package com.polya.app.data

import java.time.LocalDate

data class DailyReading(val date: LocalDate, val seconds: Int)

data class BookReading(
    val book: Book,
    val seconds: Int,
    val progress: Float,
    val finished: Boolean,
)

data class ReadingSummary(
    val totalSeconds: Int,
    val todaySeconds: Int,
    val weekSeconds: Int,
    val monthSeconds: Int,
    val averagePerActiveDay: Int,
    val bestDay: DailyReading?,
    val currentStreak: Int,
    val longestStreak: Int,
    val activeDays: Int,
    val finishedBooks: Int,
    val startedBooks: Int,
    val sessionsCount: Int,
    val averageSessionSeconds: Int,
    val longestSessionSeconds: Int,
    val last7Days: List<DailyReading>,
    val last30Days: List<DailyReading>,
    val last84Days: List<DailyReading>,
    val books: List<BookReading>,
    val recentSessions: List<ReadingSession>,
)

/** Pure aggregation used by the detailed reading statistics screen and tests. */
fun computeReadingStats(
    local: LocalData,
    books: List<Book>,
    today: LocalDate = LocalDate.now(),
): ReadingSummary {
    val secondsByDate = local.seconds.filterValues { it > 0 }
    fun parseDate(raw: String): LocalDate? = runCatching { LocalDate.parse(raw) }.getOrNull()
    fun daySeconds(offset: Long): Int = secondsByDate[today.minusDays(offset).toString()] ?: 0

    val totalSeconds = secondsByDate.values.sum()
    val todaySeconds = daySeconds(0)
    val weekSeconds = (0L..6L).sumOf { daySeconds(it) }
    val monthSeconds = (0L..29L).sumOf { daySeconds(it) }
    val last7Days =
        (6L downTo 0L).map { offset ->
            val date = today.minusDays(offset)
            DailyReading(date, secondsByDate[date.toString()] ?: 0)
        }
    val last30Days =
        (29L downTo 0L).map { offset ->
            val date = today.minusDays(offset)
            DailyReading(date, secondsByDate[date.toString()] ?: 0)
        }
    val last84Days =
        (83L downTo 0L).map { offset ->
            val date = today.minusDays(offset)
            DailyReading(date, secondsByDate[date.toString()] ?: 0)
        }

    val activityDays = (secondsByDate.keys + local.days).mapNotNull(::parseDate).toSet()
    val activeDays = activityDays.size
    val averagePerActiveDay = if (activeDays == 0) 0 else totalSeconds / activeDays
    val bestDay =
        secondsByDate.entries
            .mapNotNull { (raw, seconds) -> parseDate(raw)?.let { DailyReading(it, seconds) } }
            .maxWithOrNull(compareBy<DailyReading> { it.seconds }.thenBy { it.date })

    val streakDays = local.days.mapNotNull(::parseDate).sorted()
    var longestStreak = 0
    var run = 0
    var previous: LocalDate? = null
    for (day in streakDays) {
        run = if (previous != null && day == previous.plusDays(1)) run + 1 else 1
        if (run > longestStreak) longestStreak = run
        previous = day
    }

    val validSessions = local.sessions.filter { it.seconds > 0 }.sortedByDescending { it.startedAt }
    val sessionsCount = validSessions.size
    val averageSessionSeconds =
        if (sessionsCount == 0) 0 else validSessions.sumOf { it.seconds } / sessionsCount
    val longestSessionSeconds = validSessions.maxOfOrNull { it.seconds } ?: 0

    val bookEntries =
        books
            .mapNotNull { book ->
                val time = local.bookSeconds[book.id] ?: 0
                val finished = book.id in local.finished
                val position = local.positions[book.id]
                if (time <= 0 && !finished && position == null) return@mapNotNull null
                val progress = if (finished) 1f else (position?.progressPermille ?: 0) / 1000f
                BookReading(book = book, seconds = time, progress = progress, finished = finished)
            }
            .sortedWith(compareByDescending<BookReading> { it.seconds }.thenBy { it.book.title })

    return ReadingSummary(
        totalSeconds = totalSeconds,
        todaySeconds = todaySeconds,
        weekSeconds = weekSeconds,
        monthSeconds = monthSeconds,
        averagePerActiveDay = averagePerActiveDay,
        bestDay = bestDay,
        currentStreak = streakLength(local.days, today),
        longestStreak = longestStreak,
        activeDays = activeDays,
        finishedBooks = books.count { it.id in local.finished },
        startedBooks = bookEntries.size,
        sessionsCount = sessionsCount,
        averageSessionSeconds = averageSessionSeconds,
        longestSessionSeconds = longestSessionSeconds,
        last7Days = last7Days,
        last30Days = last30Days,
        last84Days = last84Days,
        books = bookEntries,
        recentSessions = validSessions.take(12),
    )
}
