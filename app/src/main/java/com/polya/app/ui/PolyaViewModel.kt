package com.polya.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.polya.app.data.*
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AppState(
    val local: LocalData = LocalData(),
    val screen: Screen = Screen.HOME,
    val backStack: List<Screen> = emptyList(),
    val selectedBookId: String = "rem",
    val chapters: List<Chapter> = Demo.sample,
    val chapter: Int = 0,
    val readingIndex: ReadingIndex = ReadingIndex.from(Demo.sample),
    val readerJump: Long = 0,
    val readerHighlight: String = "",
    val word: Word? = null,
    val wordQuery: WordQuery? = null,
    val wordStatus: WordStatus = WordStatus.READY,
    val wordNotice: String? = null,
    val dictionarySettings: DictionarySettings = DictionarySettings(),
    val vocabulary: List<Word> = emptyList(),
    val study: Map<String, StudyProgress> = emptyMap(),
    val studySession: StudySession? = null,
    val studyBusy: Boolean = false,
    val savingWord: Boolean = false,
    val savingDictionarySettings: Boolean = false,
    val busy: Boolean = false,
    val ready: Boolean = false,
    val message: String? = null,
    val shelf: Shelf = Shelf.READING,
    val newReviews: Boolean = false,
    val reviewEditingId: String? = null,
    val reviewBusy: Boolean = false,
    val pdfPath: String = "",
    val published: List<ReviewDraft> = emptyList(),
    val ownProfile: ReaderProfile? = null,
    val ownProfileBusy: Boolean = false,
    val ownProfileError: String? = null,
    val publicReader: PublicReader? = null,
    val publicReaderId: String = "",
    val publicReaderBusy: Boolean = false,
    val publicReaderError: String? = null,
    val readers: List<ReaderProfile> = emptyList(),
    val readersBusy: Boolean = false,
    val readersError: String? = null,
    // Community / sync / moderation state from the JSON API client.
    val syncing: Boolean = false,
    val online: Boolean = false,
    val adminFilter: String = ReviewPending,
    val adminReviews: List<Review> = emptyList(),
    val adminLoading: Boolean = false,
    val adminError: String? = null,
    val editorNonce: Int = 0,
    val commentsReviewId: String? = null,
    val comments: List<Comment> = emptyList(),
    val commentsLoading: Boolean = false,
    val commentsError: String? = null,
    val commentSending: Boolean = false,
    val subscriptions: List<UserProfile> = emptyList(),
    val subscriptionsLoading: Boolean = false,
    val subscriptionsError: String? = null,
    val feed: List<Review> = emptyList(),
) {
    val myDrafts by lazy {
        canonicalReviews(
            local.drafts.filter {
                it.scope.isBlank() ||
                    (dictionarySettings.configured && it.scope == reviewScope(dictionarySettings))
            }
        )
    }

    val fontSize
        get() = local.reader.fontSize

    val catalog: CatalogResult
        get() = Catalog.mergeWithAliases(Demo.books + local.remoteBooks + local.books)

    val books: List<Book>
        get() = catalog.books

    val selectedBook
        get() =
            books.firstOrNull { it.id == selectedBookId }
                ?: myDrafts
                    .firstOrNull { it.bookId == selectedBookId }
                    ?.let { Book(it.bookId, it.bookTitle, it.bookAuthor, it.bookAuthor) }
                ?: books.firstOrNull()
                ?: Demo.books.first()

    val publicReviews: List<Review>
        get() {
            // Before the first successful sync show the built-in demo feed;
            // afterwards the server is authoritative even if it is empty.
            val source = if (local.syncedAt > 0L) local.remoteReviews else Demo.reviews
            val byId = LinkedHashMap<String, Review>()
            source.forEach { if (it.status == ReviewApproved) byId[it.id] = it }
            return byId.values.toList()
        }

    val recommendations: List<Recommendation>
        get() = RecommendationEngine.recommend(books, local, publicReviews, 4)

    val commentsReview: Review?
        get() =
            commentsReviewId?.let { id ->
                publicReviews.firstOrNull { it.id == id }
                    ?: Demo.reviews.firstOrNull { it.id == id }
            }

    val subscribedAuthors: List<UserProfile>
        get() {
            val known = subscriptions.associateBy { it.id }
            return local.follows.sorted().map { id ->
                val existing = known[id]
                if (existing != null) {
                    existing.copy(isFollowing = true)
                } else {
                    val sample =
                        publicReviews.firstOrNull { it.userId == id }
                            ?: feed.firstOrNull { it.userId == id }
                    val name = sample?.user?.takeIf { it.isNotBlank() } ?: id
                    UserProfile(
                        id = id,
                        name = name,
                        initials =
                            sample?.initials?.takeIf { it.isNotBlank() } ?: initialsFor(name),
                        reviewsCount = publicReviews.count { it.userId == id },
                        isFollowing = true,
                    )
                }
            }
        }

    val subscribedFeed: List<Review>
        get() {
            val followed = local.follows
            if (followed.isEmpty()) return emptyList()
            val cached = publicReviews.associateBy { it.id }
            val byId = LinkedHashMap<String, Review>()
            feed.forEach { remote ->
                if (remote.userId in followed) {
                    val latest = cached[remote.id] ?: remote
                    byId[latest.id] = latest
                }
            }
            cached.values.forEach { review ->
                if (review.userId in followed && review.id !in byId) byId[review.id] = review
            }
            return byId.values.toList()
        }

    fun reviewsFor(bookId: String): List<Review> = publicReviews.filter { it.bookId == bookId }
}

class PolyaViewModel(private val repo: LocalRepository) : ViewModel() {
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()
    private val dictionaryClient = DictionaryClient()
    private var lookupJob: Job? = null
    private var lookupGeneration = 0L
    private val uploadingDrafts = mutableSetOf<String>()
    private var activeSessionId: String? = null

