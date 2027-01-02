package com.polya.app

import com.polya.app.data.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class ModelsTest {
    @Test
    fun ratingUsesTenths() {
        assertEquals("9,2", formatRating(92))
        assertEquals("10,0", formatRating(101))
        assertEquals("0,0", formatRating(-1))
    }

    @Test
    fun streakIsConsecutive() {
        val today = LocalDate.of(2026, 12, 30)
        assertEquals(2, streakLength(setOf("2026-12-29", "2026-12-28", "2026-12-26"), today))
        assertEquals(1, streakLength(setOf("2026-12-30", "2026-12-28"), today))
        assertEquals(0, streakLength(emptySet(), today))
    }

    @Test
    fun wordUsesInflectedForm() {
        assertEquals("тщеславие", resolveWord("ТЩЕСЛАВИЯ")?.key)
    }

    @Test
    fun epubPathsHandleSpaces() {
        assertEquals(
            "OEBPS/Text/My chapter.xhtml",
            EpubParser.resolve("OEBPS/content.opf", "Text/My%20chapter.xhtml"),
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun epubRejectsRemotePaths() {
        EpubParser.resolve("OEBPS/content.opf", "https://example.com/book.xhtml")
    }
}
