package com.polya.app

import com.polya.app.data.*
import org.junit.Assert.*
import org.junit.Test

class ReaderReviewTest {
    @Test
    fun oneReviewPerBook() {
        val old = ReviewDraft("rem", 92, "first", "a", false, 100, id = "a")
        val latest = old.copy(id = "b", rating = 94, timestamp = 200)
        val other = old.copy(id = "c", bookId = "sol")
        assertEquals(listOf(latest, other), canonicalReviews(listOf(old, latest, other)))
        val server = old.copy(status = ReviewStatus.APPROVED, revision = 3)
        assertEquals(server, canonicalReviews(listOf(latest, server)).single())
    }

    @Test
    fun searchAndProgress() {
        val chapters =
            listOf(
                Chapter("One", listOf("один два", "три четыре пять")),
                Chapter("Two", listOf("Пять шесть")),
            )
        val index = ReadingIndex.from(chapters)
        assertEquals(7, index.totalWords)
        assertEquals(2, index.readWords(0, 2))
        assertEquals(5, index.readWords(1, 1))
        assertEquals(1000, index.progress(1, 2))
        val hits = matchingParagraphs(chapters, "пять")
        assertEquals(listOf(0, 1), hits.map { it.chapter })
        assertEquals(listOf(2, 1), hits.map { it.paragraph })
    }
}
