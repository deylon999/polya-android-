package com.polya.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.text.Html
import android.util.Xml
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser

private fun demoSavedWords(): Set<String> = Demo.words.map { it.key }.toSet()

private fun demoDays(today: LocalDate = LocalDate.now()): Set<String> =
    (0L..6L).map { today.minusDays(it).toString() }.toSet()

private fun demoSeconds(today: LocalDate = LocalDate.now()): Map<String, Int> =
    mapOf(
        today.toString() to 720,
        today.minusDays(1).toString() to 1440,
        today.minusDays(2).toString() to 960,
        today.minusDays(3).toString() to 1860,
        today.minusDays(4).toString() to 540,
        today.minusDays(5).toString() to 1260,
        today.minusDays(6).toString() to 1080,
    )

data class LocalData(
    val books: List<Book> = emptyList(),
    val savedWords: Set<String> = demoSavedWords(),
    val want: Set<String> = setOf("sol"),
    val finished: Set<String> = emptySet(),
    val likes: Set<String> = emptySet(),
    val bookmarks: Set<String> = emptySet(),
    val follows: Set<String> = emptySet(),
    val positions: Map<String, Position> = emptyMap(),
    val drafts: List<ReviewDraft> = emptyList(),
    val readerMarks: List<ReaderMark> = emptyList(),
    val days: Set<String> = demoDays(),
    val seconds: Map<String, Int> = demoSeconds(),
    val bookSeconds: Map<String, Int> = emptyMap(),
    val sessions: List<ReadingSession> = emptyList(),
    val ratings: Map<String, Int> = emptyMap(),
    val clocks: Map<String, Long> = emptyMap(),
    val deviceId: String = "",
    val userId: String = "",
    val serverUrl: String = "http://10.0.2.2:8080",
    val adminToken: String = "",
    val remoteBooks: List<Book> = emptyList(),
    val remoteReviews: List<Review> = emptyList(),
    val syncedAt: Long = 0L,
    val pendingComments: List<Comment> = emptyList(),
    val commentCache: Map<String, List<Comment>> = emptyMap(),
    val units: Map<String, Int> = emptyMap(),
    val segmentDate: String = "",
    val segments: Set<String> = emptySet(),
    val goal: ReadingGoal = ReadingGoal(),
    val reader: ReaderPreferences = ReaderPreferences(),
)

class DuplicateBookException(val existing: Book) : Exception("Книга уже есть в библиотеке.")

class LocalRepository(context: Context) {
    private val app = context.applicationContext
    val dictionary = DictionaryStore(app)
    val dictionaryConfig = DictionaryConfigStore(app)
    private val prefs = app.getSharedPreferences("polya_local_v1", Context.MODE_PRIVATE)
    // A single conflated background writer preserves ordering and avoids JSON work on the UI
    // thread.
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = Channel<LocalData>(Channel.CONFLATED)

    init {
        writer.launch { for (data in pending) runCatching { persist(data) } }
    }

    fun close() {
        pending.close()
    }

    private val directory
        get() = File(app.filesDir, "epubs").apply { mkdirs() }

