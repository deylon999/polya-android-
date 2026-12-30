package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import kotlin.math.roundToInt

@Composable fun InputField(value:String,onChange:(String)->Unit,placeholder:String="",
                           singleLine:Boolean=true,maxLength:Int=2000,
                           modifier:Modifier=Modifier,height:Dp=if(singleLine)50.dp else 156.dp){
    BasicTextField(value,{onChange(it.take(maxLength))},modifier.fillMaxWidth().height(height)
        .clip(RoundedCornerShape(12.dp)).background(P.Surface).padding(horizontal=14.dp,vertical=13.dp),
        textStyle=TextStyle(color=P.Text,fontFamily=P.FontUI,fontSize=15.sp,lineHeight=22.sp),
        cursorBrush=SolidColor(P.Accent),singleLine=singleLine,
        decorationBox={inner->
            Box(Modifier.fillMaxSize(),contentAlignment=if(singleLine)Alignment.CenterStart else Alignment.TopStart){
                if(value.isEmpty())T(placeholder,15,false,P.Muted,lineHeight=22)
                inner()
            }
        })
}
@Composable fun Editor(s:AppState,vm:PolyaViewModel){
    val book=s.selectedBook
    var score by rememberSaveable(book.id){mutableIntStateOf(92)}
    var title by rememberSaveable(book.id){mutableStateOf("")}
    var body by rememberSaveable(book.id){mutableStateOf("")}
    var spoiler by rememberSaveable(book.id){mutableStateOf(false)}
    Column(Modifier.fillMaxSize()){
        Header("Новая рецензия",vm::back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=24.dp)){
            SpacerH(10)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp)).background(P.Surface).padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                Cover(book,39.dp,54.dp);SpacerW(13)
                Column(Modifier.weight(1f)){T(book.title,16,true,lineHeight=22);T(book.author,13,false,P.Muted,lineHeight=19)}
            }
            SpacerH(23);T("Твоя оценка",16,true,lineHeight=22)
            SpacerH(8)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Box(Modifier.clip(RoundedCornerShape(11.dp)).background(P.Raised)){IconAction(R.drawable.ic_minus,"Уменьшить оценку",{score=(score-1).coerceAtLeast(0)},box=46)}
                T(formatRating(score),64,true,P.Accent,lineHeight=72,spacing=-3f)
                Box(Modifier.clip(RoundedCornerShape(11.dp)).background(P.Raised)){IconAction(R.drawable.ic_plus,"Увеличить оценку",{score=(score+1).coerceAtMost(100)},box=46)}
            }
            Slider(value=score.toFloat(),onValueChange={score=it.roundToInt()},valueRange=0f..100f,
                colors=SliderDefaults.colors(thumbColor=P.Accent,activeTrackColor=P.Accent,inactiveTrackColor=P.Line))
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                T("0",12,false,P.Muted);T("Шаг оценки 0,1",12,false,P.Muted);T("10",12,false,P.Muted)
            }
            SpacerH(24);T("Заголовок",14,true,lineHeight=20);SpacerH(8)
            InputField(title,{title=it},"Название рецензии",maxLength=120)
            SpacerH(18);T("Рецензия",14,true,lineHeight=20);SpacerH(8)
            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(P.Surface)){
                InputField(body,{body=it},"Расскажи о своих впечатлениях",singleLine=false,height=142.dp)
                T("${body.length} / 2 000",12,false,P.Muted,Modifier.align(Alignment.End).padding(end=14.dp,bottom=11.dp))
            }
            SpacerH(16)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){T("Содержит спойлеры",14,true,lineHeight=20);T("Скрыть сюжетные повороты",12,false,P.Muted,lineHeight=18)}
                Switch(spoiler,{spoiler=it},colors=SwitchDefaults.colors(checkedThumbColor=P.Inverse,checkedTrackColor=P.Accent,uncheckedTrackColor=P.Raised,uncheckedThumbColor=P.Muted,uncheckedBorderColor=P.Line))
            };SpacerH(8)
        }
        Column(Modifier.padding(horizontal=24.dp,vertical=12.dp),horizontalAlignment=Alignment.CenterHorizontally){
            PButton("Отправить на модерацию",{vm.submit(score,title,body,spoiler)},Modifier.fillMaxWidth(),height=53)
            SpacerH(7);T("Пока рецензия сохраняется локально.",12,false,P.Muted,lineHeight=17)
        }
    }
}
@Composable fun Profile(s:AppState,vm:PolyaViewModel){
    Column(Modifier.fillMaxSize()){
        Header("Профиль",vm::back)
        Column(Modifier.padding(24.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Avatar("ДС",64);SpacerW(14);Column{T("Мой профиль",23,true);T("Локальная версия",14,false,P.Muted)}
            };SpacerH(26);Rule();SpacerH(20)
            PButton("Мои рецензии · ${s.local.drafts.size}",{vm.go(Screen.DRAFTS)},Modifier.fillMaxWidth(),secondary=true)
            SpacerH(12);PButton("Мой словарь",{vm.go(Screen.WORDS)},Modifier.fillMaxWidth(),secondary=true)
            SpacerH(24);T("Данные сохраняются на этом устройстве. Серверные функции и демонстрационные данные будут заменены на реальные в следующем этапе.",14,false,P.Muted,lineHeight=21)
        }
    }
}
@Composable fun Drafts(s:AppState,vm:PolyaViewModel){
    Column(Modifier.fillMaxSize()){
        Header("Мои рецензии",vm::back)
        androidx.compose.foundation.lazy.LazyColumn(contentPadding=PaddingValues(24.dp)){
            if(s.local.drafts.isEmpty())item { Empty("У тебя ещё нет рецензий.") }
            items(s.local.drafts.size){i ->
                val d=s.local.drafts[i];val book=s.books.firstOrNull{it.id==d.bookId}
                T(book?.title ?: "Книга",14,false,P.Muted);SpacerH(8)
                Row(verticalAlignment=Alignment.CenterVertically){T(d.title,19,true,modifier=Modifier.weight(1f));T(formatRating(d.rating),27,true,P.Accent)}
                SpacerH(9);T(d.body,15,false,P.Muted,lineHeight=22)
                SpacerH(10);T("Локальный черновик · не отправлен",12,true,P.Accent)
                SpacerH(19);Rule();SpacerH(19)
            }
        }
    }
}
