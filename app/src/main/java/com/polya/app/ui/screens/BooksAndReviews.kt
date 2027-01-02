package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun Detail(s: AppState, vm: PolyaViewModel) {
    val book = s.selectedBook
    var confirm by remember { mutableStateOf(false) }
    var openEditor by remember { mutableStateOf(false) }
    val myReview = s.myDrafts.firstOrNull { it.bookId == book.id }
    Column(Modifier.fillMaxSize()) {
        Header("Книга", vm::back, R.drawable.ic_bookmark, "Сохранить книгу", { vm.want(book) })
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 18.dp),
        ) {
            item(key = "hero") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(book, 132.dp, 183.dp)
                    SpacerW(19)
                    Column(Modifier.weight(1f)) {
                        T(
                            if (book.id == "rem") "Три\nтоварища" else book.title,
                            32,
                            true,
                            lineHeight = 36,
                            maxLines = 3,
                            spacing = -1.2f,
                        )
                        SpacerH(9)
                        T(book.author, 15, true, lineHeight = 21, maxLines = 3)
                        SpacerH(8)
                        T(book.metadata, 13, false, P.Muted, lineHeight = 20)
                        if (book.difficulty.isNotBlank()) {
                            SpacerH(7)
                            T(book.difficulty, 13, false, P.Muted, lineHeight = 19)
                        }
                    }
                }
                SpacerH(21)
                Rule()
                SpacerH(15)
                if (book.ratingTenths != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            T(
                                formatRating(book.ratingTenths),
                                54,
                                true,
                                P.Accent,
                                lineHeight = 61,
                                spacing = -2.6f,
                            )
                            SpacerW(6)
                            T(
                                "/ 10",
                                13,
                                false,
                                P.Muted,
                                Modifier.padding(bottom = 4.dp),
                                lineHeight = 18,
                            )
                        }
                        SpacerW(22)
                        Column(Modifier.weight(1f)) {
                            T("Оценка читателей", 15, true, lineHeight = 21)
                            T(
                                "${book.ratingCount} оценок · ${book.reviewCount} рецензий",
                                13,
                                false,
                                P.Muted,
                                lineHeight = 18,
                            )
                        }
                    }
                    SpacerH(18)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PButton(
                        if (book.id == "rem") "Продолжить" else "Читать",
                        { vm.read(book) },
                        Modifier.weight(1f),
                    )
                    PButton(
                        if (myReview != null) "Моя рецензия" else "Оценить",
                        {
                            if (myReview?.status == ReviewStatus.APPROVED)
                                vm.viewReview(book, myReview)
                            else if (myReview != null || book.id in s.local.finished)
                                vm.startReview(book)
                            else {
                                openEditor = true
                                confirm = true
                            }
                        },
                        Modifier.weight(1f),
                        secondary = true,
                    )
                }
                SpacerH(10)
                if (book.id !in s.local.finished)
                    PButton(
                        "Отметить прочитанной",
                        {
                            openEditor = false
                            confirm = true
                        },
                        Modifier.fillMaxWidth(),
                        secondary = true,
                    )
                else T("Прочитано", 13, true, P.Accent)
                if (myReview != null) {
                    SpacerH(8)
                    ReviewStatusPill(myReview.status)
                }
                SpacerH(24)
                Section("О книге")
                SpacerH(8)
                T(book.description, 15, false, P.Muted, lineHeight = 22)
                SpacerH(19)
                Rule()
            }
            item(key = "reviewhead") {
                SpacerH(13)
                Section("Рецензии · ${s.published.count{it.bookId==book.id}}", "Все") {
                    vm.tab(Screen.REVIEWS)
                }
                SpacerH(10)
            }
            items(s.published.filter { it.bookId == book.id }, key = { "book-review-" + it.id }) { r
                ->
                PublishedReaderLink(r, vm)
                SpacerH(6)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(r.title, 17, true, modifier = Modifier.weight(1f))
                    T(formatRating(r.rating), 26, true, P.Accent)
                }
                SpacerH(8)
                if (r.spoilers) {
                    var reveal by rememberSaveable(r.id) { mutableStateOf(false) }
                    if (reveal) T(r.body, 14, false, P.Muted, lineHeight = 21)
                    else
                        PButton(
                            "Показать спойлер",
                            { reveal = true },
                            Modifier.fillMaxWidth(),
                            secondary = true,
                        )
                } else T(r.body, 14, false, P.Muted, lineHeight = 21)
                SpacerH(14)
                Rule()
                SpacerH(12)
            }
            val review = Demo.reviews.filter { it.bookId == book.id }.maxByOrNull { it.rating }
            if (review != null)
                item(key = review.id) {
                    ReviewAuthor(review, true)
                    SpacerH(11)
                    T(review.title, 17, true, lineHeight = 23)
                    SpacerH(6)
                    T(review.body, 14, false, P.Muted, lineHeight = 21)
                    SpacerH(11)
                    ReviewActions(review, s, vm)
                }
            else if (s.published.none { it.bookId == book.id })
                item(key = "empty") { Empty("Пока нет рецензий.") }
        }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { T("Книга прочитана?", 20, true) },
            text = {
                T(
                    "Можно отметить и книгу, прочитанную на бумаге или в другом приложении.",
                    15,
                    false,
                    P.Muted,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        vm.markRead(book)
                        if (openEditor) vm.startReview(book)
                    }
                ) {
                    T("Да, прочитал", 15, true, P.Accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { T("Отмена", 15, false, P.Muted) }
            },
        )
}

