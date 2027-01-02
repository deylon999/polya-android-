package com.polya.app.data

import java.util.Base64

data class SyncField(val value: String, val clock: Long, val deviceId: String = "")

/**
 * Local state is stored as small last-write-wins fields keyed by semantic names such as "want.sol",
 * "pos.rem", "rating.dune", "word.суета". A higher clock always wins; deletions are represented by
 * value "0" so they do not resurrect from another device.
 */
fun LocalData.toSyncFields(): Map<String, SyncField> {
    val result = linkedMapOf<String, SyncField>()
    fun flag(prefix: String, id: String, present: Boolean) {
        val key = "$prefix.$id"
        val clock = clocks[key]
        if (present) {
            result[key] = SyncField("1", clock ?: 0L, deviceId)
        } else if (clock != null) {
            result[key] = SyncField("0", clock, deviceId)
        }
    }
    fun flagSet(prefix: String, values: Set<String>) {
        values.forEach { flag(prefix, it, true) }
        clocks.keys
            .filter { it.startsWith("$prefix.") }
            .forEach { key ->
                val id = key.removePrefix("$prefix.")
                if (id !in values) flag(prefix, id, false)
            }
    }
    flagSet("word", savedWords)
    flagSet("want", want)
    flagSet("finished", finished)
    flagSet("like", likes)
    flagSet("bookmark", bookmarks)
    flagSet("follow", follows)
    flagSet("day", days)
    positions.forEach { (id, p) ->
        val key = "pos.$id"
        result[key] =
            SyncField(
                "${p.chapter}|${p.paragraph}|${p.offset}|${p.progressPermille}",
                clocks[key] ?: 0L,
                deviceId,
            )
    }
    ratings.forEach { (id, value) ->
        val key = "rating.$id"
        result[key] = SyncField(value.toString(), clocks[key] ?: 0L, deviceId)
    }
    drafts.forEach { draft ->
        val key = "draft.${draft.id}"
        result[key] = SyncField(encodeDraft(draft), clocks[key] ?: draft.timestamp, deviceId)
    }
    seconds.forEach { (date, value) ->
        val key = "seconds.$date"
        result[key] = SyncField(value.toString(), clocks[key] ?: 0L, deviceId)
    }
    bookSeconds.forEach { (id, value) ->
        val key = "readsec.$id"
        result[key] = SyncField(value.toString(), clocks[key] ?: 0L, deviceId)
    }
    return result
}

fun LocalData.applySyncFields(remote: Map<String, SyncField>): LocalData {
    var newWords = savedWords
    var newWant = want
    var newFinished = finished
    var newLikes = likes
    var newBookmarks = bookmarks
    var newFollows = follows
    var newPositions = positions
    var newRatings = ratings
    var newDrafts = drafts
    var newDays = days
    var newSeconds = seconds
    var newBookSeconds = bookSeconds
    val newClocks = clocks.toMutableMap()

    for ((key, field) in remote) {
        val currentClock = newClocks[key]
        if (currentClock != null && field.clock < currentClock) continue
        var recognized = true
        when {
            key.startsWith("word.") -> {
                val id = key.removePrefix("word.")
                newWords = if (field.value == "1") newWords + id else newWords - id
            }
            key.startsWith("want.") -> {
                val id = key.removePrefix("want.")
                newWant = if (field.value == "1") newWant + id else newWant - id
            }
            key.startsWith("finished.") -> {
                val id = key.removePrefix("finished.")
                newFinished = if (field.value == "1") newFinished + id else newFinished - id
            }
            key.startsWith("like.") -> {
                val id = key.removePrefix("like.")
                newLikes = if (field.value == "1") newLikes + id else newLikes - id
            }
            key.startsWith("bookmark.") -> {
                val id = key.removePrefix("bookmark.")
                newBookmarks = if (field.value == "1") newBookmarks + id else newBookmarks - id
            }
            key.startsWith("follow.") -> {
                val id = key.removePrefix("follow.")
                newFollows = if (field.value == "1") newFollows + id else newFollows - id
            }
            key.startsWith("day.") -> {
                val id = key.removePrefix("day.")
                newDays = if (field.value == "1") newDays + id else newDays - id
            }
            key.startsWith("pos.") -> {
                val id = key.removePrefix("pos.")
                val parts = field.value.split("|")
                if (parts.size == 4) {
                    val parsed =
                        runCatching {
                                Position(
                                    chapter = parts[0].toInt().coerceAtLeast(0),
                                    paragraph = parts[1].toInt().coerceAtLeast(0),
                                    offset = parts[2].toInt().coerceAtLeast(0),
                                    progressPermille = parts[3].toInt().coerceIn(0, 1000),
                                )
                            }
                            .getOrNull()
                    if (parsed != null) newPositions = newPositions + (id to parsed)
                    else recognized = false
                } else recognized = false
            }
            key.startsWith("rating.") -> {
                val id = key.removePrefix("rating.")
                val value = field.value.toIntOrNull()
                if (value != null && value in 0..100) newRatings = newRatings + (id to value)
                else recognized = false
            }
            key.startsWith("draft.") -> {
                val draft = decodeDraft(field.value)
                if (draft != null) {
                    newDrafts = listOf(draft) + newDrafts.filterNot { it.id == draft.id }
                } else recognized = false
            }
            key.startsWith("seconds.") -> {
                val date = key.removePrefix("seconds.")
                val value = field.value.toIntOrNull()
                if (value != null && value >= 0) newSeconds = newSeconds + (date to value)
                else recognized = false
            }
            key.startsWith("readsec.") -> {
                val id = key.removePrefix("readsec.")
                val value = field.value.toIntOrNull()
                if (value != null && value >= 0) newBookSeconds = newBookSeconds + (id to value)
                else recognized = false
            }
            else -> recognized = false
        }
        if (recognized) {
            newClocks[key] = maxOf(currentClock ?: Long.MIN_VALUE, field.clock)
        }
    }
    return copy(
        savedWords = newWords,
        want = newWant,
        finished = newFinished,
        likes = newLikes,
        bookmarks = newBookmarks,
        follows = newFollows,
        positions = newPositions,
        ratings = newRatings,
        drafts = newDrafts,
        days = newDays,
        seconds = newSeconds,
        bookSeconds = newBookSeconds,
        clocks = newClocks,
    )
}

