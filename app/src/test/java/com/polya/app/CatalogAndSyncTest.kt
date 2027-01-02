package com.polya.app

import com.polya.app.data.*
import org.junit.Assert.*
import org.junit.Test

class CatalogAndSyncTest {
    private fun book(
        id: String,
        title: String,
        author: String,
        imported: Boolean = false,
        source: String = "demo",
        chapters: Int = 0,
        artwork: Int? = null,
        rating: Int? = null,
        ratingCount: String = "",
        description: String = "",
        genres: List<String> = emptyList(),
    ) =
        Book(
            id = id,
            title = title,
            author = author,
            coverAuthor = author,
            artwork = artwork,
            genres = genres,
            ratingTenths = rating,
            ratingCount = ratingCount,
            description = description,
            imported = imported,
            chapterCount = chapters,
            source = source,
        )

    @Test
    fun catalogMergesNormalizedDuplicatesAndAttachesImportedContent() {
        val demo =
            book(
                "rem",
                "Три товарища",
                "Эрих Мария Ремарк",
                artwork = 42,
                rating = 89,
                ratingCount = "2 078",
                description = "Описание",
                genres = listOf("Классика", "Драма"),
            )
        val imported =
            book(
                "local-1",
                "  ТРИ   ТОВАРИЩА! ",
                "Э. М. Ремарк",
                imported = true,
                source = "imported",
                chapters = 12,
            )
        val result = Catalog.mergeWithAliases(listOf(demo, imported))
        assertEquals(1, result.books.size)
        val merged = result.books.single()
        assertEquals("rem", merged.id)
        assertTrue(merged.imported)
        assertEquals("local-1", merged.contentId)
        assertEquals(12, merged.chapterCount)
        assertEquals(42, merged.artwork)
        assertEquals(89, merged.ratingTenths)
        assertEquals("2 078", merged.ratingCount)
        assertEquals("Описание", merged.description)
        assertEquals("rem", result.aliases["local-1"])
        assertTrue(merged.genres.contains("Классика"))
    }

    @Test
    fun catalogPrefersRemoteRatingButKeepsLocalArtwork() {
        val demo =
            book(
                "sol",
                "Солярис",
                "Станислав Лем",
                artwork = 7,
                rating = 87,
                ratingCount = "1 285",
                source = "demo",
            )
        val remote =
            book(
                "sol",
                "Солярис",
                "Станислав Лем",
                artwork = null,
                rating = 88,
                ratingCount = "1 300",
                source = "remote",
            )
        val merged = Catalog.merge(listOf(demo, remote)).single()
        assertEquals(88, merged.ratingTenths)
        assertEquals("1 300", merged.ratingCount)
        assertEquals(7, merged.artwork)
        assertEquals("remote", merged.source)
    }

    @Test
    fun catalogDeduplicatesTwoImportedCopies() {
        val first =
            book(
                "local-a",
                "Дюна",
                "Фрэнк Герберт",
                imported = true,
                chapters = 5,
                source = "imported",
            )
        val second =
            book(
                "local-b",
                "ДЮНА",
                "Ф. Герберт",
                imported = true,
                chapters = 9,
                source = "imported",
            )
        val result = Catalog.mergeWithAliases(listOf(first, second))
        assertEquals(1, result.books.size)
        assertEquals("local-b", result.books.single().id)
        assertEquals(9, result.books.single().chapterCount)
        assertEquals("local-b", result.aliases["local-a"])
    }

    @Test
    fun recommendationsArePersonalAndExcludeHandledBooks() {
        val books = Demo.books
        val local =
            LocalData(
                finished = setOf("rem"),
                want = setOf("orw"),
                ratings = mapOf("sol" to 95),
                likes = setOf("r4"),
            )
        val recommendations = RecommendationEngine.recommend(books, local, Demo.reviews, limit = 4)
        assertTrue(recommendations.isNotEmpty())
        val excluded = setOf("rem", "sol", "orw")
        assertTrue(recommendations.none { it.book.id in excluded })
        assertEquals(recommendations.sortedByDescending { it.score }, recommendations)
        assertTrue(recommendations.all { it.reason.isNotBlank() })
        val top = recommendations.first()
        assertTrue(
            top.book.genres.any {
                it in setOf("Фантастика", "Философия", "Антиутопия", "Классика", "Роман", "Драма")
            }
        )
        assertTrue(
            top.reason.contains("вам") ||
                top.reason.contains("вас") ||
                top.reason.contains("Похоже")
        )
    }

    @Test
    fun coldStartRecommendationsUseRealRatings() {
        val recommendations =
            RecommendationEngine.recommend(
                Demo.books,
                LocalData(want = emptySet()),
                Demo.reviews,
                limit = 3,
            )
        assertEquals(3, recommendations.size)
        assertEquals("mst", recommendations.first().book.id)
        assertEquals(recommendations.sortedByDescending { it.score }, recommendations)
    }

