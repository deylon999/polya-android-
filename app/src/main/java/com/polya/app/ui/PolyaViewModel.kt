package com.polya.app.ui

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.polya.app.data.*
import java.time.LocalDate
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

    val books
        get() = Demo.books + local.books

    val selectedBook
        get() =
            books.firstOrNull { it.id == selectedBookId }
                ?: myDrafts
                    .firstOrNull { it.bookId == selectedBookId }
                    ?.let { Book(it.bookId, it.bookTitle, it.bookAuthor, it.bookAuthor) }
                ?: Demo.books.first()
}

class PolyaViewModel(private val repo: LocalRepository) : ViewModel() {
    private val _state = MutableStateFlow(AppState())
    val state: StateFlow<AppState> = _state.asStateFlow()
    private val dictionaryClient = DictionaryClient()
    private var lookupJob: Job? = null
    private var lookupGeneration = 0L

    init {
        viewModelScope.launch {
            try {
                val data = repo.load()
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
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(ready = true, message = "Не удалось загрузить локальные данные.")
                }
            }
        }
    }

    private fun write(transform: (LocalData) -> LocalData) {
        if (!_state.value.ready) return
        val new = transform(_state.value.local)
        _state.update { it.copy(local = new) }
        repo.save(new)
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
        if (_state.value.screen == Screen.READER && _state.value.word != null) {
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
                            book.chapterCount - 1,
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
                    if (word != null) _state.update { it.copy(word = word) }
                }
                .onFailure {
                    _state.update { it.copy(busy = false) }
                    note("Не удалось открыть книгу.")
                }
        }
    }

    fun markRead(book: Book) {
        write { it.copy(finished = it.finished + book.id, want = it.want - book.id) }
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
            write { it.copy(positions = it.positions + (id to position)) }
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
        write { it.copy(want = toggle(it.want, book.id)) }
        note(
            if (book.id in _state.value.local.want) "Добавлено в «Хочу прочитать»"
            else "Удалено из списка"
        )
    }

    fun like(id: String) {
        write { it.copy(likes = toggle(it.likes, id)) }
    }

    fun bookmark(id: String) {
        write { it.copy(bookmarks = toggle(it.bookmarks, id)) }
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
                backStack = it.backStack.dropLastWhile { screen -> screen == Screen.DRAFTS },
            )
        }
    }

    fun submit(rating: Int, title: String, body: String, spoilers: Boolean) {
        val s = _state.value
        val book = s.selectedBook
        if (s.reviewBusy) return
        val old = s.myDrafts.firstOrNull { it.bookId == book.id }
        if (
            book.id !in s.local.finished &&
                (old == null || (old.revision == 0 && s.dictionarySettings.accountId.isNotBlank()))
        ) {
            note("Сначала отметь книгу прочитанной.")
            return
        }
        if (title.isBlank() || body.isBlank()) {
            note("Добавь заголовок и текст рецензии.")
            return
        }
        if (old?.status == ReviewStatus.APPROVED) {
            note("Опубликованную рецензию изменить нельзя.")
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
        if (config.accountId.isBlank()) {
            store(draft)
            note("Черновик сохранён. Подключи сервер для отправки.")
            afterSubmit()
            return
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

    fun import(uri: Uri) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            runCatching { repo.importEpub(uri) }
                .onSuccess { book ->
                    val exists = _state.value.local.books.any { it.id == book.id }
                    write { it.copy(books = (it.books + book).distinctBy { b -> b.id }) }
                    _state.update { it.copy(busy = false, shelf = Shelf.READING) }
                    tab(Screen.LIBRARY)
                    note(if (exists) "Эта книга уже в библиотеке." else "Книга добавлена.")
                }
                .onFailure { e ->
                    _state.update { it.copy(busy = false) }
                    note(e.message?.take(160) ?: "Не удалось импортировать книгу.")
                }
        }
    }

    fun tickReading(seconds: Int, segments: List<ReadingSegment> = emptyList()) {
        if (
            _state.value.screen !in setOf(Screen.READER, Screen.PDF_READER) ||
                _state.value.word != null ||
                !_state.value.selectedBook.imported
        )
            return
        val date = LocalDate.now().toString()
        write { data ->
            val duration = (data.seconds[date] ?: 0) + seconds
            val seen = if (data.segmentDate == date) data.segments else emptySet()
            val fresh = segments.distinctBy { it.id }.filter { it.id !in seen }
            val units = (data.units[date] ?: 0) + fresh.sumOf { it.units }
            data.copy(
                seconds = data.seconds + (date to duration),
                units = data.units + (date to units),
                segmentDate = date,
                segments = seen + fresh.map { it.id },
                days = if (data.goal.achieved(duration, units)) data.days + date else data.days,
            )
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
