package com.olyxit.mellow.shared.ai

import kotlinx.serialization.Serializable

/** Which logs a "show my logs" question asks for. */
@Serializable
enum class LogRange { TODAY, YESTERDAY, WEEK, RECENT }

/** A short follow-up to a look-back answer. */
enum class FollowUp {
    /** "More details", "what else": the findings not shown yet. */
    MORE,

    /** "Every task", "all of them": a line on each tracked item. */
    ALL
}

/**
 * Tells a request to look back ("how am I doing?", "what do you notice?", "your findings") or to
 * see the logs ("show my logs") from everything else. A plain question about today, a log or a
 * change is neither. Loose grammar and chat spelling ("can u tell my logs") are expected.
 */
object ReviewQuestion {

    /** Phrases that ask for a review whatever else the message says. */
    private val STRONG = listOf(
        "how am i doing", "how i'm doing", "how im doing", "how i am doing", "how have i been", "how did i do",
        "how is it going", "how's it going", "hows it going", "how are things", "how is everything",
        "how was my", "how is my", "how's my", "hows my", "how are my", "how did my", "how productive", "how good was",
        "what do you notice", "what have you noticed", "what did you notice", "notice anything", "noticed anything",
        "any pattern", "see a pattern", "see any pattern", "spot any", "what stands out",
        "what did you find", "what have you found", "what you found", "your findings", "the findings", "any findings",
        "your insights", "any insights",
        "how can i improve", "how do i improve", "how could i improve", "how to improve", "suggest an improvement",
        "any suggestion", "any advice", "any tips", "any ideas", "what would you suggest", "what do you suggest",
        "what do you recommend", "what would you recommend",
        "why do i keep", "why do i always", "why do i miss", "why am i missing", "why do i skip", "why can't i", "why cant i",
        "keep missing", "keep skipping", "keep forgetting",
        "review my", "review how", "recap", "summary of my", "summarize my", "summarise my", "overview of my",
        "am i on track", "am i behind", "am i ahead",
        "what should i change", "what should i focus", "what can i do better", "where can i do better",
        "give me feedback"
    )

    /** Words that ask for a review only when the message is not itself an instruction. */
    private val WEAK = listOf(
        "suggest", "advice", "advise", "improve", "tips", "pattern", "progress", "struggling", "better at",
        "insight", "finding", "feedback", "look back", "on track", "my week", "my month", "review",
        "productive", "summary", "summari", "overview", "report"
    )

    /** A message that opens with one of these is a log or a change, not a review. */
    private val INSTRUCTION_STARTS = setOf(
        "log", "add", "create", "make", "build", "set", "change", "delete", "remove", "move", "skip", "pause", "resume",
        "archive", "rename", "mark", "tick", "update", "edit", "write", "note", "spent", "paid", "did", "done", "took",
        "had", "finished", "completed", "plan", "start", "stop", "remind", "schedule", "undo"
    )

    /** Openers that say nothing about what is asked: "hey milo, please can you …". */
    private val FILLER = setOf("hey", "hi", "hello", "milo", "please", "ok", "okay", "so", "and", "now", "then", "can", "could", "would", "you", "pls")

    private val LOGS = listOf(
        "my logs", "my log", "show logs", "show the logs", "tell logs", "list logs", "list my", "recent logs", "latest logs",
        "last logs", "log history", "what did i log", "what have i logged", "what i logged", "what i've logged",
        "what did i track", "what have i tracked", "logged today", "logged yesterday", "logged this week", "my entries"
    )

    private val MORE = listOf(
        "more details", "more detail", "more info", "tell me more", "go on", "what else", "anything else", "something else",
        "elaborate", "expand on", "in detail", "more please", "say more", "keep going", "the rest of", "show more", "more findings"
    )
    private val MORE_EXACT = setOf("more", "details", "continue", "and", "and?", "next", "else")

    private val ALL = listOf(
        "every task", "every target", "every item", "every one", "all of them", "all tasks", "all targets", "all items",
        "all my", "each task", "each one", "each of them", "each target", "everything", "for all", "about all", "the whole list"
    )
    private val ALL_EXACT = setOf("all", "each", "every")

    fun matches(message: String): Boolean {
        val text = normalise(message)
        if (text.isEmpty() || logsRequest(message) != null) return false
        if (STRONG.any { it in text }) return true
        if (isInstruction(text)) return false
        return WEAK.any { Regex("\\b${Regex.escape(it)}").containsMatchIn(text) }
    }

    /** The range of logs asked for, or null when the message is not asking to see logs. */
    fun logsRequest(message: String): LogRange? {
        val text = normalise(message)
        if (text.isEmpty() || isInstruction(text, allowLog = true)) return null
        if (LOGS.none { it in text }) return null
        return when {
            "today" in text -> LogRange.TODAY
            "yesterday" in text -> LogRange.YESTERDAY
            Regex("\\bweek").containsMatchIn(text) || "7 days" in text || "seven days" in text -> LogRange.WEEK
            else -> LogRange.RECENT
        }
    }

    /**
     * A short follow-up that only makes sense after a look-back answer. Null for anything longer
     * or anything that is an instruction.
     */
    fun followUp(message: String): FollowUp? {
        val text = normalise(message)
        if (text.isEmpty() || isInstruction(text)) return null
        val words = meaningful(text)
        if (words.size > 8) return null
        val core = words.joinToString(" ")
        return when {
            ALL.any { it in text } || core in ALL_EXACT -> FollowUp.ALL
            MORE.any { it in text } || core in MORE_EXACT -> FollowUp.MORE
            else -> null
        }
    }

    /** True when the message, past greetings, opens with a change or log verb. */
    internal fun isInstruction(text: String, allowLog: Boolean = false): Boolean {
        val first = meaningful(text).firstOrNull() ?: return false
        if (allowLog && first == "log") return false
        return first in INSTRUCTION_STARTS
    }

    private fun meaningful(text: String): List<String> =
        text.split(' ').filter { it.isNotEmpty() }.dropWhile { it in FILLER }

    /** Lower case, plain apostrophes, no punctuation, and chat spellings ("u", "ur") written out. */
    internal fun normalise(message: String): String {
        val plain = message.lowercase().replace('’', '\'').replace('‘', '\'')
            .replace(Regex("[^\\p{L}\\p{N}'? ]"), " ")
        return plain.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { word ->
            when (word) {
                "u" -> "you"
                "ur" -> "your"
                "r" -> "are"
                "plz", "pls" -> "please"
                "wat", "wht" -> "what"
                "hw" -> "how"
                else -> word
            }
        }
    }
}
