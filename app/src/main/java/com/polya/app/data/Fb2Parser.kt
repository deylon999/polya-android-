package com.polya.app.data

import android.util.Xml
import java.io.File
import org.xmlpull.v1.XmlPullParser

/** Plain FictionBook XML, without external entities or embedded images. */
object Fb2Parser {
    fun parse(file: File, fallback: String): Pair<Pair<String, String>, List<Chapter>> {
        require(file.length() <= 16 * 1024 * 1024) { "FB2 больше 16 МБ." }
        val chapters = mutableListOf<Chapter>()
        val paragraphs = mutableListOf<String>()
        var heading = ""
        var paragraphCount = 0
        fun flush() {
            if (paragraphs.isEmpty()) return
            require(chapters.size < 500) { "В FB2 больше 500 разделов." }
            chapters.add(
                Chapter(heading.ifBlank { "РАЗДЕЛ ${chapters.size+1}" }, paragraphs.toList())
            )
            paragraphs.clear()
        }
        var title = ""
        val names = mutableListOf<String>()
        file.inputStream().use { input ->
            val x =
                Xml.newPullParser().apply {
                    setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
                    setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
                    setInput(input, null)
                }
            var body = 0
            var captureDepth = 0
            var capture = ""
            val buffer = StringBuilder()
            var root = false
            var titleDepth = 0
            val headingParts = mutableListOf<String>()
            while (x.eventType != XmlPullParser.END_DOCUMENT) {
                when (x.eventType) {
                    XmlPullParser.DOCDECL -> error("DTD в FB2 не поддерживается.")
                    XmlPullParser.START_TAG -> {
                        if (x.depth == 1) {
                            require(x.name == "FictionBook") { "Неверный формат FB2." }
                            root = true
                        }
                        if (x.name == "body" && body == 0) body = x.depth
                        if (body > 0 && x.name == "title" && titleDepth == 0) {
                            titleDepth = x.depth
                            headingParts.clear()
                        }
                        if (
                            captureDepth == 0 &&
                                ((body > 0 && x.name in setOf("p", "v", "subtitle")) ||
                                    (body == 0 &&
                                        x.name in setOf("book-title", "first-name", "last-name")))
                        ) {
                            captureDepth = x.depth
                            capture = x.name
                            buffer.clear()
                        }
                    }
                    XmlPullParser.TEXT,
                    XmlPullParser.CDSECT,
                    XmlPullParser.ENTITY_REF ->
                        if (captureDepth > 0) buffer.append(x.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        if (captureDepth == x.depth) {
                            val value = buffer.toString().trim()
                            if (value.isNotBlank())
                                when (capture) {
                                    "book-title" -> if (title.isEmpty()) title = value.take(200)
                                    "first-name",
                                    "last-name" -> if (names.size < 4) names.add(value.take(80))
                                    else ->
                                        if (titleDepth > 0) {
                                            headingParts.add(value.take(120))
                                        } else {
                                            val chunks = value.chunked(1800)
                                            paragraphCount += chunks.size
                                            require(paragraphCount <= 50000) {
                                                "Слишком много абзацев FB2."
                                            }
                                            paragraphs.addAll(chunks)
                                        }
                                }
                            captureDepth = 0
                        }
                        if (titleDepth == x.depth) {
                            val next = headingParts.joinToString(" ").take(120)
                            if (next.isNotBlank()) {
                                flush()
                                heading = next
                            }
                            titleDepth = 0
                        }
                        if (body == x.depth) {
                            flush()
                            heading = ""
                            body = 0
                        }
                    }
                }
                x.nextToken()
            }
            flush()
            require(root && chapters.isNotEmpty()) { "В FB2 не найден текст." }
        }
        return (title.ifBlank { fallback } to
            names.joinToString(" ").take(160).ifBlank { "Неизвестный автор" }) to chapters
    }
}
