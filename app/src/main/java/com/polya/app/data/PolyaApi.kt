package com.polya.app.data

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ApiException(message: String, val statusCode: Int? = null) : Exception(message)

data class RatingSummary(
    val bookId: String,
    val ratingTenths: Int,
    val ratingsCount: Int,
    val userValue: Int?,
)

data class SyncResponse(val userId: String, val revision: Long, val fields: Map<String, SyncField>)

data class LikeResult(val reviewId: String, val likes: Int, val liked: Boolean)

data class CommentResult(val comment: Comment, val commentCount: Int)

private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

/**
 * Small dependency-free HTTP client for the Polya API. All methods are suspend functions running on
 * Dispatchers.IO and throw ApiException on transport or protocol errors so callers can keep the
 * offline state intact.
 */
object PolyaApi {
    private const val CONNECT_TIMEOUT_MS = 4000
    private const val READ_TIMEOUT_MS = 8000

    suspend fun catalog(baseUrl: String): List<Book> =
        withContext(Dispatchers.IO) {
            val json = request(baseUrl, "GET", "/api/catalog")
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> bookFromJson(items.getJSONObject(i)) }
        }

    suspend fun reviews(
        baseUrl: String,
        sort: String = "popular",
        bookId: String? = null,
        sessionToken: String? = null,
    ): List<Review> =
        withContext(Dispatchers.IO) {
            val query = buildString {
                append("/api/reviews?sort=").append(URLEncoder.encode(sort, "UTF-8"))
                if (!bookId.isNullOrBlank())
                    append("&bookId=").append(URLEncoder.encode(bookId, "UTF-8"))
            }
            val json = request(baseUrl, "GET", query, sessionToken = sessionToken)
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> reviewFromJson(items.getJSONObject(i)) }
        }

    suspend fun myReviews(baseUrl: String, sessionToken: String): List<Review> =
        withContext(Dispatchers.IO) {
            val json = request(baseUrl, "GET", "/api/reviews/mine", sessionToken = sessionToken)
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> reviewFromJson(items.getJSONObject(i)) }
        }

    suspend fun setLike(
        baseUrl: String,
        sessionToken: String,
        reviewId: String,
        liked: Boolean,
    ): LikeResult =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("liked", liked)
            val json =
                request(
                    baseUrl,
                    "POST",
                    "/api/reviews/${enc(reviewId)}/like",
                    body,
                    sessionToken = sessionToken,
                )
            LikeResult(
                reviewId = json.optString("reviewId", reviewId),
                likes = json.optInt("likes"),
                liked = json.optBoolean("liked"),
            )
        }

    suspend fun reviewComments(baseUrl: String, reviewId: String): List<Comment> =
        withContext(Dispatchers.IO) {
            val json = request(baseUrl, "GET", "/api/reviews/${enc(reviewId)}/comments")
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> commentFromJson(items.getJSONObject(i)) }
        }

    suspend fun postComment(
        baseUrl: String,
        sessionToken: String,
        reviewId: String,
        bodyText: String,
        clientId: String,
    ): CommentResult =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("clientId", clientId).put("body", bodyText)
            val json =
                request(
                    baseUrl,
                    "POST",
                    "/api/reviews/${enc(reviewId)}/comments",
                    body,
                    sessionToken = sessionToken,
                )
            CommentResult(
                comment = commentFromJson(json.getJSONObject("comment")),
                commentCount = json.optJSONObject("review")?.optInt("comments") ?: 0,
            )
        }

    suspend fun userProfile(baseUrl: String, sessionToken: String, targetId: String): UserProfile =
        withContext(Dispatchers.IO) {
            val json =
                request(
                    baseUrl,
                    "GET",
                    "/api/users/${enc(targetId)}",
                    sessionToken = sessionToken.takeIf { it.isNotBlank() },
                )
            userProfileFromJson(json)
        }

    suspend fun setFollow(
        baseUrl: String,
        sessionToken: String,
        targetId: String,
        follow: Boolean,
    ): UserProfile =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("follow", follow)
            val json =
                request(
                    baseUrl,
                    "POST",
                    "/api/users/${enc(targetId)}/follow",
                    body,
                    sessionToken = sessionToken,
                )
            userProfileFromJson(json)
        }

    suspend fun subscriptions(baseUrl: String, sessionToken: String): List<UserProfile> =
        withContext(Dispatchers.IO) {
            val json = request(baseUrl, "GET", "/api/subscriptions", sessionToken = sessionToken)
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> userProfileFromJson(items.getJSONObject(i)) }
        }

    suspend fun feed(
        baseUrl: String,
        sessionToken: String,
        sort: String = "popular",
    ): List<Review> =
        withContext(Dispatchers.IO) {
            val json =
                request(
                    baseUrl,
                    "GET",
                    "/api/feed?sort=${URLEncoder.encode(sort, "UTF-8")}",
                    sessionToken = sessionToken,
                )
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> reviewFromJson(items.getJSONObject(i)) }
        }

    suspend fun rate(
        baseUrl: String,
        sessionToken: String,
        bookId: String,
        value: Int,
    ): RatingSummary =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("bookId", bookId).put("value", value.coerceIn(0, 100))
            val json = request(baseUrl, "POST", "/api/ratings", body, sessionToken = sessionToken)
            ratingSummaryFromJson(json)
        }

    suspend fun sync(
        baseUrl: String,
        sessionToken: String,
        deviceId: String,
        fields: Map<String, SyncField>,
    ): SyncResponse =
        withContext(Dispatchers.IO) {
            val jsonFields = JSONObject()
            fields.forEach { (key, field) ->
                val obj = JSONObject().put("value", field.value).put("clock", field.clock)
                if (field.deviceId.isNotBlank()) obj.put("deviceId", field.deviceId)
                jsonFields.put(key, obj)
            }
            val body = JSONObject().put("deviceId", deviceId).put("fields", jsonFields)
            val json = request(baseUrl, "POST", "/api/sync", body, sessionToken = sessionToken)
            val responseFields = json.optJSONObject("fields") ?: JSONObject()
            val parsed = mutableMapOf<String, SyncField>()
            responseFields.keys().forEach { key ->
                val obj = responseFields.optJSONObject(key) ?: return@forEach
                parsed[key] =
                    SyncField(
                        value = obj.optString("value"),
                        clock = obj.optLong("clock"),
                        deviceId = obj.optString("deviceId"),
                    )
            }
            SyncResponse(json.optString("userId"), json.optLong("revision"), parsed)
        }

    suspend fun adminReviews(
        baseUrl: String,
        sessionToken: String,
        status: String = "pending",
    ): List<Review> =
        withContext(Dispatchers.IO) {
            val json =
                request(
                    baseUrl,
                    "GET",
                    "/api/admin/reviews?status=$status",
                    sessionToken = sessionToken,
                )
            val items = json.optJSONArray("items") ?: JSONArray()
            List(items.length()) { i -> reviewFromJson(items.getJSONObject(i)) }
        }

    suspend fun moderate(
        baseUrl: String,
        sessionToken: String,
        reviewId: String,
        approve: Boolean,
        revision: Int,
        reason: String = "",
    ): Review =
        withContext(Dispatchers.IO) {
            val action = if (approve) "approve" else "reject"
            val body = JSONObject().put("reason", reason).put("revision", revision)
            val path = "/api/admin/reviews/${URLEncoder.encode(reviewId, "UTF-8")}/$action"
            val json = request(baseUrl, "POST", path, body, sessionToken = sessionToken)
            reviewFromJson(json.getJSONObject("review"))
        }

    private fun request(
        baseUrl: String,
        method: String,
        path: String,
        body: JSONObject? = null,
        sessionToken: String? = null,
    ): JSONObject {
        val normalizedBase =
            validateEndpoint(baseUrl) ?: throw ApiException("Укажите HTTPS-адрес сервера.")
        val connection =
            (URL(normalizedBase + path).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                if (!sessionToken.isNullOrBlank())
                    setRequestProperty("Authorization", "Bearer $sessionToken")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
        try {
            if (body != null) {
                connection.outputStream.use {
                    it.write(body.toString().toByteArray(Charsets.UTF_8))
                }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text =
                stream?.bufferedReader(Charsets.UTF_8)?.use { reader ->
                    val buffer = CharArray(8192)
                    val result = StringBuilder()
                    while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        if (result.length + n > 16 * 1024 * 1024)
                            throw ApiException("Ответ сервера слишком большой.")
                        result.append(buffer, 0, n)
                    }
                    result.toString()
                } ?: ""
            if (code !in 200..299) {
                val message =
                    runCatching { JSONObject(text).optString("error") }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() } ?: "Сервер вернул ошибку $code"
                throw ApiException(message, code)
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException("Нет связи с сервером. Проверьте адрес и подключение.")
        } finally {
            connection.disconnect()
        }
    }
}

