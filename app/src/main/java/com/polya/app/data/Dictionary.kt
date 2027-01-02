package com.polya.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.polya.app.BuildConfig
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class WordQuery(val raw: String, val sentence: String = "", val sourceTitle: String? = null) {
    val cacheKey: String
        get() = stableHash(raw.trim().lowercase(Locale.ROOT) + "\u0000" + sentence.trim())
}

data class DictionarySettings(
    val endpoint: String = "",
    val token: String = "",
    val accountId: String = "",
    val email: String = "",
) {
    val configured: Boolean
        get() = endpoint.isNotBlank() && token.isNotBlank()
}

enum class WordStatus {
    READY,
    LOADING,
    ERROR,
}

private fun stableHash(value: String): String =
    MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString(
        ""
    ) {
        (it.toInt() and 255).toString(16).padStart(2, '0')
    }

/** Keep only the tapped sentence, clipped around the exact selected word. */
fun wordQuery(paragraph: String, range: IntRange): WordQuery {
    if (paragraph.isEmpty() || range.first < 0 || range.last >= paragraph.length || range.isEmpty())
        return WordQuery("")
    val raw = paragraph.substring(range.first, range.last + 1)
    val it = BreakIterator.getSentenceInstance(Locale.forLanguageTag("ru"))
    it.setText(paragraph)
    var start =
        it.preceding(range.first + 1).takeIf { boundary -> boundary != BreakIterator.DONE } ?: 0
    var end =
        it.following(range.last).takeIf { boundary -> boundary != BreakIterator.DONE }
            ?: paragraph.length
    if (end - start > 420) {
        start = maxOf(start, range.first - 160)
        end = minOf(end, start + 420)
        if (range.last >= end) {
            end = minOf(paragraph.length, range.last + 1)
            start = maxOf(0, end - 420)
        }
        if (start > 0 && paragraph[start].isLowSurrogate()) start++
        if (end < paragraph.length && paragraph[end - 1].isHighSurrogate()) end--
    }
    return WordQuery(raw, paragraph.substring(start, end).trim())
}

internal fun validateEndpoint(raw: String, debug: Boolean = BuildConfig.DEBUG): String? =
    runCatching {
            val uri = URI(raw.trim().trimEnd('/'))
            val host = uri.host ?: return null
            if (
                uri.rawUserInfo != null ||
                    uri.rawQuery != null ||
                    uri.rawFragment != null ||
                    uri.port > 65535
            )
                return null
            if (
                uri.scheme != "https" &&
                    !(debug &&
                        uri.scheme == "http" &&
                        host in setOf("10.0.2.2", "127.0.0.1", "localhost"))
            )
                return null
            uri.toString()
        }
        .getOrNull()

private fun JSONObject.stringOrNull(key: String) =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

internal fun Word.json(): JSONObject =
    JSONObject()
        .put("key", key)
        .put("title", title)
        .put("meaning", meaning)
        .put("context", context)
        .put("image", image)
        .put("example", example)
        .put("visual_kind", visualKind)
        .put("visual_before", visualBefore)
        .put("visual_after", visualAfter)
        .put("sentence", sentence)
        .put("source_title", sourceTitle)
        .put("sense", sense)
        .put("ai", ai)

internal fun JSONObject.toWord(): Word =
    Word(
        key = getString("key"),
        title = getString("title"),
        meaning = getString("meaning"),
        context = stringOrNull("context"),
        image = if (getString("key") == "тщеславие") Demo.vanity.image else null,
        example = stringOrNull("example"),
        visualKind = stringOrNull("visual_kind"),
        visualBefore = stringOrNull("visual_before"),
        visualAfter = stringOrNull("visual_after"),
        sentence = stringOrNull("sentence"),
        sourceTitle = stringOrNull("source_title"),
        sense = stringOrNull("sense"),
        ai = optBoolean("ai"),
    )

