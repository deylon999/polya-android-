package com.polya.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull

private val wordsPattern=Regex("""[\p{L}\p{M}]+(?:[-'’][\p{L}\p{M}]+)*""")
@Composable fun Reader(s:AppState,vm:PolyaViewModel){
    val book=s.selectedBook
    val chapter=s.chapters.getOrNull(s.chapter) ?: return
    var settings by remember{mutableStateOf(false)}
    var dictionarySettings by remember{mutableStateOf(false)}
    val owner=LocalLifecycleOwner.current
    LaunchedEffect(owner,book.id){
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED){
            while(true){delay(30_000);vm.tickReading(30)}
        }
    }
    Column(Modifier.fillMaxSize().background(P.Paper)){
        Header(book.title,vm::back,R.drawable.ic_more,"Настройки чтения",{settings=true},true)
        Box(Modifier.padding(horizontal=24.dp)){Rule(P.PaperLine)}
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
            val sheetMax=maxHeight*.88f
            key(book.id,s.chapter){
                val p=s.local.positions[book.id]
                val initial=if(p?.chapter==s.chapter) p else null
                val list=rememberLazyListState((initial?.paragraph?:0).coerceIn(0,chapter.paragraphs.size), (initial?.offset?:0).coerceIn(0,20000))
                LaunchedEffect(list,s.chapter,book.id){
                    snapshotFlow{
                        if(!list.isScrollInProgress){
                            val paragraph=list.firstVisibleItemIndex
                            val fraction=(paragraph.toFloat()/chapter.paragraphs.size.coerceAtLeast(1)).coerceIn(0f,1f)
                            val permille=(((s.chapter+fraction)/s.chapters.size)*1000).toInt().coerceIn(0,1000)
                            Position(s.chapter,paragraph,list.firstVisibleItemScrollOffset,permille)
                        } else null
                    }.filterNotNull().distinctUntilChanged().collect{vm.savePosition(it)}
                }
                LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(start=24.dp,end=24.dp,top=23.dp,bottom=32.dp)){
                    item(key="chapter-head"){
                        T(chapter.title,11,true,P.PaperMuted,lineHeight=16,spacing=.75f)
                        if(!book.imported){SpacerH(8);T("Демонстрационный фрагмент",11,false,P.PaperMuted,lineHeight=15)}
                        SpacerH(24)
                    }
                    itemsIndexed(chapter.paragraphs,key={i,_->i}){_,paragraph->
                        ReaderParagraph(paragraph,s.fontSize,{q->vm.pickWord(q.copy(sourceTitle=book.title))},!book.imported);SpacerH(27)
                    }
                    item(key="chapter-footer"){
                        Rule(P.PaperLine);SpacerH(12)
                        Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                            if(s.chapter>0)PButton("Предыдущая",{vm.nextChapter(-1)},Modifier.weight(1f),paper=true)
                            if(s.chapter<s.chapters.lastIndex)PButton("Следующая",{vm.nextChapter(1)},Modifier.weight(1f),paper=true)
                            else if(book.imported)PButton("Прочитано",{vm.finish(book)},Modifier.weight(1f),paper=true)
                        }
                    }
                }
            }
            val word=s.word
            ReaderSheetVisibility(visible=word!=null,modifier=Modifier.align(Alignment.BottomCenter)){
                if(word!=null)Column(Modifier.fillMaxWidth().heightIn(max=sheetMax)
                    .clip(RoundedCornerShape(topStart=26.dp,topEnd=26.dp)).background(P.White)
                    .verticalScroll(rememberScrollState()).padding(horizontal=24.dp)){
                    SpacerH(11);Box(Modifier.align(Alignment.CenterHorizontally).width(40.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(P.PaperLine))
                    SpacerH(13)
                    Row(verticalAlignment=Alignment.CenterVertically){
                        T(word.title,29,true,P.PaperInk,Modifier.weight(1f),lineHeight=35,spacing=-.7f)
                        IconAction(R.drawable.ic_close,"Закрыть определение",vm::closeWord,P.PaperMuted,21,44)
                    }
                    WordCardBody(s,word,vm,{dictionarySettings=true})
                    SpacerH(13)
                }
            }
        }
    }
    if(dictionarySettings)DictionarySettingsDialog(s,vm){dictionarySettings=false}
    if(settings)AlertDialog(onDismissRequest={settings=false},title={T("Размер текста",21,true)},
        text={Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            IconAction(R.drawable.ic_minus,"Меньше",{vm.changeFont(-1)});T("${s.fontSize}",24,true,P.Accent)
            IconAction(R.drawable.ic_plus,"Больше",{vm.changeFont(1)})
        }},confirmButton={TextButton(onClick={settings=false}){T("Готово",15,true,P.Accent)}})
}
@Composable
private fun ReaderSheetVisibility(
    visible: Boolean,
    modifier: Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        content = content
    )
}

@Composable private fun ReaderParagraph(paragraph:String,fontSize:Int,onWord:(WordQuery)->Unit,demo:Boolean){
    var layout by remember(paragraph){mutableStateOf<TextLayoutResult?>(null)}
    val currentOnWord by rememberUpdatedState(onWord)
    val ranges=remember(paragraph){wordsPattern.findAll(paragraph).toList()}
    val annotated=remember(paragraph,demo){buildAnnotatedString{
        append(paragraph)
        if(demo)ranges.forEach{match->if(resolveWord(match.value)?.key=="тщеславие"){
            addStyle(SpanStyle(color=P.BlueInk,background=Color(0xFFDCE6F2),textDecoration=TextDecoration.Underline),match.range.first,match.range.last+1)
        }}
    }}
    Text(annotated,Modifier.fillMaxWidth().pointerInput(paragraph){
        detectTapGestures{point->
            val result=layout ?: return@detectTapGestures
            val offset=result.getOffsetForPosition(point)
            if(offset<paragraph.length && result.getBoundingBox(offset).contains(point))
                ranges.firstOrNull{offset in it.range}?.let{currentOnWord(wordQuery(paragraph,it.range))}
        }
    },style=TextStyle(color=P.PaperInk,fontFamily=P.FontRead,fontSize=fontSize.sp,lineHeight=(fontSize*1.6f).sp),
        onTextLayout={layout=it})
}
