package com.olyxit.mellow.shared.model

/** The rooms a scene can be. The UI has one picture set for each. */
enum class SceneKind { HOME, GYM, BEDROOM, OFFICE, OUTDOOR, CLUB }

/**
 * The rules that pick the room for a task and for Home right now. No model is asked: the room
 * comes from where a task's numbers come from, then from the words in its tags and title.
 */
object ScenePicker {

    /**
     * The room for [target]: its own if it says one, else the nearest parent's that does
     * ([parentOf] looks a target up by id), else [SceneKind.HOME].
     */
    fun forTarget(target: Target?, parentOf: (String) -> Target?): SceneKind {
        var t = target
        var guard = 0
        while (t != null && guard++ < 8) {
            ownScene(t)?.let { return it }
            t = t.parentId?.let(parentOf)
        }
        return SceneKind.HOME
    }

    /**
     * The room Home shows right now: the room of the [next] task when it has one of its own,
     * else the bedroom at night ([MiloMood.isNight]) and the living room by day.
     */
    fun forNow(next: Target?, hour: Int, parentOf: (String) -> Target?): SceneKind {
        val fromTask = next?.let { forTarget(it, parentOf) }?.takeIf { it != SceneKind.HOME }
        return fromTask ?: if (MiloMood.isNight(hour)) SceneKind.BEDROOM else SceneKind.HOME
    }

    /** The room [t] itself points at, or null when it says nothing. */
    private fun ownScene(t: Target): SceneKind? {
        when (t.dataSource) {
            DataSource.HEALTH_SLEEP, DataSource.HEALTH_MINDFUL -> return SceneKind.BEDROOM
            DataSource.HEALTH_STEPS, DataSource.HEALTH_DISTANCE -> return SceneKind.OUTDOOR
            DataSource.HEALTH_EXERCISE_MINS, DataSource.HEALTH_CALORIES -> return SceneKind.GYM
            else -> Unit
        }
        val text = (t.tags + t.title).joinToString(" ").lowercase()
        val words = text.split(NOT_A_LETTER).filter { it.isNotEmpty() }
        return ROOMS.firstOrNull { (_, keys) -> keys.any { key -> matches(key, text, words) } }?.first
    }

    private val NOT_A_LETTER = Regex("[^\\p{L}]+")

    /** Endings a key may carry and still be the same word: "run" is also "runs" and "running". */
    private val ENDINGS = setOf("s", "es", "ed", "er", "ers", "ing", "ning", "ner", "ners", "ting", "time", "room")

    /**
     * Whole words only, so "run" is not found in "brunch" nor "read" in "bread" or "ready". A key
     * with a space is a phrase; a key ending in "*" is a stem ("meditat*": meditate, meditation).
     */
    private fun matches(key: String, text: String, words: List<String>): Boolean = when {
        ' ' in key -> Regex("(^|[^\\p{L}])" + Regex.escape(key) + "($|[^\\p{L}])").containsMatchIn(text)
        key.endsWith("*") -> words.any { it.startsWith(key.dropLast(1)) }
        else -> words.any { it == key || (it.startsWith(key) && it.removePrefix(key) in ENDINGS) }
    }

    // In order: the first room with a matching word wins.
    private val ROOMS: List<Pair<SceneKind, List<String>>> = listOf(
        SceneKind.BEDROOM to listOf("sleep", "bed", "nap", "wind down", "meditat*", "mindful*"),
        SceneKind.GYM to listOf("gym", "fitness", "workout", "lift", "exercise", "yoga", "stretch", "pushup", "push up", "squat", "plank", "bench", "deadlift", "pull day", "push day", "leg day"),
        SceneKind.OUTDOOR to listOf("walk", "run", "jog", "steps", "cycle", "cycling", "bike", "hike", "swim", "outdoor*", "outside"),
        SceneKind.OFFICE to listOf("study", "work", "career", "finance", "budget", "bill", "learn", "read", "code", "coding", "write", "writing", "email", "meeting", "office", "homework", "course", "savings", "invest"),
        SceneKind.CLUB to listOf("social", "friend", "family", "party", "music", "club", "call mom", "call dad", "date night", "hang out")
    )
}
