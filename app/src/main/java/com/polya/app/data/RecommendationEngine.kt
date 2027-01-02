package com.polya.app.data

import kotlin.math.ln
import kotlin.math.min

/**
 * Offline-first personal recommendations. The same transparent content-based scoring model is
 * implemented on the API server, so recommendations stay available without a connection and
 * converge after synchronization.
 */
object RecommendationEngine {
    fun recommend(
        books: List<Book>,
        local: LocalData,
        reviews: List<Review> = Demo.reviews,
        limit: Int = 6,
    ): List<Recommendation> {
        if (books.isEmpty() || limit <= 0) return emptyList()
        val affinity = mutableMapOf<String, Double>()
        val source = mutableMapOf<String, String>()
        val excluded = mutableSetOf<String>()
        val readingProgress = mutableMapOf<String, Double>()

        fun addGenres(bookId: String, delta: Double) {
            if (delta == 0.0) return
            val book = books.firstOrNull { it.id == bookId } ?: return
            for (genre in book.genres) {
                val next = (affinity[genre] ?: 0.0) + delta
                affinity[genre] = next
                if (delta > 0 && (delta >= 0.8 || next <= delta)) source[genre] = book.title
            }
        }

        for (id in local.finished) {
            excluded += id
            addGenres(id, 2.6)
        }
        for (id in local.want) {
            excluded += id
            addGenres(id, 1.2)
        }
        local.positions.forEach { (id, position) ->
            val progress = position.progressPermille.coerceIn(0, 1000) / 1000.0
            if (progress > 0.0) {
                readingProgress[id] = progress
                addGenres(id, 0.8 + progress * 1.4)
            }
        }
        local.ratings.forEach { (id, value) ->
            excluded += id
            if (value >= 60) {
                addGenres(id, 0.6 + (value - 55) / 45.0 * 2.8)
            } else if (value < 50) {
                addGenres(id, -((50 - value) / 50.0 * 1.2))
            }
        }
        val allReviews =
            (local.remoteReviews.ifEmpty { reviews }) + Demo.reviews + local.remoteReviews
        for (reviewId in local.likes) {
            val review = allReviews.firstOrNull { it.id == reviewId } ?: continue
            addGenres(review.bookId, 0.35)
        }

        val maxAffinity = affinity.values.maxOrNull() ?: 0.0
        val candidates =
            books.mapNotNull { book ->
                if (book.id in excluded) return@mapNotNull null
                val progress = readingProgress[book.id]
                if (progress != null && progress >= 0.95) return@mapNotNull null

                var genreRaw = 0.0
                var topGenre = ""
                var topGenreWeight = 0.0
                for (genre in book.genres) {
                    val weight = affinity[genre] ?: 0.0
                    if (weight > 0) {
                        genreRaw += weight
                        if (weight > topGenreWeight) {
                            topGenreWeight = weight
                            topGenre = genre
                        }
                    }
                }
                val genreScore =
                    if (maxAffinity > 0 && genreRaw > 0) {
                        6.0 * min(1.0, genreRaw / (maxAffinity * 1.15))
                    } else 0.0
                val count = parseCount(book.ratingCount)
                val rating = book.ratingTenths
                val qualityScore =
                    if (rating != null) {
                        rating / 10.0 + min(1.2, ln(count + 1.0) / ln(10.0) / 4.0)
                    } else 0.0
                val reason =
                    when {
                        topGenreWeight > 0 -> {
                            val src = source[topGenre]
                            if (!src.isNullOrBlank() && src != book.title) {
                                "Похоже на «$src» — вам близок жанр «$topGenre»"
                            } else {
                                "Жанр «$topGenre» в ваших интересах"
                            }
                        }
                        rating != null && count >= 100 -> "Высокая оценка читателей"
                        else -> "Новинка каталога"
                    }
                Recommendation(
                    book = book,
                    score = ((genreScore + qualityScore) * 1000).toLong() / 1000.0,
                    reason = reason,
                )
            }
        return candidates
            .sortedWith(
                compareByDescending<Recommendation> { it.score }
                    .thenByDescending { parseCount(it.book.ratingCount) }
                    .thenBy { it.book.id }
            )
            .take(limit)
    }

    private fun parseCount(text: String): Int = text.filter { it.isDigit() }.toIntOrNull() ?: 0
}
