package com.polya.app.data

import androidx.compose.runtime.Immutable
import com.polya.app.R
import java.time.LocalDate
import java.util.Locale

@Immutable
data class Book(
    val id: String,
    val title: String,
    val author: String,
    val coverAuthor: String,
    val artwork: Int? = null,
    val coverColor: Long = 0xFF25313E,
    val lightCover: Boolean = false,
    val metadata: String = "",
    val difficulty: String = "Средняя сложность",
    val genres: List<String> = emptyList(),
    val ratingTenths: Int? = null,
    val ratingCount: String = "",
    val reviewCount: Int = 0,
    val description: String = "",
    val imported: Boolean = false,
    val chapterCount: Int = 0,
    // For a local EPUB that deduplicated into an existing catalog entry the
    // visible book keeps the catalog id, while the actual file lives under
    // contentId. This prevents duplicate cards and keeps reviews/ratings linked.
    val contentId: String? = null,
    val source: String = "demo",
    val format: BookFormat = BookFormat.EPUB,
)

@Immutable
data class Review(
    val id: String,
    val bookId: String,
    val user: String,
    val initials: String,
    val time: String,
    val ageHours: Int,
    val rating: Int,
    val title: String,
    val body: String,
    val likes: Int,
    val comments: Int,
    val status: String = "approved",
    val spoilers: Boolean = false,
    val moderationNote: String = "",
    val createdAt: Long = 0,
    val userId: String = "",
    // Filled by the server for the requesting user; null means the state is
    // not known (offline demo data) and the local toggle adds one.
    val likedByMe: Boolean? = null,
    val revision: Int = 0,
)

@Immutable
data class Comment(
    val id: String,
    val reviewId: String,
    val user: String,
    val initials: String,
    val body: String,
    val createdAt: Long = 0,
    val userId: String = "",
    val pending: Boolean = false,
)

@Immutable
data class UserProfile(
    val id: String,
    val name: String,
    val initials: String,
    val reviewsCount: Int = 0,
    val followersCount: Int = 0,
    val followingCount: Int = 0,
    val isFollowing: Boolean = false,
)

@Immutable
data class ReadingSession(
    val id: String,
    val bookId: String,
    val date: String,
    val startedAt: Long,
    val seconds: Int = 0,
)

@Immutable
data class Word(
    val key: String,
    val title: String,
    val meaning: String,
    val context: String? = null,
    val image: Int? = null,
    val example: String? = null,
    val visualKind: String? = null,
    val visualBefore: String? = null,
    val visualAfter: String? = null,
    val sentence: String? = null,
    val sourceTitle: String? = null,
    val sense: String? = null,
    val ai: Boolean = false,
)

@Immutable data class Chapter(val title: String, val paragraphs: List<String>)

@Immutable
data class Position(
    val chapter: Int = 0,
    val paragraph: Int = 0,
    val offset: Int = 0,
    val progressPermille: Int = 0,
)

@Immutable
data class ReviewDraft(
    val bookId: String,
    val rating: Int,
    val title: String,
    val body: String,
    val spoilers: Boolean,
    val timestamp: Long = System.currentTimeMillis(),
    val id: String = java.util.UUID.randomUUID().toString(),
    val status: ReviewStatus = ReviewStatus.DRAFT,
    val revision: Int = 0,
    val reason: String = "",
    val scope: String = "",
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val authorId: String = "",
    val authorName: String = "",
    val authorHandle: String = "",
    val remoteId: String? = null,
    val moderationNote: String = "",
)

@Immutable data class Recommendation(val book: Book, val score: Double, val reason: String)

enum class ReviewStatus(val label: String) {
    DRAFT("Черновик"),
    PENDING("На модерации"),
    APPROVED("Опубликовано"),
    REJECTED("Отклонено");

    companion object {
        fun fromApi(raw: String): ReviewStatus =
            when (raw.trim().lowercase(Locale.ROOT)) {
                "pending" -> PENDING
                "approved" -> APPROVED
                "rejected" -> REJECTED
                else -> DRAFT
            }
    }
}