fun ratingSummaryFromJson(json: JSONObject): RatingSummary =
    RatingSummary(
        bookId = json.optString("bookId"),
        ratingTenths = json.optInt("ratingTenths"),
        ratingsCount = json.optInt("ratingsCount"),
        userValue =
            if (json.has("userValue") && !json.isNull("userValue")) json.optInt("userValue")
            else null,
    )

fun bookFromJson(json: JSONObject): Book {
    val id = json.optString("id")
    val demo = Demo.books.firstOrNull { it.id == id }
    val genresJson = json.optJSONArray("genres")
    val genres =
        if (genresJson != null) {
            List(genresJson.length()) { genresJson.optString(it) }.filter { it.isNotBlank() }
        } else emptyList()
    val rating =
        if (json.has("ratingTenths") && !json.isNull("ratingTenths")) json.optInt("ratingTenths")
        else null
    val ratingsCount = json.optInt("ratingsCount", 0)
    val fallbackColor = 0xFF000000L or (0x284050 + (id.hashCode() and 0x1F3F3F)).toLong()
    return Book(
        id = id,
        title = json.optString("title"),
        author = json.optString("author"),
        coverAuthor = json.optString("coverAuthor").ifBlank { json.optString("author") },
        artwork = demo?.artwork,
        coverColor = demo?.coverColor ?: fallbackColor,
        lightCover = demo?.lightCover ?: false,
        metadata = json.optString("metadata"),
        difficulty = json.optString("difficulty"),
        genres = genres,
        ratingTenths = rating,
        ratingCount = if (ratingsCount > 0) formatCount(ratingsCount) else "",
        reviewCount = json.optInt("reviewsCount", 0),
        description = json.optString("description"),
        imported = false,
        chapterCount = 0,
        source = "remote",
    )
}

