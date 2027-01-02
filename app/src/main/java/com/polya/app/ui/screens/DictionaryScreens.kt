package com.polya.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun WordCardBody(s: AppState, word: Word, vm: PolyaViewModel, onConnect: () -> Unit) {
    SpacerH(7)
    if (s.wordStatus == WordStatus.LOADING) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(Modifier.size(24.dp), color = P.BlueInk, strokeWidth = 2.dp)
            SpacerW(12)
            T("Разбираем слово в контексте…", 15, false, P.PaperMuted, lineHeight = 22)
        }
        SpacerH(10)
        return
    }
    if (s.wordStatus == WordStatus.ERROR) {
        T(s.wordNotice ?: "Объяснение недоступно.", 16, false, P.PaperInk, lineHeight = 24)
        SpacerH(16)
        PButton(
            if (s.dictionarySettings.configured) "Попробовать ещё раз" else "Подключить ИИ-словарь",
            if (s.dictionarySettings.configured) vm::retryWord else onConnect,
            Modifier.fillMaxWidth(),
            paper = true,
        )
        if (s.dictionarySettings.configured) {
            SpacerH(7)
            TextButton(onClick = onConnect) { T("Настройки подключения", 14, true, P.BlueInk) }
        }
        return
    }
    if (word.sense != null) {
        T(word.sense, 12, false, P.PaperMuted, lineHeight = 17)
        SpacerH(7)
    }
    Row(verticalAlignment = Alignment.Top) {
        T(word.meaning, 16, true, P.PaperInk, Modifier.weight(1f), lineHeight = 23)
        if (word.image != null) {
            SpacerW(14)
            Image(
                painterResource(word.image),
                "Иллюстрация к слову",
                Modifier.size(113.dp, 103.dp).clip(RoundedCornerShape(11.dp)),
                contentScale = ContentScale.Crop,
            )
        }
    }
    if (word.context != null) {
        SpacerH(16)
        Rule(P.PaperLine)
        SpacerH(14)
        T("В этом предложении", 13, true, P.BlueInk, lineHeight = 19)
        SpacerH(8)
        T(word.context, 15, false, P.PaperInk, lineHeight = 22)
    }
    if (word.visualBefore != null && word.visualAfter != null) {
        SpacerH(16)
        T("Представь наглядно", 13, true, P.BlueInk, lineHeight = 19)
        SpacerH(8)
        VisualMeaning(word.visualBefore, word.visualAfter, word.visualKind)
    }
    if (word.example != null) {
        SpacerH(16)
        T("Простой пример", 13, true, P.BlueInk, lineHeight = 19)
        SpacerH(6)
        T(word.example, 15, false, P.PaperInk, lineHeight = 22)
    }
    if (!word.sourceTitle.isNullOrBlank()) {
        SpacerH(15)
        T("Из книги «${word.sourceTitle}»", 12, false, P.PaperMuted, lineHeight = 18, maxLines = 2)
    }
    s.wordNotice?.let {
        SpacerH(12)
        T(it, 12, false, P.PaperMuted, lineHeight = 18)
        TextButton(onClick = if (s.dictionarySettings.configured) vm::retryWord else onConnect) {
            T(
                if (s.dictionarySettings.configured) "Повторить запрос" else "Подключить словарь",
                13,
                true,
                P.BlueInk,
            )
        }
    }
    SpacerH(20)
    val saved = s.vocabulary.any { it.key == word.key }
    PButton(
        if (s.savingWord) "Сохраняем…"
        else if (saved) "Убрать из словаря" else "Сохранить в словарь",
        { vm.toggleWord(word) },
        Modifier.fillMaxWidth(),
        height = 51,
        paper = true,
        icon = if (saved) R.drawable.ic_check else R.drawable.ic_bookmark,
        enabled = !s.savingWord,
    )
    if (word.ai) {
        SpacerH(8)
        T(
            "Объяснение сгенерировано ИИ. Возможны неточности.",
            11,
            false,
            P.PaperMuted,
            lineHeight = 15,
        )
    }
}

