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
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import java.time.LocalDate

data class AppState(
    val local:LocalData=LocalData(),
    val screen:Screen=Screen.HOME,
    val backStack:List<Screen> = emptyList(),
    val selectedBookId:String="rem",
    val chapters:List<Chapter> = Demo.sample,
    val chapter:Int=0,
    val word:Word?=null,
    val wordQuery:WordQuery?=null,
    val wordStatus:WordStatus=WordStatus.READY,
    val wordNotice:String?=null,
    val dictionarySettings:DictionarySettings=DictionarySettings(),
    val vocabulary:List<Word> = emptyList(),
    val savingWord:Boolean=false,
    val savingDictionarySettings:Boolean=false,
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
    private val dictionaryClient = DictionaryClient()
    private var lookupJob: Job? = null
    private var lookupGeneration = 0L
    init {
        viewModelScope.launch {
            try {
                val data=repo.load()
                val saved=try{repo.dictionary.initialize(data.savedWords)}catch(e:CancellationException){throw e}
                    catch(_:Exception){note("Не удалось открыть личный словарь.");emptyList()}
                val settings=try{repo.dictionaryConfig.load()}catch(e:CancellationException){throw e}
                    catch(_:Exception){DictionarySettings()}
                _state.update { it.copy(local=data,vocabulary=saved,dictionarySettings=settings,ready=true) }
            } catch(e:CancellationException){throw e}
            catch(e:Exception){_state.update{it.copy(ready=true,message="Не удалось загрузить локальные данные.")}}
        }
    }
    private fun write(transform:(LocalData)->LocalData){if(!_state.value.ready)return;val new=transform(_state.value.local);_state.update{it.copy(local=new)};repo.save(new)}
    fun tab(screen:Screen){cancelLookup();_state.update{it.copy(screen=screen,backStack=emptyList(),word=null,wordQuery=null,wordNotice=null)}}
    fun go(screen:Screen){if(_state.value.screen==screen)return;cancelLookup();_state.update{it.copy(screen=screen,backStack=it.backStack+it.screen,word=null,wordQuery=null,wordNotice=null)}}
    fun back(){
        if(_state.value.screen==Screen.READER && _state.value.word!=null){closeWord();return}
        cancelLookup()
        _state.update{it.copy(screen=it.backStack.lastOrNull() ?: Screen.HOME,backStack=it.backStack.dropLast(1),word=null,wordQuery=null,wordNotice=null)}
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
        if(next!=s.chapter){closeWord();savePosition(Position(next));_state.update{it.copy(chapter=next)}}
    }
    fun savePosition(position:Position){val id=_state.value.selectedBookId
        if(_state.value.local.positions[id]!=position)write{it.copy(positions=it.positions+(id to position))}
    }
    private fun cancelLookup(){lookupGeneration++;lookupJob?.cancel();lookupJob=null}
    fun closeWord(){cancelLookup();_state.update{it.copy(word=null,wordQuery=null,wordNotice=null,wordStatus=WordStatus.READY)}}
    fun openSavedWord(word:Word){
        go(Screen.WORD_DETAIL)
        _state.update{it.copy(word=word,wordQuery=null,wordNotice=null,wordStatus=WordStatus.READY)}
    }
    fun pickWord(query:WordQuery,force:Boolean=false){
        if(query.raw.isBlank()||query.raw.length>80)return
        cancelLookup()
        val generation=lookupGeneration
        val fallback=offlineWord(query)
        val placeholder=Word("pending",query.raw.replaceFirstChar{it.titlecase()},"",sentence=query.sentence,sourceTitle=query.sourceTitle)
        val settings=_state.value.dictionarySettings
        _state.update{it.copy(word=placeholder,wordQuery=query,wordNotice=null,wordStatus=WordStatus.LOADING)}
        lookupJob=viewModelScope.launch {
            try {
                if(!force){
                    val cache=repo.dictionary.cached(query)
                    if(cache!=null){
                        if(generation==lookupGeneration)_state.update{it.copy(word=cache,wordStatus=WordStatus.READY)}
                        return@launch
                    }
                }
                if(!settings.configured){
                    if(generation==lookupGeneration)_state.update{it.copy(word=fallback?:placeholder,wordStatus=if(fallback!=null)WordStatus.READY else WordStatus.ERROR,
                        wordNotice=if(fallback!=null)"Офлайн-определение. Для точного смысла по контексту подключи ИИ." else "Подключи ИИ-словарь, чтобы объяснить это слово.")}
                    return@launch
                }
                val result=dictionaryClient.explain(settings,query)
                // The user can close/select another word during a request. Never replace the newer card.
                if(generation!=lookupGeneration)return@launch
                _state.update{it.copy(word=result,wordStatus=WordStatus.READY,wordNotice=null)}
                try{repo.dictionary.cache(query,result)}catch(e:CancellationException){throw e}catch(_:Exception){/* result remains usable */}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(generation==lookupGeneration)_state.update{it.copy(word=fallback?:placeholder,wordStatus=if(fallback!=null)WordStatus.READY else WordStatus.ERROR,
                    wordNotice=if(fallback!=null)"Связь со словарём недоступна. Показываем офлайн-значение." else (e as? DictionaryException)?.message?:"Не удалось получить объяснение. Проверь интернет.")}
            }
        }
    }
    fun retryWord(){_state.value.wordQuery?.let{pickWord(it,true)}}
    fun configureDictionary(endpoint:String,token:String){
        if(_state.value.savingDictionarySettings)return
        val cleanToken=token.trim()
        val config=if(endpoint.isBlank()&&cleanToken.isBlank()) DictionarySettings() else {
            val url=validateEndpoint(endpoint)
            if(url==null){note("Укажи HTTPS-адрес сервера словаря.");return}
            if(cleanToken.startsWith("sk-")){note("Не вводи ключ OpenAI. Нужен отдельный код доступа к сервису.");return}
            if(cleanToken.length !in 24..256 || cleanToken.any{it.isWhitespace()}){note("Укажи код доступа к сервису (24–256 символов).");return}
            DictionarySettings(url,cleanToken)
        }
        _state.update{it.copy(savingDictionarySettings=true)}
        viewModelScope.launch{
            try{
                repo.dictionaryConfig.save(config)
                _state.update{it.copy(dictionarySettings=config,savingDictionarySettings=false)}
                note(if(config.configured)"Подключение сохранено." else "ИИ-словарь отключён.")
                retryWord()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){_state.update{it.copy(savingDictionarySettings=false)};note("Не удалось сохранить подключение.")}
        }
    }
    fun toggleWord(word:Word){
        val s=_state.value
        if(s.savingWord||s.wordStatus!=WordStatus.READY||word.meaning.isBlank()||word.key=="pending")return
        val save=s.vocabulary.none{it.key==word.key}
        _state.update{it.copy(savingWord=true)}
        viewModelScope.launch{
            try{
                val words=repo.dictionary.setSaved(word,save)
                _state.update{it.copy(vocabulary=words,savingWord=false)}
            }catch(e:CancellationException){throw e}
            catch(_:Exception){_state.update{it.copy(savingWord=false)};note("Не удалось сохранить слово.")}
        }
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
    override fun onCleared(){cancelLookup();repo.close();repo.dictionary.close();super.onCleared()}
    companion object {
        fun factory(repository:()->LocalRepository)=object:ViewModelProvider.Factory{
            @Suppress("UNCHECKED_CAST")
            override fun <T:ViewModel> create(modelClass:Class<T>):T=PolyaViewModel(repository()) as T
        }
    }
}
