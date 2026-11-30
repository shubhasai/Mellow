package com.olyxit.mellow.shared.ai

import kotlinx.serialization.Serializable

/** Which logs a "show my logs" question asks for. */
@Serializable
enum class LogRange { TODAY, YESTERDAY, WEEK, RECENT, MONTH }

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
        val asked = LOGS.any { it in text } ||
            (LOG_WORD.containsMatchIn(text) && SHOW_WORD.containsMatchIn(text)) ||
            (Regex("\\ball my\\b").containsMatchIn(text) && Regex("\\b(entries|history)\\b").containsMatchIn(text))
        if (!asked) return null
        return when {
            "today" in text -> LogRange.TODAY
            "yesterday" in text -> LogRange.YESTERDAY
            Regex("\\bweek").containsMatchIn(text) || "7 days" in text || "seven days" in text -> LogRange.WEEK
            Regex("\\bmonth").containsMatchIn(text) -> LogRange.MONTH
            else -> LogRange.RECENT
        }
    }

    /**
     * A question about how much, on something: "where have I spent", "how much did I run this
     * week", "total steps this week". Returns the range asked for, this month when none is said.
     * Null for anything else, including a log such as "I spent 40 on lunch".
     */
    fun amountRequest(message: String): LogRange? {
        val text = normalise(message).replace("?", "")
        if (text.isEmpty() || isInstruction(text)) return null
        if (AMOUNT_PATTERNS.none { it.containsMatchIn(text) }) return null
        return when {
            "today" in text -> LogRange.TODAY
            "yesterday" in text -> LogRange.YESTERDAY
            Regex("\\bweek").containsMatchIn(text) || "7 days" in text -> LogRange.WEEK
            else -> LogRange.MONTH
        }
    }

    /** The words of an amount question that can name what it is about ("spent", "steps", "run"). */
    fun amountSubject(message: String): String? {
        val words = normalise(message).replace("?", "").split(' ')
            .filter { it.isNotEmpty() && it !in FILLER && it !in AMOUNT_STOP && it.none(Char::isDigit) }
        return words.joinToString(" ").takeIf { it.isNotEmpty() }
    }

    private val AMOUNT_PATTERNS = listOf(
        Regex("\\bwhere\\b.*\\b(spen|paid|pay|bought)"),
        Regex("\\bwhat (have|did|do) i (spend|spent|pay|paid|buy|bought) (on|for)\\b"),
        Regex("\\bwhat (have|did) i (spend|spent|pay|paid)\\b"),
        Regex("\\bhow (much|many|far|long)\\b.*\\b(have|did|do) i\\b"),
        Regex("\\bhow (much|many)\\b.*\\b(spent|spend|spending|paid)\\b"),
        Regex("^(what is |what's |whats |show |tell me )?(me )?(my |the )?total\\b"),
        Regex("\\bin total\\b"),
        Regex("\\b(spent|spending|spend) (so far|this (week|month)|today)\\b")
    )
    private val AMOUNT_STOP = setOf(
        "where", "have", "has", "did", "do", "i", "i've", "how", "much", "many", "far", "long", "total", "in", "this", "that",
        "week", "month", "today", "yesterday", "tell", "me", "what", "whats", "what's", "is", "was", "on", "for", "the", "my", "so",
        "a", "an", "of", "show", "been", "all", "it", "time", "days", "last", "put", "altogether", "overall", "can", "could", "you", "done", "doing", "get", "got", "make", "made", "up", "to"
    )

    /** "Show me all logs": lift the usual cap. */
    fun wantsAll(message: String): Boolean = Regex("\\ball\\b|\\bevery\\b").containsMatchIn(normalise(message))

    /**
     * The X in "logs for my X", "show my X logs" or "what did I log for X", or null when the
     * request names nothing in particular.
     */
    fun logsSubject(message: String): String? {
        val text = normalise(message).replace("?", "").trim()
        val found = SUBJECT_AFTER.find(text)?.groupValues?.get(1) ?: SUBJECT_BEFORE.find(text)?.groupValues?.get(1) ?: return null
        var subject = " $found "
        RANGE_WORDS.forEach { subject = subject.replace(" $it ", " ") }
        val words = subject.trim().split(' ').filter { it.isNotEmpty() }.dropWhile { it in SUBJECT_LEADS }
        val core = words.joinToString(" ").trim()
        return core.takeIf { it.isNotEmpty() && it !in SUBJECT_STOP && words.size <= 4 }
    }

    /**
     * A message that is only a logging verb ("I spent", "I took", "log"): nothing to act on yet.
     * Returns that verb, or null when the message says anything more.
     */
    fun bareLogVerb(message: String): String? {
        val text = normalise(message).replace("?", "")
        if (text.any { it.isDigit() }) return null
        val words = text.split(' ').filter { it.isNotEmpty() && it !in FILLER && it !in BARE_FILLER }
        return words.singleOrNull()?.takeIf { it in LOG_VERBS }
    }

    /** True for a verb about money, so the follow-up question can ask "how much, and on what". */
    fun isMoneyVerb(verb: String): Boolean = verb in setOf("spent", "spend", "paid", "pay", "bought", "buy")

    private val LOG_WORD = Regex("\\b(logs|log entries|entries|logged)\\b")
    private val SHOW_WORD = Regex("\\b(show|tell|list|see|view|give|what|all|display|read|check)\\b")
    private val SUBJECT_AFTER = Regex("\\b(?:logs?|entries|history|logged)\\s+(?:for|of|on|about)\\s+(.+)$")
    private val SUBJECT_BEFORE = Regex("\\b(?:show|list|see|view|all|check)\\s+(?:me\\s+)?(?:all\\s+)?(?:of\\s+)?(?:my\\s+)?(.+?)\\s+(?:logs|entries|history)\\b")
    private val RANGE_WORDS = listOf("today", "yesterday", "this week", "this month", "last week", "last month", "so far", "please", "recently", "lately", "week", "month")
    private val SUBJECT_LEADS = setOf("my", "the", "all", "of", "me", "your")
    private val SUBJECT_STOP = setOf("all", "my", "the", "me", "recent", "latest", "last", "everything", "them", "it", "today", "you")
    private val LOG_VERBS = setOf(
        "spent", "spend", "paid", "pay", "bought", "did", "done", "took", "take", "taken", "ran", "run", "walked", "ate", "drank",
        "read", "logged", "log", "add", "finished", "completed", "had", "made", "practiced", "practised", "worked", "slept", "studied"
    )
    private val BARE_FILLER = setOf("i", "i've", "ive", "have", "has", "just", "already", "some", "something", "it", "a", "bit", "also", "too", "again", "today")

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
