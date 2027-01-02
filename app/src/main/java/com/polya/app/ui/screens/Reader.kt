package com.polya.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import com.polya.app.ui.theme.*
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private val wordsPattern = Regex("""[\p{L}\p{M}]+(?:[-'’][\p{L}\p{M}]+)*""")

@Composable
fun Reader(s: AppState, vm: PolyaViewModel) {
    val book = s.selectedBook
    val chapter = s.chapters.getOrNull(s.chapter) ?: return
    var settings by remember { mutableStateOf(false) }
    var dictionarySettings by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf<ReaderPanel?>(null) }
    var quote by remember { mutableStateOf<Pair<Int, String>?>(null) }
    val owner = LocalLifecycleOwner.current
    val prefs = s.local.reader
    val palette = readerPalette(prefs.theme)
    val paused = s.word != null || settings || dictionarySettings || panel != null || quote != null
    DisposableEffect(book.id) {
        vm.startReadingSession(book.id)
        onDispose { vm.stopReadingSession() }
    }
    Column(Modifier.fillMaxSize().background(palette.bg)) {
        Header(
            book.title,
            vm::back,
            R.drawable.ic_more,
            "Настройки чтения",
            { settings = true },
            palette.light,
        )
        Rule(palette.line)
        key(book.id, s.chapter, s.readerJump) {
            val p = s.local.positions[book.id]
            val initial = if (p?.chapter == s.chapter) p else null
            val list =
                rememberLazyListState(
                    (initial?.paragraph ?: 0).coerceIn(0, chapter.paragraphs.size + 1),
                    (initial?.offset ?: 0).coerceIn(0, 20000),
                )
            val scope = rememberCoroutineScope()
            val pageMode = prefs.mode == ReaderMode.SCREEN
            val position by remember {
                derivedStateOf {
                    Position(
                        s.chapter,
                        list.firstVisibleItemIndex,
                        list.firstVisibleItemScrollOffset,
                        s.readingIndex.progress(s.chapter, list.firstVisibleItemIndex),
                    )
                }
            }
            val bookmarked =
                s.local.readerMarks.any {
                    it.bookId == book.id &&
                        it.chapter == s.chapter &&
                        it.paragraph == position.paragraph &&
                        it.quote.isBlank()
                }
            fun step(direction: Int) {
                if (list.isScrollInProgress || paused) return
                if (direction > 0 && !list.canScrollForward) {
                    if (s.chapter < s.chapters.lastIndex) vm.nextChapter(1)
                    else if (book.imported) vm.finish(book)
                    return
                }
                if (direction < 0 && !list.canScrollBackward) {
                    if (s.chapter > 0)
                        vm.jumpReading(
                            s.chapter - 1,
                            (s.chapters[s.chapter - 1].paragraphs.size - 1).coerceAtLeast(0),
                        )
                    return
                }
                scope.launch {
                    val viewport =
                        list.layoutInfo.viewportEndOffset - list.layoutInfo.viewportStartOffset
                    list.animateScrollBy(direction * (viewport - 48).coerceAtLeast(120).toFloat())
                }
            }
            val currentStep by rememberUpdatedState<(Int) -> Unit>({ step(it) })
            LaunchedEffect(owner, list, book.id, s.chapter, paused) {
                if (!paused)
                    owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                        fun visible() =
                            list.layoutInfo.visibleItemsInfo
                                .filter { item ->
                                    item.index in 1..chapter.paragraphs.size &&
                                        minOf(
                                            item.offset + item.size,
                                            list.layoutInfo.viewportEndOffset,
                                        ) -
                                            maxOf(
                                                item.offset,
                                                list.layoutInfo.viewportStartOffset,
                                            ) >=
                                            minOf(
                                                item.size,
                                                (list.layoutInfo.viewportEndOffset -
                                                    list.layoutInfo.viewportStartOffset),
                                            ) / 2
                                }
                                .map { it.index - 1 }
                                .toSet()
                        while (true) {
                            val before = visible()
                            delay(10_000)
                            vm.tickReading(
                                10,
                                before.intersect(visible()).map { i ->
                                    ReadingSegment(
                                        "${book.id}:${s.chapter}:$i",
                                        readingUnits(chapter.paragraphs[i]),
                                    )
                                },
                            )
                        }
                    }
            }
            LaunchedEffect(list, s.chapter, book.id, s.readerJump) {
                snapshotFlow { if (!list.isScrollInProgress) position else null }
                    .filterNotNull()
                    .distinctUntilChanged()
                    .collect { vm.saveReaderPosition(book.id, s.readerJump, it) }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val sheetMax = maxHeight * .88f
                val swipe =
                    if (pageMode)
                        Modifier.pointerInput(book.id, s.chapter) {
                            var dx = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dx = 0f },
                                onDragEnd = { if (abs(dx) > 40) currentStep(if (dx < 0) 1 else -1) },
                            ) { change, amount ->
                                change.consume()
                                dx += amount
                            }
                        }
                    else Modifier
                LazyColumn(
                    Modifier.fillMaxSize().then(swipe),
                    state = list,
                    userScrollEnabled = !pageMode,
                    contentPadding =
                        PaddingValues(
                            start = prefs.margin.dp,
                            end = prefs.margin.dp,
                            top = 23.dp,
                            bottom = 32.dp,
                        ),
                ) {
                    item(key = "chapter-head") {
                        T(chapter.title, 13, true, palette.muted, lineHeight = 18, spacing = .35f)
                        if (!book.imported) {
                            SpacerH(8)
                            T(
                                "Демонстрационный фрагмент",
                                11,
                                false,
                                palette.muted,
                                lineHeight = 15,
                            )
                        }
                        SpacerH(24)
                    }
                    itemsIndexed(chapter.paragraphs, key = { i, _ -> i }) { i, paragraph ->
                        ReaderParagraph(
                            paragraph,
                            prefs,
                            { q -> vm.pickWord(q.copy(sourceTitle = book.title)) },
                            { quote = (i + 1) to paragraph },
                            !book.imported,
                            palette,
                            s.readerHighlight,
                        )
                        SpacerH(22)
                    }
                    item(key = "chapter-footer") {
                        Rule(palette.line)
                        SpacerH(12)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (s.chapter > 0)
                                PButton(
                                    "Предыдущая",
                                    { vm.nextChapter(-1) },
                                    Modifier.weight(1f),
                                    paper = palette.light,
                                )
                            if (s.chapter < s.chapters.lastIndex)
                                PButton(
                                    "Следующая",
                                    { vm.nextChapter(1) },
                                    Modifier.weight(1f),
                                    paper = palette.light,
                                )
                            else if (book.imported)
                                PButton(
                                    "Прочитано",
                                    { vm.finish(book) },
                                    Modifier.weight(1f),
                                    paper = palette.light,
                                )
                        }
                    }
                }
                val word = s.word
                ReaderSheetVisibility(
                    visible = word != null,
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    if (word != null)
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(max = sheetMax)
                                .clip(RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp))
                                .background(P.White)
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp)
                        ) {
                            SpacerH(11)
                            Box(
                                Modifier.align(Alignment.CenterHorizontally)
                                    .width(40.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(P.PaperLine)
                            )
                            SpacerH(13)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                T(
                                    word.title,
                                    29,
                                    true,
                                    P.PaperInk,
                                    Modifier.weight(1f),
                                    lineHeight = 35,
                                    spacing = -.7f,
                                )
                                IconAction(
                                    R.drawable.ic_close,
                                    "Закрыть определение",
                                    vm::closeWord,
                                    P.PaperMuted,
                                    21,
                                    44,
                                )
                            }
                            WordCardBody(s, word, vm, { dictionarySettings = true })
                            SpacerH(13)
                        }
                }
            }
            if (s.word == null) {
                Rule(palette.line)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val left =
                        (s.readingIndex.totalWords -
                                s.readingIndex.readWords(s.chapter, position.paragraph))
                            .coerceAtLeast(0)
                    T(
                        "${position.progressPermille/10}% · раздел ${s.chapter+1}/${s.chapters.size}",
                        12,
                        true,
                        palette.muted,
                        Modifier.weight(1f),
                    )
                    T(
                        if (left == 0) "Конец книги" else "~${(left+199)/200} мин",
                        12,
                        false,
                        palette.muted,
                    )
                }
                Box(
                    Modifier.fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(palette.line)
                ) {
                    Box(
                        Modifier.fillMaxWidth(position.progressPermille / 1000f)
                            .fillMaxHeight()
                            .background(if (palette.light) P.BlueInk else P.Accent)
                    )
                }
                if (pageMode)
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconAction(
                            R.drawable.ic_back,
                            "Предыдущий экран",
                            { step(-1) },
                            palette.ink,
                        )
                        T(
                            "Перелистывание",
                            12,
                            false,
                            palette.muted,
                            Modifier.align(Alignment.CenterVertically),
                        )
                        IconAction(R.drawable.ic_right, "Следующий экран", { step(1) }, palette.ink)
                    }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    ReaderTool(R.drawable.ic_list, "Разделы", palette) {
                        panel = ReaderPanel.CONTENTS
                    }
                    ReaderTool(R.drawable.ic_search, "Поиск", palette) {
                        panel = ReaderPanel.SEARCH
                    }
                    ReaderTool(
                        if (bookmarked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark,
                        "Закладка",
                        palette,
                    ) {
                        vm.toggleReaderBookmark(position)
                    }
                    ReaderTool(R.drawable.ic_book, "Сохранённые", palette) {
                        panel = ReaderPanel.MARKS
                    }
                }
            }
        }
    }
    panel?.let { ReaderNavigator(s, vm, it) { panel = null } }
    quote?.let { q ->
        AlertDialog(
            onDismissRequest = { quote = null },
            title = { T("Сохранить цитату", 21, true) },
            text = {
                Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    T(q.second, 16, false, P.Text, lineHeight = 24)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.saveQuote(s.chapter, q.first, q.second)
                        quote = null
                    }
                ) {
                    T("Сохранить", 15, true, P.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { quote = null }) { T("Отмена", 15, false, P.Muted) }
            },
        )
    }
    if (dictionarySettings) DictionarySettingsDialog(s, vm) { dictionarySettings = false }
    if (settings) ReaderSettingsDialog(s, vm, true) { settings = false }
}

