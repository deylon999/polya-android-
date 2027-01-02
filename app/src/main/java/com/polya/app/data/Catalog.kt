package com.polya.app.data

import java.text.Normalizer
import java.util.Locale

data class CatalogResult(val books: List<Book>, val aliases: Map<String, String> = emptyMap())

/**
 * Single source of truth for the unified book catalog.
 *
 * Demo books, cached server catalog entries and local EPUB imports are merged into one list without
 * duplicates. Identity is based on a normalized title + author surname pair; an imported EPUB with
 * the same identity becomes the readable content of the existing catalog card instead of a second
 * card.
 */
object Catalog {
    private fun fold(raw: String): String {
        val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        return buildString {
                normalized.forEach { ch -> append(if (ch == 'ё' || ch == 'Ё') 'е' else ch) }
            }
            .lowercase(Locale.ROOT)
    }

    fun normalizeTitle(raw: String): String {
        val out = StringBuilder()
        var pendingSpace = false
        for (ch in fold(raw)) {
            if (Character.isLetterOrDigit(ch)) {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                out.append(ch)
                pendingSpace = false
            } else if (out.isNotEmpty()) {
                pendingSpace = true
            }
        }
        return out.toString().trim()
    }

    fun normalizeAuthor(raw: String): String {
        val tokens = normalizeTitle(raw).split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return ""
        // Surname is the last token, which is stable across "Имя Фамилия",
        // "Фамилия И. О." and "Имя Отчество Фамилия".
        return tokens.last()
    }

    fun canonicalKey(title: String, author: String): String =
        normalizeTitle(title) + "|" + normalizeAuthor(author)

    fun canonicalKey(book: Book): String = canonicalKey(book.title, book.author)

    fun merge(books: List<Book>): List<Book> = mergeWithAliases(books).books

    fun mergeWithAliases(books: List<Book>): CatalogResult {
        if (books.isEmpty()) return CatalogResult(emptyList())
        val groups = mutableListOf<MutableList<Book>>()
        val byId = HashMap<String, MutableList<Book>>()
        val byKey = HashMap<String, MutableList<Book>>()
        for (book in books) {
            val key = canonicalKey(book)
            val group = byId[book.id] ?: byKey[key]
            if (group != null) {
                group.add(book)
                byId[book.id] = group
                byKey[key] = group
            } else {
                val created = mutableListOf(book)
                groups.add(created)
                byId[book.id] = created
                byKey[key] = created
            }
        }
        val aliases = mutableMapOf<String, String>()
        val merged =
            groups.map { group ->
                val result = mergeGroup(group)
                for (member in group) {
                    if (member.id != result.id) aliases[member.id] = result.id
                }
                result
            }
        return CatalogResult(merged, aliases)
    }

    private fun mergeGroup(members: List<Book>): Book {
        val catalogMembers = members.filter { !it.imported }
        val primary =
            catalogMembers.firstOrNull { it.source == "remote" }
                ?: catalogMembers.firstOrNull()
                ?: members.maxByOrNull { it.chapterCount }
                ?: members.first()
        val imported = members.filter { it.imported }.maxByOrNull { it.chapterCount }
        val demoFallback = members.firstOrNull { it.source == "demo" && !it.imported }
        val artFallback = members.firstOrNull { it.artwork != null } ?: demoFallback

        val firstDescription =
            members.firstOrNull { it.description.isNotBlank() }?.description ?: ""
        val firstMetadata = members.firstOrNull { it.metadata.isNotBlank() }?.metadata ?: ""
        val firstDifficulty = members.firstOrNull { it.difficulty.isNotBlank() }?.difficulty ?: ""
        val firstRating = members.firstNotNullOfOrNull { it.ratingTenths }
        val firstRatingCount =
            members.firstOrNull { it.ratingCount.isNotBlank() }?.ratingCount ?: ""
        val maxReviews = members.maxOfOrNull { it.reviewCount } ?: 0
        val maxChapters = members.maxOfOrNull { it.chapterCount } ?: 0
        val genres = members.flatMap { it.genres }.distinct()
        val hasImport = imported != null || primary.imported
        val contentId =
            when {
                primary.imported -> primary.contentId
                imported != null -> imported.contentId ?: imported.id
                else -> null
            }

        return primary.copy(
            coverAuthor =
                primary.coverAuthor.ifBlank { artFallback?.coverAuthor ?: primary.author },
            artwork = primary.artwork ?: artFallback?.artwork,
            coverColor =
                if (primary.artwork == null && artFallback != null) artFallback.coverColor
                else primary.coverColor,
            lightCover =
                if (primary.artwork == null && artFallback != null) artFallback.lightCover
                else primary.lightCover,
            metadata = primary.metadata.ifBlank { firstMetadata },
            difficulty = primary.difficulty.ifBlank { firstDifficulty },
            genres = genres,
            ratingTenths = primary.ratingTenths ?: firstRating,
            ratingCount = primary.ratingCount.ifBlank { firstRatingCount },
            reviewCount = if (primary.reviewCount > 0) primary.reviewCount else maxReviews,
            description = primary.description.ifBlank { firstDescription },
            imported = hasImport,
            chapterCount = maxOf(primary.chapterCount, maxChapters),
            contentId = contentId,
        )
    }

    fun genreMatchScore(book: Book, affinity: Map<String, Double>): Double =
        book.genres.sumOf { (affinity[it] ?: 0.0).coerceAtLeast(0.0) }
}
