package com.polya.app.data

import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal fun reviewScope(s: DictionarySettings): String =
    MessageDigest.getInstance("SHA-256")
        .digest((s.endpoint.trimEnd('/') + "\n" + (s.accountId.ifBlank { s.token })).toByteArray())
        .joinToString("") { "%02x".format(it) }

internal fun decodeReview(j: JSONObject, s: DictionarySettings) =
    ReviewDraft(
        j.getString("book_id"),
        j.getInt("rating"),
        j.getString("title"),
        j.getString("body"),
        j.getBoolean("spoilers"),
        j.getLong("updated"),
        j.getString("id"),
        ReviewStatus.valueOf(j.getString("status").uppercase(java.util.Locale.ROOT)),
        j.getInt("revision"),
        j.optString("reason"),
        reviewScope(s),
        j.getString("book_title"),
        j.getString("book_author"),
        j.optString("author_id"),
        j.optString("author_name"),
        j.optString("author_handle"),
    )

class ReviewClient {
    private suspend fun request(
        s: DictionarySettings,
        body: JSONObject? = null,
        path: String = "/v1/reviews/mine",
    ): String =
        withContext(Dispatchers.IO) {
            val url = validateEndpoint(s.endpoint) ?: error("Подключи сервер.")
            val c = URL(url.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.setRequestProperty("Authorization", "Bearer ${s.token}")
                if (body != null) {
                    c.requestMethod = "PUT"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val code = c.responseCode
                if (code == 409) error("Рецензия изменена на сервере. Обнови статус.")
                if (code !in 200..299) error("Сервер отклонил запрос ($code).")
                c.inputStream.bufferedReader().use { reader ->
                    val out = StringBuilder()
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        out.append(buf, 0, n)
                        require(out.length <= 4_000_000) { "Слишком большой ответ сервера." }
                    }
                    out.toString()
                }
            } finally {
                c.disconnect()
            }
        }

    suspend fun published(s: DictionarySettings): List<ReviewDraft> {
        val a = JSONArray(request(s, path = "/v1/reviews/published"))
        return List(a.length()) { decodeReview(a.getJSONObject(it), s) }
    }

    suspend fun mine(s: DictionarySettings): List<ReviewDraft> {
        val a = JSONArray(request(s))
        return List(a.length()) { decodeReview(a.getJSONObject(it), s) }
    }

    suspend fun submit(s: DictionarySettings, d: ReviewDraft): ReviewDraft =
        decodeReview(
            JSONObject(
                request(
                    s,
                    JSONObject()
                        .put("id", d.id)
                        .put("book_id", d.bookId)
                        .put("book_title", d.bookTitle)
                        .put("book_author", d.bookAuthor)
                        .put("rating", d.rating)
                        .put("title", d.title)
                        .put("body", d.body)
                        .put("spoilers", d.spoilers)
                        .put("read", true)
                        .put("revision", d.revision),
                )
            ),
            s,
        )
}
