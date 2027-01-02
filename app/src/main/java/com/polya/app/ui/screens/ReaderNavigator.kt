package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class ReaderPanel {
    CONTENTS,
    SEARCH,
    MARKS,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderNavigator(s: AppState, vm: PolyaViewModel, initial: ReaderPanel, onDismiss: () -> Unit) {
    val pdf = s.selectedBook.format == BookFormat.PDF
    val choices = if (pdf) listOf(ReaderPanel.CONTENTS, ReaderPanel.MARKS) else ReaderPanel.entries
    var panel by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<ReaderHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf((s.chapter + 1).toString()) }
    val marks = s.local.readerMarks.filter { it.bookId == s.selectedBookId }
    LaunchedEffect(query, s.chapters) {
        results = emptyList()
        if (query.trim().length < 2) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(220)
        results = withContext(Dispatchers.Default) { matchingParagraphs(s.chapters, query) }
        searching = false
    }
    fun jump(chapter: Int, paragraph: Int = 0, offset: Int = 0, highlight: String = "") {
        vm.jumpReading(chapter, paragraph, offset, highlight)
        onDismiss()
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = P.Surface,
        contentColor = P.Text,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp).navigationBarsPadding().imePadding()
        ) {
            Tabs(
                choices.map {
                    when (it) {
                        ReaderPanel.CONTENTS -> if (pdf) "Страница" else "Оглавление"
                        ReaderPanel.SEARCH -> "Поиск"
                        ReaderPanel.MARKS -> "Закладки"
                    }
                },
                choices.indexOf(panel).coerceAtLeast(0),
                { panel = choices[it] },
                gap = 12,
            )
            SpacerH(16)
            when (panel) {
                ReaderPanel.CONTENTS ->
                    if (pdf) {
                        T("Перейти к странице", 19, true)
                        SpacerH(12)
                        InputField(
                            page,
                            { page = it.filter(Char::isDigit).take(4) },
                            "Номер страницы",
                            maxLength = 4,
                        )
                        SpacerH(8)
                        T("Всего ${s.selectedBook.chapterCount} страниц", 13, false, P.Muted)
                        SpacerH(16)
                        PButton(
                            "Перейти",
                            { page.toIntOrNull()?.let { jump(it - 1) } },
                            Modifier.fillMaxWidth(),
                            enabled = (page.toIntOrNull() ?: 0) in 1..s.selectedBook.chapterCount,
                        )
                        SpacerH(24)
                    } else
                        LazyColumn(Modifier.heightIn(max = 460.dp)) {
                            items(s.chapters.size) { i ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable { jump(i) }
                                        .padding(vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    T(
                                        "${i+1}",
                                        13,
                                        true,
                                        if (i == s.chapter) P.Accent else P.Muted,
                                        Modifier.width(38.dp),
                                    )
                                    T(
                                        s.chapters[i].title,
                                        16,
                                        i == s.chapter,
                                        if (i == s.chapter) P.Accent else P.Text,
                                        Modifier.weight(1f),
                                        lineHeight = 22,
                                    )
                                    if (i == s.chapter)
                                        Glyph(R.drawable.ic_check, "Текущий раздел", 18, P.Accent)
                                    else Glyph(R.drawable.ic_right, null, 17, P.Muted)
                                }
                                Rule()
                            }
                        }
                ReaderPanel.SEARCH -> {
                    InputField(query, { query = it }, "Найти в книге", maxLength = 120)
                    SpacerH(10)
                    T(
                        if (searching) "Ищем…"
                        else if (query.trim().length < 2) "Введи хотя бы два символа"
                        else if (results.size == 100) "Первые 100 совпадений"
                        else "Найдено: ${results.size}",
                        13,
                        false,
                        P.Muted,
                    )
                    LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(results, key = { "${it.chapter}:${it.paragraph}" }) { hit ->
                            Column(
                                Modifier.fillMaxWidth()
                                    .clickable {
                                        jump(hit.chapter, hit.paragraph, highlight = query.trim())
                                    }
                                    .padding(vertical = 13.dp)
                            ) {
                                T(s.chapters[hit.chapter].title, 12, true, P.Accent, maxLines = 2)
                                SpacerH(5)
                                T(hit.snippet, 15, false, P.Text, lineHeight = 22)
                            }
                            Rule()
                        }
                    }
                }
                ReaderPanel.MARKS -> {
                    if (marks.isEmpty())
                        Empty(
                            "Сохрани закладку в читалке или удерживай абзац, чтобы сохранить цитату."
                        )
                    else
                        LazyColumn(Modifier.heightIn(max = 460.dp)) {
                            items(marks, key = { it.id }) { mark ->
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        Modifier.weight(1f).clickable {
                                            jump(mark.chapter, mark.paragraph, mark.offset)
                                        }
                                    ) {
                                        T(
                                            if (mark.quote.isBlank()) "Закладка" else "Цитата",
                                            12,
                                            true,
                                            P.Accent,
                                        )
                                        SpacerH(4)
                                        T(
                                            mark.label.ifBlank { "Раздел ${mark.chapter+1}" },
                                            14,
                                            true,
                                        )
                                        if (mark.quote.isNotBlank()) {
                                            SpacerH(5)
                                            T(
                                                mark.quote,
                                                14,
                                                false,
                                                P.Muted,
                                                maxLines = 4,
                                                lineHeight = 20,
                                            )
                                        }
                                    }
                                    IconAction(
                                        R.drawable.ic_close,
                                        "Удалить закладку или цитату",
                                        { vm.removeReaderMark(mark.id) },
                                        P.Muted,
                                        18,
                                    )
                                }
                                Rule()
                            }
                        }
                }
            }
            SpacerH(24)
        }
    }
}