class DictionaryStore(context: Context) :
    SQLiteOpenHelper(context, "polya_dictionary.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE saved (id TEXT PRIMARY KEY, payload TEXT NOT NULL, saved_at INTEGER NOT NULL)"
        )
        db.execSQL(
            "CREATE TABLE cache (id TEXT PRIMARY KEY, payload TEXT NOT NULL, touched_at INTEGER NOT NULL)"
        )
        db.execSQL("CREATE TABLE metadata (id TEXT PRIMARY KEY)")
        createStudy(db)
    }

    private fun createStudy(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS study (id TEXT PRIMARY KEY, level INTEGER NOT NULL, due_at INTEGER NOT NULL, attempts INTEGER NOT NULL)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createStudy(db)
    }

    private fun progressNow(db: SQLiteDatabase): Map<String, StudyProgress> =
        db.rawQuery(
                "SELECT study.id,level,due_at,attempts FROM study JOIN saved ON saved.id=study.id",
                null,
            )
            .use { c ->
                buildMap {
                    while (c.moveToNext()) {
                        val key = c.getString(0)
                        put(key, StudyProgress(key, c.getInt(1), c.getLong(2), c.getInt(3)))
                    }
                }
            }

    suspend fun studyProgress(): Map<String, StudyProgress> =
        withContext(Dispatchers.IO) { progressNow(readableDatabase) }

    suspend fun grade(key: String, grade: StudyGrade, now: Long): Map<String, StudyProgress> =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val exists =
                    db.rawQuery("SELECT 1 FROM saved WHERE id=?", arrayOf(key)).use {
                        it.moveToFirst()
                    }
                check(exists) { "Слово удалено из словаря." }
                val previous =
                    db.rawQuery("SELECT level,due_at,attempts FROM study WHERE id=?", arrayOf(key))
                        .use { c ->
                            if (c.moveToFirst())
                                StudyProgress(key, c.getInt(0), c.getLong(1), c.getInt(2))
                            else StudyProgress(key)
                        }
                val next = nextStudy(previous, grade, now)
                val values =
                    ContentValues().apply {
                        put("id", key)
                        put("level", next.level)
                        put("due_at", next.dueAt)
                        put("attempts", next.attempts)
                    }
                check(
                    db.insertWithOnConflict(
                        "study",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_REPLACE,
                    ) != -1L
                ) {
                    "Не удалось сохранить результат."
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            progressNow(db)
        }

    private fun values(id: String, word: Word, timeKey: String) =
        ContentValues().apply {
            put("id", id)
            put("payload", word.json().toString())
            put(timeKey, System.currentTimeMillis())
        }

    suspend fun initialize(legacy: Set<String>): List<Word> =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                val migrated =
                    db.rawQuery("SELECT id FROM metadata WHERE id='legacy-v1'", null).use {
                        it.moveToFirst()
                    }
                if (!migrated) {
                    Demo.words
                        .filter { it.key in legacy }
                        .forEach { w ->
                            val word = offlineWord(WordQuery(w.title)) ?: w
                            db.insertWithOnConflict(
                                "saved",
                                null,
                                values(w.key, word, "saved_at"),
                                SQLiteDatabase.CONFLICT_IGNORE,
                            )
                        }
                    db.execSQL("INSERT INTO metadata(id) VALUES('legacy-v1')")
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            savedNow(db)
        }

    private fun savedNow(db: SQLiteDatabase): List<Word> =
        db.query("saved", arrayOf("payload"), null, null, null, null, "saved_at DESC, id").use { c
            ->
            buildList {
                while (c.moveToNext()) runCatching { JSONObject(c.getString(0)).toWord() }
                    .getOrNull()
                    ?.let { add(it) }
            }
        }

    suspend fun setSaved(word: Word, save: Boolean): List<Word> =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                if (save)
                    check(
                        db.insertWithOnConflict(
                            "saved",
                            null,
                            values(word.key, word, "saved_at"),
                            SQLiteDatabase.CONFLICT_REPLACE,
                        ) != -1L
                    )
                else {
                    db.delete("study", "id=?", arrayOf(word.key))
                    db.delete("saved", "id=?", arrayOf(word.key))
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            savedNow(db)
        }

    suspend fun cached(query: WordQuery): Word? =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            val w =
                db.query(
                        "cache",
                        arrayOf("payload"),
                        "id=?",
                        arrayOf(query.cacheKey),
                        null,
                        null,
                        null,
                    )
                    .use { c ->
                        if (c.moveToFirst())
                            runCatching { JSONObject(c.getString(0)).toWord() }.getOrNull()
                        else null
                    }
            if (w != null)
                db.update(
                    "cache",
                    ContentValues().apply { put("touched_at", System.currentTimeMillis()) },
                    "id=?",
                    arrayOf(query.cacheKey),
                )
            w?.copy(sourceTitle = query.sourceTitle)
        }

    suspend fun cache(query: WordQuery, word: Word) =
        withContext(Dispatchers.IO) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.insertWithOnConflict(
                    "cache",
                    null,
                    values(query.cacheKey, word, "touched_at"),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                db.execSQL(
                    "DELETE FROM cache WHERE id IN (SELECT id FROM cache ORDER BY touched_at DESC, id LIMIT -1 OFFSET 300)"
                )
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
}

/** The access code is not an OpenAI key. Encrypt at rest with an Android Keystore key. */
class DictionaryConfigStore(context: Context) {
    private val prefs =
        context.getSharedPreferences("polya_dictionary_connection", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("polya-dictionary-token", null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            "polya-dictionary-token",
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build()
                )
            }
            .generateKey()
    }

    suspend fun load(): DictionarySettings =
        withContext(Dispatchers.IO) {
            val endpoint = prefs.getString("endpoint", "").orEmpty()
            val encrypted = prefs.getString("token", "").orEmpty()
            val token =
                runCatching {
                        if (encrypted.isEmpty()) ""
                        else {
                            val parts = encrypted.split(":")
                            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                            cipher.init(
                                Cipher.DECRYPT_MODE,
                                key(),
                                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)),
                            )
                            String(
                                cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)),
                                Charsets.UTF_8,
                            )
                        }
                    }
                    .getOrDefault("")
            DictionarySettings(
                endpoint,
                token,
                prefs.getString("accountId", "").orEmpty(),
                prefs.getString("email", "").orEmpty(),
            )
        }

    suspend fun save(settings: DictionarySettings) =
        withContext(Dispatchers.IO) {
            val encrypted =
                if (settings.token.isEmpty()) ""
                else {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, key())
                    Base64.encodeToString(cipher.iv, Base64.NO_WRAP) +
                        ":" +
                        Base64.encodeToString(
                            cipher.doFinal(settings.token.toByteArray(Charsets.UTF_8)),
                            Base64.NO_WRAP,
                        )
                }
            check(
                prefs
                    .edit()
                    .putString("endpoint", settings.endpoint)
                    .putString("token", encrypted)
                    .putString("accountId", settings.accountId)
                    .putString("email", settings.email)
                    .commit()
            ) {
                "Не удалось сохранить подключение."
            }
        }
}