    @Test
    fun syncFieldsRoundTripAndRespectLastWriteWins() {
        val source =
            LocalData(
                savedWords = setOf("тщеславие", "суета"),
                want = setOf("sol"),
                finished = setOf("rem"),
                likes = setOf("r1"),
                bookmarks = setOf("r2"),
                positions = mapOf("rem" to Position(2, 5, 40, 350)),
                ratings = mapOf("sol" to 85),
                drafts =
                    listOf(
                        ReviewDraft(
                            bookId = "sol",
                            rating = 85,
                            title = "Заголовок | с чертой",
                            body = "Текст рецензии",
                            spoilers = true,
                            timestamp = 123456L,
                            id = "draft-1",
                            status = ReviewStatus.PENDING,
                            remoteId = "rev-1",
                            moderationNote = "",
                        )
                    ),
                days = setOf("2027-01-02"),
                seconds = mapOf("2027-01-02" to 1800),
                clocks = mapOf("want.rem" to 100L, "word.суета" to 200L),
            )
        val fields = source.toSyncFields()
        assertEquals("1", fields["word.суета"]?.value)
        assertEquals("0", fields["want.rem"]?.value)
        assertEquals("2|5|40|350", fields["pos.rem"]?.value)
        assertEquals("85", fields["rating.sol"]?.value)
        assertNotNull(fields["draft.draft-1"])

        val target =
            LocalData(
                savedWords = emptySet(),
                want = emptySet(),
                finished = emptySet(),
                likes = emptySet(),
                bookmarks = emptySet(),
                positions = emptyMap(),
                ratings = emptyMap(),
                drafts = emptyList(),
                days = emptySet(),
                seconds = emptyMap(),
            )
        val applied = target.applySyncFields(fields)
        assertEquals(source.savedWords, applied.savedWords)
        assertEquals(source.want, applied.want)
        assertEquals(source.finished, applied.finished)
        assertEquals(source.likes, applied.likes)
        assertEquals(source.bookmarks, applied.bookmarks)
        assertEquals(source.positions, applied.positions)
        assertEquals(source.ratings, applied.ratings)
        assertEquals(source.days, applied.days)
        assertEquals(source.seconds, applied.seconds)
        assertEquals(source.drafts, applied.drafts)
        assertFalse("rem" in applied.want)

        // Older clock cannot overwrite a newer value.
        val remote =
            mapOf("rating.rem" to SyncField("30", 100L), "pos.rem" to SyncField("1|2|3|400", 100L))
        val first = target.applySyncFields(remote)
        assertEquals(30, first.ratings["rem"])
        assertEquals(400, first.positions["rem"]?.progressPermille)
        val stale = first.applySyncFields(mapOf("rating.rem" to SyncField("90", 50L)))
        assertEquals(30, stale.ratings["rem"])
        val newer = first.applySyncFields(mapOf("rating.rem" to SyncField("90", 200L)))
        assertEquals(90, newer.ratings["rem"])
        // Tombstone removes a flag.
        val removed = newer.applySyncFields(mapOf("want.sol" to SyncField("0", 999L)))
        assertFalse("sol" in removed.want)
    }

    @Test
    fun syncRoundTripsFollowsBookSecondsAndTombstones() {
        val source =
            LocalData(
                follows = setOf("alex.s"),
                bookSeconds = mapOf("rem" to 900, "sol" to 300),
                clocks = mapOf("follow.old" to 50L, "readsec.rem" to 60L),
            )
        val fields = source.toSyncFields()
        assertEquals("1", fields["follow.alex.s"]?.value)
        assertEquals("0", fields["follow.old"]?.value)
        assertEquals("900", fields["readsec.rem"]?.value)
        assertEquals("300", fields["readsec.sol"]?.value)

        val target =
            LocalData(
                savedWords = emptySet(),
                want = emptySet(),
                follows = emptySet(),
                days = emptySet(),
                seconds = emptyMap(),
            )
        val applied = target.applySyncFields(fields)
        assertEquals(setOf("alex.s"), applied.follows)
        assertEquals(mapOf("rem" to 900, "sol" to 300), applied.bookSeconds)
        assertEquals(60L, applied.clocks["readsec.rem"])

        val updated =
            applied.applySyncFields(
                mapOf(
                    "follow.alex.s" to SyncField("0", 999L),
                    "readsec.sol" to SyncField("120", 100L),
                )
            )
        assertTrue(updated.follows.isEmpty())
        assertEquals(120, updated.bookSeconds["sol"])
        assertEquals(900, updated.bookSeconds["rem"])

        val stale = updated.applySyncFields(mapOf("readsec.rem" to SyncField("50", 10L)))
        assertEquals(900, stale.bookSeconds["rem"])
    }

    @Test
    fun migrateBookIdsMovesReadingTimeAndSessions() {
        val local =
            LocalData(
                bookSeconds = mapOf("local-1" to 600),
                sessions = listOf(ReadingSession("s1", "local-1", "2027-01-02", 10L, 600)),
                clocks = mapOf("readsec.local-1" to 10L),
            )
        val migrated = local.migrateBookIds(mapOf("local-1" to "rem"))
        assertEquals(600, migrated.bookSeconds["rem"])
        assertFalse("local-1" in migrated.bookSeconds)
        assertEquals("rem", migrated.sessions.single().bookId)
        assertTrue(migrated.clocks.containsKey("readsec.rem"))
        assertFalse(migrated.clocks.containsKey("readsec.local-1"))
    }

    @Test
    fun migrateBookIdsMovesLibraryAndProgress() {
        val local =
            LocalData(
                books = emptyList(),
                want = setOf("local-1"),
                finished = setOf("local-2"),
                positions = mapOf("local-1" to Position(1, 2, 3, 400)),
                ratings = mapOf("local-2" to 90),
                drafts = listOf(ReviewDraft("local-1", 80, "T", "B", false, 1L, "d1")),
                clocks = mapOf("want.local-1" to 10L, "pos.local-1" to 11L),
            )
        val migrated = local.migrateBookIds(mapOf("local-1" to "rem", "local-2" to "orw"))
        assertTrue("rem" in migrated.want)
        assertTrue("orw" in migrated.finished)
        assertNotNull(migrated.positions["rem"])
        assertEquals(90, migrated.ratings["orw"])
        assertEquals("rem", migrated.drafts.single().bookId)
        assertTrue(migrated.clocks.containsKey("pos.rem"))
        assertFalse(migrated.clocks.containsKey("pos.local-1"))
    }
}
