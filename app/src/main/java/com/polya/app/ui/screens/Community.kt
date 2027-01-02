package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
fun CommentsScreen(s: AppState, vm: PolyaViewModel) {
    val reviewId = s.commentsReviewId
    val review = s.commentsReview
    LaunchedEffect(reviewId) { if (reviewId != null) vm.loadComments(reviewId) }
    var draft by rememberSaveable(reviewId) { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Header("Комментарии", vm::back)
        if (review == null) {
            Empty("Рецензия больше недоступна.")
            return@Column
        }
        Column(Modifier.padding(horizontal = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(review.initials, 34, alt = review.user == "maria.v")
                SpacerW(10)
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(review.user, 14, true, lineHeight = 19)
                        if (review.userId.isNotBlank()) {
                            SpacerW(8)
                            FollowChip(review.userId, s, vm)
                        }
                    }
                    SpacerH(2)
                    T(
                        "${review.time} · ${formatRating(review.rating)}",
                        12,
                        false,
                        P.Muted,
                        lineHeight = 17,
                    )
                }
            }
            SpacerH(9)
            T(review.title, 17, true, lineHeight = 23)
            SpacerH(4)
            T(review.body, 14, false, P.Muted, lineHeight = 21, maxLines = 4)
            SpacerH(12)
            Rule()
        }
        when {
            s.commentsLoading && s.comments.isEmpty() ->
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = P.Accent, modifier = Modifier.size(28.dp))
                }
            else ->
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding =
                        PaddingValues(start = 24.dp, end = 24.dp, top = 10.dp, bottom = 10.dp),
                ) {
                    if (s.commentsError != null)
                        item(key = "error") {
                            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                                T(s.commentsError, 14, false, P.Muted, lineHeight = 21)
                                SpacerH(10)
                                PButton(
                                    "Повторить",
                                    { vm.loadComments(review.id) },
                                    Modifier.fillMaxWidth(),
                                    height = 43,
                                    secondary = true,
                                )
                            }
                        }
                    if (s.comments.isEmpty() && !s.commentsLoading && s.commentsError == null)
                        item(key = "empty") { Empty("Пока нет комментариев. Будьте первым.") }
                    items(s.comments, key = { it.id }) { comment -> CommentRow(comment) }
                    if (s.commentsLoading && s.comments.isNotEmpty())
                        item(key = "refreshing") {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    color = P.Accent,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                }
        }
        Column(Modifier.padding(horizontal = 24.dp)) {
            Rule()
            SpacerH(10)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    InputField(draft, { draft = it }, "Написать комментарий…", maxLength = 1000)
                }
                SpacerW(8)
                PButton(
                    if (s.commentSending) "…" else "Отправить",
                    {
                        val text = draft.trim()
                        if (text.isNotEmpty() && !s.commentSending) {
                            draft = ""
                            vm.sendComment(text)
                        }
                    },
                    Modifier.width(116.dp),
                    height = 50,
                    enabled = !s.commentSending && draft.isNotBlank(),
                )
            }
            SpacerH(6)
            T(
                if (s.commentSending) "Публикуем комментарий…"
                else "Комментарии сохраняются офлайн и отправляются при синхронизации.",
                11,
                false,
                P.Muted,
                lineHeight = 16,
            )
            SpacerH(10)
        }
    }
}

@Composable
private fun CommentRow(comment: Comment) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Avatar(comment.initials, 34, alt = comment.user == "maria.v")
        SpacerW(11)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(comment.user, 13, true, lineHeight = 18)
                SpacerW(8)
                T(
                    if (comment.pending) "отправляется…" else relativeReviewTime(comment.createdAt),
                    11,
                    false,
                    if (comment.pending) P.Accent else P.Muted,
                    lineHeight = 16,
                )
            }
            SpacerH(4)
            T(comment.body, 14, false, if (comment.pending) P.Muted else P.Text, lineHeight = 21)
        }
    }
    Rule()
}