@Composable
fun ReaderTool(icon: Int, label: String, palette: ReaderPalette, onClick: () -> Unit) {
    Column(
        Modifier.widthIn(min = 68.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Glyph(icon, label, 21, palette.ink)
        SpacerH(3)
        T(label, 10, false, palette.muted, lineHeight = 14)
    }
}

@Composable
private fun ReaderSheetVisibility(
    visible: Boolean,
    modifier: Modifier,
    content: @Composable AnimatedVisibilityScope.() -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        content = content,
    )
}

@Composable
private fun ReaderParagraph(
    paragraph: String,
    prefs: ReaderPreferences,
    onWord: (WordQuery) -> Unit,
    onQuote: () -> Unit,
    demo: Boolean,
    palette: ReaderPalette,
    highlight: String,
) {
    var layout by remember(paragraph) { mutableStateOf<TextLayoutResult?>(null) }
    val currentOnWord by rememberUpdatedState(onWord)
    val currentQuote by rememberUpdatedState(onQuote)
    val ranges = remember(paragraph) { wordsPattern.findAll(paragraph).toList() }
    val annotated =
        remember(paragraph, demo, highlight, palette) {
            buildAnnotatedString {
                append(paragraph)
                if (demo)
                    ranges.forEach { match ->
                        if (resolveWord(match.value)?.key == "тщеславие") {
                            addStyle(
                                SpanStyle(
                                    color = P.BlueInk,
                                    background = Color(0xFFDCE6F2),
                                    textDecoration = TextDecoration.Underline,
                                ),
                                match.range.first,
                                match.range.last + 1,
                            )
                        }
                    }
                if (highlight.length >= 2) {
                    var at = paragraph.indexOf(highlight, ignoreCase = true)
                    while (at >= 0) {
                        addStyle(
                            SpanStyle(
                                background =
                                    if (palette.light) Color(0xFFE0C98B) else Color(0xFF665525)
                            ),
                            at,
                            at + highlight.length,
                        )
                        at = paragraph.indexOf(highlight, at + highlight.length, ignoreCase = true)
                    }
                }
            }
        }
    Text(
        annotated,
        Modifier.fillMaxWidth().pointerInput(paragraph) {
            detectTapGestures(
                onLongPress = { currentQuote() },
                onTap = { point ->
                    val result = layout ?: return@detectTapGestures
                    val offset = result.getOffsetForPosition(point)
                    if (offset < paragraph.length && result.getBoundingBox(offset).contains(point))
                        ranges
                            .firstOrNull { offset in it.range }
                            ?.let { currentOnWord(wordQuery(paragraph, it.range)) }
                },
            )
        },
        style =
            TextStyle(
                color = palette.ink,
                fontFamily = if (prefs.font == ReaderFont.SERIF) P.FontRead else P.FontUI,
                fontSize = prefs.fontSize.sp,
                lineHeight = (prefs.fontSize * prefs.spacing / 100f).sp,
            ),
        onTextLayout = { layout = it },
    )
}