class DictionaryException(message: String) : Exception(message)

class DictionaryClient {
    suspend fun explain(settings: DictionarySettings, query: WordQuery): Word =
        withContext(Dispatchers.IO) {
            val endpoint =
                validateEndpoint(settings.endpoint)
                    ?: throw DictionaryException("Настрой HTTPS-адрес словаря.")
            val connection =
                URI(endpoint + "/v1/words/explain").toURL().openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 5_000
                connection.readTimeout = 24_000
                connection.instanceFollowRedirects = false
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Authorization", "Bearer " + settings.token)
                val payload =
                    JSONObject()
                        .put("word", query.raw.take(80))
                        .put("sentence", query.sentence.take(420))
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(payload.size)
                connection.outputStream.use { it.write(payload) }
                when (connection.responseCode) {
                    200 -> Unit
                    401,
                    403 -> throw DictionaryException("Проверь код доступа к словарю.")
                    429 ->
                        throw DictionaryException("Слишком много запросов. Попробуй немного позже.")
                    400 -> throw DictionaryException("Не удалось распознать слово.")
                    else ->
                        throw DictionaryException("Словарь временно недоступен. Попробуй ещё раз.")
                }
                val raw = connection.inputStream.use { input -> input.readNBytesCompat(16_384) }
                val json = JSONObject(String(raw, Charsets.UTF_8))
                fun required(k: String, limit: Int): String =
                    json.getString(k).trim().also {
                        if (it.isEmpty() || it.length > limit)
                            throw DictionaryException("Получено неполное объяснение.")
                    }
                val lemma = required("lemma", 80)
                val sense = required("sense", 80)
                val meaning = required("meaning", 320)
                val context = if (query.sentence.isBlank()) null else required("context", 360)
                val kind = required("visual_kind", 20)
                if (
                    kind !in
                        setOf(
                            "action",
                            "emotion",
                            "person",
                            "thought",
                            "change",
                            "object",
                            "place",
                            "time",
                            "speech",
                        )
                )
                    throw DictionaryException("Получено неполное объяснение.")
                Word(
                    key = "ai-" + stableHash(normalizeWord(lemma) + "|" + normalizeWord(sense)),
                    title = lemma.replaceFirstChar { it.titlecase() },
                    meaning = meaning,
                    context = context,
                    example = required("example", 300),
                    visualKind = kind,
                    visualBefore = required("visual_before", 70),
                    visualAfter = required("visual_after", 70),
                    sentence = query.sentence.takeIf { it.isNotBlank() },
                    sourceTitle = query.sourceTitle,
                    sense = sense,
                    ai = true,
                )
            } finally {
                connection.disconnect()
            }
        }
}

private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(2048)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (out.size() + n > limit) throw DictionaryException("Ответ словаря слишком большой.")
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

fun offlineWord(query: WordQuery): Word? {
    val w = resolveWord(query.raw) ?: return null
    val visual =
        when (w.key) {
            "тщеславие" -> Triple("person", "Человек ищет похвалу", "Ему важно восхищение других")
            "снисходительность" -> Triple("emotion", "Друг ошибся", "Ты относишься мягко")
            "благоволение" -> Triple("person", "Человек добр к тебе", "Он хочет помочь")
            "великодушие" -> Triple("emotion", "Тебя обидели", "Ты способен простить")
            "суета" -> Triple("action", "Много мелких дел", "Спешка без важного результата")
            "скрупулёзный" ->
                Triple("thought", "Проверяет каждую мелочь", "Работает очень тщательно")
            "негодование" -> Triple("emotion", "Несправедливый поступок", "Сильное возмущение")
            "озарение" -> Triple("thought", "Долго не понимал", "Внезапно всё стало ясно")
            "сдержанность" -> Triple("emotion", "Сильные чувства", "Спокойное поведение")
            "безмятежность" -> Triple("emotion", "Тихое место", "Спокойствие без тревоги")
            "ропот" -> Triple("speech", "Люди недовольны", "Тихо жалуются")
            else -> Triple("thought", "На человека давят", "Он не меняет решения")
        }
    val exactDemo = w.key == "тщеславие" && query.sentence.contains("от вечной гонки")
    return w.copy(
        context = if (exactDemo) w.context else null,
        visualKind = visual.first,
        visualBefore = visual.second,
        visualAfter = visual.third,
        sentence = query.sentence.takeIf { it.isNotBlank() },
        sourceTitle = query.sourceTitle,
    )
}
