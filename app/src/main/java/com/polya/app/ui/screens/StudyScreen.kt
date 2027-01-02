package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun StudyScreen(s: AppState, vm: PolyaViewModel) {
    val session = s.studySession
    Column(Modifier.fillMaxSize()) {
        Header("Повторение", vm::back)
        if (session == null) {
            Empty("Открой словарь, чтобы начать повторение.")
            return@Column
        }
        if (session.completed) {
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                T("Повторение завершено", 27, true, align = TextAlign.Center)
                SpacerH(16)
                T("${session.remembered} / ${session.keys.size}", 47, true, P.Accent)
                T("Вспомнил самостоятельно", 14, false, P.Muted)
                SpacerH(12)
                T("${session.difficult} — нужно закрепить", 14, false, P.Muted)
                SpacerH(24)
                PButton("В словарь", vm::back, Modifier.fillMaxWidth())
            }
            return@Column
        }
        val word = s.vocabulary.firstOrNull { it.key == session.currentKey }
        var revealed by rememberSaveable(session.id, session.currentKey) { mutableStateOf(false) }
        Column(
            Modifier.weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(
                    "${session.index+1} из ${session.keys.size}",
                    14,
                    true,
                    P.Accent,
                    Modifier.weight(1f),
                )
                T("Вспомни значение", 13, false, P.Muted)
            }
            SpacerH(10)
            Progress(session.index.toFloat() / session.keys.size)
            SpacerH(24)
            Column(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(P.Surface)
                    .border(1.dp, P.Line, RoundedCornerShape(22.dp))
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (word == null) {
                    T("Слово удалено", 20, true)
                    SpacerH(12)
                    PButton("В словарь", vm::back, Modifier.fillMaxWidth())
                    return@Column
                }
                T(word.title, 32, true, align = TextAlign.Center, lineHeight = 40)
                if (!revealed) {
                    SpacerH(24)
                    T("Что означает это слово?", 15, false, P.Muted, align = TextAlign.Center)
                }
                if (revealed) {
                    SpacerH(20)
                    Rule()
                    SpacerH(18)
                    T(word.meaning, 19, true, align = TextAlign.Center, lineHeight = 27)
                    if (!word.example.isNullOrBlank()) {
                        SpacerH(14)
                        T(
                            word.example,
                            15,
                            false,
                            P.Muted,
                            align = TextAlign.Center,
                            lineHeight = 22,
                        )
                    }
                    if (!word.visualBefore.isNullOrBlank() && !word.visualAfter.isNullOrBlank()) {
                        SpacerH(14)
                        T(
                            word.visualBefore + " → " + word.visualAfter,
                            14,
                            false,
                            P.Accent,
                            align = TextAlign.Center,
                            lineHeight = 20,
                        )
                    }
                }
            }
            if (revealed && word != null) {
                SpacerH(22)
                T("Насколько хорошо ты вспомнил?", 15, true)
            }
        }
        if (word != null)
            Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp)) {
                if (!revealed)
                    PButton(
                        "Показать значение",
                        { revealed = true },
                        Modifier.fillMaxWidth(),
                        height = 54,
                    )
                else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PButton(
                            "Не помню",
                            { vm.gradeStudy(StudyGrade.AGAIN) },
                            Modifier.weight(1f),
                            secondary = true,
                            enabled = !s.studyBusy,
                        )
                        PButton(
                            "С трудом",
                            { vm.gradeStudy(StudyGrade.HARD) },
                            Modifier.weight(1f),
                            secondary = true,
                            enabled = !s.studyBusy,
                        )
                    }
                    SpacerH(10)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PButton(
                            "Помню",
                            { vm.gradeStudy(StudyGrade.GOOD) },
                            Modifier.weight(1f),
                            enabled = !s.studyBusy,
                        )
                        PButton(
                            "Легко",
                            { vm.gradeStudy(StudyGrade.EASY) },
                            Modifier.weight(1f),
                            secondary = true,
                            enabled = !s.studyBusy,
                        )
                    }
                    SpacerH(8)
                    T(
                        "Не помню — через 10 минут. Остальные — по расписанию.",
                        12,
                        false,
                        P.Muted,
                        lineHeight = 17,
                    )
                }
            }
    }
}
