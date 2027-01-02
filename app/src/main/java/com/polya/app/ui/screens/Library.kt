package com.polya.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun Library(s: AppState, vm: PolyaViewModel) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let(vm::import)
        }
    val books =
        when (s.shelf) {
            Shelf.READING ->
                s.books
                    .filter {
                        (it.imported || it.id in s.local.positions) && it.id !in s.local.finished
                    }
                    .ifEmpty { s.books.filter { it.id == "rem" && it.id !in s.local.finished } }
            Shelf.WANT -> s.books.filter { it.id in s.local.want }
            Shelf.FINISHED -> s.books.filter { it.id in s.local.finished }
        }
    val words = s.vocabulary
    Column(Modifier.fillMaxSize()) {
        Header("Мои книги")
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 18.dp),
        ) {
            item(key = "upload") {
                Row(
                    Modifier.fillMaxWidth()
                        .height(73.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, P.Line, RoundedCornerShape(14.dp))
                        .clickable(enabled = !s.busy) { launcher.launch(arrayOf("*/*")) }
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(45.dp).clip(RoundedCornerShape(11.dp)).background(P.Accent),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(R.drawable.ic_plus, null, 25, P.Inverse)
                    }
                    SpacerW(13)
                    Column(Modifier.weight(1f)) {
                        T(
                            if (s.busy) "Открываем книгу…" else "Добавить книгу",
                            17,
                            true,
                            lineHeight = 23,
                        )
                        T("EPUB, FB2, PDF", 13, false, P.Muted, lineHeight = 19)
                    }
                    Glyph(R.drawable.ic_right, null, 19, P.Muted)
                }
                SpacerH(18)
                Tabs(
                    listOf("Читаю", "Хочу прочитать", "Прочитал"),
                    s.shelf.ordinal,
                    { vm.shelf(Shelf.entries[it]) },
                    20,
                )
                SpacerH(8)
            }
            if (books.isEmpty()) item(key = "empty") { Empty("Пока здесь нет книг.") }
            items(books, key = { it.id }) { book ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(book, 112.dp, 159.dp, onClick = { vm.detail(book) })
                    SpacerW(16)
                    Column(Modifier.weight(1f)) {
                        T(book.title, 21, true, lineHeight = 26, maxLines = 3, spacing = -.6f)
                        SpacerH(5)
                        T(book.author, 14, false, P.Muted, lineHeight = 20, maxLines = 2)
                        SpacerH(13)
                        if (s.shelf == Shelf.READING) {
                            val chapter = (s.local.positions[book.id]?.chapter ?: 0) + 1
                            val progress =
                                (s.local.positions[book.id]?.progressPermille ?: 0) / 1000f
                            T(
                                if (book.imported)
                                    "${(progress*100).toInt()}% · ${if(book.format==BookFormat.PDF)"стр." else "глава"} $chapter"
                                else "38% · 142 из 374 стр.",
                                13,
                                true,
                                P.Accent,
                                lineHeight = 18,
                            )
                            SpacerH(5)
                            Progress(if (book.imported) progress else .38f)
                            SpacerH(13)
                            PButton("Продолжить", { vm.read(book) }, Modifier.fillMaxWidth(), 43)
                        } else
                            PButton(
                                "Открыть книгу",
                                { vm.detail(book) },
                                Modifier.fillMaxWidth(),
                                43,
                                secondary = true,
                            )
                    }
                }
            }
            item(key = "dicthead") {
                SpacerH(10)
                Rule()
                SpacerH(22)
                Section("Словарь", "Все") { vm.go(Screen.WORDS) }
                T("${words.size} сохранённых слов", 13, false, P.Muted, lineHeight = 19)
                SpacerH(16)
                Rule()
            }
            items(words.take(2), key = { "word-" + it.key }) { word ->
                WordRow(word) { vm.openSavedWord(word) }
                Rule()
            }
            if (words.isEmpty())
                item(key = "words-empty") {
                    Empty("Нажми на слово при чтении, чтобы сохранить его здесь.")
                }
        }
        PolyaNav(Screen.LIBRARY, vm::tab)
    }
}

@Composable
fun WordRow(word: Word, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(word.title, 16, true, lineHeight = 22)
            SpacerH(4)
            T(word.meaning, 14, false, P.Muted, lineHeight = 20, maxLines = 2)
        }
        SpacerW(12)
        Glyph(R.drawable.ic_right, null, 18, P.Muted)
    }
}

@Composable
fun Words(s: AppState, vm: PolyaViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    var connection by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            kotlinx.coroutines.delay(30_000)
        }
    }
    val due = remember(s.vocabulary, s.study, now) { dueStudy(s.vocabulary, s.study, now).size }
    val filtered =
        remember(s.vocabulary, query) {
            s.vocabulary.filter {
                it.title.contains(query.trim(), true) || it.meaning.contains(query.trim(), true)
            }
        }
    Column(Modifier.fillMaxSize()) {
        Header(
            "Словарь",
            vm::back,
            R.drawable.ic_more,
            "Подключение ИИ-словаря",
            { connection = true },
        )
        Column(Modifier.padding(horizontal = 24.dp)) {
            InputField(query, { query = it }, "Найти слово", maxLength = 80)
            SpacerH(10)
            T("${s.vocabulary.size} сохранённых слов", 13, false, P.Muted, lineHeight = 19)
            if (s.vocabulary.isNotEmpty()) {
                SpacerH(14)
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(P.Surface)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        T(if (due > 0) "К повторению: $due" else "На сегодня всё", 17, true)
                        T("Интервальное запоминание", 12, false, P.Muted)
                    }
                    SpacerW(8)
                    PButton(
                        "Начать",
                        vm::startStudy,
                        height = 42,
                        enabled = due > 0 && !s.studyBusy,
                    )
                }
            }
            if (!s.dictionarySettings.configured) {
                SpacerH(12)
                PButton(
                    "Подключить ИИ-словарь",
                    { connection = true },
                    Modifier.fillMaxWidth(),
                    secondary = true,
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        ) {
            if (filtered.isEmpty())
                item {
                    Empty(
                        if (query.isBlank()) "Нажми на слово в книге и сохрани объяснение."
                        else "Ничего не найдено."
                    )
                }
            items(filtered, key = { it.key }) { word ->
                WordRow(word) { vm.openSavedWord(word) }
                Rule()
            }
        }
    }
    if (connection) DictionarySettingsDialog(s, vm) { connection = false }
}