fun bookToJson(book: Book): JSONObject =
    JSONObject()
        .put("id", book.id)
        .put("title", book.title)
        .put("author", book.author)
        .put("coverAuthor", book.coverAuthor)
        .put("artwork", book.artwork ?: JSONObject.NULL)
        .put("coverColor", book.coverColor)
        .put("lightCover", book.lightCover)
        .put("metadata", book.metadata)
        .put("difficulty", book.difficulty)
        .put("genres", JSONArray(book.genres))
        .put("ratingTenths", book.ratingTenths ?: JSONObject.NULL)
        .put("ratingCount", book.ratingCount)
        .put("reviewCount", book.reviewCount)
        .put("description", book.description)
        .put("imported", book.imported)
        .put("chapterCount", book.chapterCount)
        .put("contentId", book.contentId ?: JSONObject.NULL)
        .put("source", book.source)

fun bookFromCache(json: JSONObject): Book {
    val genresJson = json.optJSONArray("genres")
    val genres =
        if (genresJson != null) List(genresJson.length()) { genresJson.optString(it) }
        else emptyList()
    return Book(
        id = json.optString("id"),
        title = json.optString("title"),
        author = json.optString("author"),
        coverAuthor = json.optString("coverAuthor"),
        artwork =
            if (json.has("artwork") && !json.isNull("artwork")) json.optInt("artwork") else null,
        coverColor = json.optLong("coverColor", 0xFF25313EL),
        lightCover = json.optBoolean("lightCover", false),
        metadata = json.optString("metadata"),
        difficulty = json.optString("difficulty"),
        genres = genres,
        ratingTenths =
            if (json.has("ratingTenths") && !json.isNull("ratingTenths"))
                json.optInt("ratingTenths")
            else null,
        ratingCount = json.optString("ratingCount"),
        reviewCount = json.optInt("reviewCount", 0),
        description = json.optString("description"),
        imported = json.optBoolean("imported", false),
        chapterCount = json.optInt("chapterCount", 0),
        contentId =
            if (json.has("contentId") && !json.isNull("contentId")) json.optString("contentId")
            else null,
        source = json.optString("source", "remote"),
    )
}