val ReviewStatus.apiValue: String
    get() =
        when (this) {
            ReviewStatus.DRAFT -> "local"
            ReviewStatus.PENDING -> "pending"
            ReviewStatus.APPROVED -> "approved"
            ReviewStatus.REJECTED -> "rejected"
        }

const val ReviewPending = "pending"
const val ReviewApproved = "approved"
const val ReviewRejected = "rejected"

enum class BookFormat {
    EPUB,
    FB2,
    PDF,
}

enum class ReaderTheme(val label: String) {
    LIGHT("Светлая"),
    SEPIA("Бежевая"),
    DARK("Тёмная"),
}

enum class ReaderMode(val label: String) {
    SCROLL("Прокрутка"),
    SCREEN("Перелистывание"),
}

enum class ReaderFont(val label: String) {
    SERIF("С засечками"),
    SANS("Без засечек"),
}

data class ReaderPreferences(
    val theme: ReaderTheme = ReaderTheme.LIGHT,
    val fontSize: Int = 19,
    val spacing: Int = 160,
    val margin: Int = 24,
    val font: ReaderFont = ReaderFont.SERIF,
    val mode: ReaderMode = ReaderMode.SCROLL,
    val invertPdf: Boolean = false,
)

data class ReaderMark(
    val id: String = java.util.UUID.randomUUID().toString(),
    val bookId: String,
    val chapter: Int,
    val paragraph: Int,
    val offset: Int = 0,
    val label: String = "",
    val quote: String = "",
    val created: Long = System.currentTimeMillis(),
)

data class ReaderHit(val chapter: Int, val paragraph: Int, val snippet: String)

fun canonicalReviews(reviews: List<ReviewDraft>): List<ReviewDraft> =
    reviews
        .groupBy { it.bookId }
        .values
        .map { group ->
            group.maxWith(
                compareBy<ReviewDraft>(
                    { it.revision > 0 },
                    { it.revision },
                    { it.timestamp },
                    { it.id },
                )
            )
        }
        .sortedByDescending { it.timestamp }

fun matchingParagraphs(chapters: List<Chapter>, query: String, limit: Int = 100): List<ReaderHit> {
    val term = query.trim()
    if (term.length < 2) return emptyList()
    val result = mutableListOf<ReaderHit>()
    chapters.forEachIndexed { ci, ch ->
        ch.paragraphs.forEachIndexed { pi, paragraph ->
            val at = paragraph.indexOf(term, ignoreCase = true)
            if (at >= 0) {
                val start = (at - 45).coerceAtLeast(0)
                val end = (at + term.length + 85).coerceAtMost(paragraph.length)
                result.add(
                    ReaderHit(
                        ci,
                        pi + 1,
                        (if (start > 0) "…" else "") +
                            paragraph.substring(start, end) +
                            (if (end < paragraph.length) "…" else ""),
                    )
                )
                if (result.size >= limit) return result
            }
        }
    }
    return result
}

class ReadingIndex
private constructor(
    private val prefixes: List<IntArray>,
    private val starts: IntArray,
    val totalWords: Int,
) {
    fun readWords(chapter: Int, lazyIndex: Int): Int {
        val p = prefixes.getOrNull(chapter) ?: return 0
        return starts[chapter] + p[(lazyIndex - 1).coerceIn(0, p.lastIndex)]
    }

    fun progress(chapter: Int, lazyIndex: Int) =
        ((readWords(chapter, lazyIndex).toLong() * 1000) / totalWords.coerceAtLeast(1))
            .toInt()
            .coerceIn(0, 1000)

    companion object {
        fun from(chapters: List<Chapter>): ReadingIndex {
            var total = 0
            val starts = IntArray(chapters.size)
            val cumulative =
                chapters.mapIndexed { ci, ch ->
                    starts[ci] = total
                    IntArray(ch.paragraphs.size + 1).apply {
                        ch.paragraphs.forEachIndexed { i, p ->
                            this[i + 1] = this[i] + readingUnits(p)
                        }
                        total += last()
                    }
                }
            return ReadingIndex(cumulative, starts, total)
        }
    }
}