    suspend fun load(): LocalData =
        withContext(Dispatchers.IO) {
            val d = LocalData()
            val j =
                runCatching { JSONObject(prefs.getString("state", "{}") ?: "{}") }
                    .getOrElse { JSONObject() }
            var generatedIdentity = false
            val deviceId =
                j.optString("deviceId").ifBlank {
                    generatedIdentity = true
                    UUID.randomUUID().toString()
                }
            val userId =
                j.optString("userId").ifBlank {
                    generatedIdentity = true
                    "user-" + UUID.randomUUID().toString().take(12)
                }
            fun set(key: String, default: Set<String>) =
                j.optJSONArray(key)?.let { a ->
                    (0 until a.length())
                        .mapNotNull { a.optString(it).takeIf(String::isNotBlank) }
                        .toSet()
                } ?: default
            val imports =
                directory
                    .listFiles()
                    ?.filter { it.isDirectory }
                    ?.mapNotNull { folder -> runCatching { readBook(folder) }.getOrNull() }
                    ?.sortedBy { it.title } ?: emptyList()
            val positions =
                j.optJSONObject("positions")?.let { p ->
                    p.keys()
                        .asSequence()
                        .mapNotNull { k ->
                            p.optJSONObject(k)?.let {
                                k to
                                    Position(
                                        it.optInt("chapter"),
                                        it.optInt("paragraph"),
                                        it.optInt("offset"),
                                        it.optInt("progress"),
                                    )
                            }
                        }
                        .toMap()
                } ?: emptyMap()
            val drafts =
                j.optJSONArray("drafts")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        a.optJSONObject(n)?.let {
                            val timestamp = it.optLong("timestamp")
                            val bookId = it.optString("bookId")
                            ReviewDraft(
                                bookId = bookId,
                                rating = it.optInt("rating"),
                                title = it.optString("title"),
                                body = it.optString("body"),
                                spoilers = it.optBoolean("spoilers"),
                                timestamp = timestamp,
                                id = it.optString("id").ifBlank { "legacy-$timestamp-$bookId" },
                                status = ReviewStatus.fromApi(it.optString("status")),
                                revision = it.optInt("revision"),
                                reason = it.optString("reason"),
                                scope = it.optString("scope"),
                                bookTitle = it.optString("bookTitle"),
                                bookAuthor = it.optString("bookAuthor"),
                                authorId = it.optString("authorId"),
                                authorName = it.optString("authorName"),
                                authorHandle = it.optString("authorHandle"),
                                remoteId =
                                    it.optString("remoteId").takeIf { value -> value.isNotBlank() },
                                moderationNote = it.optString("moderationNote"),
                            )
                        }
                    }
                } ?: emptyList()
            // Preserve the original migration data once, then retain only one active review per
            // scope and book.
            val uniqueDrafts =
                drafts
                    .groupBy { it.scope }
                    .values
                    .flatMap(::canonicalReviews)
                    .sortedByDescending { it.timestamp }
            if (uniqueDrafts.size < drafts.size && !prefs.contains("pre_unique_reviews_v1")) {
                prefs
                    .edit()
                    .putString(
                        "pre_unique_reviews_v1",
                        j.optJSONArray("drafts")?.toString().orEmpty(),
                    )
                    .commit()
            }
            val marks =
                j.optJSONArray("readerMarks")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        a.optJSONObject(n)?.let {
                            ReaderMark(
                                it.optString("id"),
                                it.optString("bookId"),
                                it.optInt("chapter"),
                                it.optInt("paragraph"),
                                it.optInt("offset"),
                                it.optString("label"),
                                it.optString("quote"),
                                it.optLong("created"),
                            )
                        }
                    }
                } ?: emptyList()
            val ratings =
                j.optJSONObject("ratings")?.let { r ->
                    r.keys()
                        .asSequence()
                        .mapNotNull { k ->
                            runCatching { k to r.getInt(k).coerceIn(0, 100) }.getOrNull()
                        }
                        .toMap()
                } ?: emptyMap()
            val bookSeconds =
                j.optJSONObject("bookSeconds")?.let { o ->
                    o.keys()
                        .asSequence()
                        .mapNotNull { k ->
                            runCatching { k to o.getInt(k).coerceAtLeast(0) }.getOrNull()
                        }
                        .toMap()
                } ?: emptyMap()
            val sessions =
                j.optJSONArray("sessions")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        a.optJSONObject(n)?.let { o ->
                            val id = o.optString("id")
                            val bookId = o.optString("bookId")
                            if (id.isBlank() || bookId.isBlank()) null
                            else
                                ReadingSession(
                                    id = id,
                                    bookId = bookId,
                                    date = o.optString("date"),
                                    startedAt = o.optLong("startedAt"),
                                    seconds = o.optInt("seconds").coerceAtLeast(0),
                                )
                        }
                    }
                } ?: emptyList()
            val pendingComments =
                j.optJSONArray("pendingComments")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        a.optJSONObject(n)?.let {
                            runCatching { commentFromJson(it, pending = true) }.getOrNull()
                        }
                    }
                } ?: emptyList()
            val commentCache =
                j.optJSONObject("commentCache")?.let { o ->
                    o.keys()
                        .asSequence()
                        .associateWith { reviewId ->
                            val a = o.optJSONArray(reviewId) ?: JSONArray()
                            (0 until a.length()).mapNotNull { n ->
                                a.optJSONObject(n)?.let {
                                    runCatching { commentFromJson(it) }.getOrNull()
                                }
                            }
                        }
                        .filterValues { it.isNotEmpty() }
                } ?: emptyMap()
            val clocks =
                j.optJSONObject("clocks")?.let { c ->
                    c.keys().asSequence().associateWith { c.optLong(it) }
                } ?: emptyMap()
            val seconds =
                j.optJSONObject("seconds")?.let { s ->
                    s.keys().asSequence().associateWith { s.optInt(it) }
                } ?: d.seconds
            val remoteBooks =
                j.optJSONArray("remoteBooks")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        runCatching { bookFromCache(a.getJSONObject(n)) }.getOrNull()
                    }
                } ?: emptyList()
            val remoteReviews =
                j.optJSONArray("remoteReviews")?.let { a ->
                    (0 until a.length()).mapNotNull { n ->
                        runCatching { reviewFromJson(a.getJSONObject(n)) }.getOrNull()
                    }
                } ?: emptyList()
            val loaded =
                d.copy(
                    books = imports,
                    savedWords = set("words", d.savedWords),
                    want = set("want", d.want),
                    finished = set("finished", d.finished),
                    likes = set("likes", d.likes),
                    bookmarks = set("bookmarks", d.bookmarks),
                    follows = set("follows", emptySet()),
                    positions = positions,
                    drafts = uniqueDrafts,
                    readerMarks = marks,
                    days = set("days", d.days),
                    seconds = seconds,
                    bookSeconds = bookSeconds,
                    sessions = sessions,
                    ratings = ratings,
                    clocks = clocks,
                    deviceId = deviceId,
                    userId = userId,
                    serverUrl = j.optString("serverUrl").ifBlank { d.serverUrl },
                    adminToken = j.optString("adminToken"),
                    remoteBooks = remoteBooks,
                    remoteReviews = remoteReviews,
                    syncedAt = j.optLong("syncedAt", 0L),
                    pendingComments = pendingComments,
                    commentCache = commentCache,
                    units =
                        j.optJSONObject("units")?.let { u ->
                            u.keys().asSequence().associateWith { u.optInt(it) }
                        } ?: emptyMap(),
                    segmentDate = j.optString("segmentDate"),
                    segments = set("segments", emptySet()),
                    goal =
                        ReadingGoal(
                            runCatching { GoalMode.valueOf(j.optString("goalMode")) }
                                .getOrDefault(GoalMode.MINUTES),
                            j.optInt("goalAmount", 10).coerceIn(1, 180),
                        ),
                    reader =
                        ReaderPreferences(
                            runCatching { ReaderTheme.valueOf(j.optString("theme")) }
                                .getOrDefault(ReaderTheme.LIGHT),
                            j.optInt("fontSize", 19).coerceIn(14, 32),
                            j.optInt("spacing", 160).coerceIn(120, 200),
                            j.optInt("margin", 24).coerceIn(12, 40),
                            runCatching { ReaderFont.valueOf(j.optString("readerFont")) }
                                .getOrDefault(ReaderFont.SERIF),
                            runCatching { ReaderMode.valueOf(j.optString("readerMode")) }
                                .getOrDefault(ReaderMode.SCROLL),
                            j.optBoolean("invertPdf"),
                        ),
                )
            if (generatedIdentity) persist(loaded)
            loaded
        }

    fun save(data: LocalData) {
        pending.trySend(data)
    }

    private fun persist(data: LocalData) {
        val pos = JSONObject()
        data.positions.forEach { (k, v) ->
            pos.put(
                k,
                JSONObject()
                    .put("chapter", v.chapter)
                    .put("paragraph", v.paragraph)
                    .put("offset", v.offset)
                    .put("progress", v.progressPermille),
            )
        }
        val seconds = JSONObject()
        data.seconds.forEach { (k, v) -> seconds.put(k, v) }
        val bookSeconds = JSONObject()
        data.bookSeconds.forEach { (k, v) -> bookSeconds.put(k, v) }
        val sessions = JSONArray()
        data.sessions.forEach {
            sessions.put(
                JSONObject()
                    .put("id", it.id)
                    .put("bookId", it.bookId)
                    .put("date", it.date)
                    .put("startedAt", it.startedAt)
                    .put("seconds", it.seconds)
            )
        }
        val pendingComments = JSONArray()
        data.pendingComments.forEach { pendingComments.put(commentToJson(it)) }
        val commentCache = JSONObject()
        data.commentCache.forEach { (reviewId, list) ->
            commentCache.put(
                reviewId,
                JSONArray().apply { list.forEach { put(commentToJson(it)) } },
            )
        }
        val ratings = JSONObject()
        data.ratings.forEach { (k, v) -> ratings.put(k, v) }
        val clocks = JSONObject()
        data.clocks.forEach { (k, v) -> clocks.put(k, v) }
        val drafts = JSONArray()
        data.drafts.forEach {
            drafts.put(
                JSONObject()
                    .put("bookId", it.bookId)
                    .put("rating", it.rating)
                    .put("title", it.title)
                    .put("body", it.body)
                    .put("spoilers", it.spoilers)
                    .put("timestamp", it.timestamp)
                    .put("id", it.id)
                    .put("status", it.status.name)
                    .put("revision", it.revision)
                    .put("reason", it.reason)
                    .put("scope", it.scope)
                    .put("bookTitle", it.bookTitle)
                    .put("bookAuthor", it.bookAuthor)
                    .put("authorId", it.authorId)
                    .put("authorName", it.authorName)
                    .put("authorHandle", it.authorHandle)
                    .put("remoteId", it.remoteId ?: "")
                    .put("moderationNote", it.moderationNote)
            )
        }
        val marks = JSONArray()
        data.readerMarks.forEach {
            marks.put(
                JSONObject()
                    .put("id", it.id)
                    .put("bookId", it.bookId)
                    .put("chapter", it.chapter)
                    .put("paragraph", it.paragraph)
                    .put("offset", it.offset)
                    .put("label", it.label)
                    .put("quote", it.quote)
                    .put("created", it.created)
            )
        }
        val remoteBooks = JSONArray()
        data.remoteBooks.forEach { remoteBooks.put(bookToJson(it)) }
        val remoteReviews = JSONArray()
        data.remoteReviews.forEach { remoteReviews.put(reviewToJson(it)) }
        val j =
            JSONObject()
                .put("readerMarks", marks)
                .put("words", JSONArray(data.savedWords.toList()))
                .put("want", JSONArray(data.want.toList()))
                .put("finished", JSONArray(data.finished.toList()))
                .put("likes", JSONArray(data.likes.toList()))
                .put("bookmarks", JSONArray(data.bookmarks.toList()))
                .put("follows", JSONArray(data.follows.toList()))
                .put("positions", pos)
                .put("ratings", ratings)
                .put("clocks", clocks)
                .put("drafts", drafts)
                .put("days", JSONArray(data.days.toList()))
                .put("seconds", seconds)
                .put("bookSeconds", bookSeconds)
                .put("sessions", sessions)
                .put("pendingComments", pendingComments)
                .put("commentCache", commentCache)
                .put("deviceId", data.deviceId)
                .put("userId", data.userId)
                .put("serverUrl", data.serverUrl)
                .put("adminToken", data.adminToken)
                .put("remoteBooks", remoteBooks)
                .put("remoteReviews", remoteReviews)
                .put("syncedAt", data.syncedAt)
                .put("units", JSONObject(data.units))
                .put("segmentDate", data.segmentDate)
                .put("segments", JSONArray(data.segments.toList()))
                .put("goalMode", data.goal.mode.name)
                .put("goalAmount", data.goal.amount)
                .put("theme", data.reader.theme.name)
                .put("fontSize", data.reader.fontSize)
                .put("spacing", data.reader.spacing)
                .put("margin", data.reader.margin)
                .put("readerFont", data.reader.font.name)
                .put("readerMode", data.reader.mode.name)
                .put("invertPdf", data.reader.invertPdf)
        prefs.edit().putString("state", j.toString()).apply()
    }

    private fun readBook(folder: File): Book {
        val m = JSONObject(File(folder, "meta.json").readText())
        val format =
            runCatching { BookFormat.valueOf(m.optString("format", "EPUB")) }
                .getOrDefault(BookFormat.EPUB)
        val author = m.optString("author", "Неизвестный автор")
        return Book(
            folder.name,
            m.getString("title"),
            author,
            author,
            metadata = "${format.name} · личная книга",
            difficulty = "",
            imported = true,
            description = "Добавлена с устройства.",
            chapterCount = m.optInt("chapterCount"),
            source = "imported",
            format = format,
        )
    }

    private fun fileHash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun duplicateFolder(folder: File, hash: String, title: String, author: String): File? {
        val key = if (title.isNotBlank()) Catalog.canonicalKey(title, author) else ""
        return directory.listFiles()?.firstOrNull { other ->
            if (other == folder || !other.isDirectory) return@firstOrNull false
            runCatching {
                    val metaFile = File(other, "meta.json")
                    if (!metaFile.exists()) return@runCatching false
                    val m = JSONObject(metaFile.readText())
                    val source = File(other, "source.epub")
                    val previousHash =
                        m.optString("sha256").ifBlank {
                            if (!source.exists()) ""
                            else
                                fileHash(source).also {
                                    m.put("sha256", it)
                                    metaFile.writeText(m.toString())
                                }
                        }
                    val sameHash = hash.isNotBlank() && previousHash == hash
                    val sameBook =
                        key.isNotBlank() &&
                            Catalog.canonicalKey(m.optString("title"), m.optString("author")) == key
                    sameHash || sameBook
                }
                .getOrDefault(false)
        }
    }

    suspend fun importEpub(uri: Uri): Book =
        withContext(Dispatchers.IO) {
            val fileName =
                app.contentResolver
                    .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Книга.epub"
            // A provider can omit the extension, so inspect the ZIP/OPF rather than trusting MIME
            // alone.
            val id = "local-" + UUID.randomUUID().toString()
            val folder = File(directory, id).apply { mkdirs() }
            val zip = File(folder, "source.epub")
            try {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    zip.outputStream().use { output ->
                        val buf = ByteArray(32 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            require(total <= 64L * 1024 * 1024) { "Файл больше 64 МБ." }
                            output.write(buf, 0, n)
                        }
                    }
                } ?: error("Не удалось открыть выбранный файл.")
                val hash = fileHash(zip)
                duplicateFolder(folder, hash, "", "")?.let { other ->
                    val existing = readBook(other)
                    folder.deleteRecursively()
                    throw DuplicateBookException(existing)
                }
                val format =
                    when {
                        zip.inputStream().use {
                            val b = ByteArray(5)
                            it.read(b)
                            String(b, Charsets.US_ASCII) == "%PDF-"
                        } -> BookFormat.PDF
                        fileName.endsWith(".fb2", true) ||
                            app.contentResolver.getType(uri) == "application/x-fictionbook+xml" ->
                            BookFormat.FB2
                        else -> BookFormat.EPUB
                    }
                val fallback = fileName.substringBeforeLast('.').take(200)
                if (format == BookFormat.PDF) {
                    val count =
                        android.os.ParcelFileDescriptor.open(
                                zip,
                                android.os.ParcelFileDescriptor.MODE_READ_ONLY,
                            )
                            .let { fd ->
                                try {
                                    android.graphics.pdf.PdfRenderer(fd).use { it.pageCount }
                                } catch (e: Exception) {
                                    runCatching { fd.close() }
                                    throw e
                                }
                            }
                    require(count in 1..5000) { "PDF должен содержать от 1 до 5000 страниц." }
                    File(folder, "meta.json")
                        .writeText(
                            JSONObject()
                                .put("title", fallback)
                                .put("author", "Неизвестный автор")
                                .put("chapterCount", count)
                                .put("format", format.name)
                                .put("sha256", hash)
                                .toString()
                        )
                    return@withContext Book(
                        id,
                        fallback,
                        "Неизвестный автор",
                        "",
                        metadata = "PDF · личная книга",
                        difficulty = "",
                        description = "Добавлена с устройства.",
                        imported = true,
                        chapterCount = count,
                        source = "imported",
                        format = format,
                    )
                }
                val content =
                    if (format == BookFormat.FB2) Fb2Parser.parse(zip, fallback)
                    else EpubParser.parse(zip, fallback)
                duplicateFolder(folder, "", content.first.first, content.first.second)?.let { other
                    ->
                    val existing = readBook(other)
                    folder.deleteRecursively()
                    throw DuplicateBookException(existing)
                }
                val meta =
                    JSONObject()
                        .put("title", content.first.first)
                        .put("author", content.first.second)
                        .put("chapterCount", content.second.size)
                        .put("format", format.name)
                        .put("sha256", hash)
                File(folder, "meta.json").writeText(meta.toString())
                File(folder, "chapters.json")
                    .writeText(
                        JSONArray(
                                content.second.map { ch ->
                                    JSONObject()
                                        .put("title", ch.title)
                                        .put("paragraphs", JSONArray(ch.paragraphs))
                                }
                            )
                            .toString()
                    )
                Book(
                    id,
                    content.first.first,
                    content.first.second,
                    content.first.second,
                    metadata = "${format.name} · личная книга",
                    difficulty = "",
                    description = "Добавлена с устройства.",
                    imported = true,
                    chapterCount = content.second.size,
                    source = "imported",
                    format = format,
                )
            } catch (e: Exception) {
                if (e !is DuplicateBookException) folder.deleteRecursively()
                throw e
            }
        }

    fun pdfPath(book: Book): String =
        File(File(directory, book.contentId ?: book.id), "source.epub").absolutePath

    suspend fun chapters(book: Book): List<Chapter> =
        withContext(Dispatchers.IO) {
            if (!book.imported)
                return@withContext if (book.id == "rem") Demo.sample else emptyList()
            val a =
                JSONArray(
                    File(File(directory, book.contentId ?: book.id), "chapters.json").readText()
                )
            List(a.length()) { i ->
                val ch = a.getJSONObject(i)
                val ps = ch.getJSONArray("paragraphs")
                Chapter(ch.getString("title"), List(ps.length()) { ps.getString(it) })
            }
        }
}

