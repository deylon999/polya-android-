package com.polya.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.polya.app.data.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.LocalDate

data class AppState(
    val local:LocalData=LocalData(),
    val screen:Screen=Screen.HOME,
    val backStack:List<Screen> = emptyList(),
    val selectedBookId:String="rem",
    val chapters:List<Chapter> = Demo.sample,
    val chapter:Int=0,
    val word:Word?=null,
    val busy:Boolean=false,
    val ready:Boolean=false,
    val message:String?=null,
    val shelf:Shelf=Shelf.READING,
    val newReviews:Boolean=false,
    val fontSize:Int=19
) {
    val books get() = Demo.books + local.books
    val selectedBook get() = books.firstOrNull{it.id==selectedBookId} ?: Demo.books.first()
}
class PolyaViewModel(private val repo:LocalRepository):ViewModel() {
    private val _state=MutableStateFlow(AppState())
    val state:StateFlow<AppState> = _state.asStateFlow()
    init { viewModelScope.launch { runCatching{repo.load()}.onSuccess { data -> _state.update { it.copy(local=data,ready=true) } }.onFailure { _state.update{it.copy(ready=true,message="Не удалось загрузить локальные данные.")} } } }
    private fun write(transform:(LocalData)->LocalData){if(!_state.value.ready)return;val new=transform(_state.value.local);_state.update{it.copy(local=new)};repo.save(new)}
    fun tab(screen:Screen){_state.update{it.copy(screen=screen,backStack=emptyList(),word=null)}}
    fun go(screen:Screen){_state.update{if(it.screen==screen)it else it.copy(screen=screen,backStack=it.backStack+it.screen,word=null)}}
    fun back(){
        if(_state.value.word!=null){closeWord();return}
        _state.update{it.copy(screen=it.backStack.lastOrNull() ?: Screen.HOME,backStack=it.backStack.dropLast(1),word=null)}
    }
    fun detail(book:Book){_state.update{it.copy(selectedBookId=book.id)};go(Screen.DETAIL)}
    fun read(book:Book,word:Word?=null){
        if(_state.value.busy)return
        if(!book.imported && book.id!="rem"){note("В демонстрации доступен только фрагмент «Три товарища». Добавь свой EPUB.");return}
        _state.update{it.copy(selectedBookId=book.id,busy=true)}
        viewModelScope.launch {
            runCatching{repo.chapters(book)}.onSuccess { chapters ->
                if(chapters.isEmpty()){note("Эта книга не содержит доступного текста.");_state.update{it.copy(busy=false)};return@onSuccess}
                val position=_state.value.local.positions[book.id] ?: Position()
                _state.update{it.copy(chapters=chapters,chapter=position.chapter.coerceIn(0,chapters.lastIndex),busy=false)}
                go(Screen.READER)
                if(word!=null)_state.update{it.copy(word=word)}
            }.onFailure { _state.update{it.copy(busy=false)};note("Не удалось открыть книгу.") }
        }
    }
    fun finish(book:Book){write{it.copy(finished=it.finished+book.id)};tab(Screen.LIBRARY);shelf(Shelf.FINISHED);note("Книга отмечена как прочитанная.")}
    fun nextChapter(delta:Int){
        val s=_state.value;val next=(s.chapter+delta).coerceIn(0,s.chapters.lastIndex)
        if(next!=s.chapter){savePosition(Position(next));_state.update{it.copy(chapter=next,word=null)}}
    }
    fun savePosition(position:Position){val id=_state.value.selectedBookId
        if(_state.value.local.positions[id]!=position)write{it.copy(positions=it.positions+(id to position))}
    }
    fun pickWord(raw:String){
        val known=resolveWord(raw)
        if(known!=null)_state.update{it.copy(word=known)}
        else _state.update{it.copy(word=Word(normalizeWord(raw),raw.replaceFirstChar{c->c.titlecase()},"Объяснение этого слова появится после подключения ИИ-словаря."))}
    }
    fun closeWord(){_state.update{it.copy(word=null)}}
    fun toggleWord(word:Word){
        if(Demo.words.none{it.key==word.key}){note("Для этого слова пока нет проверенного объяснения.");return}
        write{it.copy(savedWords=toggle(it.savedWords,word.key))}
    }
    fun want(book:Book){write{it.copy(want=toggle(it.want,book.id))};note(if(book.id in _state.value.local.want)"Добавлено в «Хочу прочитать»" else "Удалено из списка")}
    fun like(id:String){write{it.copy(likes=toggle(it.likes,id))}}
    fun bookmark(id:String){write{it.copy(bookmarks=toggle(it.bookmarks,id))}}
    fun shelf(value:Shelf){_state.update{it.copy(shelf=value)}}
    fun sort(new:Boolean){_state.update{it.copy(newReviews=new)}}
    fun note(message:String){_state.update{it.copy(message=message)}}
    fun dismissNote(){_state.update{it.copy(message=null)}}
    fun changeFont(delta:Int){_state.update{it.copy(fontSize=(it.fontSize+delta).coerceIn(15,27))}}
    fun submit(rating:Int,title:String,body:String,spoilers:Boolean){
        if(title.isBlank()||body.isBlank()){note("Добавь заголовок и текст рецензии.");return}
        val draft=ReviewDraft(_state.value.selectedBookId,rating.coerceIn(0,100),title.trim(),body.trim(),spoilers)
        write{it.copy(drafts=(listOf(draft)+it.drafts).take(100))}
        note("Рецензия сохранена локально. Отправка появится после подключения сервера.")
        go(Screen.DRAFTS)
    }
    fun import(uri:Uri){
        if(_state.value.busy)return
        _state.update{it.copy(busy=true)}
        viewModelScope.launch {
            runCatching{repo.importEpub(uri)}.onSuccess { book ->
                write{it.copy(books=it.books+book)};_state.update{it.copy(busy=false,shelf=Shelf.READING)}
                tab(Screen.LIBRARY);note("Книга добавлена.")
            }.onFailure { e -> _state.update{it.copy(busy=false)};note(e.message?.take(160) ?: "Не удалось импортировать EPUB.") }
        }
    }
    fun tickReading(seconds:Int){
        val date=LocalDate.now().toString()
        write { data ->
            val duration=(data.seconds[date] ?: 0)+seconds
            data.copy(seconds=data.seconds+(date to duration),days=if(duration>=60)data.days+date else data.days)
        }
    }
    private fun toggle(set:Set<String>,value:String)= if(value in set)set-value else set+value
    override fun onCleared(){repo.close();super.onCleared()}
    companion object {
        fun factory(repository:()->LocalRepository)=object:ViewModelProvider.Factory{
            @Suppress("UNCHECKED_CAST")
            override fun <T:ViewModel> create(modelClass:Class<T>):T=PolyaViewModel(repository()) as T
        }
    }
}
