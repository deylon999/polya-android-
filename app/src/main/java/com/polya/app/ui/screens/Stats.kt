package com.polya.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.polya.app.data.*
import com.polya.app.ui.*
import com.polya.app.ui.theme.P
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val shortDateFormatter = DateTimeFormatter.ofPattern("dd.MM", Locale.ROOT)
private val timeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

@Composable
fun Stats(s: AppState, vm: PolyaViewModel) {
    val summary = remember(s.local, s.books) { computeReadingStats(s.local, s.books) }
    val today = LocalDate.now()
    Column(Modifier.fillMaxSize()) {
        Header("Статистика чтения", vm::back)
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 28.dp),
        ) {
            item(key = "hero") {
                Row(
                    Modifier.fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(P.Surface)
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        T("Всего за чтением", 13, false, P.Muted, lineHeight = 18)
                        SpacerH(4)
                        T(
                            formatDuration(summary.totalSeconds),
                            30,
                            true,
                            lineHeight = 36,
                            spacing = -.8f,
                            maxLines = 2,
                        )
                        SpacerH(5)
                        T(
                            "Сегодня: ${formatDuration(summary.todaySeconds)}",
                            13,
                            true,
                            P.Accent,
                            lineHeight = 18,
                        )
                    }
                    SpacerW(12)
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.width(96.dp),
                    ) {
                        T(
                            summary.currentStreak.toString(),
                            38,
                            true,
                            P.Accent,
                            lineHeight = 44,
                            spacing = -2f,
                        )
                        T("дней подряд", 12, false, P.Muted, lineHeight = 16)
                    }
                }
            }
            item(key = "metrics") {
                SpacerH(12)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard("Сегодня", formatDuration(summary.todaySeconds), Modifier.weight(1f))
                    MetricCard(
                        "За неделю",
                        formatDuration(summary.weekSeconds),
                        Modifier.weight(1f),
                    )
                }
                SpacerH(10)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        "За 30 дней",
                        formatDuration(summary.monthSeconds),
                        Modifier.weight(1f),
                    )
                    MetricCard(
                        "В среднем за день",
                        formatDuration(summary.averagePerActiveDay),
                        Modifier.weight(1f),
                    )
                }
            }
            item(key = "week") {
                SpacerH(22)
                Section("Последние 7 дней")
                SpacerH(4)
                T("Время чтения по дням, включая сегодняшний", 12, false, P.Muted, lineHeight = 17)
                SpacerH(12)
                WeekBars(summary.last7Days, today)
                SpacerH(10)
                Rule()
            }
            item(key = "streaks") {
                SpacerH(18)
                Section("Серии и активность")
                SpacerH(10)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        "Текущая серия",
                        formatDays(summary.currentStreak),
                        Modifier.weight(1f),
                    )
                    MetricCard(
                        "Лучшая серия",
                        formatDays(summary.longestStreak),
                        Modifier.weight(1f),
                    )
                }
                SpacerH(10)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard("Активных дней", summary.activeDays.toString(), Modifier.weight(1f))
                    MetricCard(
                        "Лучший день",
                        summary.bestDay?.let {
                            "${it.date.format(shortDateFormatter)} · ${formatDuration(it.seconds)}"
                        } ?: "—",
                        Modifier.weight(1.35f),
                    )
                }
                SpacerH(18)
                Rule()
            }
            item(key = "activity") {
                SpacerH(18)
                Section("Активность")
                SpacerH(4)
                T("Последние 30 дней и 12 недель", 12, false, P.Muted, lineHeight = 17)
                SpacerH(12)
                MonthSparkline(summary.last30Days)
                SpacerH(18)
                Heatmap(summary.last84Days, today)
                SpacerH(8)
                HeatmapLegend()
                SpacerH(18)
                Rule()
            }
            item(key = "sessions") {
                SpacerH(18)
                Section("Сессии чтения")
                SpacerH(10)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard("Сессий", summary.sessionsCount.toString(), Modifier.weight(1f))
                    MetricCard(
                        "В среднем",
                        if (summary.sessionsCount > 0) formatDuration(summary.averageSessionSeconds)
                        else "—",
                        Modifier.weight(1f),
                    )
                }
                SpacerH(10)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MetricCard(
                        "Самая долгая",
                        if (summary.sessionsCount > 0) formatDuration(summary.longestSessionSeconds)
                        else "—",
                        Modifier.weight(1f),
                    )
                    MetricCard("Книг начато", summary.startedBooks.toString(), Modifier.weight(1f))
                }
                SpacerH(12)
                if (summary.recentSessions.isEmpty()) {
                    T(
                        "Сессии появятся, когда вы начнёте читать книгу: время учитывается каждые 30 секунд.",
                        13,
                        false,
                        P.Muted,
                        lineHeight = 19,
                    )
                } else {
                    summary.recentSessions.forEach { session ->
                        val book = s.books.firstOrNull { it.id == session.bookId }
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.size(8.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(P.Accent)
                            )
                            SpacerW(11)
                            Column(Modifier.weight(1f)) {
                                T(book?.title ?: "Книга", 13, true, lineHeight = 18, maxLines = 1)
                                T(
                                    formatSessionTime(session.startedAt, session.date),
                                    11,
                                    false,
                                    P.Muted,
                                    lineHeight = 16,
                                    maxLines = 1,
                                )
                            }
                            SpacerW(8)
                            T(formatDuration(session.seconds), 13, true, P.Accent, lineHeight = 18)
                        }
                        Rule()
                    }
                }
                SpacerH(18)
                Rule()
            }
            item(key = "books") {
                SpacerH(18)
                Section("По книгам")
                SpacerH(4)
                T(
                    "Начато: ${summary.startedBooks} · Дочитано: ${summary.finishedBooks}",
                    12,
                    false,
                    P.Muted,
                    lineHeight = 17,
                )
                SpacerH(10)
                if (summary.books.isEmpty()) {
                    T(
                        "Время по книгам появится после начала чтения.",
                        13,
                        false,
                        P.Muted,
                        lineHeight = 19,
                    )
                } else {
                    summary.books.forEach { entry -> BookStatRow(entry) }
                }
                SpacerH(8)
            }
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(13.dp))
            .background(P.Surface)
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        T(label, 12, false, P.Muted, lineHeight = 16, maxLines = 1)
        SpacerH(4)
        T(value, 18, true, lineHeight = 23, maxLines = 2, spacing = -.3f)
    }
}