/**
 * Text-only, bounded EPUB importer. It never unpacks archive paths to the filesystem or executes
 * HTML.
 */
object EpubParser {
    private const val ENTRY_LIMIT = 4 * 1024 * 1024

    private fun InputStream.bounded(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16384)
        var total = 0
        while (true) {
            val n = read(buf)
            if (n < 0) break
            total += n
            require(total <= max) { "Слишком большой раздел EPUB." }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun ZipFile.read(path: String, max: Int = ENTRY_LIMIT): ByteArray {
        val e = getEntry(path) ?: error("В EPUB отсутствует необходимый раздел.")
        require(!e.isDirectory && (e.size < 0 || e.size <= max)) { "Слишком большой раздел EPUB." }
        return getInputStream(e).use { it.bounded(max) }
    }

    private fun parser(data: ByteArray): XmlPullParser =
        Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(data.inputStream(), null)
        }

    internal fun resolve(base: String, href: String): String {
        val u =
            URI(null, null, "/" + base, null).resolve(URI(href.substringBefore('#'))).normalize()
        require(
            !u.isAbsolute &&
                u.rawAuthority == null &&
                u.path.startsWith("/") &&
                !u.path.contains("/../")
        ) {
            "Недопустимый путь EPUB."
        }
        val path = u.path.removePrefix("/")
        require(path.isNotBlank() && path.split('/').none { it == ".." }) {
            "Недопустимый путь EPUB."
        }
        return path
    }

