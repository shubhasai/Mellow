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
        // "How many tasks do I have left" asks what is left today, not for a sum.
        if (TASK_WORD.containsMatchIn(text) && (LEFT_STRONG.containsMatchIn(text) || LEFT_WEAK.containsMatchIn(text))) return null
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

    /**
     * A question about what is still to do today: "what's left", "anything pending", "my tasks
     * for today?", "show my task", "what do I have today", and the romanised Hindi people type
     * ("kuch bacha hai", "aaj kya karna hai", "kya baaki hai", "aaj ka kaam"). False for a log, a
     * change, a statement ("I finished my tasks"), and anything the logs, amount or review
     * questions already cover. When unsure it is false, and the model answers as before.
     */
    fun leftTodayRequest(message: String): Boolean {
        val text = normalise(message).replace("?", " ").trim().replace(Regex("\\s+"), " ")
        if (text.isEmpty() || isInstruction(text)) return false
        if (logsRequest(message) != null || amountRequest(message) != null || matches(message)) return false
        val words = meaningful(text)
        if (words.isEmpty() || words.size > 12) return false
        val asked = '?' in message || TODAY_QUESTION.containsMatchIn(text)
        // "I finished my tasks", "I still have two left": telling, not asking.
        if (words.first() in STATEMENT_STARTS && !asked) return false
        if (words.any { it in CHANGE_WORDS } || "how much" in text || words.any { it in LogSubjects.MONEY_WORDS }) return false
        // "When is it due", "why is it pending", "how many days left": some other question.
        if (words.any { it in OTHER_QUESTIONS } || ("how" in words && "how many" !in text)) return false
        val today = TODAY_WORD.containsMatchIn(text)
        val task = TASK_WORD.containsMatchIn(text)
        return when {
            LEFT_STRONG.containsMatchIn(text) || TO_DO_HINDI.containsMatchIn(text) -> today || task || asked
            LEFT_WEAK.containsMatchIn(text) -> asked && words.none { it in SPAN_WORDS } && (today || task || words.size <= 5)
            WHATS_ON.containsMatchIn(text) -> today
            // A plain "my tasks for today?", "show my task", "aaj ka kaam".
            task -> (today || MY.containsMatchIn(text)) && (asked || words.size <= 5) &&
                words.size <= 7 && words.none { it in ADVICE_WORDS }
            else -> false
        }
    }

    private val TODAY_WORD = Regex("\\b(today|todays|today's|tonight|aaj|abhi)\\b")
    private val TASK_WORD = Regex("\\b(tasks?|todos?|to dos?|chores|agenda|plans?|schedule|kaam|kam)\\b")
    private val MY = Regex("\\b(my|mere|mera|meri)\\b")
    /** Words that mean still to do, whatever else the question says. */
    private val LEFT_STRONG = Regex(
        "\\b(pending|remaining|outstanding|unfinished|undone|incomplete|not done|not yet done|yet to do|still to do|" +
            "still have to|still need to|bacha|bachaa|bache|bachi|baki|baaki|baqi|bakee)\\b"
    )
    /** "Karna hai": has to be done. */
    private val TO_DO_HINDI = Regex("\\b(karna|karne|krna|krne) (hai|he|h|hain)\\b")
    /** Words that mean still to do only in a question about today or tasks ("turn left" is not one). */
    private val LEFT_WEAK = Regex("\\b(left|due|remain|remains|to do|todo|have to do|need to do|got to do)\\b")
    private val WHATS_ON = Regex("\\b(what|whats|what's)( is)? on\\b|\\b(what|whats|what's) (do i have|have i got|i have|i got)\\b")
    private val TODAY_QUESTION = Regex(
        "\\b(what|whats|what's|which|anything|any|show|tell|list|give|see|check|how many|is there|are there|" +
            "kya|kuch|kitna|kitne|kaun|kaunsa|konsa|batao|bata|dikhao|dikha)\\b"
    )
    private val STATEMENT_STARTS = setOf("i", "i've", "ive", "im", "i'm", "we", "mujhe", "maine", "mai", "main")
    /** A change named anywhere, as Hinglish puts the verb late ("aaj gym add karna hai"). */
    private val CHANGE_WORDS = setOf("add", "create", "delete", "remove", "mark", "tick", "rename", "kardo", "karo", "daalo", "dalo", "likho", "hatao")
    private val OTHER_QUESTIONS = setOf("when", "where", "why", "kab", "kyun", "kyu")
    private val SPAN_WORDS = setOf("day", "days", "week", "weeks", "month", "months", "hour", "hours", "minutes", "until", "till")
    private val ADVICE_WORDS = setOf("how", "why", "should", "could", "would", "best", "way", "help", "idea", "ideas", "tips", "organize", "organise")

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

    /**
     * A request to build a plan of several steps: "build me a plan for …", "make a 13-week
     * interview plan", "13-week plan, 14 questions a week", "I need a study plan", "plan for my
     * exams", or the "Build a plan with Milo" row's own words typed in. Plan Builder's job, not
     * the small model's. Conservative: a single task ("remind me to …", "add a habit to …"), a
     * statement ("I plan to go to the gym today", "I finished my study plan") and a question about
     * a plan that exists ("what's the plan today", "show my 13 week plan") are not.
     */
    fun planRequest(message: String): Boolean {
        val text = normalise(message).replace("?", " ").replace(Regex("\\s+"), " ").trim()
        if (text.isEmpty()) return false
        val words = meaningful(text)
        val core = words.joinToString(" ")
        if (core.startsWith("build a plan with milo")) return true
        if (PLAN_BUILD.containsMatchIn(text) || PLAN_WANT.containsMatchIn(text)) return true
        // What follows only names a plan, so a question about one or a statement is not a request.
        val first = words.firstOrNull() ?: return false
        if (first in PLAN_QUESTION_STARTS || first in STATEMENT_STARTS || first in setOf("my", "our")) return false
        if (Regex("^(a |me a |new |a new )?plan (for|to) ").containsMatchIn("$core ")) return true
        return PLAN_SPAN.containsMatchIn(text) || PLAN_KIND.containsMatchIn(text)
    }

    private const val PLAN_NOUN = "(plan|plans|program|programme|roadmap|routine)"
    /** Words between a build verb and the plan that point at one that exists ("make the plan shorter"). */
    private const val PLAN_GAP = "(?:(?!(?:the|my|this|that|your|our|it|its) )[\\p{L}\\p{N}']+ ){0,4}?"

    /** "Build me a plan", "make a 12 week reading plan", "draft a new routine", "come up with a plan". */
    private val PLAN_BUILD = Regex(
        "\\b(build|make|create|draft|design|write|prepare|generate|put together|come up with|set up|give) " +
            "(me |us )?(a |an |some |a new |new )$PLAN_GAP$PLAN_NOUN\\b"
    )

    /** "I need a plan for …", "we'd like a study plan". */
    private val PLAN_WANT = Regex("\\b(need|want|would like|d like) (a |an |some |a new |new )$PLAN_GAP$PLAN_NOUN (for|to)\\b|" +
        "\\b(need|want|would like|d like) (a |an |a new |new )$PLAN_GAP$PLAN_NOUN$")

    /** "13 week interview plan", "a 30 day programme": a plan that runs for a span. */
    private val PLAN_SPAN = Regex(
        "\\b(\\d+|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve) (week|month|day|wk)s? " +
            "([\\p{L}\\p{N}']+ ){0,3}?(plan|program|programme|schedule|roadmap|routine)\\b"
    )

    /** "Study plan", "training programme": kinds of plan named by what they are for, in general words. */
    private val PLAN_KIND = Regex("\\b(study|training|learning|practice|revision) (plan|program|programme|schedule|roadmap)\\b")

    private val PLAN_QUESTION_STARTS = setOf(
        "what", "whats", "what's", "which", "when", "where", "why", "who", "how", "is", "are", "was", "were", "do", "does",
        "did", "show", "tell", "list", "see", "check", "open", "view", "delete", "remove", "pause", "skip", "rename", "change",
        "edit", "update", "move", "archive", "resume", "log", "mark", "tick", "finished", "done", "completed", "kya", "mera", "meri"
    )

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