@Composable
fun ReviewAuthor(review: Review, showScore: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(review.initials, 37, alt = review.user == "maria.v")
        SpacerW(11)
        Column(Modifier.weight(1f)) {
            T(review.user, 14, true, lineHeight = 20)
            T(review.time, 12, false, P.Muted, lineHeight = 17)
        }
        if (showScore)
            T(formatRating(review.rating), 30, true, P.Accent, lineHeight = 37, spacing = -1.2f)
    }
}

@Composable
fun ReviewActions(review: Review, s: AppState, vm: PolyaViewModel) {
    val liked = review.id in s.local.likes
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.heightIn(min = 42.dp).clip(RoundedCornerShape(6.dp)).clickable {
                vm.like(review.id)
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_heart, "Нравится", 19, if (liked) P.Accent else P.Muted)
            SpacerW(5)
            T(
                (review.likes + if (liked) 1 else 0).toString(),
                13,
                false,
                if (liked) P.Accent else P.Muted,
                lineHeight = 18,
            )
        }
        SpacerW(23)
        Row(
            Modifier.heightIn(min = 42.dp).clickable {
                vm.note("Комментарии будут доступны после подключения сообщества.")
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(R.drawable.ic_chat, "Комментарии", 19, P.Muted)
            SpacerW(6)
            T(review.comments.toString(), 13, false, P.Muted, lineHeight = 18)
        }
        Spacer(Modifier.weight(1f))
        IconAction(
            R.drawable.ic_bookmark,
            "Сохранить рецензию",
            { vm.bookmark(review.id) },
            if (review.id in s.local.bookmarks) P.Accent else P.Muted,
            19,
            44,
        )
    }
}

