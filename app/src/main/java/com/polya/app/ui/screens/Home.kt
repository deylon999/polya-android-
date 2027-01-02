package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.polya.app.R
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import java.time.LocalDate

@Composable
fun Home(s: AppState, vm: PolyaViewModel) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.width(4.dp)
                    .height(29.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(P.Accent)
            )
            SpacerW(8)
            T("поля.", 34, true, modifier = Modifier.weight(1f), lineHeight = 42, spacing = -1.9f)
            Avatar(s.ownProfile?.initials ?: "Я", 38, { vm.go(Screen.PROFILE) })
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 12.dp),
        ) {
            item(key = "streak") {
                Streak(s, vm)
                SpacerH(18)
                Rule()
            }
            item(key = "continue") {
                SpacerH(18)
                Section("Продолжить чтение")
                SpacerH(12)
                val book =
                    s.books.firstOrNull { it.id in s.local.positions && it.id !in s.local.finished }
                        ?: s.books.firstOrNull { it.id == "rem" }
                        ?: s.books.firstOrNull()
                        ?: Demo.books.first()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Cover(book, 94.dp, 133.dp, onClick = { vm.detail(book) })
                    SpacerW(16)
                    Column(Modifier.weight(1f)) {
                        T(book.title, 21, true, lineHeight = 26, maxLines = 2, spacing = -.6f)
                        SpacerH(5)
                        T(book.author, 14, false, P.Muted, lineHeight = 20, maxLines = 2)
                        SpacerH(7)
                        val position = s.local.positions[book.id]
                        val hasRealProgress = position != null || book.imported
                        val percent =
                            if (hasRealProgress) (position?.progressPermille ?: 0) / 1000f else .38f
                        val chapter = position?.chapter?.plus(1) ?: if (book.imported) 1 else 6
                        T(
                            if (hasRealProgress) "${(percent*100).toInt()}% · глава $chapter"
                            else "38% · глава 6",
                            13,
                            true,
                            P.Accent,
                            lineHeight = 18,
                        )
                        SpacerH(6)
                        Progress(percent)
                        SpacerH(10)
                        PButton(
                            if (hasRealProgress) "Продолжить" else "Начать читать",
                            { vm.read(book) },
                            Modifier.fillMaxWidth(),
                            height = 43,
                        )
                    }
                }
            }
            item(key = "recommended") {
                SpacerH(24)
                Section("Для тебя", "Все") { vm.tab(Screen.SEARCH) }
                val recommendations = s.recommendations
                val subtitle =
                    recommendations.firstOrNull()?.reason
                        ?: "Подбираем книги по вашим оценкам и чтению"
                T(subtitle, 13, false, P.Muted, lineHeight = 18, maxLines = 2)
                SpacerH(13)
                if (recommendations.isEmpty()) {
                    T(
                        "Оцените или добавьте книги, чтобы получить персональные рекомендации.",
                        13,
                        false,
                        P.Muted,
                        lineHeight = 19,
                    )
                } else
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        recommendations.take(3).forEach { recommendation ->
                            val book = recommendation.book
                            BoxWithConstraints(Modifier.weight(1f)) {
                                val coverWidth = maxWidth
                                Column(Modifier.fillMaxWidth().clickable { vm.detail(book) }) {
                                    Cover(book, coverWidth, 208.dp)
                                    SpacerH(8)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        T(
                                            book.title,
                                            15,
                                            true,
                                            modifier = Modifier.weight(1f),
                                            lineHeight = 20,
                                            maxLines = 2,
                                        )
                                        if (book.ratingTenths != null)
                                            T(
                                                formatRating(book.ratingTenths),
                                                14,
                                                true,
                                                P.Accent,
                                                lineHeight = 19,
                                            )
                                    }
                                    T(
                                        book.author,
                                        12,
                                        false,
                                        P.Muted,
                                        lineHeight = 17,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
            }
        }
        PolyaNav(Screen.HOME, vm::tab)
    }
}

@Composable
private fun Streak(s: AppState, vm: PolyaViewModel) {
    val today = LocalDate.now()
    val days = s.local.days
    val min = (s.local.seconds[today.toString()] ?: 0) / 60
    val goal = s.local.goal
    val v = if (goal.mode == GoalMode.MINUTES) min else (s.local.units[today.toString()] ?: 0) / 250
    val label = if (goal.mode == GoalMode.MINUTES) "мин" else "стр."
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable { vm.go(Screen.STATS) }
            .padding(top = 3.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(streakLength(days, today).toString(), 38, true, P.Accent, lineHeight = 44, spacing = -2f)
        SpacerW(8)
        T("дней подряд", 17, true, lineHeight = 24)
        Spacer(Modifier.weight(1f))
        T("$v/${goal.amount} $label", 13, false, P.Muted, lineHeight = 19, maxLines = 1)
        SpacerW(4)
        Glyph(R.drawable.ic_right, "Статистика чтения", 16, P.Accent)
    }
    Progress((v.toFloat() / goal.amount).coerceIn(0f, 1f))
    SpacerH(12)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val labels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        (6 downTo 0).forEach { offset ->
            val day = today.minusDays(offset.toLong())
            val done = day.toString() in days
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                T(
                    labels[day.dayOfWeek.value - 1],
                    12,
                    offset == 0,
                    if (offset == 0) P.Text else P.Muted,
                    lineHeight = 16,
                    align = TextAlign.Center,
                )
                SpacerH(6)
                Box(
                    Modifier.width(34.dp)
                        .height(25.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(
                            if (done && offset == 0) P.Accent else if (done) P.Dim else P.Raised
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (done)
                        Glyph(
                            R.drawable.ic_check,
                            null,
                            19,
                            if (offset == 0) P.Inverse else P.Accent,
                        )
                }
            }
        }
    }
}