fun reviewFromJson(json: JSONObject): Review {
    val createdAt = json.optLong("createdAt", 0)
    val likedByMe =
        if (json.has("liked") && !json.isNull("liked")) json.optBoolean("liked") else null
    return Review(
        id = json.optString("id"),
        bookId = json.optString("bookId"),
        user = json.optString("user"),
        initials = json.optString("initials"),
        time = relativeReviewTime(createdAt),
        ageHours = ageHours(createdAt),
        rating = json.optInt("rating"),
        title = json.optString("title"),
        body = json.optString("body"),
        likes = json.optInt("likes"),
        comments = json.optInt("comments"),
        status = json.optString("status", "approved"),
        spoilers = json.optBoolean("spoilers", false),
        moderationNote = json.optString("moderationNote"),
        createdAt = createdAt,
        userId = json.optString("userId"),
        likedByMe = likedByMe,
        revision = json.optInt("revision"),
    )
}

fun reviewToJson(review: Review): JSONObject =
    JSONObject()
        .put("id", review.id)
        .put("bookId", review.bookId)
        .put("userId", review.userId)
        .put("user", review.user)
        .put("initials", review.initials)
        .put("time", review.time)
        .put("ageHours", review.ageHours)
        .put("rating", review.rating)
        .put("title", review.title)
        .put("body", review.body)
        .put("likes", review.likes)
        .put("comments", review.comments)
        .put("status", review.status)
        .put("revision", review.revision)
        .put("spoilers", review.spoilers)
        .put("moderationNote", review.moderationNote)
        .put("createdAt", review.createdAt)
        .put("liked", review.likedByMe ?: JSONObject.NULL)

fun commentFromJson(json: JSONObject, pending: Boolean = false): Comment =
    Comment(
        id = json.optString("id"),
        reviewId = json.optString("reviewId"),
        user = json.optString("user"),
        initials = json.optString("initials"),
        body = json.optString("body"),
        createdAt = json.optLong("createdAt", 0),
        userId = json.optString("userId"),
        pending = pending,
    )

fun commentToJson(comment: Comment): JSONObject =
    JSONObject()
        .put("id", comment.id)
        .put("reviewId", comment.reviewId)
        .put("userId", comment.userId)
        .put("user", comment.user)
        .put("initials", comment.initials)
        .put("body", comment.body)
        .put("createdAt", comment.createdAt)

fun userProfileFromJson(json: JSONObject): UserProfile =
    UserProfile(
        id = json.optString("id"),
        name = json.optString("name").ifBlank { json.optString("id") },
        initials = json.optString("initials").ifBlank { initialsFor(json.optString("name")) },
        reviewsCount = json.optInt("reviewsCount"),
        followersCount = json.optInt("followersCount"),
        followingCount = json.optInt("followingCount"),
        isFollowing = json.optBoolean("isFollowing"),
    )

fun relativeReviewTime(createdAt: Long): String {
    if (createdAt <= 0L) return "недавно"
    val millis = (System.currentTimeMillis() - createdAt).coerceAtLeast(0L)
    val minutes = millis / 60_000
    val hours = millis / 3_600_000
    val days = millis / 86_400_000
    return when {
        minutes < 1 -> "только что"
        minutes < 60 -> "$minutes мин назад"
        hours == 1L -> "1 час назад"
        hours < 24 -> "$hours ч назад"
        days == 1L -> "вчера"
        days < 30 -> "$days дн назад"
        else -> "$days дн назад"
    }
}

private fun ageHours(createdAt: Long): Int {
    if (createdAt <= 0L) return 0
    return ((System.currentTimeMillis() - createdAt).coerceAtLeast(0L) / 3_600_000L).toInt()
}

fun initialsFor(name: String): String {
    val parts = name.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    if (parts.isEmpty()) return "Я"
    return parts.take(2).mapNotNull { it.firstOrNull()?.uppercase(Locale.ROOT) }.joinToString("")
}