enum class GoalMode {
    MINUTES,
    PAGES,
}

data class ReadingGoal(val mode: GoalMode = GoalMode.MINUTES, val amount: Int = 10) {
    val target
        get() = amount * if (mode == GoalMode.MINUTES) 60 else 250

    fun achieved(seconds: Int, units: Int) =
        (if (mode == GoalMode.MINUTES) seconds else units) >= target
}

data class ReadingSegment(val id: String, val units: Int)

fun readingUnits(text: String): Int {
    var count = 0
    var word = false
    for (c in text) {
        if (c.isWhitespace()) {
            if (word) count++
            word = false
        } else if (c.isLetterOrDigit()) word = true
    }
    return count + if (word) 1 else 0
}

enum class Shelf {
    READING,
    WANT,
    FINISHED,
}

enum class Screen {
    HOME,
    SEARCH,
    REVIEWS,
    LIBRARY,
    DETAIL,
    EDITOR,
    READER,
    WORDS,
    WORD_DETAIL,
    PROFILE,
    DRAFTS,
    SETTINGS,
    PDF_READER,
    ACCOUNT,
    STUDY,
    PROFILE_EDIT,
    PUBLIC_PROFILE,
    READERS,
    ADMIN,
    COMMENTS,
    SUBSCRIPTIONS,
    STATS,
}