@Composable
fun Subscriptions(s: AppState, vm: PolyaViewModel) {
    LaunchedEffect(Unit) { vm.loadSubscriptions() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val authors = s.subscribedAuthors
    val feed = s.subscribedFeed
    Column(Modifier.fillMaxSize()) {
        Header("Подписки", vm::back)
        Column(Modifier.padding(horizontal = 24.dp)) {
            T(
                if (authors.isEmpty())
                    "Подпишитесь на авторов рецензий, чтобы следить за их публикациями."
                else "Авторов в подписках: ${authors.size}",
                13,
                false,
                P.Muted,
                lineHeight = 19,
            )
            SpacerH(8)
            Tabs(
                listOf("Авторы · ${authors.size}", "Лента · ${feed.size}"),
                tab,
                { tab = it },
                gap = 20,
            )
        }
        if (s.subscriptionsError != null && (authors.isNotEmpty() || feed.isNotEmpty())) {
            T(
                s.subscriptionsError,
                12,
                false,
                P.Muted,
                Modifier.padding(horizontal = 24.dp, vertical = 6.dp),
                lineHeight = 17,
            )
        }
        when {
            s.subscriptionsError != null &&
                authors.isEmpty() &&
                feed.isEmpty() &&
                !s.subscriptionsLoading ->
                Column(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
                    T(s.subscriptionsError, 14, false, P.Muted, lineHeight = 21)
                    SpacerH(10)
                    PButton(
                        "Повторить",
                        { vm.loadSubscriptions() },
                        Modifier.fillMaxWidth(),
                        height = 43,
                        secondary = true,
                    )
                }
            tab == 0 ->
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding =
                        PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp),
                ) {
                    if (authors.isEmpty())
                        item(key = "empty") {
                            Empty(
                                "Пока нет подписок. Откройте рецензии и нажмите «Подписаться» рядом с автором."
                            )
                        }
                    items(authors, key = { it.id }) { author ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(author.initials, 42, alt = author.name == "maria.v")
                            SpacerW(12)
                            Column(Modifier.weight(1f)) {
                                T(author.name, 15, true, lineHeight = 21, maxLines = 1)
                                SpacerH(2)
                                T(
                                    authorCounters(author),
                                    12,
                                    false,
                                    P.Muted,
                                    lineHeight = 17,
                                    maxLines = 1,
                                )
                            }
                            SpacerW(8)
                            FollowChip(author.id, s, vm)
                        }
                        Rule()
                    }
                    if (s.subscriptionsLoading)
                        item(key = "loading") {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    color = P.Accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                        }
                }
            else ->
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding =
                        PaddingValues(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 20.dp),
                ) {
                    if (feed.isEmpty())
                        item(key = "empty") {
                            Column(Modifier.fillMaxWidth()) {
                                Empty(
                                    "В ленте пока нет рецензий. Подпишитесь на авторов, чтобы видеть их публикации здесь."
                                )
                                PButton(
                                    "К рецензиям",
                                    { vm.tab(Screen.REVIEWS) },
                                    Modifier.fillMaxWidth(),
                                    height = 43,
                                    secondary = true,
                                )
                            }
                        }
                    items(feed, key = { it.id }) { review ->
                        val book = s.books.firstOrNull { it.id == review.bookId }
                        ReviewAuthor(review, s, vm)
                        SpacerH(11)
                        if (book != null) {
                            Row(
                                Modifier.fillMaxWidth().clickable { vm.detail(book) },
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Cover(book, 38.dp, 54.dp)
                                SpacerW(11)
                                Column(Modifier.weight(1f)) {
                                    T(book.title, 14, true, lineHeight = 20, maxLines = 2)
                                    T(
                                        book.author,
                                        12,
                                        false,
                                        P.Muted,
                                        lineHeight = 17,
                                        maxLines = 1,
                                    )
                                }
                                SpacerW(7)
                                T(
                                    formatRating(review.rating),
                                    26,
                                    true,
                                    P.Accent,
                                    lineHeight = 32,
                                    spacing = -1.2f,
                                )
                            }
                            SpacerH(10)
                        }
                        T(review.title, 18, true, lineHeight = 24, spacing = -.3f)
                        SpacerH(6)
                        T(review.body, 14, false, P.Muted, lineHeight = 21)
                        if (review.spoilers) {
                            SpacerH(6)
                            T("Содержит спойлеры", 11, true, P.Accent, lineHeight = 15)
                        }
                        SpacerH(4)
                        ReviewActions(review, s, vm)
                        SpacerH(10)
                        Rule()
                        SpacerH(16)
                    }
                }
        }
    }
}

private fun authorCounters(author: UserProfile): String {
    val parts = mutableListOf<String>()
    if (author.reviewsCount > 0) parts += "рецензий: ${author.reviewsCount}"
    if (author.followersCount > 0) parts += "подписчиков: ${author.followersCount}"
    parts += "ID: ${author.id}"
    return parts.joinToString(" · ")
}