    fun parse(file: File, fallback: String): Pair<Pair<String, String>, List<Chapter>> =
        ZipFile(file).use { z ->
            require(z.size() <= 10000) { "Слишком много файлов в книге." }
            val x = parser(z.read("META-INF/container.xml", 256 * 1024))
            var opf: String? = null
            while (x.eventType != XmlPullParser.END_DOCUMENT) {
                if (x.eventType == XmlPullParser.START_TAG && x.name == "rootfile") {
                    opf = x.getAttributeValue(null, "full-path")
                    break
                }
                x.next()
            }
            val opfPath = opf ?: error("Не найдена структура EPUB.")
            require(!opfPath.startsWith("/") && opfPath.split('/').none { it == ".." })
            val p = parser(z.read(opfPath))
            var title = ""
            var author = ""
            val manifest = linkedMapOf<String, String>()
            val spine = mutableListOf<String>()
            var navPath: String? = null
            var ncxPath: String? = null
            while (p.eventType != XmlPullParser.END_DOCUMENT) {
                if (p.eventType == XmlPullParser.START_TAG)
                    when (p.name) {
                        "title" -> if (title.isEmpty()) title = p.nextText()
                        "creator" -> if (author.isEmpty()) author = p.nextText()
                        "item" -> {
                            val id = p.getAttributeValue(null, "id")
                            val href = p.getAttributeValue(null, "href")
                            val type = p.getAttributeValue(null, "media-type")
                            if (
                                id != null &&
                                    href != null &&
                                    type in listOf("application/xhtml+xml", "text/html")
                            ) {
                                val path = resolve(opfPath, href)
                                manifest[id] = path
                                if (
                                    p.getAttributeValue(null, "properties")
                                        .orEmpty()
                                        .split(Regex("""\s+"""))
                                        .contains("nav")
                                )
                                    navPath = path
                            }
                            if (href != null && type == "application/x-dtbncx+xml")
                                ncxPath = resolve(opfPath, href)
                        }
                        "itemref" -> p.getAttributeValue(null, "idref")?.let { spine.add(it) }
                    }
                p.next()
            }
            val paths =
                spine.mapNotNull(manifest::get).ifEmpty { manifest.values.toList() }.distinct()
            require(paths.size <= 500) { "В книге больше 500 разделов." }
            val toc = linkedMapOf<String, String>()
            navPath?.let { path ->
                runCatching {
                    val nav = z.read(path).toString(Charsets.UTF_8)
                    val block =
                        Regex(
                                """(?is)<nav\b[^>]*(?:epub:type|role)\s*=\s*["'][^"']*(?:toc|doc-toc)[^"']*["'][^>]*>(.*?)</nav>"""
                            )
                            .find(nav)
                            ?.groupValues
                            ?.get(1) ?: nav
                    Regex("""(?is)<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""")
                        .findAll(block)
                        .forEach { m ->
                            val label =
                                Html.fromHtml(m.groupValues[2], Html.FROM_HTML_MODE_LEGACY)
                                    .toString()
                                    .trim()
                                    .take(120)
                            if (label.isNotBlank())
                                runCatching { resolve(path, m.groupValues[1]) }
                                    .getOrNull()
                                    ?.let { toc.putIfAbsent(it, label) }
                        }
                }
            }
            ncxPath?.let { path ->
                runCatching {
                    val nav = parser(z.read(path))
                    var label = ""
                    while (nav.eventType != XmlPullParser.END_DOCUMENT) {
                        if (nav.eventType == XmlPullParser.START_TAG)
                            when (nav.name) {
                                "navPoint" -> label = ""
                                "text" -> label = nav.nextText().trim().take(120)
                                "content" ->
                                    if (label.isNotBlank())
                                        nav.getAttributeValue(null, "src")?.let { src ->
                                            runCatching { resolve(path, src) }
                                                .getOrNull()
                                                ?.let { toc.putIfAbsent(it, label) }
                                        }
                            }
                        nav.next()
                    }
                }
            }
            var total = 0
            val chapters =
                paths.mapIndexedNotNull { i, path ->
                    val raw = z.read(path)
                    total += raw.size
                    require(total <= 16 * 1024 * 1024) {
                        "Суммарный текст книги превышает лимит 16 МБ."
                    }
                    val html =
                        raw.toString(Charsets.UTF_8)
                            .replace(Regex("(?is)<(script|style|head)\\b[^>]*>.*?</\\1>"), "")
                    val plain = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
                    val paragraphs =
                        plain
                            .split(Regex("\\n+"))
                            .map(String::trim)
                            .filter(String::isNotBlank)
                            .flatMap { if (it.length <= 1800) listOf(it) else it.chunked(1800) }
                    val heading =
                        Regex("""(?is)<h[1-3]\b[^>]*>(.*?)</h[1-3]>""")
                            .find(html)
                            ?.groupValues
                            ?.get(1)
                            ?.let {
                                Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY)
                                    .toString()
                                    .trim()
                                    .take(120)
                            }
                            ?.takeIf { it.isNotBlank() }
                    if (paragraphs.isEmpty()) null
                    else Chapter(toc[path] ?: heading ?: "РАЗДЕЛ ${i+1}", paragraphs)
                }
            require(chapters.isNotEmpty()) { "В EPUB не найден читаемый текст." }
            (title.trim().take(200).ifBlank { fallback.take(200) } to
                author.trim().take(160).ifBlank { "Неизвестный автор" }) to chapters
        }
}