    init {
        viewModelScope.launch {
            try {
                val loaded = repo.load()
                val data = migrateCatalogOnLoad(loaded)
                val saved =
                    try {
                        repo.dictionary.initialize(data.savedWords)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        note("Не удалось открыть личный словарь.")
                        emptyList()
                    }
                val study =
                    try {
                        repo.dictionary.studyProgress()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyMap()
                    }
                val settings =
                    try {
                        repo.dictionaryConfig.load()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        DictionarySettings()
                    }
                _state.update {
                    it.copy(
                        local = data,
                        vocabulary = saved,
                        study = study,
                        dictionarySettings = settings,
                        ready = true,
                    )
                }
                repo.save(data)
                loadOwnProfile()
                if (data.serverUrl.isNotBlank() && data.userId.isNotBlank()) {
                    syncNow(manual = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update {
                    it.copy(ready = true, message = "Не удалось загрузить локальные данные.")
                }
            }
        }
    }

    private fun migrateCatalogOnLoad(data: LocalData): LocalData {
        // Sessions started right before process death may have zero seconds.
        val cleaned =
            if (data.sessions.any { it.seconds <= 0 })
                data.copy(sessions = data.sessions.filter { it.seconds > 0 })
            else data
        val merge = Catalog.mergeWithAliases(Demo.books + cleaned.remoteBooks + cleaned.books)
        val migrated = cleaned.migrateBookIds(merge.aliases)
        if (migrated != data) repo.save(migrated)
        return migrated
    }

    private fun updateLocal(transform: (LocalData) -> LocalData): LocalData {
        val new = transform(_state.value.local)
        _state.update { it.copy(local = new) }
        repo.save(new)
        return new
    }

    private fun write(transform: (LocalData) -> LocalData) {
        if (!_state.value.ready) return
        updateLocal(transform)
    }

    fun tab(screen: Screen) {
        cancelLookup()
        _state.update {
            it.copy(
                screen = screen,
                backStack = emptyList(),
                word = null,
                wordQuery = null,
                wordNotice = null,
            )
        }
    }

    fun go(screen: Screen) {
        if (_state.value.screen == screen) return
        cancelLookup()
        _state.update {
            it.copy(
                screen = screen,
                backStack = it.backStack + it.screen,
                word = null,
                wordQuery = null,
                wordNotice = null,
            )
        }
    }

    fun back() {
        if (_state.value.word != null) {
            closeWord()
            return
        }
        cancelLookup()
        _state.update {
            it.copy(
                screen = it.backStack.lastOrNull() ?: Screen.HOME,
                backStack = it.backStack.dropLast(1),
                word = null,
                wordQuery = null,
                wordNotice = null,
            )
        }
    }

    fun detail(book: Book) {
        _state.update { it.copy(selectedBookId = book.id) }
        go(Screen.DETAIL)
    }

    fun read(book: Book, word: Word? = null) {
        if (_state.value.busy) return
        if (!book.imported && book.id != "rem") {
            note("В демонстрации доступен только фрагмент «Три товарища». Добавь свой EPUB.")
            return
        }
        if (book.format == BookFormat.PDF) {
            _state.update {
                it.copy(
                    selectedBookId = book.id,
                    pdfPath = repo.pdfPath(book),
                    chapter =
                        (it.local.positions[book.id]?.chapter ?: 0).coerceIn(
                            0,
                            (book.chapterCount - 1).coerceAtLeast(0),
                        ),
                )
            }
            go(Screen.PDF_READER)
            return
        }
        _state.update { it.copy(selectedBookId = book.id, busy = true) }
        viewModelScope.launch {
            runCatching { repo.chapters(book) }
                .onSuccess { chapters ->
                    if (chapters.isEmpty()) {
                        note("Эта книга не содержит доступного текста.")
                        _state.update { it.copy(busy = false) }
                        return@onSuccess
                    }
                    val position = _state.value.local.positions[book.id] ?: Position()
                    val index = withContext(Dispatchers.Default) { ReadingIndex.from(chapters) }
                    _state.update {
                        it.copy(
                            chapters = chapters,
                            readingIndex = index,
                            chapter = position.chapter.coerceIn(0, chapters.lastIndex),
                            readerHighlight = "",
                            readerJump = it.readerJump + 1,
                            busy = false,
                        )
                    }
                    go(Screen.READER)
                    if (word != null) {
                        _state.update {
                            it.copy(word = word, wordQuery = null, wordStatus = WordStatus.READY)
                        }
                    }
                }
                .onFailure {
                    _state.update { it.copy(busy = false) }
                    note("Не удалось открыть книгу.")
                }
        }
    }

    fun markRead(book: Book) {
        write {
            it.copy(finished = it.finished + book.id, want = it.want - book.id)
                .withClock("finished.${book.id}", "want.${book.id}")
        }
    }

    fun finish(book: Book) {
        markRead(book)
        tab(Screen.LIBRARY)
        shelf(Shelf.FINISHED)
        note("Книга отмечена как прочитанная.")
    }

    fun nextChapter(delta: Int) {
        val s = _state.value
        val next = s.chapter + delta
        if (next in s.chapters.indices) jumpReading(next, 0)
    }

    fun jumpReading(chapter: Int, paragraph: Int = 0, offset: Int = 0, highlight: String = "") {
        val s = _state.value
        if (s.screen == Screen.PDF_READER) {
            val n = chapter.coerceIn(0, (s.selectedBook.chapterCount - 1).coerceAtLeast(0))
            savePosition(
                Position(
                    n,
                    progressPermille = (n + 1) * 1000 / s.selectedBook.chapterCount.coerceAtLeast(1),
                )
            )
            _state.update { it.copy(chapter = n, readerJump = it.readerJump + 1) }
            return
        }
        if (chapter !in s.chapters.indices) return
        closeWord()
        val p = paragraph.coerceIn(0, s.chapters[chapter].paragraphs.size + 1)
        savePosition(
            Position(chapter, p, offset.coerceAtLeast(0), s.readingIndex.progress(chapter, p))
        )
        _state.update {
            it.copy(chapter = chapter, readerJump = it.readerJump + 1, readerHighlight = highlight)
        }
    }

    fun savePosition(position: Position) {
        val id = _state.value.selectedBookId
        if (_state.value.local.positions[id] != position)
            write { it.copy(positions = it.positions + (id to position)).withClock("pos.$id") }
    }

    fun saveReaderPosition(bookId: String, jump: Long, position: Position) {
        val s = _state.value
        if (
            s.screen == Screen.READER &&
                s.selectedBookId == bookId &&
                s.readerJump == jump &&
                s.chapter == position.chapter
        )
            savePosition(position)
    }

    fun toggleReaderBookmark(position: Position) {
        val s = _state.value
        val book = s.selectedBook
        val existing =
            s.local.readerMarks.firstOrNull {
                it.bookId == book.id &&
                    it.chapter == position.chapter &&
                    it.paragraph == position.paragraph &&
                    it.quote.isBlank()
            }
        if (existing != null) {
            removeReaderMark(existing.id)
            note("Закладка удалена.")
            return
        }
        val label =
            if (book.format == BookFormat.PDF) "Страница ${position.chapter+1}"
            else s.chapters.getOrNull(position.chapter)?.title.orEmpty()
        write {
            it.copy(
                readerMarks =
                    listOf(
                        ReaderMark(
                            bookId = book.id,
                            chapter = position.chapter,
                            paragraph = position.paragraph,
                            offset = position.offset,
                            label = label,
                        )
                    ) + it.readerMarks
            )
        }
        note("Закладка добавлена.")
    }

    fun saveQuote(chapter: Int, paragraph: Int, quote: String) {
        val s = _state.value
        if (
            s.local.readerMarks.any {
                it.bookId == s.selectedBookId &&
                    it.chapter == chapter &&
                    it.paragraph == paragraph &&
                    it.quote == quote
            }
        ) {
            note("Цитата уже сохранена.")
            return
        }
        write {
            it.copy(
                readerMarks =
                    listOf(
                        ReaderMark(
                            bookId = s.selectedBookId,
                            chapter = chapter,
                            paragraph = paragraph,
                            label = s.chapters[chapter].title,
                            quote = quote.take(1800),
                        )
                    ) + it.readerMarks
            )
        }
        note("Цитата сохранена.")
    }

    fun removeReaderMark(id: String) = write {
        it.copy(readerMarks = it.readerMarks.filter { mark -> mark.id != id })
    }

    fun changeMargin(delta: Int) = write {
        it.copy(reader = it.reader.copy(margin = (it.reader.margin + delta).coerceIn(12, 40)))
    }

    fun readerFont(font: ReaderFont) = write { it.copy(reader = it.reader.copy(font = font)) }

    fun readerMode(mode: ReaderMode) = write { it.copy(reader = it.reader.copy(mode = mode)) }

    fun invertPdf() = write { it.copy(reader = it.reader.copy(invertPdf = !it.reader.invertPdf)) }

    private fun cancelLookup() {
        lookupGeneration++
        lookupJob?.cancel()
        lookupJob = null
    }

    fun closeWord() {
        cancelLookup()
        _state.update {
            it.copy(word = null, wordQuery = null, wordNotice = null, wordStatus = WordStatus.READY)
        }
    }

    fun openSavedWord(word: Word) {
        go(Screen.WORD_DETAIL)
        _state.update {
            it.copy(word = word, wordQuery = null, wordNotice = null, wordStatus = WordStatus.READY)
        }
    }

    fun pickWord(query: WordQuery, force: Boolean = false) {
        if (query.raw.isBlank() || query.raw.length > 80) return
        cancelLookup()
        val generation = lookupGeneration
        val fallback = offlineWord(query)
        val placeholder =
            Word(
                "pending",
                query.raw.replaceFirstChar { it.titlecase() },
                "",
                sentence = query.sentence,
                sourceTitle = query.sourceTitle,
            )
        val settings = _state.value.dictionarySettings
        _state.update {
            it.copy(
                word = placeholder,
                wordQuery = query,
                wordNotice = null,
                wordStatus = WordStatus.LOADING,
            )
        }
        lookupJob =
            viewModelScope.launch {
                try {
                    if (!force) {
                        val cache = repo.dictionary.cached(query)
                        if (cache != null) {
                            if (generation == lookupGeneration)
                                _state.update {
                                    it.copy(word = cache, wordStatus = WordStatus.READY)
                                }
                            return@launch
                        }
                    }
                    if (!settings.configured) {
                        if (generation == lookupGeneration)
                            _state.update {
                                it.copy(
                                    word = fallback ?: placeholder,
                                    wordStatus =
                                        if (fallback != null) WordStatus.READY
                                        else WordStatus.ERROR,
                                    wordNotice =
                                        if (fallback != null)
                                            "Офлайн-определение. Для точного смысла по контексту подключи ИИ."
                                        else "Подключи ИИ-словарь, чтобы объяснить это слово.",
                                )
                            }
                        return@launch
                    }
                    val result = dictionaryClient.explain(settings, query)
                    // The user can close/select another word during a request. Never replace the
                    // newer card.
                    if (generation != lookupGeneration) return@launch
                    _state.update {
                        it.copy(word = result, wordStatus = WordStatus.READY, wordNotice = null)
                    }
                    try {
                        repo.dictionary.cache(query, result)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        /* result remains usable */
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == lookupGeneration)
                        _state.update {
                            it.copy(
                                word = fallback ?: placeholder,
                                wordStatus =
                                    if (fallback != null) WordStatus.READY else WordStatus.ERROR,
                                wordNotice =
                                    if (fallback != null)
                                        "Связь со словарём недоступна. Показываем офлайн-значение."
                                    else
                                        (e as? DictionaryException)?.message
                                            ?: "Не удалось получить объяснение. Проверь интернет.",
                            )
                        }
                }
            }
    }

    fun retryWord() {
        _state.value.wordQuery?.let { pickWord(it, true) }
    }

    fun configureDictionary(endpoint: String, token: String) {
        if (_state.value.savingDictionarySettings) return
        if (_state.value.dictionarySettings.accountId.isNotBlank()) {
            note("Аккаунт уже подключён. Для смены подключения выйди из аккаунта.")
            return
        }
        val cleanToken = token.trim()
        val config =
            if (endpoint.isBlank() && cleanToken.isBlank()) DictionarySettings()
            else {
                val url = validateEndpoint(endpoint)
                if (url == null) {
                    note("Укажи HTTPS-адрес сервера словаря.")
                    return
                }
                if (cleanToken.startsWith("sk-")) {
                    note("Не вводи ключ OpenAI. Нужен отдельный код доступа к сервису.")
                    return
                }
                if (cleanToken.length !in 24..256 || cleanToken.any { it.isWhitespace() }) {
                    note("Укажи код доступа к сервису (24–256 символов).")
                    return
                }
                DictionarySettings(url, cleanToken)
            }
        _state.update { it.copy(savingDictionarySettings = true) }
        viewModelScope.launch {
            try {
                repo.dictionaryConfig.save(config)
                _state.update {
                    it.copy(dictionarySettings = config, savingDictionarySettings = false)
                }
                note(if (config.configured) "Подключение сохранено." else "ИИ-словарь отключён.")
                retryWord()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(savingDictionarySettings = false) }
                note("Не удалось сохранить подключение.")
            }
        }
    }

    fun toggleWord(word: Word) {
        val s = _state.value
        if (
            s.savingWord ||
                s.wordStatus != WordStatus.READY ||
                word.meaning.isBlank() ||
                word.key == "pending"
        )
            return
        val save = s.vocabulary.none { it.key == word.key }
        _state.update { it.copy(savingWord = true) }
        viewModelScope.launch {
            try {
                val words = repo.dictionary.setSaved(word, save)
                val progress = repo.dictionary.studyProgress()
                write {
                    it.copy(savedWords = toggle(it.savedWords, word.key))
                        .withClock("word.${word.key}")
                }
                _state.update { it.copy(vocabulary = words, study = progress, savingWord = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.update { it.copy(savingWord = false) }
                note("Не удалось сохранить слово.")
            }
        }
    }

    fun startStudy() {
        val s = _state.value
        if (s.studyBusy) return
        val queue = dueStudy(s.vocabulary, s.study, System.currentTimeMillis()).take(20)
        if (queue.isEmpty()) {
            note("На сегодня всё повторено.")
            return
        }
        _state.update { it.copy(studySession = StudySession(queue.map { w -> w.key })) }
        go(Screen.STUDY)
    }

    fun gradeStudy(grade: StudyGrade) {
        val s = _state.value
        val session = s.studySession ?: return
        val key = session.currentKey ?: return
        if (s.studyBusy || s.screen != Screen.STUDY) return
        _state.update { it.copy(studyBusy = true) }
        viewModelScope.launch {
            try {
                val progress = repo.dictionary.grade(key, grade, System.currentTimeMillis())
                val remembered = grade == StudyGrade.GOOD || grade == StudyGrade.EASY
                _state.update {
                    it.copy(
                        study = progress,
                        studySession =
                            session.copy(
                                index = session.index + 1,
                                remembered = session.remembered + if (remembered) 1 else 0,
                                difficult = session.difficult + if (remembered) 0 else 1,
                            ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note(e.message ?: "Не удалось сохранить результат.")
            } finally {
                _state.update { it.copy(studyBusy = false) }
            }
        }
    }

    fun want(book: Book) {
        write { it.copy(want = toggle(it.want, book.id)).withClock("want.${book.id}") }
        note(
            if (book.id in _state.value.local.want) "Добавлено в «Хочу прочитать»"
            else "Удалено из списка"
        )
    }

    fun like(id: String) {
        val before = _state.value.local
        val liked = id !in before.likes
        write { it.copy(likes = toggle(it.likes, id)).withClock("like.$id") }
        val current = _state.value.local
        if (current.serverUrl.isBlank()) return
        viewModelScope.launch {
            runCatching { PolyaApi.setLike(current.serverUrl, current.userId, id, liked) }
                .onSuccess { result ->
                    // Ignore a stale response if the user tapped again while
                    // the request was in flight; the sync field reconciles anyway.
                    if ((id in _state.value.local.likes) == result.liked) {
                        val updated = updateLocal { data ->
                            data.copy(
                                remoteReviews =
                                    data.remoteReviews.map { review ->
                                        if (review.id == id)
                                            review.copy(
                                                likes = result.likes,
                                                likedByMe = result.liked,
                                            )
                                        else review
                                    }
                            )
                        }
                        _state.update { it.copy(local = updated, online = true) }
                        if (updated.remoteReviews.none { it.id == id }) {
                            runCatching { refreshPublicData() }
                        }
                    } else {
                        _state.update { it.copy(online = true) }
                    }
                }
                .onFailure { _state.update { it.copy(online = false) } }
        }
    }

    fun toggleFollow(targetId: String) {
        val id = targetId.trim()
        val before = _state.value.local
        if (id.isEmpty() || id == before.userId) return
        val follow = id !in before.follows
        write { it.copy(follows = toggle(it.follows, id)).withClock("follow.$id") }
        val current = _state.value.local
        if (current.serverUrl.isBlank()) return
        viewModelScope.launch {
            runCatching { PolyaApi.setFollow(current.serverUrl, current.userId, id, follow) }
                .onSuccess { profile ->
                    _state.update { state ->
                        val exists = state.subscriptions.any { it.id == id }
                        val subscriptions =
                            if (follow) {
                                if (exists)
                                    state.subscriptions.map {
                                        if (it.id == id) profile.copy(isFollowing = true) else it
                                    }
                                else state.subscriptions + profile.copy(isFollowing = true)
                            } else {
                                state.subscriptions.map {
                                    if (it.id == id) profile.copy(isFollowing = false) else it
                                }
                            }
                        val stillFollowed = id in state.local.follows
                        if (stillFollowed == follow) {
                            state.copy(subscriptions = subscriptions, online = true)
                        } else {
                            state.copy(online = true)
                        }
                    }
                    runCatching { PolyaApi.feed(current.serverUrl, current.userId, "popular") }
                        .onSuccess { list -> _state.update { it.copy(feed = list) } }
                }
                .onFailure { _state.update { it.copy(online = false) } }
        }
    }

    fun loadSubscriptions() {
        val local = _state.value.local
        if (local.serverUrl.isBlank()) {
            _state.update {
                it.copy(
                    subscriptions = emptyList(),
                    feed = emptyList(),
                    subscriptionsLoading = false,
                    subscriptionsError = "Укажите адрес сервера в профиле.",
                )
            }
            return
        }
        if (_state.value.subscriptionsLoading) return
        _state.update { it.copy(subscriptionsLoading = true, subscriptionsError = null) }
        viewModelScope.launch {
            runCatching {
                    val subscriptions = PolyaApi.subscriptions(local.serverUrl, local.userId)
                    val feed = PolyaApi.feed(local.serverUrl, local.userId, "popular")
                    subscriptions to feed
                }
                .onSuccess { (subscriptions, feed) ->
                    _state.update {
                        it.copy(
                            subscriptions = subscriptions,
                            feed = feed,
                            subscriptionsLoading = false,
                            subscriptionsError = null,
                            online = true,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update {
                        it.copy(
                            subscriptionsLoading = false,
                            subscriptionsError = e.message ?: "Не удалось загрузить подписки.",
                            online = false,
                        )
                    }
                }
        }
    }

    fun openComments(review: Review) {
        val local = _state.value.local
        val cached = local.commentCache[review.id]
        val fallback =
            if (local.syncedAt == 0L && cached.isNullOrEmpty()) {
                Demo.comments.filter { it.reviewId == review.id } +
                    local.pendingComments.filter { it.reviewId == review.id }
            } else mergeComments(local, review.id)
        _state.update {
            it.copy(
                commentsReviewId = review.id,
                comments = fallback,
                commentsLoading = local.serverUrl.isNotBlank(),
                commentsError = null,
                commentSending = false,
            )
        }
        go(Screen.COMMENTS)
    }

    private fun mergeComments(
        local: LocalData,
        reviewId: String,
        remote: List<Comment>? = null,
    ): List<Comment> {
        val base = remote ?: local.commentCache[reviewId].orEmpty()
        val pending = local.pendingComments.filter { it.reviewId == reviewId }
        return (base + pending).sortedWith(
            compareBy<Comment> { it.pending }.thenBy { it.createdAt }
        )
    }

    fun loadComments(reviewId: String) {
        val local = _state.value.local
        if (local.serverUrl.isBlank()) {
            _state.update {
                it.copy(commentsLoading = false, commentsError = "Укажите адрес сервера в профиле.")
            }
            return
        }
        _state.update { it.copy(commentsLoading = true, commentsError = null) }
        viewModelScope.launch {
            runCatching { PolyaApi.reviewComments(local.serverUrl, reviewId) }
                .onSuccess { list ->
                    val updated = updateLocal { data ->
                        data.copy(commentCache = data.commentCache + (reviewId to list))
                    }
                    _state.update { state ->
                        state.copy(
                            local = updated,
                            comments =
                                if (state.commentsReviewId == reviewId)
                                    mergeComments(updated, reviewId)
                                else state.comments,
                            commentsLoading = false,
                            commentsError = null,
                            online = true,
                        )
                    }
                }
                .onFailure { e ->
                    _state.update { state ->
                        val hasCache = !state.local.commentCache[reviewId].isNullOrEmpty()
                        val demoFallback = state.local.syncedAt == 0L && !hasCache
                        val fallback =
                            if (demoFallback) {
                                Demo.comments.filter { it.reviewId == reviewId } +
                                    state.local.pendingComments.filter { it.reviewId == reviewId }
                            } else mergeComments(state.local, reviewId)
                        state.copy(
                            commentsLoading = false,
                            comments =
                                if (state.commentsReviewId == reviewId) fallback
                                else state.comments,
                            commentsError =
                                if (demoFallback) null
                                else (e.message ?: "Не удалось загрузить комментарии."),
                            online = false,
                        )
                    }
                }
        }
    }

    fun sendComment(text: String) {
        val reviewId = _state.value.commentsReviewId ?: return
        val body = text.trim().take(1000)
        if (body.isEmpty() || _state.value.commentSending) return
        val local = _state.value.local
        val pending =
            Comment(
                id = "pc-" + UUID.randomUUID().toString(),
                reviewId = reviewId,
                user = "dmitry.s",
                initials = "ДС",
                body = body,
                createdAt = System.currentTimeMillis(),
                userId = local.userId,
                pending = true,
            )
        val updated = updateLocal { it.copy(pendingComments = it.pendingComments + pending) }
        _state.update {
            it.copy(
                local = updated,
                comments =
                    if (it.commentsReviewId == reviewId) mergeComments(updated, reviewId)
                    else it.comments,
                commentSending = true,
                commentsError = null,
            )
        }
        if (local.serverUrl.isBlank()) {
            _state.update { it.copy(commentSending = false) }
            note("Комментарий сохранён и будет отправлен при синхронизации.")
            return
        }
        viewModelScope.launch {
            runCatching {
                    PolyaApi.postComment(
                        local.serverUrl,
                        local.userId,
                        reviewId,
                        pending.body,
                        pending.user,
                        pending.initials,
                    )
                }
                .onSuccess { result ->
                    val next = updateLocal { data ->
                        val cache =
                            data.commentCache[reviewId].orEmpty().filterNot {
                                it.id == result.comment.id
                            } + result.comment
                        data.copy(
                            pendingComments =
                                data.pendingComments.filterNot { it.id == pending.id },
                            commentCache = data.commentCache + (reviewId to cache),
                            remoteReviews =
                                data.remoteReviews.map { review ->
                                    if (review.id == reviewId)
                                        review.copy(comments = result.commentCount)
                                    else review
                                },
                        )
                    }
                    _state.update { state ->
                        state.copy(
                            local = next,
                            comments =
                                if (state.commentsReviewId == reviewId)
                                    mergeComments(next, reviewId)
                                else state.comments,
                            commentSending = false,
                            online = true,
                        )
                    }
                }
                .onFailure {
                    _state.update { it.copy(commentSending = false, online = false) }
                    note("Комментарий сохранён и будет отправлен при синхронизации.")
                }
        }
    }

    fun bookmark(id: String) {
        write { it.copy(bookmarks = toggle(it.bookmarks, id)).withClock("bookmark.$id") }
    }

    fun shelf(value: Shelf) {
        _state.update { it.copy(shelf = value) }
    }

    fun sort(new: Boolean) {
        _state.update { it.copy(newReviews = new) }
    }

    fun note(message: String) {
        _state.update { it.copy(message = message) }
    }

    fun dismissNote() {
        _state.update { it.copy(message = null) }
    }

    fun changeFont(delta: Int) = write {
        it.copy(reader = it.reader.copy(fontSize = (it.reader.fontSize + delta).coerceIn(14, 32)))
    }

    fun changeSpacing(delta: Int) = write {
        it.copy(reader = it.reader.copy(spacing = (it.reader.spacing + delta).coerceIn(120, 200)))
    }

    fun theme(theme: ReaderTheme) = write { it.copy(reader = it.reader.copy(theme = theme)) }

    fun goal(mode: GoalMode, amount: Int) = write { data ->
        val g = ReadingGoal(mode, amount.coerceIn(1, if (mode == GoalMode.MINUTES) 180 else 100))
        val date = LocalDate.now().toString()
        data.copy(
            goal = g,
            days =
                if (g.achieved(data.seconds[date] ?: 0, data.units[date] ?: 0)) data.days + date
                else data.days,
        )
    }

    fun pdfPage(delta: Int) {
        val s = _state.value
        jumpReading(s.chapter + delta)
    }

    fun setServerUrl(url: String) {
        write { it.copy(serverUrl = url) }
    }

    fun setAdminToken(token: String) {
        write { it.copy(adminToken = token) }
    }

    fun setUserId(id: String) {
        val cleaned =
            id.trim()
                .filter {
                    it in 'A'..'Z' ||
                        it in 'a'..'z' ||
                        it in '0'..'9' ||
                        it == '_' ||
                        it == '.' ||
                        it == '-'
                }
                .take(80)
        write { if (it.userId == cleaned) it else it.copy(userId = cleaned) }
    }

    fun rate(bookId: String, value: Int) {
        val clamped = value.coerceIn(0, 100)
        write { it.copy(ratings = it.ratings + (bookId to clamped)).withClock("rating.$bookId") }
        val current = _state.value.local
        if (current.serverUrl.isBlank()) {
            note("Оценка сохранена.")
            return
        }
        viewModelScope.launch {
            runCatching { PolyaApi.rate(current.serverUrl, current.userId, bookId, clamped) }
                .onSuccess {
                    _state.update { it.copy(online = true) }
                    runCatching { refreshPublicData() }
                    note("Оценка сохранена.")
                }
                .onFailure {
                    _state.update { it.copy(online = false) }
                    note("Оценка сохранена локально и будет отправлена при синхронизации.")
                }
        }
    }

    fun rateAndClose(bookId: String, value: Int) {
        rate(bookId, value)
        _state.update { it.copy(editorNonce = it.editorNonce + 1) }
        back()
    }

    private val reviews = ReviewClient()
    private val accounts = AccountClient()
    private val profiles = ProfileClient()
    private var profileJob: Job? = null
    private var readerJob: Job? = null

    fun loadOwnProfile() {
        val s = _state.value
        if (
            !s.dictionarySettings.configured ||
                s.dictionarySettings.accountId.isBlank() ||
                s.ownProfileBusy
        )
            return
        _state.update { it.copy(ownProfileBusy = true, ownProfileError = null) }
        viewModelScope.launch {
            try {
                val p = profiles.mine(s.dictionarySettings)
                if (_state.value.dictionarySettings == s.dictionarySettings)
                    _state.update { it.copy(ownProfile = p, ownProfileBusy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.dictionarySettings == s.dictionarySettings)
                    _state.update {
                        it.copy(
                            ownProfileError = e.message ?: "Не удалось загрузить профиль.",
                            ownProfileBusy = false,
                        )
                    }
            }
        }
    }

    fun saveProfile(input: ProfileInput) {
        val s = _state.value
        if (s.ownProfileBusy || s.dictionarySettings.accountId.isBlank()) return
        if (
            !validHandle(input.handle) ||
                input.displayName.trim().length !in 2..40 ||
                input.bio.trim().length > 180
        ) {
            note("Проверь ник и имя.")
            return
        }
        _state.update { it.copy(ownProfileBusy = true, ownProfileError = null) }
        viewModelScope.launch {
            try {
                val p = profiles.save(s.dictionarySettings, input)
                if (_state.value.dictionarySettings == s.dictionarySettings) {
                    _state.update { it.copy(ownProfile = p, ownProfileBusy = false) }
                    note("Профиль сохранён.")
                    if (_state.value.screen == Screen.PROFILE_EDIT) back()
                    refreshReviews()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.dictionarySettings == s.dictionarySettings) {
                    _state.update {
                        it.copy(
                            ownProfileBusy = false,
                            ownProfileError = e.message ?: "Не удалось сохранить профиль.",
                        )
                    }
                    note(e.message ?: "Не удалось сохранить профиль.")
                }
            }
        }
    }

    fun openPublicProfile(id: String) {
        if (id.isBlank()) return
        profileJob?.cancel()
        val config = _state.value.dictionarySettings
        _state.update {
            it.copy(
                publicReaderId = id,
                publicReader = null,
                publicReaderBusy = true,
                publicReaderError = null,
            )
        }
        go(Screen.PUBLIC_PROFILE)
        profileJob =
            viewModelScope.launch {
                try {
                    val p = profiles.publicProfile(config, id)
                    if (
                        _state.value.publicReaderId == id &&
                            _state.value.dictionarySettings == config
                    )
                        _state.update { it.copy(publicReader = p, publicReaderBusy = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (
                        _state.value.publicReaderId == id &&
                            _state.value.dictionarySettings == config
                    )
                        _state.update {
                            it.copy(
                                publicReaderError = e.message ?: "Не удалось загрузить профиль.",
                                publicReaderBusy = false,
                            )
                        }
                }
            }
    }

    fun searchReaders(query: String) {
        readerJob?.cancel()
        val config = _state.value.dictionarySettings
        _state.update { it.copy(readers = emptyList(), readersBusy = true, readersError = null) }
        readerJob =
            viewModelScope.launch {
                try {
                    val found = profiles.find(config, query)
                    if (_state.value.dictionarySettings == config)
                        _state.update { it.copy(readers = found, readersBusy = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (_state.value.dictionarySettings == config)
                        _state.update {
                            it.copy(
                                readersError = e.message ?: "Не удалось загрузить читателей.",
                                readersBusy = false,
                            )
                        }
                }
            }
    }

    fun authenticate(endpoint: String, email: String, password: String, register: Boolean) {
        if (
            _state.value.savingDictionarySettings ||
                _state.value.reviewBusy ||
                _state.value.ownProfileBusy
        )
            return
        if (email.isBlank() || password.length < 10) {
            note("Укажи email и пароль не короче 10 символов.")
            return
        }
        _state.update { it.copy(savingDictionarySettings = true) }
        viewModelScope.launch {
            try {
                val config = accounts.signIn(endpoint, email, password, register)
                repo.dictionaryConfig.save(config)
                _state.update {
                    it.copy(
                        dictionarySettings = config,
                        published = emptyList(),
                        ownProfile = null,
                        ownProfileBusy = false,
                        ownProfileError = null,
                        publicReader = null,
                        publicReaderId = "",
                        publicReaderBusy = false,
                        publicReaderError = null,
                        readers = emptyList(),
                        readersBusy = false,
                        readersError = null,
                    )
                }
                note(if (register) "Аккаунт создан." else "Ты вошёл в аккаунт.")
                refreshReviews()
                loadOwnProfile()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note(e.message ?: "Не удалось войти.")
            } finally {
                _state.update { it.copy(savingDictionarySettings = false) }
            }
        }
    }

    fun logout() {
        val s = _state.value
        if (s.savingDictionarySettings || s.reviewBusy || s.ownProfileBusy) return
        _state.update { it.copy(savingDictionarySettings = true) }
        viewModelScope.launch {
            try {
                if (s.dictionarySettings.accountId.isNotBlank())
                    accounts.logout(s.dictionarySettings)
                val cleared = DictionarySettings(endpoint = s.dictionarySettings.endpoint)
                repo.dictionaryConfig.save(cleared)
                _state.update {
                    it.copy(
                        dictionarySettings = cleared,
                        published = emptyList(),
                        reviewEditingId = null,
                        ownProfile = null,
                        ownProfileBusy = false,
                        ownProfileError = null,
                        publicReader = null,
                        publicReaderId = "",
                        publicReaderBusy = false,
                        publicReaderError = null,
                        readers = emptyList(),
                        readersBusy = false,
                        readersError = null,
                    )
                }
                note("Ты вышел из аккаунта.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note(e.message ?: "Не удалось выйти, попробуй снова.")
            } finally {
                _state.update { it.copy(savingDictionarySettings = false) }
            }
        }
    }

    fun viewReview(book: Book, draft: ReviewDraft) {
        _state.update { it.copy(selectedBookId = book.id, reviewEditingId = draft.id) }
        go(Screen.EDITOR)
    }

    fun openEditor(book: Book) {
        _state.update { it.copy(selectedBookId = book.id, reviewEditingId = null) }
        go(Screen.EDITOR)
    }

    fun startReview(book: Book) {
        val d = _state.value.myDrafts.firstOrNull { it.bookId == book.id }
        if (book.id !in _state.value.local.finished && d == null) {
            note("Сначала отметь книгу прочитанной.")
            return
        }
        if (d?.status == ReviewStatus.APPROVED) {
            note("Опубликованную рецензию изменить нельзя.")
            go(Screen.DRAFTS)
            return
        }
        _state.update { it.copy(selectedBookId = book.id, reviewEditingId = d?.id) }
        go(Screen.EDITOR)
    }

    fun refreshReviews() {
        val s = _state.value
        if (s.dictionarySettings.accountId.isBlank() || s.reviewBusy) return
        _state.update { it.copy(reviewBusy = true) }
        viewModelScope.launch {
            try {
                val remote = reviews.mine(s.dictionarySettings)
                val published = reviews.published(s.dictionarySettings)
                val ids = remote.map { it.id }.toSet()
                if (_state.value.dictionarySettings == s.dictionarySettings) {
                    write { data ->
                        data.copy(
                            drafts =
                                (remote +
                                        data.drafts.filter {
                                            it.id !in ids &&
                                                remote.none { r ->
                                                    r.bookId == it.bookId && r.scope == it.scope
                                                }
                                        })
                                    .sortedByDescending { it.timestamp }
                        )
                    }
                    if (_state.value.screen == Screen.EDITOR) {
                        val active =
                            _state.value.myDrafts.firstOrNull {
                                it.bookId == _state.value.selectedBookId
                            }
                        if (active != null) _state.update { it.copy(reviewEditingId = active.id) }
                    }
                    _state.update { it.copy(published = published) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note(e.message ?: "Не удалось обновить статусы.")
            } finally {
                _state.update { it.copy(reviewBusy = false) }
            }
        }
    }

    private fun afterSubmit() {
        _state.update {
            it.copy(
                screen = Screen.DRAFTS,
                reviewEditingId = null,
                editorNonce = it.editorNonce + 1,
                backStack = it.backStack.dropLastWhile { screen -> screen == Screen.DRAFTS },
            )
        }
    }

    fun submit(rating: Int, title: String, body: String, spoilers: Boolean) {
        val s = _state.value
        val book = s.selectedBook
        if (s.reviewBusy) return
        // Rating-only path from the community API client: store and push the score.
        if (title.isBlank() && body.isBlank()) {
            rate(book.id, rating)
            _state.update { it.copy(editorNonce = it.editorNonce + 1) }
            back()
            return
        }
        if (title.isBlank() || body.isBlank()) {
            note("Добавь заголовок и текст рецензии.")
            return
        }
        val old = s.myDrafts.firstOrNull { it.bookId == book.id }
        if (old?.status == ReviewStatus.APPROVED) {
            note("Опубликованную рецензию изменить нельзя.")
            return
        }
        val config = s.dictionarySettings
        if (config.accountId.isNotBlank()) {
            submitToAccount(book, old, rating, title, body, spoilers)
        } else {
            submitToCommunity(book, old, rating, title, body, spoilers)
        }
    }

    private fun submitToAccount(
        book: Book,
        old: ReviewDraft?,
        rating: Int,
        title: String,
        body: String,
        spoilers: Boolean,
    ) {
        val s = _state.value
        if (
            book.id !in s.local.finished &&
                (old == null || (old.revision == 0 && s.dictionarySettings.accountId.isNotBlank()))
        ) {
            note("Сначала отметь книгу прочитанной.")
            return
        }
        val config = s.dictionarySettings
        if (
            old != null &&
                old.scope.isNotBlank() &&
                (!config.configured || old.scope != reviewScope(config))
        ) {
            note("Для изменения подключи тот же сервер и код доступа.")
            return
        }
        val draft =
            (old ?: ReviewDraft(book.id, rating, title, body, spoilers)).copy(
                rating = rating.coerceIn(0, 100),
                title = title.trim(),
                body = body.trim(),
                spoilers = spoilers,
                bookTitle = book.title,
                bookAuthor = book.author,
                timestamp = System.currentTimeMillis(),
            )
        fun store(d: ReviewDraft) = write {
            it.copy(
                drafts =
                    listOf(d) +
                        it.drafts.filter { r ->
                            r.id != d.id && !(r.bookId == d.bookId && r.scope == d.scope)
                        }
            )
        }
        // Store a stable ID before the first network attempt, so retries cannot create duplicates.
        if (old == null || old.status == ReviewStatus.DRAFT) {
            store(draft.copy(scope = reviewScope(config)))
            _state.update { it.copy(reviewEditingId = draft.id) }
        }
        _state.update { it.copy(reviewBusy = true) }
        viewModelScope.launch {
            var refresh = false
            try {
                val result = reviews.submit(config, draft)
                store(result)
                note("Рецензия на модерации.")
                afterSubmit()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                note(e.message ?: "Не удалось отправить. Проверь подключение.")
                refresh = true
            } finally {
                _state.update { it.copy(reviewBusy = false) }
            }
            if (refresh) refreshReviews()
        }
    }

    private fun submitToCommunity(
        book: Book,
        old: ReviewDraft?,
        rating: Int,
        title: String,
        body: String,
        spoilers: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val draft =
            ReviewDraft(
                bookId = book.id,
                rating = rating.coerceIn(0, 100),
                title = title.trim(),
                body = body.trim(),
                spoilers = spoilers,
                timestamp = now,
                id = old?.id ?: ("draft-" + UUID.randomUUID().toString()),
                status = ReviewStatus.DRAFT,
                bookTitle = book.title,
                bookAuthor = book.author,
            )
        write { data ->
            data
                .copy(
                    drafts = listOf(draft) + data.drafts.filterNot { it.id == draft.id },
                    ratings = data.ratings + (book.id to draft.rating),
                )
                .withClock("draft.${draft.id}", "rating.${book.id}", time = now)
        }
        afterSubmit()
        if (_state.value.local.serverUrl.isBlank() || _state.value.local.userId.isBlank()) {
            note("Рецензия сохранена локально и будет отправлена при синхронизации.")
            return
        }
        viewModelScope.launch {
            val sent = runCatching { uploadOne(draft) }.isSuccess
            if (sent) {
                note("Рецензия отправлена на модерацию.")
                syncNow(manual = false)
            } else {
                note("Рецензия сохранена локально и будет отправлена при синхронизации.")
            }
        }
    }

    private suspend fun uploadOne(original: ReviewDraft): Review {
        if (!uploadingDrafts.add(original.id)) {
            throw ApiException("Рецензия уже отправляется.")
        }
        try {
            val state = _state.value.local
            val result =
                PolyaApi.submitReview(
                    baseUrl = state.serverUrl,
                    userId = state.userId,
                    draft = original,
                    displayName = "dmitry.s",
                    initials = "ДС",
                )
            val now = System.currentTimeMillis()
            write { data ->
                val updatedDraft =
                    original.copy(
                        remoteId = result.review.id,
                        status = ReviewStatus.fromApi(result.review.status),
                        moderationNote = result.review.moderationNote,
                    )
                val exists = data.drafts.any { it.id == original.id }
                val drafts =
                    if (exists) data.drafts.map { if (it.id == original.id) updatedDraft else it }
                    else listOf(updatedDraft) + data.drafts
                data
                    .copy(
                        drafts = drafts,
                        ratings = data.ratings + (original.bookId to original.rating),
                    )
                    .withClock("draft.${original.id}", "rating.${original.bookId}", time = now)
            }
            _state.update { it.copy(online = true) }
            return result.review
        } finally {
            uploadingDrafts.remove(original.id)
        }
    }

    private suspend fun uploadPendingDrafts(baseUrl: String, userId: String): Int {
        var count = 0
        val pending =
            _state.value.local.drafts.filter {
                it.remoteId == null && it.status == ReviewStatus.DRAFT && it.scope.isBlank()
            }
        for (draft in pending) {
            if (draft.id in uploadingDrafts) continue
            try {
                uploadOne(draft)
                count++
            } catch (e: ApiException) {
                // A lost connection makes the remaining requests pointless.
                if (e.statusCode == null) break
            } catch (_: Exception) {}
        }
        return count
    }

    private suspend fun uploadRatings(baseUrl: String, userId: String): Int {
        var count = 0
        for ((bookId, value) in _state.value.local.ratings.toList()) {
            try {
                PolyaApi.rate(baseUrl, userId, bookId, value)
                count++
            } catch (e: ApiException) {
                // Connection failure aborts the remaining uploads; HTTP errors
                // (for example a local-only book) are skipped.
                if (e.statusCode == null) break
            } catch (_: Exception) {}
        }
        return count
    }

    private suspend fun uploadPendingComments(baseUrl: String, userId: String): Int {
        var count = 0
        val pending = _state.value.local.pendingComments.toList()
        for (comment in pending) {
            try {
                val result =
                    PolyaApi.postComment(
                        baseUrl,
                        userId,
                        comment.reviewId,
                        comment.body,
                        comment.user,
                        comment.initials,
                    )
                val updated = updateLocal { data ->
                    val cache =
                        data.commentCache[comment.reviewId].orEmpty().filterNot {
                            it.id == result.comment.id
                        } + result.comment
                    data.copy(
                        pendingComments = data.pendingComments.filterNot { it.id == comment.id },
                        commentCache = data.commentCache + (comment.reviewId to cache),
                        remoteReviews =
                            data.remoteReviews.map { review ->
                                if (review.id == comment.reviewId)
                                    review.copy(comments = result.commentCount)
                                else review
                            },
                    )
                }
                _state.update { state ->
                    if (state.commentsReviewId == comment.reviewId) {
                        state.copy(
                            local = updated,
                            comments = mergeComments(updated, comment.reviewId),
                        )
                    } else {
                        state.copy(local = updated)
                    }
                }
                count++
            } catch (e: ApiException) {
                if (e.statusCode == null) break
                if (e.statusCode in 400..499) {
                    // The review is gone or no longer public; drop an undeliverable pending
                    // comment.
                    val updated = updateLocal { data ->
                        data.copy(
                            pendingComments = data.pendingComments.filterNot { it.id == comment.id }
                        )
                    }
                    _state.update { state ->
                        if (state.commentsReviewId == comment.reviewId) {
                            state.copy(
                                local = updated,
                                comments = mergeComments(updated, comment.reviewId),
                            )
                        } else {
                            state.copy(local = updated)
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return count
    }

    fun syncNow(manual: Boolean = true) {
        if (_state.value.syncing || !_state.value.ready) return
        if (_state.value.local.userId.isBlank()) {
            if (manual) note("Укажите ID пользователя в профиле.")
            return
        }
        _state.update { it.copy(syncing = true) }
        viewModelScope.launch {
            try {
                val initial = _state.value.local
                uploadPendingDrafts(initial.serverUrl, initial.userId)
                uploadPendingComments(initial.serverUrl, initial.userId)
                uploadRatings(initial.serverUrl, initial.userId)
                val current = _state.value.local
                val response =
                    PolyaApi.sync(
                        baseUrl = current.serverUrl,
                        userId = current.userId,
                        deviceId = current.deviceId,
                        fields = current.toSyncFields(),
                    )
                val merged = current.applySyncFields(response.fields)
                applyRemoteSnapshot(merged, synced = false)
                runCatching { refreshPublicData() }
                // The sync endpoint itself succeeded, so the user is online
                // even when a secondary catalog refresh failed.
                _state.update { it.copy(syncing = false, online = true) }
                if (manual) note("Синхронизация завершена.")
            } catch (e: Exception) {
                _state.update { it.copy(syncing = false, online = false) }
                if (manual) note(e.message ?: "Не удалось синхронизировать данные.")
            }
        }
    }

    private suspend fun refreshPublicData() {
        val current = _state.value.local
        val remoteCatalog = PolyaApi.catalog(current.serverUrl)
        val remoteReviews =
            PolyaApi.reviews(current.serverUrl, sort = "popular", userId = current.userId)
        val ownReviews =
            runCatching { PolyaApi.myReviews(current.serverUrl, current.userId) }
                .getOrDefault(emptyList())
        applyRemoteSnapshot(
            _state.value.local,
            remoteBooks = remoteCatalog,
            remoteReviews = remoteReviews,
            synced = true,
            ownReviews = ownReviews,
        )
    }

    private fun applyRemoteSnapshot(
        base: LocalData,
        remoteBooks: List<Book>? = null,
        remoteReviews: List<Review>? = null,
        synced: Boolean,
        ownReviews: List<Review>? = null,
    ) {
        val booksToCache = remoteBooks ?: base.remoteBooks
        val reviewsToCache = remoteReviews ?: base.remoteReviews
        var drafts = base.drafts
        val clockUpdates = mutableMapOf<String, Long>()
        if (ownReviews != null) {
            val now = System.currentTimeMillis()
            val working = drafts.toMutableList()
            for (review in ownReviews) {
                val status = ReviewStatus.fromApi(review.status)
                val index = working.indexOfFirst { it.remoteId == review.id }
                if (index >= 0) {
                    val existing = working[index]
                    if (
                        existing.status != status ||
                            existing.moderationNote != review.moderationNote
                    ) {
                        working[index] =
                            existing.copy(status = status, moderationNote = review.moderationNote)
                        clockUpdates["draft.${existing.id}"] = now
                    }
                } else {
                    val draftId = "remote-${review.id}"
                    working.add(
                        0,
                        ReviewDraft(
                            bookId = review.bookId,
                            rating = review.rating,
                            title = review.title,
                            body = review.body,
                            spoilers = review.spoilers,
                            timestamp = review.createdAt.takeIf { it > 0 } ?: now,
                            id = draftId,
                            status = status,
                            remoteId = review.id,
                            moderationNote = review.moderationNote,
                        ),
                    )
                    clockUpdates["draft.$draftId"] = now
                }
            }
            drafts = working
        }
        val clocks = if (clockUpdates.isEmpty()) base.clocks else base.clocks + clockUpdates
        val candidate =
            base.copy(
                remoteBooks = booksToCache,
                remoteReviews = reviewsToCache,
                drafts = drafts,
                clocks = clocks,
                syncedAt = if (synced) System.currentTimeMillis() else base.syncedAt,
            )
        val catalogCheck =
            Catalog.mergeWithAliases(Demo.books + candidate.remoteBooks + candidate.books)
        val updated = candidate.migrateBookIds(catalogCheck.aliases)
        _state.update { state ->
            state.copy(
                local = updated,
                selectedBookId = catalogCheck.aliases[state.selectedBookId] ?: state.selectedBookId,
            )
        }
        repo.save(updated)
    }

    fun loadAdminReviews(status: String = _state.value.adminFilter) {
        val current = _state.value.local
        if (current.adminToken.isBlank()) {
            _state.update {
                it.copy(
                    adminFilter = status,
                    adminLoading = false,
                    adminReviews = emptyList(),
                    adminError = "Укажите токен администратора в профиле.",
                )
            }
            return
        }
        _state.update { it.copy(adminFilter = status, adminLoading = true, adminError = null) }
        viewModelScope.launch {
            runCatching { PolyaApi.adminReviews(current.serverUrl, current.adminToken, status) }
                .onSuccess { reviews ->
                    _state.update {
                        it.copy(
                            adminReviews = reviews,
                            adminLoading = false,
                            adminError = null,
                            online = true,
                        )
                    }
                }
                .onFailure { e ->
                    val message =
                        if ((e as? ApiException)?.statusCode == 401)
                            "Неверный токен администратора."
                        else (e.message ?: "Не удалось загрузить очередь модерации.")
                    _state.update { it.copy(adminLoading = false, adminError = message) }
                }
        }
    }

    fun setAdminFilter(status: String) {
        loadAdminReviews(status)
    }

    fun moderateReview(reviewId: String, approve: Boolean, reason: String = "") {
        val current = _state.value.local
        viewModelScope.launch {
            runCatching {
                    PolyaApi.moderate(
                        current.serverUrl,
                        current.adminToken,
                        reviewId,
                        approve,
                        reason,
                    )
                }
                .onSuccess { updated ->
                    _state.update { state ->
                        val remaining = state.adminReviews.filterNot { it.id == updated.id }
                        state.copy(adminReviews = remaining, adminError = null)
                    }
                    note(if (approve) "Рецензия опубликована." else "Рецензия отклонена.")
                    loadAdminReviews(_state.value.adminFilter)
                    syncNow(manual = false)
                }
                .onFailure { e ->
                    val message =
                        if ((e as? ApiException)?.statusCode == 401)
                            "Неверный токен администратора."
                        else (e.message ?: "Не удалось выполнить действие.")
                    _state.update { it.copy(adminError = message) }
                    note(message)
                }
        }
    }

    fun import(uri: Uri) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { repo.importEpub(uri) }
                .onSuccess { rawBook ->
                    write { data ->
                        val withBook =
                            data.copy(books = (data.books + rawBook).distinctBy { it.id })
                        val merge =
                            Catalog.mergeWithAliases(
                                Demo.books + withBook.remoteBooks + withBook.books
                            )
                        withBook.migrateBookIds(merge.aliases)
                    }
                    _state.update { it.copy(busy = false, shelf = Shelf.READING) }
                    tab(Screen.LIBRARY)
                    note("Книга добавлена.")
                }
                .onFailure { e ->
                    _state.update { it.copy(busy = false) }
                    if (e is DuplicateBookException) {
                        tab(Screen.LIBRARY)
                        note("Эта книга уже в библиотеке.")
                    } else {
                        note(e.message?.take(160) ?: "Не удалось импортировать книгу.")
                    }
                }
        }
    }

    fun startReadingSession(bookId: String) {
        if (activeSessionId != null || !_state.value.ready) return
        val session =
            ReadingSession(
                id = "session-" + UUID.randomUUID().toString(),
                bookId = bookId,
                date = LocalDate.now().toString(),
                startedAt = System.currentTimeMillis(),
                seconds = 0,
            )
        activeSessionId = session.id
        val updated = updateLocal { data ->
            data.copy(sessions = (data.sessions + session).takeLast(300))
        }
        _state.update { it.copy(local = updated) }
    }

    fun stopReadingSession() {
        val id = activeSessionId ?: return
        activeSessionId = null
        val updated = updateLocal { data ->
            data.copy(sessions = data.sessions.filterNot { it.id == id && it.seconds <= 0 })
        }
        _state.update { it.copy(local = updated) }
    }

    fun tickReading(seconds: Int, segments: List<ReadingSegment> = emptyList()) {
        val s = _state.value
        if (
            s.screen !in setOf(Screen.READER, Screen.PDF_READER) ||
                s.word != null ||
                (seconds <= 0 && segments.isEmpty())
        )
            return
        val book = s.selectedBook
        val date = LocalDate.now().toString()
        val now = System.currentTimeMillis()
        val sessionId = activeSessionId
        val clockKeys = arrayOf("seconds.$date", "day.$date", "readsec.${book.id}")
        write { data ->
            val duration = (data.seconds[date] ?: 0) + seconds.coerceAtLeast(0)
            val seen = if (data.segmentDate == date) data.segments else emptySet()
            val fresh = segments.distinctBy { it.id }.filter { it.id !in seen }
            val units = (data.units[date] ?: 0) + fresh.sumOf { it.units }
            val bookTime =
                data.bookSeconds +
                    (book.id to ((data.bookSeconds[book.id] ?: 0) + seconds.coerceAtLeast(0)))
            val sessions =
                if (sessionId != null) {
                    data.sessions.map {
                        if (it.id == sessionId)
                            it.copy(seconds = it.seconds + seconds.coerceAtLeast(0))
                        else it
                    }
                } else data.sessions
            data
                .copy(
                    seconds = data.seconds + (date to duration),
                    units = data.units + (date to units),
                    segmentDate = date,
                    segments = seen + fresh.map { it.id },
                    bookSeconds = bookTime,
                    sessions = sessions,
                    days =
                        if (data.goal.achieved(duration, units) || duration >= 60) data.days + date
                        else data.days,
                )
                .withClock(*clockKeys, time = now)
        }
    }

    private fun toggle(set: Set<String>, value: String) =
        if (value in set) set - value else set + value

    override fun onCleared() {
        cancelLookup()
        repo.close()
        repo.dictionary.close()
        super.onCleared()
    }

    companion object {
        fun factory(repository: () -> LocalRepository) =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    PolyaViewModel(repository()) as T
            }
    }
}