object Demo {
    val books =
        listOf(
            Book(
                "rem",
                "Три товарища",
                "Эрих Мария Ремарк",
                "Э. М. Ремарк",
                R.drawable.cover_remarque,
                0xFF222C3C,
                metadata = "Роман · 1936",
                genres = listOf("Классика", "Драма", "Роман"),
                ratingTenths = 89,
                ratingCount = "2 078",
                reviewCount = 4,
                description =
                    "Трое друзей пытаются найти опору в Германии между войнами. История о любви, дружбе и утрате.",
            ),
            Book(
                "sol",
                "Солярис",
                "Станислав Лем",
                "Станислав Лем",
                R.drawable.cover_solaris,
                0xFFD4DDEA,
                true,
                "Научная фантастика · 1961",
                genres = listOf("Фантастика", "Философия"),
                ratingTenths = 87,
                ratingCount = "1 285",
                reviewCount = 2,
                description =
                    "Учёные исследуют загадочную планету, которая заставляет их столкнуться с собственными воспоминаниями.",
            ),
            Book(
                "orw",
                "1984",
                "Джордж Оруэлл",
                "Джордж Оруэлл",
                R.drawable.cover_orwell,
                0xFF29392E,
                metadata = "Антиутопия · 1949",
                genres = listOf("Антиутопия", "Фантастика", "Философия"),
                ratingTenths = 89,
                ratingCount = "2 451",
                reviewCount = 2,
                description =
                    "В мире тотального контроля Уинстон пытается сохранить право на собственные мысли и сомнения.",
            ),
            Book(
                "mst",
                "Мастер и Маргарита",
                "Михаил Булгаков",
                "Михаил Булгаков",
                null,
                0xFF3A2B32,
                metadata = "Роман · 1967",
                genres = listOf("Классика", "Роман", "Мистика"),
                ratingTenths = 94,
                ratingCount = "3 420",
                reviewCount = 1,
                description =
                    "Роман о любви, творчестве и свободе, где сатира переплетается с философской притчей.",
            ),
            Book(
                "pre",
                "Преступление и наказание",
                "Фёдор Достоевский",
                "Ф. М. Достоевский",
                null,
                0xFF4A2A25,
                metadata = "Классика · 1866",
                difficulty = "Высокая сложность",
                genres = listOf("Классика", "Драма", "Психология"),
                ratingTenths = 92,
                ratingCount = "2 810",
                reviewCount = 2,
                description =
                    "История бывшего студента, который пытается проверить границы собственной совести.",
            ),
            Book(
                "lit",
                "Маленький принц",
                "Антуан де Сент-Экзюпери",
                "А. де Сент-Экзюпери",
                null,
                0xFF314A58,
                metadata = "Философская сказка · 1943",
                difficulty = "Лёгкая",
                genres = listOf("Философия", "Классика"),
                ratingTenths = 91,
                ratingCount = "4 102",
                reviewCount = 1,
                description = "Тихая притча о дружбе, ответственности и умении видеть главное.",
            ),
            Book(
                "f451",
                "451 градус по Фаренгейту",
                "Рэй Брэдбери",
                "Рэй Брэдбери",
                null,
                0xFF4A3328,
                metadata = "Антиутопия · 1953",
                genres = listOf("Антиутопия", "Фантастика"),
                ratingTenths = 88,
                ratingCount = "1 930",
                reviewCount = 1,
                description =
                    "Пожарный Гай Монтэг сжигает книги, пока одна встреча не заставляет его усомниться в устройстве мира.",
            ),
            Book(
                "we",
                "Мы",
                "Евгений Замятин",
                "Евгений Замятин",
                null,
                0xFF2D3A3F,
                metadata = "Антиутопия · 1920",
                genres = listOf("Антиутопия", "Фантастика", "Философия"),
                ratingTenths = 85,
                ratingCount = "940",
                reviewCount = 2,
                description =
                    "Город будущего из стекла и чисел, где человек превращён в винтик единого механизма.",
            ),
            Book(
                "dune",
                "Дюна",
                "Фрэнк Герберт",
                "Фрэнк Герберт",
                null,
                0xFF55402A,
                metadata = "Научная фантастика · 1965",
                difficulty = "Высокая сложность",
                genres = listOf("Фантастика", "Философия"),
                ratingTenths = 90,
                ratingCount = "2 200",
                reviewCount = 2,
                description =
                    "Пустынная планета Арракис, борьба за пряность и взросление наследника великого дома.",
            ),
            Book(
                "sher",
                "Приключения Шерлока Холмса",
                "Артур Конан Дойл",
                "Артур Конан Дойл",
                null,
                0xFF3B4435,
                metadata = "Детектив · 1892",
                difficulty = "Лёгкая",
                genres = listOf("Детектив", "Классика"),
                ratingTenths = 89,
                ratingCount = "1 650",
                reviewCount = 1,
                description =
                    "Сборник историй о знаменитом сыщике, который раскрывает дела силой наблюдения и логики.",
            ),
        )
    val reviews =
        listOf(
            Review(
                "r1",
                "rem",
                "alex.s",
                "АС",
                "2 часа назад",
                2,
                90,
                "Дружба сильнее времени",
                "Ремарк не идеализирует героев. Именно поэтому их дружба кажется настоящей.",
                128,
                2,
                userId = "alex.s",
            ),
            Review(
                "r2",
                "sol",
                "maria.v",
                "МВ",
                "1 час назад",
                1,
                85,
                "Не про космос, а про нас",
                "Лем заставляет задуматься: можно ли понять чужой разум, если не понимаешь себя?",
                87,
                1,
                userId = "maria.v",
            ),
            Review(
                "r3",
                "rem",
                "maria.v",
                "МВ",
                "Вчера",
                24,
                95,
                "Тихая сила этой книги",
                "Ремарк не объясняет, как надо жить. Он показывает, почему важно быть рядом.",
                94,
                1,
                userId = "maria.v",
            ),
            Review(
                "r4",
                "orw",
                "alex.s",
                "АС",
                "Вчера",
                25,
                91,
                "Свобода начинается с мысли",
                "Книга о цене правды и способности оставаться собой.",
                41,
                1,
                userId = "alex.s",
            ),
        )
    val comments =
        listOf(
            Comment(
                "c1",
                "r1",
                "maria.v",
                "МВ",
                "Согласна: дружба здесь важнее любых событий.",
                userId = "maria.v",
            ),
            Comment(
                "c2",
                "r1",
                "ivan.p",
                "ИП",
                "Перечитываю каждый год и каждый раз нахожу что-то новое.",
                userId = "ivan.p",
            ),
            Comment(
                "c3",
                "r2",
                "alex.s",
                "АС",
                "Тоже увидел здесь прежде всего историю о человеке.",
                userId = "alex.s",
            ),
            Comment("c4", "r3", "lena.k", "ЛК", "Очень точная формулировка.", userId = "lena.k"),
            Comment(
                "c5",
                "r4",
                "maria.v",
                "МВ",
                "Мысль — последняя свобода, да.",
                userId = "maria.v",
            ),
        )
    val vanity =
        Word(
            "тщеславие",
            "Тщеславие",
            "Сильное желание, чтобы другие тобой восхищались и хвалили тебя.",
            "Герой устал жить ради чужого одобрения и постоянно доказывать, что он успешен.",
            R.drawable.word_vanity,
        )
    val words =
        listOf(
            vanity,
            Word("снисходительность", "Снисходительность", "Мягкое отношение к чужим слабостям."),
            Word("благоволение", "Благоволение", "Доброжелательное отношение к человеку."),
            Word("великодушие", "Великодушие", "Умение прощать и поступать щедро."),
            Word("суета", "Суета", "Спешка из-за мелких, часто неважных дел."),
            Word("скрупулёзный", "Скрупулёзный", "Очень внимательный к мелким деталям."),
            Word("негодование", "Негодование", "Сильное возмущение чем-то несправедливым."),
            Word("озарение", "Озарение", "Внезапное ясное понимание."),
            Word(
                "сдержанность",
                "Сдержанность",
                "Умение не показывать слишком сильно свои эмоции.",
            ),
            Word("безмятежность", "Безмятежность", "Состояние спокойствия без тревоги."),
            Word("ропот", "Ропот", "Тихое недовольство или жалобы."),
            Word("непреклонный", "Непреклонный", "Тот, кто твёрдо стоит на своём решении."),
        )
    // Original illustrative fragment written for the mockup, not an actual quotation from Remarque.
    val sample =
        listOf(
            Chapter(
                "ГЛАВА 6",
                listOf(
                    "В тот вечер город казался особенно большим и чужим. Мы шли вдоль домов, говорили о пустяках и смеялись громче обычного.",
                    "Он признался, что устал от вечной гонки — от планов, ожиданий и собственного тщеславия.",
                    "Всё чаще ему казалось, что настоящая жизнь проходит мимо.",
                    "Нам хотелось забыть обо всём хотя бы на один вечер.",
                ),
            )
        )
    val sampleReviewBody =
        "Ремарк показывает, как люди сохраняют человечность, когда мир становится чужим. Здесь важны не только события, но и то, что происходит между героями."
}

