package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.*

@Composable fun Settings(s:AppState,vm:PolyaViewModel){
    Column(Modifier.fillMaxSize()){
        Header("Настройки",vm::back)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp)){
            Section("Цель стрика");SpacerH(12)
            val g=s.local.goal
            Tabs(listOf("Минуты","Страницы"),g.mode.ordinal,{vm.goal(GoalMode.entries[it],10)})
            SpacerH(15)
            Stepper(if(g.mode==GoalMode.MINUTES)"${g.amount} мин" else "${g.amount} стр.",{vm.goal(g.mode,g.amount-1)},{vm.goal(g.mode,g.amount+1)})
            SpacerH(8);T(if(g.mode==GoalMode.MINUTES)"Учитывается время в открытой читалке." else "EPUB/FB2: примерно 250 слов за страницу. PDF: физические страницы. Повторный просмотр за день не прибавляет страницы.",13,false,P.Muted,lineHeight=19)
            SpacerH(24);Rule();SpacerH(20);Section("Оформление");SpacerH(14)
            ReaderOptions(s,vm,true)
        }
    }
}
@Composable private fun Stepper(label:String,minus:()->Unit,plus:()->Unit){
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
        IconAction(R.drawable.ic_minus,"Уменьшить",minus);T(label,23,true,P.Accent);IconAction(R.drawable.ic_plus,"Увеличить",plus)
    }
}
@Composable fun ReaderOptions(s:AppState,vm:PolyaViewModel,reflow:Boolean){
    val p=s.local.reader
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        ReaderTheme.entries.forEach{theme->
            val c=readerPalette(theme)
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(c.bg).clickable{vm.theme(theme)}.padding(vertical=14.dp),horizontalAlignment=Alignment.CenterHorizontally){
                T("Аа",24,true,c.ink);T(theme.label,11,true,c.ink);if(theme==p.theme)T("✓",12,true,c.ink) else SpacerH(16)
            }
        }
    }
    if(reflow){
        SpacerH(14);T("Размер текста",14,true);Stepper("${p.fontSize}",{vm.changeFont(-1)},{vm.changeFont(1)})
        SpacerH(10);T("Межстрочный интервал",14,true);Stepper("${p.spacing}%",{vm.changeSpacing(-10)},{vm.changeSpacing(10)})
    }else{SpacerH(12);T("PDF сохраняет исходную вёрстку: можно увеличивать страницу, но не менять размер букв.",13,false,P.Muted,lineHeight=19)}
}
@Composable fun ReaderSettingsDialog(s:AppState,vm:PolyaViewModel,reflow:Boolean,onDismiss:()->Unit){
    AlertDialog(onDismissRequest=onDismiss,title={T("Оформление",21,true)},text={Column{ReaderOptions(s,vm,reflow)}},confirmButton={TextButton(onClick=onDismiss){T("Готово",15,true,P.Accent)}})
}