fun LocalData.migrateBookIds(aliases: Map<String, String>): LocalData {
    if (aliases.isEmpty()) return this
    fun move(id: String): String = aliases[id] ?: id
    val newClocks = clocks.toMutableMap()
    for ((oldId, newId) in aliases) {
        for (prefix in listOf("want", "finished", "pos", "rating", "readsec")) {
            val oldKey = "$prefix.$oldId"
            val newKey = "$prefix.$newId"
            val oldClock = clocks[oldKey]
            if (oldClock != null) {
                newClocks[newKey] =
                    maxOf(newClocks[newKey] ?: 0L, oldClock, System.currentTimeMillis())
                newClocks.remove(oldKey)
            }
        }
    }
    val newBookSeconds = bookSeconds.toMutableMap()
    for ((oldId, newId) in aliases) {
        val value = newBookSeconds.remove(oldId) ?: continue
        newBookSeconds[newId] = maxOf(newBookSeconds[newId] ?: 0, value)
    }
    return copy(
        want = want.mapTo(mutableSetOf()) { move(it) },
        finished = finished.mapTo(mutableSetOf()) { move(it) },
        positions = positions.entries.associate { move(it.key) to it.value },
        ratings = ratings.entries.associate { move(it.key) to it.value },
        bookSeconds = newBookSeconds,
        sessions =
            sessions.map { session ->
                val mapped = move(session.bookId)
                if (mapped == session.bookId) session else session.copy(bookId = mapped)
            },
        drafts =
            drafts.map { d ->
                val mapped = move(d.bookId)
                if (mapped == d.bookId) d else d.copy(bookId = mapped)
            },
        clocks = newClocks,
    )
}

fun LocalData.withClock(vararg keys: String, time: Long = System.currentTimeMillis()): LocalData {
    val updated = clocks.toMutableMap()
    for (key in keys) updated[key] = time
    return copy(clocks = updated)
}

internal fun encodeDraft(draft: ReviewDraft): String {
    val enc = Base64.getUrlEncoder().withoutPadding()
    fun b64(value: String): String = enc.encodeToString(value.toByteArray(Charsets.UTF_8))
    return listOf(
            draft.id,
            b64(draft.bookId),
            draft.rating.toString(),
            b64(draft.title),
            b64(draft.body),
            if (draft.spoilers) "1" else "0",
            draft.timestamp.toString(),
            draft.remoteId?.let(::b64) ?: "",
            b64(draft.status.apiValue),
            b64(draft.moderationNote),
        )
        .joinToString("|")
}

internal fun decodeDraft(value: String): ReviewDraft? {
    val parts = value.split("|")
    if (parts.size != 10) return null
    val dec = Base64.getUrlDecoder()
    fun text(part: String): String? =
        runCatching { if (part.isEmpty()) "" else String(dec.decode(part), Charsets.UTF_8) }
            .getOrNull()
    return runCatching {
            val bookId = text(parts[1]) ?: return null
            val title = text(parts[3]) ?: return null
            val body = text(parts[4]) ?: return null
            val remoteId = text(parts[7])?.takeIf { it.isNotEmpty() }
            val status = ReviewStatus.fromApi(text(parts[8]) ?: "local")
            val note = text(parts[9]) ?: ""
            ReviewDraft(
                bookId = bookId,
                rating = parts[2].toInt().coerceIn(0, 100),
                title = title,
                body = body,
                spoilers = parts[5] == "1",
                timestamp = parts[6].toLong(),
                id = parts[0],
                remoteId = remoteId,
                status = status,
                moderationNote = note,
            )
        }
        .getOrNull()
}
