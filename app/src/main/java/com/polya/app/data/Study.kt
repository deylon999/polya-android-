package com.polya.app.data

enum class StudyGrade(val label: String) {
    AGAIN("Не помню"),
    HARD("С трудом"),
    GOOD("Помню"),
    EASY("Легко"),
}

data class StudyProgress(
    val key: String,
    val level: Int = 0,
    val dueAt: Long = 0,
    val attempts: Int = 0,
)

data class StudySession(
    val keys: List<String>,
    val index: Int = 0,
    val remembered: Int = 0,
    val difficult: Int = 0,
    val id: String = java.util.UUID.randomUUID().toString(),
) {
    val currentKey
        get() = keys.getOrNull(index)

    val completed
        get() = index >= keys.size
}

private const val DAY = 86_400_000L
private val intervals = longArrayOf(1, 3, 7, 14, 30, 60)

fun nextStudy(previous: StudyProgress, grade: StudyGrade, now: Long): StudyProgress {
    val level =
        when (grade) {
            StudyGrade.AGAIN -> 0
            StudyGrade.HARD -> (previous.level - 1).coerceAtLeast(0)
            StudyGrade.GOOD -> (previous.level + 1).coerceAtMost(intervals.size)
            StudyGrade.EASY -> (previous.level + 2).coerceAtMost(intervals.size)
        }
    val delay =
        when (grade) {
            StudyGrade.AGAIN -> 10 * 60_000L
            StudyGrade.HARD -> DAY
            else -> intervals[(level - 1).coerceIn(0, intervals.lastIndex)] * DAY
        }
    return previous.copy(level = level, dueAt = now + delay, attempts = previous.attempts + 1)
}

fun dueStudy(words: List<Word>, progress: Map<String, StudyProgress>, now: Long): List<Word> =
    words
        .filter { (progress[it.key]?.dueAt ?: 0L) <= now }
        .sortedWith(compareBy({ progress[it.key]?.dueAt ?: 0L }, { it.key }))
