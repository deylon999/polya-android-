package com.polya.app

import com.polya.app.data.*
import org.junit.Assert.*
import org.junit.Test

class StudyTest {
    @Test
    fun intervalsAndReset() {
        val now = 1000L
        val initial = StudyProgress("a")
        val good = nextStudy(initial, StudyGrade.GOOD, now)
        assertEquals(1, good.level)
        assertEquals(now + 86_400_000L, good.dueAt)
        val next = nextStudy(good, StudyGrade.GOOD, good.dueAt)
        assertEquals(2, next.level)
        assertEquals(good.dueAt + 3 * 86_400_000L, next.dueAt)
        val again = nextStudy(next, StudyGrade.AGAIN, now)
        assertEquals(0, again.level)
        assertEquals(now + 600_000L, again.dueAt)
        assertEquals(3, again.attempts)
        val hard = nextStudy(next, StudyGrade.HARD, now)
        assertEquals(1, hard.level)
        assertEquals(now + 86_400_000L, hard.dueAt)
        val easy = nextStudy(initial, StudyGrade.EASY, now)
        assertEquals(2, easy.level)
    }

    @Test
    fun onlyDueSavedWords() {
        val a = Word("a", "A", "one")
        val b = Word("b", "B", "two")
        val c = Word("c", "C", "three")
        val progress =
            mapOf(
                "b" to StudyProgress("b", 2, 100),
                "c" to StudyProgress("c", 1, 50),
                "deleted" to StudyProgress("deleted"),
            )
        assertEquals(listOf(a, c), dueStudy(listOf(a, b, c), progress, 50))
        assertEquals(listOf(a, c, b), dueStudy(listOf(a, b, c), progress, 100))
    }

    @Test
    fun usernames() {
        assertTrue(validHandle(" Reader_12 "))
        assertFalse(validHandle("друг"))
        assertFalse(validHandle("x!"))
    }
}