@Composable
fun Reviews(s: AppState, vm: PolyaViewModel) {
    LaunchedEffect(s.dictionarySettings) { vm.refreshReviews() }
    val reviews =
        if (s.newReviews) Demo.reviews.sortedBy { it.ageHours }
        else Demo.reviews.sortedByDescending { it.likes }
    Column(Modifier.fillMaxSize()) {
        Header(
            "Рецензии",
            action = R.drawable.ic_search,
            actionLabel = "Поиск",
            onAction = { vm.tab(Screen.SEARCH) },
        )
        Row(
            Modifier.padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PButton("Мои рецензии", { vm.go(Screen.DRAFTS) }, Modifier.weight(1f), secondary = true)
            PButton("Читатели", { vm.go(Screen.READERS) }, Modifier.weight(1f), secondary = true)
        }
        SpacerH(10)
        Box(Modifier.padding(horizontal = 24.dp)) {
            Tabs(listOf("Популярные", "Новые"), if (s.newReviews) 1 else 0, { vm.sort(it == 1) })
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
        ) {
            items(s.published, key = { "published-" + it.id }) { review ->
                PublishedReaderLink(review, vm)
                SpacerH(6)
                T(review.bookTitle, 14, true, P.Muted)
                SpacerH(8)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(review.title, 19, true, modifier = Modifier.weight(1f))
                    T(formatRating(review.rating), 30, true, P.Accent)
                }
                SpacerH(7)
                if (review.spoilers) {
                    var reveal by rememberSaveable(review.id) { mutableStateOf(false) }
                    if (reveal) T(review.body, 15, false, P.Muted, lineHeight = 22)
                    else
                        PButton(
                            "Показать спойлер",
                            { reveal = true },
                            Modifier.fillMaxWidth(),
                            secondary = true,
                        )
                } else T(review.body, 15, false, P.Muted, lineHeight = 22)
                SpacerH(16)
                Rule()
                SpacerH(16)
            }
            if (s.published.isEmpty())
                item {
                    T("Пример ленты", 13, false, P.Muted)
                    SpacerH(10)
                }
            items(if (s.published.isEmpty()) reviews else emptyList(), key = { it.id }) { review ->
                val book = Demo.books.first { it.id == review.bookId }
                ReviewAuthor(review)
                SpacerH(12)
                Row(
                    Modifier.fillMaxWidth().clickable { vm.detail(book) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.width(3.dp)
                            .height(67.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(P.Dim)
                    )
                    SpacerW(10)
                    Cover(book, 47.dp, 67.dp)
                    SpacerW(12)
                    Column(Modifier.weight(1f)) {
                        T(book.title, 16, true, lineHeight = 22, maxLines = 2)
                        T(book.author, 13, false, P.Muted, lineHeight = 18, maxLines = 2)
                    }
                    SpacerW(7)
                    T(
                        formatRating(review.rating),
                        34,
                        true,
                        P.Accent,
                        lineHeight = 42,
                        spacing = -1.8f,
                    )
                }
                SpacerH(15)
                T(review.title, 19, true, lineHeight = 24, spacing = -.3f)
                SpacerH(7)
                T(review.body, 15, false, P.Muted, lineHeight = 22)
                SpacerH(4)
                ReviewActions(review, s, vm)
                SpacerH(10)
                Rule()
                SpacerH(16)
            }
        }
        PolyaNav(Screen.REVIEWS, vm::tab)
    }
}

@Composable
fun Search(s: AppState, vm: PolyaViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    val found =
        s.books.filter {
            query.isBlank() ||
                it.title.contains(query.trim(), true) ||
                it.author.contains(query.trim(), true)
        }
    Column(Modifier.fillMaxSize()) {
        Header("Поиск")
        Box(Modifier.padding(horizontal = 24.dp)) {
            InputField(query, { query = it }, "Название или автор", singleLine = true)
        }
        SpacerH(12)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        ) {
            if (found.isEmpty()) item { Empty("Ничего не найдено.") }
            items(found, key = { it.id }) { book ->
                Row(
                    Modifier.fillMaxWidth().clickable { vm.detail(book) }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Cover(book, 54.dp, 76.dp)
                    SpacerW(14)
                    Column(Modifier.weight(1f)) {
                        T(book.title, 17, true, lineHeight = 23)
                        T(book.author, 14, false, P.Muted, lineHeight = 20)
                    }
                    if (book.ratingTenths != null)
                        T(formatRating(book.ratingTenths), 23, true, P.Accent, lineHeight = 29)
                    else Glyph(R.drawable.ic_right, null, 18, P.Muted)
                }
                Rule()
            }
        }
        PolyaNav(Screen.SEARCH, vm::tab)
    }
}
