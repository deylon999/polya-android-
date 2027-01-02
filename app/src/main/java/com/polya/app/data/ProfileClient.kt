package com.polya.app.data

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class ReaderProfile(
    val id: String,
    val handle: String = "",
    val displayName: String = "",
    val bio: String = "",
    val isPublic: Boolean = false,
    val reviewCount: Int = 0,
    val averageRating: Int = 0,
) {
    val name
        get() = displayName.ifBlank { "Читатель" }

    val initials
        get() =
            name.trim().split(Regex("""\s+""")).take(2).joinToString("") { it.take(1) }.uppercase()
}

data class PublicReader(val profile: ReaderProfile, val reviews: List<ReviewDraft>)

data class ProfileInput(
    val handle: String,
    val displayName: String,
    val bio: String,
    val isPublic: Boolean,
)

fun validHandle(raw: String) =
    raw.trim().lowercase(java.util.Locale.ROOT).matches(Regex("[a-z0-9_]{3,24}"))

class ProfileClient {
    private suspend fun request(
        s: DictionarySettings,
        path: String,
        body: JSONObject? = null,
        authenticated: Boolean = false,
    ): String =
        withContext(Dispatchers.IO) {
            val endpoint =
                validateEndpoint(s.endpoint) ?: error("Сначала подключи сервер в аккаунте.")
            val c = URL(endpoint.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 10000
                c.readTimeout = 15000
                if (authenticated) c.setRequestProperty("Authorization", "Bearer " + s.token)
                if (body != null) {
                    c.requestMethod = "PUT"
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    val bytes = body.toString().toByteArray(Charsets.UTF_8)
                    c.setFixedLengthStreamingMode(bytes.size)
                    c.outputStream.use { it.write(bytes) }
                }
                when (val code = c.responseCode) {
                    200 -> Unit
                    400 -> error("Проверь имя, ник и описание.")
                    401 -> error("Войди в аккаунт заново.")
                    404 -> error("Профиль не найден или закрыт.")
                    409 -> error("Этот ник уже занят.")
                    else -> error("Сервер недоступен ($code).")
                }
                c.inputStream.bufferedReader().use { reader ->
                    val result = StringBuilder()
                    val buf = CharArray(4096)
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        require(result.length + n <= 1_500_000) { "Ответ сервера слишком большой." }
                        result.append(buf, 0, n)
                    }
                    result.toString()
                }
            } finally {
                c.disconnect()
            }
        }

    private fun profile(j: JSONObject) =
        ReaderProfile(
            j.getString("id"),
            j.optString("handle"),
            j.optString("display_name"),
            j.optString("bio"),
            j.optBoolean("public"),
            j.optInt("review_count"),
            j.optInt("average_rating"),
        )

    suspend fun mine(s: DictionarySettings) =
        profile(JSONObject(request(s, "/v1/profiles/me", authenticated = true)))

    suspend fun save(s: DictionarySettings, input: ProfileInput) =
        profile(
            JSONObject(
                request(
                    s,
                    "/v1/profiles/me",
                    JSONObject()
                        .put("handle", input.handle)
                        .put("display_name", input.displayName)
                        .put("bio", input.bio)
                        .put("public", input.isPublic),
                    authenticated = true,
                )
            )
        )

    suspend fun find(s: DictionarySettings, query: String): List<ReaderProfile> {
        val a = JSONArray(request(s, "/v1/profiles?q=" + URLEncoder.encode(query.trim(), "UTF-8")))
        return List(a.length()) { profile(a.getJSONObject(it)) }
    }

    suspend fun publicProfile(s: DictionarySettings, id: String): PublicReader {
        require(id.matches(Regex("[0-9a-f]{32}"))) { "Неизвестный читатель." }
        val j = JSONObject(request(s, "/v1/profiles/" + id))
        val a = j.getJSONArray("reviews")
        return PublicReader(profile(j), List(a.length()) { decodeReview(a.getJSONObject(it), s) })
    }
}