@Composable
private fun WeekBars(days: List<DailyReading>, today: LocalDate) {
    val maxSeconds = days.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val labels = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
    Row(
        Modifier.fillMaxWidth().height(164.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        days.forEach { day ->
            val isToday = day.date == today
            val ratio =
                if (day.seconds <= 0) 0f
                else (day.seconds.toFloat() / maxSeconds).coerceIn(.08f, 1f)
            Column(
                Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                T(
                    if (day.seconds > 0) compactDuration(day.seconds) else "",
                    10,
                    false,
                    if (isToday) P.Accent else P.Muted,
                    lineHeight = 13,
                    maxLines = 1,
                )
                SpacerH(4)
                Box(
                    Modifier.fillMaxWidth().height(106.dp),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .fillMaxHeight(ratio)
                            .clip(
                                RoundedCornerShape(
                                    topStart = 6.dp,
                                    topEnd = 6.dp,
                                    bottomStart = 3.dp,
                                    bottomEnd = 3.dp,
                                )
                            )
                            .background(
                                if (isToday) P.Accent else if (day.seconds > 0) P.Dim else P.Raised
                            )
                    )
                }
                SpacerH(7)
                T(
                    labels[day.date.dayOfWeek.value - 1],
                    11,
                    isToday,
                    if (isToday) P.Text else P.Muted,
                    lineHeight = 15,
                    maxLines = 1,
                )
                T(
                    day.date.format(shortDateFormatter),
                    9,
                    false,
                    P.Muted,
                    lineHeight = 12,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun MonthSparkline(days: List<DailyReading>) {
    val maxSeconds = days.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val active = days.count { it.seconds > 0 }
    Column(Modifier.fillMaxWidth()) {
        T("Активных дней: $active из ${days.size}", 12, false, P.Muted, lineHeight = 16)
        SpacerH(8)
        Box(
            Modifier.fillMaxWidth()
                .height(76.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(P.Surface)
                .padding(10.dp)
        ) {
            Row(
                Modifier.fillMaxSize(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                days.forEachIndexed { index, day ->
                    val ratio =
                        if (day.seconds <= 0) 0f
                        else (day.seconds.toFloat() / maxSeconds).coerceIn(.07f, 1f)
                    val isToday = index == days.lastIndex
                    Box(
                        Modifier.weight(1f).fillMaxHeight(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            Modifier.fillMaxWidth()
                                .fillMaxHeight(ratio.coerceAtLeast(.03f))
                                .clip(RoundedCornerShape(2.dp))
                                .background(
                                    if (day.seconds > 0)
                                        if (isToday) P.Accent else P.Accent.copy(alpha = .55f)
                                    else P.Raised
                                )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Heatmap(days: List<DailyReading>, today: LocalDate) {
    val byDate = days.associateBy { it.date }
    val maxSeconds = days.maxOfOrNull { it.seconds }?.coerceAtLeast(1) ?: 1
    val firstWeekStart = today.minusDays(83)
    Column(Modifier.fillMaxWidth()) {
        T("Каждый столбец — неделя, клетка — день", 11, false, P.Muted, lineHeight = 15)
        SpacerH(8)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (week in 0 until 12) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (dayInWeek in 0 until 7) {
                        val date = firstWeekStart.plusDays((week * 7 + dayInWeek).toLong())
                        val seconds = if (date.isAfter(today)) 0 else byDate[date]?.seconds ?: 0
                        val future = date.isAfter(today)
                        val color =
                            when {
                                future -> Color.Transparent
                                seconds <= 0 -> P.Surface
                                else -> {
                                    val strength =
                                        (seconds.toFloat() / maxSeconds).coerceIn(.2f, 1f)
                                    P.Accent.copy(alpha = .22f + .78f * strength)
                                }
                            }
                        Box(
                            Modifier.fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(4.dp))
                                .background(color)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeatmapLegend() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
        modifier = Modifier.fillMaxWidth(),
    ) {
        T("Меньше", 10, false, P.Muted, lineHeight = 14)
        SpacerW(6)
        listOf(0f, .3f, .55f, .8f, 1f).forEach { alpha ->
            Box(
                Modifier.padding(horizontal = 2.dp)
                    .size(10.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (alpha == 0f) P.Surface else P.Accent.copy(alpha = alpha))
            )
        }
        SpacerW(6)
        T("Больше", 10, false, P.Muted, lineHeight = 14)
    }
}

@Composable
private fun BookStatRow(entry: BookReading) {
    val book = entry.book
    Column(Modifier.fillMaxWidth().padding(vertical = 9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(book, 38.dp, 54.dp)
            SpacerW(12)
            Column(Modifier.weight(1f)) {
                T(book.title, 14, true, lineHeight = 20, maxLines = 2)
                T(book.author, 12, false, P.Muted, lineHeight = 17, maxLines = 1)
                SpacerH(4)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(formatDuration(entry.seconds), 12, true, P.Accent, lineHeight = 16)
                    SpacerW(8)
                    T(
                        if (entry.finished) "Прочитано" else "${(entry.progress*100).toInt()}%",
                        12,
                        false,
                        if (entry.finished) P.Accent else P.Muted,
                        lineHeight = 16,
                    )
                }
            }
        }
        SpacerH(7)
        Progress(entry.progress)
        SpacerH(8)
        Rule()
    }
}

private fun formatDays(count: Int): String {
    val mod100 = count % 100
    val mod10 = count % 10
    val word =
        when {
            mod100 in 11..14 -> "дней"
            mod10 == 1 -> "день"
            mod10 in 2..4 -> "дня"
            else -> "дней"
        }
    return "$count $word"
}

private fun compactDuration(seconds: Int): String {
    val s = seconds.coerceAtLeast(0)
    return when {
        s >= 3600 ->
            if (s % 3600 == 0) "${s/3600}ч" else String.format(Locale.ROOT, "%.1fч", s / 3600f)
        s >= 60 -> "${(s+59)/60}м"
        else -> "${s}с"
    }
}

private fun formatSessionTime(startedAt: Long, date: String): String {
    return runCatching {
            val zoned = Instant.ofEpochMilli(startedAt).atZone(ZoneId.systemDefault())
            "${zoned.format(shortDateFormatter)} · ${zoned.format(timeFormatter)}"
        }
        .getOrElse {
            val parsed = runCatching { LocalDate.parse(date) }.getOrNull()
            if (parsed != null) parsed.format(shortDateFormatter) else date
        }
}