@Composable
private fun VisualMeaning(before: String, after: String, kind: String?) {
    val icon =
        when (kind) {
            "emotion" -> R.drawable.ic_heart
            "person" -> R.drawable.ic_book
            "speech" -> R.drawable.ic_chat
            "place" -> R.drawable.ic_home
            "thought" -> R.drawable.ic_book
            else -> R.drawable.ic_right
        }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(P.Paper).padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Glyph(icon, null, 22, P.BlueInk)
            SpacerH(8)
            T(
                before,
                13,
                true,
                P.PaperInk,
                lineHeight = 18,
                align = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        SpacerW(5)
        Glyph(R.drawable.ic_right, null, 17, P.BlueInk)
        SpacerW(5)
        Column(
            Modifier.weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(P.Accent.copy(alpha = .28f))
                .padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Glyph(R.drawable.ic_check, null, 22, P.BlueInk)
            SpacerH(8)
            T(
                after,
                13,
                true,
                P.PaperInk,
                lineHeight = 18,
                align = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
}

@Composable
fun SavedWordDetail(s: AppState, vm: PolyaViewModel) {
    val word = s.word
    var connection by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(P.Paper)) {
        Header("Словарь", vm::back, light = true)
        if (word != null)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp)) {
                T(word.title, 32, true, P.PaperInk, lineHeight = 37, spacing = -.7f)
                if (!word.sentence.isNullOrBlank()) {
                    SpacerH(10)
                    T("Как встретилось в книге", 12, true, P.BlueInk, lineHeight = 18)
                    SpacerH(6)
                    T(word.sentence, 14, false, P.PaperMuted, lineHeight = 20)
                }
                SpacerH(12)
                WordCardBody(s, word, vm, { connection = true })
                SpacerH(20)
            }
    }
    if (connection) DictionarySettingsDialog(s, vm) { connection = false }
}

@Composable
fun DictionarySettingsDialog(s: AppState, vm: PolyaViewModel, onDismiss: () -> Unit) {
    var endpoint by remember { mutableStateOf(s.dictionarySettings.endpoint) }
    var token by remember { mutableStateOf(s.dictionarySettings.token) }
    var consent by remember { mutableStateOf(s.dictionarySettings.configured) }
    val valid =
        validateEndpoint(endpoint) != null &&
            token.trim().length in 24..256 &&
            token.trim().none { it.isWhitespace() } &&
            consent
    AlertDialog(
        onDismissRequest = { if (!s.savingDictionarySettings) onDismiss() },
        title = { T("ИИ-словарь", 23, true) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                T(
                    "Подключи свой сервер словаря. Ключ OpenAI хранится на сервере, не в приложении.",
                    14,
                    false,
                    P.Muted,
                    lineHeight = 21,
                )
                SpacerH(12)
                OutlinedTextField(
                    endpoint,
                    {
                        endpoint = it
                        consent = false
                    },
                    label = { Text("Адрес сервера") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                SpacerH(8)
                OutlinedTextField(
                    token,
                    { token = it },
                    label = { Text("Код доступа") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth(),
                )
                SpacerH(10)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(consent, { consent = it })
                    T(
                        "Разрешаю отправлять на этот сервер только выбранное слово и одно предложение для объяснения.",
                        13,
                        false,
                        P.Text,
                        Modifier.weight(1f),
                        lineHeight = 19,
                    )
                }
                if (s.dictionarySettings.configured) {
                    TextButton(
                        onClick = {
                            vm.configureDictionary("", "")
                            onDismiss()
                        },
                        enabled = !s.savingDictionarySettings,
                    ) {
                        T("Отключить ИИ", 14, true, P.Accent)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.configureDictionary(endpoint, token)
                    onDismiss()
                },
                enabled = valid && !s.savingDictionarySettings,
            ) {
                T("Сохранить", 14, true, P.Accent)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { T("Отмена", 14, false, P.Muted) } },
    )
}
