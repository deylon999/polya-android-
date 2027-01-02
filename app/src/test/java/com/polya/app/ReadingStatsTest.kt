package com.polya.app

import com.polya.app.data.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ReadingStatsTest {
    private fun book(id: String, title: String = id) =
        Book(id = id, title = title, author = "Автор", coverAuthor = "Автор")

    @Test
    fun readingStatsAggregatesTimeSessionsAndStreaks() {
        val today = LocalDate.of(2027, 1, 10)
        val local =
            LocalData(
                seconds =
                    mapOf(
                        "2027-01-10" to 1200,
                        "2027-01-09" to 3600,
                        "2027-01-08" to 600,
                        "2027-01-05" to 1800,
                        "2026-12-20" to 900,
                    ),
                days =
                    setOf(
                        "2027-01-10",
                        "2027-01-09",
                        "2027-01-08",
                        "2027-01-05",
                        "2026-12-23",
                        "2026-12-22",
                        "2026-12-21",
                        "2026-12-20",
                    ),
                bookSeconds = mapOf("rem" to 4200, "sol" to 300),
                positions = mapOf("rem" to Position(0, 0, 0, 500), "orw" to Position(0, 0, 0, 200)),
                finished = setOf("sol"),
                sessions =
                    listOf(
                        ReadingSession("s1", "rem", "2027-01-10", 1000, 1200),
                        ReadingSession("s2", "rem", "2027-01-09", 2000, 3600),
                        ReadingSession("s3", "sol", "2027-01-08", 3000, 600),
                        ReadingSession("s0", "rem", "2027-01-01", 0, 0),
                    ),
            )
        val books =
            listOf(
                book("rem", "Три товарища"),
                book("sol", "Солярис"),
                book("orw", "1984"),
                book("dune", "Дюна"),
            )
        val summary = computeReadingStats(local, books, today)

        assertEquals(8100, summary.totalSeconds)
        assertEquals(1200, summary.todaySeconds)
        assertEquals(7200, summary.weekSeconds)
        assertEquals(8100, summary.monthSeconds)
        assertEquals(8, summary.activeDays)
        assertEquals(8100 / 8, summary.averagePerActiveDay)
        assertEquals(LocalDate.of(2027, 1, 9), summary.bestDay?.date)
        assertEquals(3600, summary.bestDay?.seconds)
        assertEquals(3, summary.currentStreak)
        assertEquals(4, summary.longestStreak)

        assertEquals(7, summary.last7Days.size)
        assertEquals(LocalDate.of(2027, 1, 4), summary.last7Days.first().date)
        assertEquals(1200, summary.last7Days.last().seconds)
        assertEquals(3600, summary.last7Days[5].seconds)
        assertEquals(30, summary.last30Days.size)
        assertEquals(84, summary.last84Days.size)
        assertEquals(1200, summary.last84Days.last().seconds)

        assertEquals(3, summary.sessionsCount)
        assertEquals(1800, summary.averageSessionSeconds)
        assertEquals(3600, summary.longestSessionSeconds)
        assertEquals(listOf("s3", "s2", "s1"), summary.recentSessions.map { it.id })

        assertEquals(1, summary.finishedBooks)
        assertEquals(3, summary.startedBooks)
        assertEquals(listOf("rem", "sol", "orw"), summary.books.map { it.book.id })
        assertEquals(4200, summary.books[0].seconds)
        assertEquals(0.5f, summary.books[0].progress, 0.0001f)
        assertEquals(1f, summary.books[1].progress, 0.0001f)
        assertTrue(summary.books[1].finished)
        assertFalse(summary.books[2].finished)
    }

    @Test
    fun emptyStatsAreSafeAndFutureDaysIgnoredForPeriods() {
        val today = LocalDate.of(2027, 1, 10)
        val local =
            LocalData(
                seconds = mapOf("2027-01-10" to 600, "2026-11-01" to 3000),
                days = setOf("2027-01-10"),
                sessions = emptyList(),
            )
        val summary = computeReadingStats(local, listOf(book("rem")), today)
        assertEquals(3600, summary.totalSeconds)
        assertEquals(600, summary.todaySeconds)
        assertEquals(600, summary.weekSeconds)
        assertEquals(600, summary.monthSeconds)
        assertEquals(1, summary.currentStreak)
        assertEquals(1, summary.longestStreak)
        assertEquals(LocalDate.of(2026, 11, 1), summary.bestDay?.date)
        assertEquals(0, summary.sessionsCount)
        assertEquals(0, summary.averageSessionSeconds)
        assertEquals(0, summary.longestSessionSeconds)
        assertTrue(summary.books.isEmpty())
        assertTrue(summary.recentSessions.isEmpty())
        assertTrue(summary.last7Days.all { it.seconds == 0 || it.date == today })
    }

    @Test
    fun durationsAndLikesAreFormattedForDisplay() {
        assertEquals("0 мин", formatDuration(0))
        assertEquals("0 мин", formatDuration(-10))
        assertEquals("45 сек", formatDuration(45))
        assertEquals("1 мин", formatDuration(60))
        assertEquals("1 ч", formatDuration(3600))
        assertEquals("1 ч 30 мин", formatDuration(5400))
        assertEquals("2 ч 5 мин", formatDuration(7500))

        val review =
            Review(
                id = "r1",
                bookId = "rem",
                user = "alex.s",
                initials = "АС",
                time = "1 ч назад",
                ageHours = 1,
                rating = 90,
                title = "Т",
                body = "Б",
                likes = 10,
                comments = 2,
            )
        assertEquals(10, review.displayLikes(false))
        assertEquals(11, review.displayLikes(true))
        val likedOnServer = review.copy(likes = 11, likedByMe = true)
        assertEquals(11, likedOnServer.displayLikes(true))
        assertEquals(10, likedOnServer.displayLikes(false))
        val unlikedOnServer = review.copy(likes = 10, likedByMe = false)
        assertEquals(11, unlikedOnServer.displayLikes(true))
        assertEquals(0, review.copy(likes = 0).displayLikes(false))
    }
}
