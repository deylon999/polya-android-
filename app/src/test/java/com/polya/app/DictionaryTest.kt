package com.polya.app

import com.polya.app.data.*
import org.junit.Assert.*
import org.junit.Test

class DictionaryTest {
    @Test
    fun sentenceUsesTappedOccurrence() {
        val text = "Ключ лежал на столе. В лесу бил ключ. Потом мы ушли."
        val at = text.lastIndexOf("ключ")
        val request = wordQuery(text, at..at + 3)
        assertEquals("ключ", request.raw)
        assertEquals("В лесу бил ключ.", request.sentence)
        assertNotEquals(wordQuery(text, 0..3).cacheKey, request.cacheKey)
    }

    @Test
    fun contextIsBounded() {
        val text = "слово ".repeat(120) + "тщеславие" + " пример".repeat(120)
        val at = text.indexOf("тщеславие")
        val q = wordQuery(text, at until at + "тщеславие".length)
        assertTrue(q.sentence.length <= 420)
        assertTrue(q.sentence.contains("тщеславие"))
    }

    @Test
    fun endpointSecurity() {
        assertEquals("https://example.org", validateEndpoint("https://example.org/", false))
        assertNull(validateEndpoint("http://example.org", true))
        assertNull(validateEndpoint("https://user:pass@example.org", true))
        assertNull(validateEndpoint("https://example.org/?token=secret", true))
        assertNull(validateEndpoint("http://10.0.2.2:8080", false))
        assertEquals("http://10.0.2.2:8080", validateEndpoint("http://10.0.2.2:8080", true))
    }

    @Test
    fun offlineWordDoesNotInventContext() {
        assertNull(offlineWord(WordQuery("неизвестный-термин")))
        val word = offlineWord(WordQuery("тщеславия", "Эта история о тщеславии."))
        assertEquals("тщеславие", word?.key)
        assertNull(word?.context)
        assertNotNull(word?.visualAfter)
        assertFalse(word!!.ai)
    }
}
