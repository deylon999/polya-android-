package com.polya.app.ui.screens

import androidx.compose.foundation.background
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
import com.polya.app.data.Review
import com.polya.app.data.ReviewApproved
import com.polya.app.data.ReviewPending
import com.polya.app.data.ReviewRejected
import com.polya.app.data.formatRating
import com.polya.app.ui.*
import com.polya.app.ui.theme.P

@Composable
fun AdminPanel(s: AppState, vm: PolyaViewModel) {
    LaunchedEffect(Unit) { vm.loadAdminReviews() }
    var rejectReason by rememberSaveable { mutableStateOf("") }
    val tabIndex =
        when (s.adminFilter) {
            ReviewApproved -> 1
            ReviewRejected -> 2
            else -> 0
        }
    Column(Modifier.fillMaxSize()) {
        Header("Модерация", vm::back)
        Column(Modifier.padding(horizontal = 24.dp)) {
            if (s.local.adminToken.isBlank()) {
                T(
                    "Укажите токен администратора в профиле, чтобы открыть очередь модерации.",
                    13,
                    false,
                    P.Muted,
                    lineHeight = 19,
                )
                SpacerH(10)
            }
            Tabs(
                listOf("На проверке", "Опубликованные", "Отклонённые"),
                tabIndex,
                { index ->
                    vm.setAdminFilter(
                        when (index) {
                            1 -> ReviewApproved
                            2 -> ReviewRejected
                            else -> ReviewPending
                        }
                    )
                },
                gap = 12,
            )
            SpacerH(10)
            if (s.adminFilter == ReviewPending && s.local.adminToken.isNotBlank()) {
                InputField(
                    rejectReason,
                    { rejectReason = it },
                    "Причина отклонения (необязательно)",
                    maxLength = 500,
                )
                SpacerH(8)
            }
        }
        when {
            s.adminLoading ->
                Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = P.Accent, modifier = Modifier.size(28.dp))
                }
            s.adminError != null ->
                Column(Modifier.padding(horizontal = 24.dp, vertical = 10.dp)) {
                    T(s.adminError, 14, false, P.Muted, lineHeight = 21)
                    SpacerH(10)
                    PButton(
                        "Повторить",
                        { vm.loadAdminReviews() },
                        Modifier.fillMaxWidth(),
                        height = 43,
                        secondary = true,
                    )
                }
            else ->
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding =
                        PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 24.dp),
                ) {
                    if (s.adminReviews.isEmpty()) {
                        item(key = "empty") {
                            T(
                                when (s.adminFilter) {
                                    ReviewPending -> "Очередь на проверке пуста."
                                    ReviewApproved -> "Опубликованных рецензий пока нет."
                                    else -> "Отклонённых рецензий нет."
                                },
                                15,
                                false,
                                P.Muted,
                                Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                lineHeight = 22,
                            )
                        }
                    }
                    items(s.adminReviews, key = { it.id }) { review ->
                        AdminReviewCard(review, s, vm, rejectReason)
                        SpacerH(14)
                    }
                }
        }
    }
}

@Composable
private fun AdminReviewCard(review: Review, s: AppState, vm: PolyaViewModel, rejectReason: String) {
    val book = s.books.firstOrNull { it.id == review.bookId }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(P.Surface).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Avatar(review.initials, 34)
            SpacerW(10)
            Column(Modifier.weight(1f)) {
                T(review.user, 14, true, lineHeight = 19)
                T(review.time, 12, false, P.Muted, lineHeight = 16)
            }
            T(formatRating(review.rating), 26, true, P.Accent, lineHeight = 32, spacing = -1f)
        }
        SpacerH(10)
        T(
            book?.let { "${it.title} · ${it.author}" } ?: "Книга удалена из каталога",
            12,
            false,
            P.Muted,
            lineHeight = 17,
        )
        SpacerH(7)
        T(review.title, 18, true, lineHeight = 23)
        SpacerH(6)
        T(review.body, 14, false, P.Muted, lineHeight = 21)
        if (review.spoilers) {
            SpacerH(7)
            T("Содержит спойлеры", 11, true, P.Accent, lineHeight = 15)
        }
        SpacerH(12)
        when (review.status) {
            ReviewPending ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PButton(
                        "Опубликовать",
                        { vm.moderateReview(review.id, true) },
                        Modifier.weight(1f),
                        height = 42,
                    )
                    PButton(
                        "Отклонить",
                        { vm.moderateReview(review.id, false, rejectReason) },
                        Modifier.weight(1f),
                        height = 42,
                        secondary = true,
                    )
                }
            ReviewApproved ->
                T(
                    "Опубликовано" +
                        if (review.moderationNote.isNotBlank()) " · ${review.moderationNote}"
                        else "",
                    12,
                    true,
                    P.Accent,
                    lineHeight = 17,
                )
            ReviewRejected ->
                T(
                    "Отклонено" +
                        if (review.moderationNote.isNotBlank()) " · ${review.moderationNote}"
                        else "",
                    12,
                    true,
                    P.Muted,
                    lineHeight = 17,
                )
        }
    }
}