fun formatRating(tenths: Int): String {
    val value = tenths.coerceIn(0, 100)
    return "${value / 10},${value % 10}"
}

fun formatCount(value: Int): String =
    String.format(Locale.ROOT, "%,d", value).replace(',', ' ').replace('\u00A0', ' ')

fun formatDuration(totalSeconds: Int): String {
    val seconds = totalSeconds.coerceAtLeast(0)
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        hours > 0 && minutes > 0 -> "$hours ч $minutes мин"
        hours > 0 -> "$hours ч"
        minutes > 0 -> "$minutes мин"
        seconds > 0 -> "$seconds сек"
        else -> "0 мин"
    }
}

/** Total like counter taking the pending local toggle into account. */
fun Review.displayLikes(likedLocally: Boolean): Int {
    val delta = (if (likedLocally) 1 else 0) - (if (likedByMe == true) 1 else 0)
    return (likes + delta).coerceAtLeast(0)
}

fun normalizeWord(text: String): String = text.trim().lowercase(Locale.ROOT).replace('ё', 'е')

fun resolveWord(raw: String): Word? {
    val key = normalizeWord(raw)
    if (key in setOf("тщеславия", "тщеславием", "тщеславию", "тщеславии")) return Demo.vanity
    return Demo.words.firstOrNull { normalizeWord(it.key) == key }
}

fun streakLength(days: Set<String>, today: LocalDate = LocalDate.now()): Int {
    var day = if (today.toString() in days) today else today.minusDays(1)
    var count = 0
    while (day.toString() in days) {
        count++
        day = day.minusDays(1)
    }
    return count
}
