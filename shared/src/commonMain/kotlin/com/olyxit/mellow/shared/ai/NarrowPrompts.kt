package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.engine.TodayPlan
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.model.Units
import com.olyxit.mellow.shared.engine.InsightEngine
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus

/**
 * What a message is for, as the router reads it. Turns that go to a small on-device model are
 * split by this first, so each one gets a short prompt with only what that job needs.
 */
enum class TurnIntent {
    /** Greetings, thanks, questions about Milo, anything unclear. Nothing can change. */
    CHAT,

    /** A question about the user's own tasks, answered from facts worked out here. Nothing can change. */
    ASK,

    /** The user did something: ADD_LOG only. */
    LOG,

    /** Something new to track: CREATE_TARGET only. */
    NEW,

    /** A change to a task or an earlier log. */
    EDIT;

    companion object {
        /**
         * The router's answer: its first word, when that is one of the five. Anything else is
         * CHAT, the one path on which nothing can be changed.
         */
        fun parse(text: String): TurnIntent {
            val first = Regex("[A-Za-z]+").find(text.trim().trimStart('"', '\'', '*', '`'))?.value?.uppercase()
            return entries.firstOrNull { it.name == first } ?: CHAT
        }
    }
}

/** The language a reply should be in, read from the message. */
internal enum class ReplyLanguage(val hint: String) {
    ENGLISH("Reply in English."),
    HINGLISH("Reply in Hinglish: Hindi words in Latin letters, like the message."),
    HINDI("Reply in Hindi, in Devanagari like the message.");

    companion object {
        /** Common Hindi words typed in Latin letters; none of them is also a common English word. */
        private val HINGLISH_WORDS = setOf(
            "hai", "hain", "kya", "kar", "karo", "karna", "karne", "sakte", "sakta", "sakti", "mein", "mai", "kaun", "tum",
            "aap", "nahi", "nahin", "aaj", "kal", "yeh", "ye", "woh", "baat", "bacha", "baki", "baaki", "kuch", "kuchh",
            "raha", "rahi", "rahe", "hoon", "hun", "mujhe", "maine", "mera", "meri", "mere", "liya", "kitna", "kitne", "kitni",
            "hua", "hue", "hui", "bhi", "abhi", "kab", "kaise", "kyun", "kyu", "batao", "bata", "dikhao", "chahiye", "gaya",
            "gayi", "wala", "wali", "kaam", "ho", "tha", "thi", "lekin", "aur", "accha", "acha", "theek", "thik", "haan", "nahi"
        )

        fun of(message: String): ReplyLanguage {
            if (message.any { it in 'ऀ'..'ॿ' }) return HINDI
            val words = message.lowercase().split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
            // Asked to speak Hindi, in English: answer in Hindi as it is typed here, in Latin letters.
            if ("hindi" in words || words.any { it in HINGLISH_WORDS }) return HINGLISH
            return ENGLISH
        }
    }
}

/**
 * The short prompts the on-device pipeline uses, one per job ([TurnIntent]). Each carries only
 * what that job needs; a small model then has far less to get wrong than with the one big
 * prompt, and answers about twice as fast. Wording was tuned against Apple's on-device model.
 */
object NarrowPrompts {

    /** One word back. Plain text. */
    fun router(message: String): String = ROUTER.replace("{{MSG}}", message.trim().replace('"', '\''))

    private val ROUTER = """
        Classify a message sent to a habit and task tracker. Answer with one word only: CHAT, ASK, LOG, NEW or EDIT.
        CHAT - a greeting, goodbye, thanks, small talk, a question about the assistant itself, or anything unclear or garbled
        ASK - a question about the user's own tasks, progress, spending, logs or schedule. A question never changes anything.
        LOG - the user says they did, took, spent, ate, drank, finished or measured something
        NEW - the user asks for a new task, habit, goal, plan or reminder to be added
        EDIT - the user asks to change, rename, reschedule, skip, pause, archive or delete an existing task, write a note on it, or correct an earlier log
        The message may be in English, Hindi or Hinglish. When unsure, answer CHAT.
        Examples:
        "hello" -> CHAT
        "good morning" -> CHAT
        "what can you do" -> CHAT
        "asdf ok hmm" -> CHAT
        "how much did I spend today" -> ASK
        "did I do my workout" -> ASK
        "kitne steps hue aaj" -> ASK
        "is hafte kitna kharcha hua" -> ASK
        "ran 5 km" -> LOG
        "paid 300 for groceries" -> LOG
        "maine paani pi liya" -> LOG
        "start tracking my water intake" -> NEW
        "roz 10 minute padhna hai, add kar do" -> NEW
        "pause my running goal" -> EDIT
        "it was 30 not 20" -> EDIT
        Message: "{{MSG}}"
        Answer:
    """.trimIndent()

    /** A reply only: no task list, no actions. Plain text. */
    fun chat(message: String): String = CHAT
        .replace("{{LANG}}", ReplyLanguage.of(message).hint)
        .replace("{{MSG}}", message.trim())

    /**
     * Examples instead of rules: with "if they ask who you are, say you are Milo" a small model
     * introduced itself in reply to anything, and "say you are welcome" came back as "I am welcome".
     */
    private val CHAT = """
        You are Milo, a calm assistant in Mellow, an app for habits, tasks and spending. Milo can log what the user did, tell them what is left today, and add or change their tasks.
        Write a short, kind reply to the user's message, one or two sentences, that answers only what the message says. {{LANG}} No emoji. No exclamation marks. Never say you logged or changed anything.
        Examples of good replies:
        "hi" -> "Hello. What would you like to do today?"
        "thanks" -> "You're welcome."
        "bye" -> "Take care. See you soon."
        "I had a long day" -> "That sounds tiring. I hope you can rest this evening."
        "what can you do" -> "I can log what you did, tell you what is left today, and add or change your tasks."
        "who are you" or "who made you" -> "I'm Milo, the assistant in Mellow."
        "asdf" -> "I didn't catch that. You could say something like spent 40 on lunch."
        Message: "{{MSG}}"
        Reply:
    """.trimIndent()

    /** An answer from [facts] only. Plain text. */
    fun ask(facts: AskFacts, message: String): String = ASK
        .replace("{{LANG}}", ReplyLanguage.of(message).hint)
        .replace("{{FACTS}}", facts.lines.joinToString("\n") { "- $it" })
        .replace("{{MSG}}", message.trim())

    private val ASK = """
        You are Milo, a calm assistant in a habit and task tracker. Answer the user's question using only the facts below.
        - Copy names, numbers and times exactly as the facts write them. Never add a task, number or time that is not in the facts.
        - Anything under "Still to do today" is not done yet. Say something is done only when the facts say so.
        - If the facts do not answer the question, say you cannot tell from today's tasks.
        - One or two short sentences. {{LANG}} No emoji, no exclamation marks.
        Facts:
        {{FACTS}}
        Question: {{MSG}}
        Answer:
    """.trimIndent()

    /** Only ADD_LOG, with a short list of tasks that can take a log. JSON in Milo's usual shape. */
    fun log(evaluator: TargetEvaluator, today: LocalDate, message: String, scopeTargetId: String? = null): BuiltPrompt {
        val candidates = LogCandidates.pick(evaluator, today, message, scopeTargetId)
        val aliases = LinkedHashMap<String, String>()
        val lines = candidates.map { t ->
            val base = PromptBuilder.slug(t.title) ?: "t${aliases.size + 1}"
            var alias = base
            var n = 2
            while (alias in aliases) alias = "${base}_${n++}"
            aliases[alias] = t.id
            LogCandidates.line(evaluator, t, alias)
        }
        val text = LOG
            .replace("{{TASKS}}", if (lines.isEmpty()) "(none)" else lines.joinToString("\n"))
            .replace("{{MSG}}", message.trim())
        return BuiltPrompt(text, aliases, emptyMap(), PromptBuilder.estimateTokens(text), trimmed = false)
    }

    private val LOG = """
        You are Milo, a calm assistant in a habit and task tracker. The user is telling you what they did. Turn it into log entries.
        Reply with one JSON object: {"mentions":[...],"actions":[...],"reply":"..."}
        - "mentions": one short phrase, in the user's words, for each separate thing the user did.
        - "actions": one for each mention that fits a task in the list, in the same order: {"type":"ADD_LOG","ref":"<alias>"} plus only these, and only when the user said them:
          "value": the number the user said for it, such as 40 for "spent 40" or 3 for "read 3 chapters"
          "slot": "HH:mm", only for a task that has times in its last column, and only a time the user said
          "dayOffset": -1 when the user said yesterday
          "metrics": for one set of an exercise with a weight and reps, [{"key":"weight_kg","value":...},{"key":"reps","value":...}]
        - "ref" must be an alias from the first column, copied exactly. Pick the task whose title best fits the meaning of the mention: a meal goes on food, a taxi on transport. If no task fits, add no action for that mention.
        - "reply": one short sentence saying what was logged.

        Tasks (alias | title | unit | times):
        {{TASKS}}

        Example: with "groceries | Groceries | ${'$'}" and "vitamin_c | Vitamin C | doses | 09:00,21:00" listed, "spent 20 at the supermarket and took my 9pm vitamin c" gives {"mentions":["spent 20 at the supermarket","took 9pm vitamin c"],"actions":[{"type":"ADD_LOG","ref":"groceries","value":20},{"type":"ADD_LOG","ref":"vitamin_c","slot":"21:00"}],"reply":"Logged both."}
        Example: "fed the cat" gives {"mentions":["fed the cat"],"actions":[],"reply":"No task matches feeding the cat."}

        User: {{MSG}}
        JSON:
    """.trimIndent()

    /** The instructions for a NEW turn: only CREATE_TARGET. The list and message follow, as in [PromptBuilder]. */
    internal val NEW_INSTRUCTIONS = """
        You are Milo, the calm assistant inside the Mellow tracker. The user wants something new added. Reply with ONE JSON object and nothing else:
        {"mentions":[...],"actions":[...],"reply":"..."}
        - "mentions": one short phrase for each new thing the user asks for.
        - "actions": one CREATE_TARGET for each mention, in the same order.
        - "reply": one short sentence, written last. Only claim what the actions do.
        CREATE_TARGET is {"type":"CREATE_TARGET","draft":{...}} with these draft fields, and only the ones the user gave: ref, parentRef, title, trackingMode, targetValue, overallTargetValue, unit, recurrenceType, interval, daysOfWeek, daysOfMonth, startDayOffset, durationDays, reminderTimes, details
        Rules:
        - title: a short name of one to four words for the thing itself, such as "Water the plants", in the language the user wrote it.
        - Never put a field in the draft unless the user's message gives its value.
        - A new target stands on its own: leave parentRef out unless the user names the listed target it belongs under. durationDays is in days, so 8 weeks is 56.
        - A part, step or subtask of something has parentRef set to the alias of the listed target it goes under. When a target is in focus and the user says "add a part" or "add a subtask" without naming a parent, parentRef is the alias of the target in focus.
        - trackingMode: CHECKLIST (something to tick off), REACH_TARGET (reach a number), REACH_DOWN_TO (bring a number down), STAY_UNDER (a limit). recurrenceType: ONCE, DAILY, WEEKLY, MONTHLY, N_DAYS. daysOfWeek: MONDAY..SUNDAY. reminderTimes: "HH:mm".
        - Example: "remind me to water the plants every evening at 7" gives {"mentions":["water the plants every evening at 7"],"actions":[{"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Water the plants","trackingMode":"CHECKLIST","recurrenceType":"DAILY","reminderTimes":["19:00"]}}],"reply":"Added Water the plants, every day at 7 pm."}
    """.trimIndent()

    /** The instructions for an EDIT turn: every change except logging and creating. */
    internal val EDIT_INSTRUCTIONS = """
        You are Milo, the calm assistant inside the Mellow tracker. The user wants to change an existing task or an earlier log. Reply with ONE JSON object and nothing else:
        {"mentions":[...],"actions":[...],"reply":"..."}
        - "mentions": one short phrase for each change the user asks for.
        - "actions": exactly one action for each mention, in the same order.
        - "reply": one short sentence, written last. Only claim what the actions do.
        Each action is an object with "type" and only the fields it needs:
        - EDIT_LOG, DELETE_LOG: ref, logRef (a log alias such as l1; leave it out for the most recent log), value, notes
        - UPDATE_TARGET: ref, draft {only the fields that change, from: title, trackingMode, targetValue, overallTargetValue, unit, recurrenceType, interval, daysOfWeek, daysOfMonth, durationDays, reminderTimes, details}
        - UPDATE_MARKDOWN: ref, markdown, markdownMode (APPEND or REPLACE)
        - RESCHEDULE: ref, skipDayOffset, moveToDayOffset (0 today, 1 tomorrow, -1 yesterday)
        - SET_STATUS: ref, status (ACTIVE, PAUSED or ARCHIVED)
        - DELETE_TARGET: ref
        Rules:
        - "ref" is always the alias in the first column of the list below, copied exactly. Never make up a "ref". If no listed target fits, add no action and say so in "reply".
        - Never put a field in an action unless the user's message gives its value.
        - Use UPDATE_MARKDOWN only when the user asks to write or change a note.
        - Example: with "reading | Reading | ..." listed, "move reading to tomorrow" gives {"mentions":["move reading to tomorrow"],"actions":[{"type":"RESCHEDULE","ref":"reading","skipDayOffset":0,"moveToDayOffset":1}],"reply":"Moved Reading to tomorrow."}
    """.trimIndent()
}

/** The tasks a LOG turn lists: the ones that can take a log, the ones the message names first. */
internal object LogCandidates {

    const val LIMIT = 25

    fun pick(ev: TargetEvaluator, today: LocalDate, message: String, scopeTargetId: String?): List<Target> {
        val live = ev.targets.filter { it.status == TargetStatus.ACTIVE && it.archivedAt == null }
        val scoped = scopeTargetId?.let(ev::target)
        if (scoped != null) {
            // A chat about one task: that task, or the parts of it that take logs.
            return loggableUnder(ev, scoped).take(LIMIT)
        }
        val named = live.filter { mentions(ev, it, message) }.flatMap { loggableUnder(ev, it) }
        val due = live.filter { t ->
            val e = ev.evaluate(t.id, today)
            (e.isDueOnDate && e.status != PeriodStatus.NOT_DUE) || e.isOverdue
        }.filter { takesLogs(ev, it) && ev.childrenOf(it.id).isEmpty() }
        return (named + due).distinctBy { it.id }.take(LIMIT)
    }

    /** True when the message names the task: its title, a word of it, a tag or its unit. */
    fun mentions(ev: TargetEvaluator, t: Target, message: String): Boolean {
        if (PromptBuilder.namedIn(message, t.title)) return true
        val words = message.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()
        if (words.isEmpty()) return false
        val titleWords = t.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
        if (titleWords.any { w -> words.any { Units.same(it, w) } }) return true
        if (t.unit.isNotBlank() && !Units.isCurrency(t.unit) && words.any { Units.same(it, t.unit) }) return true
        return t.tags.any { tag -> words.any { it.equals(tag, ignoreCase = true) } }
    }

    /** A group done when its parts are done is never logged on directly; its parts are. */
    fun takesLogs(ev: TargetEvaluator, t: Target): Boolean = !countsParts(ev, t)

    private fun countsParts(ev: TargetEvaluator, t: Target): Boolean {
        val kids = ev.childrenOf(t.id)
        return kids.isNotEmpty() &&
            (t.rollupMode ?: if (t.trackingMode == TrackingMode.CHECKLIST) RollupMode.COMPLETED_CHILDREN else RollupMode.SUM_LOGS) ==
            RollupMode.COMPLETED_CHILDREN
    }

    /** [t] itself when it takes logs and has no parts, otherwise its parts that do, deepest first. */
    private fun loggableUnder(ev: TargetEvaluator, t: Target, depth: Int = 0): List<Target> {
        val kids = ev.childrenOf(t.id).filter { it.status == TargetStatus.ACTIVE && it.archivedAt == null }.sortedBy { it.sortOrder }
        if (kids.isEmpty() || depth > 6) return if (takesLogs(ev, t)) listOf(t) else emptyList()
        return kids.flatMap { loggableUnder(ev, it, depth + 1) }
    }

    /** alias | title (in parent) | unit | times. A tick has "tick" for its unit. */
    fun line(ev: TargetEvaluator, t: Target, alias: String): String {
        val parent = t.parentId?.let(ev::target)?.title
        val unit = when {
            t.trackingMode == TrackingMode.CHECKLIST -> "tick"
            t.unit.isNotBlank() -> t.unit.trim()
            else -> "number"
        }
        val parts = mutableListOf(alias, t.title + if (parent != null) " (in $parent)" else "", unit)
        if (t.reminderTimes.isNotEmpty()) parts += t.reminderTimes.sorted().joinToString(",")
        return parts.joinToString(" | ")
    }
}

/** What an ASK turn may be answered from, and the sentence to fall back on. */
data class AskFacts(
    val lines: List<String>,
    /** A correct answer made here from the same facts, used when the model's answer does not hold up. */
    val fallback: String
)

/** Works out the facts for an ASK turn: today's rows, and a line on each task the question names. */
internal object AskFactsBuilder {

    private const val MAX_NAMED = 3
    private const val MAX_LIMITS = 6

    /** "this month", "this week", "today", or "so far" for any other window. */
    private fun period(ev: TargetEvaluator, t: Target, today: LocalDate): String {
        val e = ev.evaluate(t.id, today)
        val len = e.windowStart.daysUntil(e.windowEnd) + 1
        return when {
            len == 1 -> "today"
            len in 6..8 -> "this week"
            len in 27..31 -> "this month"
            else -> "so far"
        }
    }

    private fun used(ev: TargetEvaluator, t: Target, today: LocalDate): String {
        val e = ev.evaluate(t.id, today)
        return "${InsightEngine.amount(e.currentValue ?: 0.0, t.unit)} of ${InsightEngine.amount(e.targetValue ?: 0.0, t.unit)} used"
    }

    fun build(ev: TargetEvaluator, now: LocalDateTime, message: String, scopeTargetId: String?): AskFacts {
        val today = now.date
        val lines = ArrayList<String>()
        lines += "Now: ${now.dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() }} ${today.day} ${month(today)}, " +
            LeftToday.clock("${now.hour.toString().padStart(2, '0')}:${now.minute.toString().padStart(2, '0')}")

        val scoped = scopeTargetId?.let(ev::target)
        val named = if (scoped != null) listOf(scoped) else namedIn(ev, message)
        val namedLines = named.map { describe(ev, it, today) }

        val r = LeftToday.work(ev, today)
        val doneRows = TodayPlan.rows(ev, today).filter { it.counts && it.done }
        // A question about one thing gets the facts about that thing alone: a small model mixes up
        // a long list ("did I take X" answered from someone else's row).
        val general = scoped == null && namedLines.isEmpty()
        if (general) {
            if (r.left.isEmpty()) {
                lines += if (r.due == 0) "Nothing is due today." else "Everything due today is done."
            } else {
                lines += "Still to do today (${r.left.size}): " + r.left.take(LeftToday.CARD_LIMIT).joinToString("; ") { leftText(it) }
            }
            if (doneRows.isEmpty()) lines += "Done today: nothing yet." else {
                lines += "Done today (${doneRows.size}), and nothing else: " + doneRows.take(LeftToday.CARD_LIMIT).joinToString("; ") { row ->
                    row.target.title + (row.slot?.let { " at ${LeftToday.clock(it)}" } ?: "")
                }
            }
        }
        if (general) {
            // Limits are not to-dos, so they are not in the rows above; how much is left of each is.
            val limits = ev.targets.filter { it.trackingMode == TrackingMode.STAY_UNDER && it.status == TargetStatus.ACTIVE && it.targetValue != null }
                .sortedWith(compareBy({ it.parentId != null }, { it.sortOrder })).take(MAX_LIMITS)
                .map { t -> "${t.title}: ${used(ev, t, today)} ${period(ev, t, today)}" }
            if (limits.isNotEmpty()) lines += "Limits: " + limits.joinToString("; ")
        }
        lines += namedLines
        val fallback = when {
            namedLines.isNotEmpty() -> namedLines.joinToString(" ") { it.trimEnd('.') + "." }
            else -> "I couldn't work that out reliably on this device. " + LeftToday.reply(r, r.left.size)
        }
        return AskFacts(lines, fallback)
    }

    private fun leftText(d: DayLine): String =
        d.title + (d.time?.let { " at ${LeftToday.clock(it)}" } ?: "") + (if (d.detail.isNotBlank()) " (${d.detail})" else "")

    /** The tasks the question names, most specific first: a title, a word of it, a tag or a unit. */
    private fun namedIn(ev: TargetEvaluator, message: String): List<Target> {
        val live = ev.targets.filter { it.status != TargetStatus.ARCHIVED && it.archivedAt == null }
        val byTitle = live.filter { PromptBuilder.namedIn(message, it.title) }
        val hits = byTitle.ifEmpty { live.filter { LogCandidates.mentions(ev, it, message) } }
        // A part wins over the plan it is in when both match ("Pull day" in "Pull day: lat pulldown").
        val leaves = hits.filter { h -> hits.none { it.parentId == h.id } }
        return leaves.sortedByDescending { it.title.length }.take(MAX_NAMED)
    }

    /**
     * One line on a task as it stands today. "Done today: no" is spelled out: a small model reads
     * a plain yes or no far more reliably than "none of them done yet".
     */
    fun describe(ev: TargetEvaluator, t: Target, today: LocalDate): String {
        val e = ev.evaluate(t.id, today)
        val kids = ev.childrenOf(t.id).filter { it.status == TargetStatus.ACTIVE }
        val due = e.isDueOnDate && e.status != PeriodStatus.NOT_DUE
        val daily = e.windowStart == e.windowEnd
        val doneWord = if (daily) "done today" else "done"
        val sb = StringBuilder(t.title)
        when {
            !due && !e.isOverdue -> sb.append(": not due today")
            t.reminderTimes.isNotEmpty() -> {
                val taken = ev.logsFor(t.id).filter { it.localDate == today }.mapNotNull { it.slot }.toSet()
                val times = t.reminderTimes.sorted()
                val n = times.count { it in taken }
                sb.append(", done today: ").append(if (n == 0) "no" else if (n == times.size) "yes" else "$n of ${times.size}")
                sb.append(". Times today: ").append(times.joinToString(", ") { LeftToday.clock(it) + if (it in taken) " (done)" else " (not done)" })
            }
            kids.isNotEmpty() && (t.trackingMode == TrackingMode.CHECKLIST || t.rollupMode == RollupMode.COMPLETED_CHILDREN) -> {
                sb.append(", $doneWord: ").append(if (TodayPlan.isDone(e.status)) "yes" else "no").append(". Parts: ")
                sb.append(kids.joinToString(", ") { k ->
                    val ke = ev.evaluate(k.id, today)
                    k.title + when {
                        TodayPlan.isDone(ke.status) -> " (done)"
                        ke.status == PeriodStatus.NOT_DUE -> " (not due today)"
                        else -> " (not done)"
                    }
                })
            }
            t.trackingMode == TrackingMode.CHECKLIST -> sb.append(", $doneWord: ").append(if (TodayPlan.isDone(e.status)) "yes" else "no")
            else -> {
                sb.append(": ").append(LogReply.progress(ev, t.id, today, today) ?: "nothing logged in this period")
                if (t.trackingMode != TrackingMode.STAY_UNDER) sb.append(". Goal reached: ").append(if (TodayPlan.isDone(e.status) && e.status == PeriodStatus.COMPLETED) "yes" else "no")
            }
        }
        when {
            e.isOverdue -> sb.append(". Overdue")
            due && !TodayPlan.isDone(e.status) && e.windowEnd > today -> sb.append(". Due by ${e.windowEnd.day} ${month(e.windowEnd)}")
            due && !TodayPlan.isDone(e.status) && t.reminderTimes.isEmpty() -> sb.append(". Due today")
        }
        // The last entry, for "when did I last ...".
        val last = (listOf(t) + kids).flatMap { k -> ev.logsFor(k.id).map { k to it } }.maxByOrNull { it.second.loggedAt }
        if (last != null) {
            val (k, log) = last
            val day = when (log.localDate) {
                today -> "today"
                today.minus(1, DateTimeUnit.DAY) -> "yesterday"
                else -> "${log.localDate.day} ${month(log.localDate)}"
            }
            // The day only: a single entry's amount reads too easily as the total.
            sb.append(". Last logged ").append(day)
            if (k.id != t.id) sb.append(" on ").append(k.title)
        } else {
            sb.append(". Never logged")
        }
        return sb.append('.').toString()
    }

    private fun list(xs: List<String>): String = if (xs.size <= 1) xs.joinToString() else xs.dropLast(1).joinToString(", ") + " and " + xs.last()

    private fun month(d: LocalDate) = d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }
}

/**
 * The checks between a small model's answer and anything the app does with it. Generic: they
 * look at the list the model was given and the user's own words, never at what a task is about.
 */
internal object TurnVerifier {

    // ------------------------------------------------------------------ replies

    /**
     * A model's words made fit to show: no leading "Milo:" or "Reply:", no wrapping quotes, no
     * emoji, no exclamation marks, and at most [maxSentences] sentences.
     */
    fun cleanReply(text: String, maxSentences: Int = 3): String {
        // Emoji and other pictographs first, and the joiners and selectors that build them.
        var out = buildString {
            var i = 0
            while (i < text.length) {
                val cp = codePointAt(text, i)
                val len = if (cp > 0xFFFF) 2 else 1
                if (!isPictograph(cp)) append(text, i, i + len)
                i += len
            }
        }
        out = out.lines().joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " ").trim()
        repeat(3) {
            out = out.replace(Regex("^(\\*\\*)?(milo|reply|answer|assistant)(\\*\\*)?\\s*:\\s*", RegexOption.IGNORE_CASE), "")
            out = out.trim().removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("'").trim()
        }
        out = out.replace(Regex("!+"), ".").replace(Regex("\\.\\s*\\."), ".").replace(Regex("\\s+([.,?])"), "$1")
            .replace(Regex("\\s+"), " ").trim()
        // A sentence ends at a full stop or question mark before a space, so "$256.5" stays whole.
        // A small model sometimes repeats itself; each sentence is said once.
        val sentences = out.split(Regex("(?<=[.?।])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        out = sentences.joinToString(" ")
        if (sentences.size > maxSentences) out = sentences.take(maxSentences).joinToString(" ")
        return out.trim()
    }

    /**
     * A chat reply after [cleanReply], without the lines a small model adds that the message did
     * not ask for: a sentence that only introduces Milo ("I'm Milo, the assistant in Mellow."),
     * "I am welcome", and a "You're welcome" or a closing "Thank you." when nobody was thanking
     * anyone. A thank-you from the user is answered with "You're welcome." A sentence is only
     * dropped while another one remains.
     */
    fun tidyChat(reply: String, message: String): String {
        val text = message.lowercase().replace('’', '\'')
        val asksAboutMilo = ABOUT_MILO.containsMatchIn(text)
        val thanked = THANKS.containsMatchIn(text)
        val sentences = reply.split(Regex("(?<=[.?।])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        fun plain(s: String) = s.lowercase().replace('’', '\'').trim().trimEnd('.', '?', ' ')
        fun dropWhere(test: (String) -> Boolean) {
            val keep = sentences.filterNot { test(plain(it)) }
            if (keep.isNotEmpty()) { sentences.clear(); sentences += keep }
        }
        if (!asksAboutMilo) dropWhere { SELF_INTRO.matches(it) }
        // "I am welcome": the thanks rule taken the wrong way round.
        if (thanked) {
            for (i in sentences.indices) if (MISSPOKEN_WELCOME.matches(plain(sentences[i]))) sentences[i] = "You're welcome."
        } else {
            dropWhere { MISSPOKEN_WELCOME.matches(it) || YOURE_WELCOME.matches(it) }
        }
        // A closing "Thank you." answers nothing the user said; a thank-you is met with "You're welcome."
        val last = sentences.lastOrNull()
        if (last != null && BARE_THANKS.matches(plain(last)) && sentences.size > 1) {
            sentences.removeAt(sentences.lastIndex)
            if (thanked && sentences.none { YOURE_WELCOME.matches(plain(it)) }) sentences += "You're welcome."
        } else if (last != null && thanked && sentences.size == 1 && BARE_THANKS.matches(plain(last))) {
            sentences[0] = "You're welcome."
        }
        return sentences.distinctBy { it.lowercase() }.joinToString(" ")
    }

    /** A question about Milo itself, where an introduction is the answer. */
    private val ABOUT_MILO = Regex(
        "\\b(who|what) (are|r) (you|u)\\b|\\bwho (made|built|created|designed) (you|u)\\b|\\byour name\\b|\\bintroduce yourself\\b|" +
            "\\babout yourself\\b|\\b(who|what) is milo\\b|\\bwhat can (you|u) do\\b|\\bwhat do (you|u) do\\b|\\bkaun (ho|hai|hain)\\b|" +
            "\\bnaam\\b|\\bkya kar sakte\\b|\\bkya kya kar\\b"
    )
    private val THANKS = Regex("\\b(thanks|thank you|thank u|thankyou|thx|ty|cheers|shukriya|dhanyavaad|dhanyawad)\\b")
    /** "I'm Milo.", "Hi there, I am Milo, the assistant in Mellow.", "Main Milo hoon." and nothing else. */
    private val SELF_INTRO = Regex(
        "^((hello|hi|hey|hi there|hello there|namaste)[,.]? )?(i'm|i am|im|main|mai) milo" +
            "(,? (the|your|a) (calm )?assistant (in|inside|for|of) mellow)?( hoon| hun)?"
    )
    private val MISSPOKEN_WELCOME = Regex("^(i am|i'm|im) (very |most )?welcome\\b.*")
    private val YOURE_WELCOME = Regex("^(you're|you are|youre) (very |most )?welcome")
    private val BARE_THANKS = Regex("^(thank you|thanks)( so much| very much)?")

    private fun codePointAt(s: String, i: Int): Int {
        val c = s[i]
        if (c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
            return ((c.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00) + 0x10000
        }
        return c.code
    }

    private fun isPictograph(cp: Int): Boolean =
        cp in 0x1F000..0x1FAFF || cp in 0x2600..0x27BF || cp in 0x2B00..0x2BFF || cp in 0xFE00..0xFE0F || cp == 0x200D || cp in 0x1F1E6..0x1F1FF

    // ------------------------------------------------------------------ numbers and times

    private val DIGITS = Regex("\\d[\\d,]*(?:\\.\\d+)?(?:[kK](?![\\p{L}]))?")
    private val NUMBER_WORDS = mapOf(
        "one" to 1.0, "two" to 2.0, "three" to 3.0, "four" to 4.0, "five" to 5.0, "six" to 6.0, "seven" to 7.0, "eight" to 8.0,
        "nine" to 9.0, "ten" to 10.0, "eleven" to 11.0, "twelve" to 12.0, "fifteen" to 15.0, "twenty" to 20.0, "thirty" to 30.0,
        "forty" to 40.0, "fifty" to 50.0, "hundred" to 100.0, "half" to 0.5, "single" to 1.0, "once" to 1.0, "twice" to 2.0
    )
    private val HINDI_NUMBER_WORDS = mapOf(
        "ek" to 1.0, "do" to 2.0, "teen" to 3.0, "char" to 4.0, "chaar" to 4.0, "paanch" to 5.0, "panch" to 5.0, "chhe" to 6.0,
        "saat" to 7.0, "aath" to 8.0, "nau" to 9.0, "das" to 10.0, "aadha" to 0.5,
        "एक" to 1.0, "दो" to 2.0, "तीन" to 3.0, "चार" to 4.0, "पांच" to 5.0, "पाँच" to 5.0, "छह" to 6.0, "सात" to 7.0,
        "आठ" to 8.0, "नौ" to 9.0, "दस" to 10.0
    )

    /** Devanagari digits as ASCII, so "४" reads as 4. */
    private fun asciiDigits(text: String): String = buildString {
        text.forEach { c -> append(if (c in '०'..'९') ('0' + (c - '०')) else c) }
    }

    /** Every number in [text], as digits ("2,000", "72.4", "5k") or a number word. */
    fun numbersIn(text: String, words: Boolean = true, hindiWords: Boolean = true): Set<Double> {
        val plain = asciiDigits(text)
        val out = HashSet<Double>()
        DIGITS.findAll(plain).forEach { m ->
            val raw = m.value.trimEnd(',')
            val thousands = raw.endsWith("k") || raw.endsWith("K")
            raw.trimEnd('k', 'K').replace(",", "").toDoubleOrNull()?.let { out += if (thousands) it * 1000 else it }
        }
        if (words) {
            val tokens = plain.lowercase().split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }
            tokens.forEach { w ->
                NUMBER_WORDS[w]?.let(out::add)
                if (hindiWords) HINDI_NUMBER_WORDS[w]?.let(out::add)
            }
        }
        return out
    }

    private val CLOCK = Regex(
        "(?:\\b(at|@)\\s*)?(?<![\\d.,])(\\d{1,2})(?::(\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?|baje|o'?clock)?(?![\\d.,]\\d|\\d)",
        RegexOption.IGNORE_CASE
    )

    /** A number is a clock time with minutes ("8:00"), a word that makes it one ("8 pm", "8 baje"), or after "at". */
    private fun isClock(m: MatchResult): Boolean =
        m.groupValues[1].isNotEmpty() || m.groupValues[3].isNotEmpty() || m.groupValues[4].isNotEmpty()

    /** Clock times in [text] as minutes since midnight; a time without am or pm counts as both. */
    fun timesIn(text: String): Set<Int> {
        val out = HashSet<Int>()
        CLOCK.findAll(asciiDigits(text)).forEach { m ->
            if (!isClock(m)) return@forEach
            val suffix = m.groupValues[4].lowercase().replace(".", "")
            val h = m.groupValues[2].toInt()
            val min = m.groupValues[3].toIntOrNull() ?: 0
            if (h > 23 || min > 59) return@forEach
            when (suffix) {
                "am" -> out += (h % 12) * 60 + min
                "pm" -> out += (h % 12 + 12) * 60 + min
                else -> {
                    out += h * 60 + min
                    if (h in 1..11) out += (h + 12) * 60 + min
                    if (h == 12) out += min
                }
            }
        }
        return out
    }

    /** [text] with its clock times taken out, so what is left can be checked number by number. */
    internal fun withoutTimes(text: String): String =
        CLOCK.replace(asciiDigits(text)) { m -> if (isClock(m)) " " else m.value }

    private val YESTERDAY = Regex("\\b(yesterday|yday|last night)\\b", RegexOption.IGNORE_CASE)
    private val TODAY = Regex("\\b(today|tonight|this morning|aaj)\\b", RegexOption.IGNORE_CASE)
    private val TOMORROW = Regex("\\btomorrow\\b", RegexOption.IGNORE_CASE)
    private val DAY_AFTER = Regex("\\bday after tomorrow\\b", RegexOption.IGNORE_CASE)

    /** Words that ask for something to come round again, in English or romanised Hindi. */
    private val REPEATS = Regex(
        "\\b(every|each|daily|everyday|weekly|monthly|nightly|weekdays?|weekends?|per (day|week|month)|" +
            "(a|times a) (day|week|month)|(mon|tues|wednes|thurs|fri|satur|sun)days|roz|har|rozana)\\b",
        RegexOption.IGNORE_CASE
    )

    // ------------------------------------------------------------------ actions

    /** What the verify step made of one action the model returned. */
    enum class Outcome {
        /** Kept, perhaps with fields taken out. */
        KEPT,

        /** Not an action this path may take. */
        NOT_ALLOWED,

        /** Its ref is not a listed alias. */
        UNKNOWN_REF,

        /** A log on a task counted in a unit, with no amount: held back, to ask. */
        NEEDS_AMOUNT,

        /** A log on a task the message neither names nor gives an amount for: asked, not applied. */
        UNSURE
    }

    /** What the verify step did to the model's actions. */
    data class Verified(
        val actions: List<AiActionDto>,
        /** One per action the model returned, in its order. */
        val outcomes: List<Outcome> = emptyList(),
        /** Tasks whose log came without an amount. */
        val needAmount: List<String> = emptyList(),
        /** Logs the user has to confirm: nothing in the message ties them to their task. */
        val unsure: List<AiActionDto> = emptyList(),
        /** Some kept action lost a field the model made up, so its reply may claim too much. */
        val changed: Boolean = false
    ) {
        /** Everything the model proposed is kept as it was. */
        val intact: Boolean get() = !changed && outcomes.all { it == Outcome.KEPT }
    }

    /**
     * Keeps only what the model was allowed to do on this path, on tasks it was shown, with
     * numbers and times the user actually said. [aliases] are the listed aliases; [scopeTargetId]
     * lets an action leave its ref out in a chat about one task.
     */
    fun verify(
        intent: TurnIntent,
        actions: List<AiActionDto>,
        aliases: Map<String, String>,
        ev: TargetEvaluator,
        message: String,
        scopeTargetId: String? = null,
        /** For EDIT: the message and the last exchanges, which may name the task ("it was 30, not 20"). */
        context: String = message
    ): Verified {
        val allowed = when (intent) {
            TurnIntent.CHAT, TurnIntent.ASK -> emptySet()
            TurnIntent.LOG -> setOf(AiActionType.ADD_LOG)
            TurnIntent.NEW -> setOf(AiActionType.CREATE_TARGET)
            TurnIntent.EDIT -> AiActionType.entries.toSet() - AiActionType.ADD_LOG - AiActionType.CREATE_TARGET
        }
        // "8am" is a time, not an amount of 8.
        val said = numbersIn(withoutTimes(message))
        val saidTimes = timesIn(message)
        val yesterday = YESTERDAY.containsMatchIn(message)
        val mixedDays = yesterday && TODAY.containsMatchIn(message)
        val draftRefs = actions.mapNotNull { it.draft?.ref }.toSet()
        val singleLog = actions.count { it.type == AiActionType.ADD_LOG } == 1

        val kept = ArrayList<AiActionDto>()
        val unsure = ArrayList<AiActionDto>()
        val outcomes = ArrayList<Outcome>()
        val needAmount = ArrayList<String>()
        var changed = false
        fun keep(original: AiActionDto, checked: AiActionDto) {
            kept += checked
            outcomes += Outcome.KEPT
            if (checked != original) changed = true
        }
        for (a in actions) {
            if (a.type !in allowed) { outcomes += Outcome.NOT_ALLOWED; continue }
            if (a.type == AiActionType.CREATE_TARGET) { keep(a, verifyCreate(a, aliases, draftRefs, said, saidTimes, message)); continue }
            val ref = a.ref?.trim()?.takeIf { it.isNotEmpty() }?.let { listedAlias(it, aliases, ev) ?: it }
            val target = when {
                ref == null -> scopeTargetId?.let(ev::target)
                ref in aliases -> ev.target(aliases.getValue(ref))
                else -> null
            }
            if (target == null) { outcomes += Outcome.UNKNOWN_REF; continue }
            when (a.type) {
                AiActionType.ADD_LOG -> {
                    val checked = verifyLog(a, target, said, saidTimes, yesterday, mixedDays)
                    // One log, one number in the message, and the model left it out: that number is the amount.
                    val log = if (needsAmount(target, checked) && singleLog && said.size == 1) checked.copy(value = said.single()) else checked
                    val plain = log.value == null && log.metrics.isEmpty() && log.slot == null
                    val namedGroup = if (plain && !LogCandidates.mentions(ev, target, message)) groupNamed(ev, target, message) else null
                    when {
                        needsAmount(target, log) -> {
                            needAmount += target.id
                            outcomes += Outcome.NEEDS_AMOUNT
                        }
                        // "Took my meds" put on one part of a group the message names: ask which part.
                        namedGroup != null -> keep(a, log.copy(ref = namedGroup.id))
                        // "Drank milk" put on a task named nothing like it, with no amount said: ask.
                        !tiedToMessage(ev, target, log, message) -> {
                            val group = topGroup(ev, target)
                            if (group != null) keep(a, log.copy(ref = group.id)) else {
                                unsure += log.copy(ref = ref)
                                outcomes += Outcome.UNSURE
                            }
                        }
                        else -> keep(a, log)
                    }
                }
                // A change goes only to a task the user named, here or just before, or the one in focus.
                else -> if (target.id != scopeTargetId && !namedAround(ev, target, context)) {
                    outcomes += Outcome.UNKNOWN_REF
                    continue
                } else Unit
            }
            when (a.type) {
                AiActionType.ADD_LOG -> Unit
                AiActionType.EDIT_LOG -> keep(a, a.copy(value = a.value?.takeIf { it in said }, metrics = a.metrics.filter { it.value in said }))
                AiActionType.UPDATE_TARGET -> keep(a, a.copy(draft = a.draft?.let { pruneUpdate(it, target, aliases, said, saidTimes) }))
                else -> keep(a, a)
            }
        }
        return Verified(kept, outcomes, needAmount.distinct(), unsure, changed)
    }

    /**
     * The listed alias a ref stands for: the alias itself, or a listed task's title written out
     * ("leg day" for leg_day). The executor reads a title too; anything else was not listed.
     */
    private fun listedAlias(ref: String, aliases: Map<String, String>, ev: TargetEvaluator): String? {
        if (ref in aliases) return ref
        PromptBuilder.slug(ref)?.takeIf { it in aliases }?.let { return it }
        return aliases.entries.firstOrNull { (_, id) -> ev.target(id)?.title?.equals(ref, ignoreCase = true) == true }?.key
    }

    private fun verifyLog(a: AiActionDto, t: Target, said: Set<Double>, saidTimes: Set<Int>, yesterday: Boolean, mixedDays: Boolean): AiActionDto {
        val metrics = a.metrics.filter { it.value in said }
        // A set with its weight and reps is one set, whatever count the model added.
        val value = a.value?.takeIf { it in said && (metrics.isEmpty() || metrics.none { m -> m.value == it }) }
        // A slot must be one of the task's own, and the time the user said; with no time said,
        // the executor ticks the earliest one still open.
        val slot = a.slot?.trim()?.takeIf { s ->
            s in t.reminderTimes && saidTimes.isNotEmpty() && TodayPlan.minutesOf(s) in saidTimes
        }
        val dayOffset = when {
            !yesterday -> null
            mixedDays -> a.dayOffset?.takeIf { it == -1 }
            else -> -1
        }
        return a.copy(value = value, metrics = metrics, slot = slot, dayOffset = dayOffset)
    }

    /** True when [text] names [t] or something it is part of. */
    private fun namedAround(ev: TargetEvaluator, t: Target, text: String): Boolean {
        var x: Target? = t
        var guard = 0
        while (x != null && guard++ < 8) {
            if (LogCandidates.mentions(ev, x, text)) return true
            x = x.parentId?.let(ev::target)
        }
        return false
    }

    /** The nearest group above [t] that is done when its parts are, and that the message names. */
    private fun groupNamed(ev: TargetEvaluator, t: Target, message: String): Target? {
        var x = t.parentId?.let(ev::target)
        var guard = 0
        while (x != null && guard++ < 8) {
            if (!LogCandidates.takesLogs(ev, x) && LogCandidates.mentions(ev, x, message)) return x
            x = x.parentId?.let(ev::target)
        }
        return null
    }

    /**
     * The outermost group above [t] that is done when its parts are. A log the message does not
     * tie to [t] goes there instead, so the executor asks which of its parts was meant.
     */
    private fun topGroup(ev: TargetEvaluator, t: Target): Target? {
        var x = t.parentId?.let(ev::target)
        var found: Target? = null
        var guard = 0
        while (x != null && guard++ < 8) {
            if (!LogCandidates.takesLogs(ev, x)) found = x
            x = x.parentId?.let(ev::target)
        }
        return found
    }

    /**
     * True when something in the message ties a log to its task: the task or what it is part of
     * is named (a title word, a tag, its unit), or the log carries an amount or time the user said.
     */
    private fun tiedToMessage(ev: TargetEvaluator, t: Target, log: AiActionDto, message: String): Boolean {
        if (log.value != null || log.metrics.isNotEmpty() || log.slot != null) return true
        var x: Target? = t
        var guard = 0
        while (x != null && guard++ < 8) {
            if (LogCandidates.mentions(ev, x, message)) return true
            x = x.parentId?.let(ev::target)
        }
        return false
    }

    /**
     * A log on a task counted in a unit, with no amount and nothing that makes a plain tick
     * right (a reminder slot, a set, a goal of one): it would land as a made-up 1.
     */
    fun needsAmount(t: Target, a: AiActionDto): Boolean {
        if (a.value != null || a.metrics.isNotEmpty() || a.slot != null) return false
        if (t.trackingMode == TrackingMode.CHECKLIST || t.reminderTimes.isNotEmpty()) return false
        if (t.unit.isBlank()) return false
        return !(t.targetValue == 1.0 && t.trackingMode == TrackingMode.REACH_TARGET)
    }

    /** True when the message asks for something to come round again ("every day", "weekly"). */
    fun repeats(message: String): Boolean = REPEATS.containsMatchIn(message)

    /**
     * The one day a message names, as days from today: 0 today, 1 tomorrow, 2 the day after.
     * Null when it names none, or asks for a repeat.
     */
    fun oneDay(message: String): Int? = when {
        repeats(message) -> null
        DAY_AFTER.containsMatchIn(message) -> 2
        TOMORROW.containsMatchIn(message) -> 1
        TODAY.containsMatchIn(message) -> 0
        else -> null
    }

    /**
     * A title for something the user has or did that no task matches, from the mention in their
     * words: "I have my chemistry lab today" becomes "Chemistry lab". Leading "I have (my)", "my",
     * "a", "the" and the like go, as do day words and clock times at the end. Null when fewer
     * than three letters are left, or it is too long to be a name.
     */
    fun offerTitle(mention: String): String? {
        var t = " " + withoutTimes(mention).lowercase().replace('’', '\'').replace(Regex("[^\\p{L}\\p{N}' ]"), " ").replace(Regex("\\s+"), " ").trim() + " "
        val original = withoutTimes(mention).replace(Regex("[^\\p{L}\\p{N}' ]"), " ").replace(Regex("\\s+"), " ").trim()
        repeat(4) {
            t = t.replace(LEADING_HAVE, " ").replace(TRAILING_DAY, " ").replace(Regex("\\s+"), " ")
        }
        val core = t.trim()
        if (core.count { it.isLetter() } < 3 || core.split(' ').size > 6) return null
        // The user's own spelling where it can be found, in sentence case.
        val start = original.lowercase().indexOf(core)
        val words = if (start >= 0) original.substring(start, start + core.length) else core
        return words.replaceFirstChar { it.uppercase() }
    }

    private val LEADING_HAVE = Regex("^ (i have got|i've got|ive got|i have|i've|ive|i got|i had|i|my|a|an|the|got|have) ")
    private val TRAILING_DAY = Regex(" (today|tonight|tomorrow|this morning|this afternoon|this evening|day after tomorrow|now|at|on) $")

    private fun verifyCreate(
        a: AiActionDto, aliases: Map<String, String>, draftRefs: Set<String>, said: Set<Double>, saidTimes: Set<Int>, message: String
    ): AiActionDto {
        val d0 = a.draft ?: return a
        // "Remind me at 9 pm tomorrow" names one day. A small model tends to make that a daily
        // habit starting today; unless the message asks for a repeat, it is once, on that day.
        val oneDay = oneDay(message)
        val d = if (oneDay == null) d0 else d0.copy(
            recurrenceType = RecurrenceType.ONCE, interval = null, daysOfWeek = emptyList(), daysOfMonth = emptyList(),
            startDayOffset = oneDay.takeIf { it != 0 }
        )
        val parent = d.parentRef?.takeIf { it in aliases || it in draftRefs }
        val goal = d.targetValue?.takeIf { it in said }
        val overall = d.overallTargetValue?.takeIf { it in said }
        // A goal the user never gave is not invented: without one, it is something to tick off.
        val needsGoal = d.trackingMode != null && d.trackingMode != TrackingMode.CHECKLIST
        val mode = if (needsGoal && goal == null && overall == null) TrackingMode.CHECKLIST else d.trackingMode
        val unit = if (mode == TrackingMode.CHECKLIST && goal == null) null else d.unit?.takeIf { it.isNotBlank() }
        return a.copy(
            ref = null,
            draft = d.copy(
                parentRef = parent, targetValue = goal, overallTargetValue = overall, trackingMode = mode, unit = unit,
                reminderTimes = d.reminderTimes.filter { TodayPlan.minutesOf(it) in saidTimes },
                interval = d.interval?.takeIf { it.toDouble() in said || it == 1 },
                details = d.details?.takeIf { it.isNotBlank() }
            )
        )
    }

    /**
     * Only the fields that really change, and only numbers and times the user said. Small models
     * tend to copy every field back, some of them wrong ("durationDays": 0, "details": "").
     */
    private fun pruneUpdate(d: TargetDraft, t: Target, aliases: Map<String, String>, said: Set<Double>, saidTimes: Set<Int>): TargetDraft {
        fun <T> changed(new: T?, old: T): T? = new?.takeIf { it != old }
        return TargetDraft(
            parentRef = d.parentRef?.takeIf { it in aliases && aliases[it] != t.parentId && aliases[it] != t.id },
            title = d.title?.trim()?.takeIf { it.isNotEmpty() && !it.equals(t.title, ignoreCase = false) },
            tags = d.tags.takeIf { it.isNotEmpty() && it.toSet() != t.tags.toSet() }.orEmpty(),
            trackingMode = changed(d.trackingMode, t.trackingMode),
            aggregation = changed(d.aggregation, t.aggregation),
            rollupMode = d.rollupMode?.takeIf { it != t.rollupMode },
            targetValue = d.targetValue?.takeIf { it in said && it != t.targetValue },
            overallTargetValue = d.overallTargetValue?.takeIf { it in said && it != t.overallTargetValue },
            unit = d.unit?.trim()?.takeIf { it.isNotEmpty() && it != t.unit },
            recurrenceType = changed(d.recurrenceType, t.recurrence.type),
            interval = d.interval?.takeIf { it.toDouble() in said && it != t.recurrence.interval },
            // Every day of the week is no change to make; it is how a model fills the field in.
            daysOfWeek = d.daysOfWeek.takeIf { it.isNotEmpty() && it.toSet().size < 7 && it.toSet() != t.recurrence.daysOfWeek }.orEmpty(),
            daysOfMonth = d.daysOfMonth.takeIf { it.isNotEmpty() && it.toSet() != t.recurrence.daysOfMonth && it.all { n -> n.toDouble() in said } }.orEmpty(),
            startDayOffset = d.startDayOffset?.takeIf { it != 0 },
            durationDays = d.durationDays?.takeIf { it > 0 },
            reminderTimes = d.reminderTimes.filter { TodayPlan.minutesOf(it) in saidTimes }.takeIf { it.toSet() != t.reminderTimes.toSet() }.orEmpty(),
            details = d.details?.takeIf { it.isNotBlank() && it != t.details },
            dataSource = d.dataSource
        )
    }

    /** True when the new target's title shares a word with what the user wrote. */
    fun grounded(title: String, message: String): Boolean {
        val said = message.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
        val words = title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
        return words.any { w -> said.any { Units.same(it, w) || it.startsWith(w) || w.startsWith(it) } }
    }

    /**
     * Mentions that are really in the message (a junk phrase is not) and that had no matching
     * task. When the model gave one action per mention, as asked, the two line up; otherwise a
     * mention counts as covered when it shares a word with a task that was logged (its title or
     * unit) or carries the amount that was logged.
     */
    fun unmatched(
        mentions: List<String>,
        outcomes: List<Outcome>,
        covered: List<Target>,
        coveredValues: List<Double?>,
        message: String,
        ev: TargetEvaluator? = null,
        listed: Collection<String> = emptyList()
    ): List<String> {
        val text = message.lowercase()
        fun real(m: String): Boolean {
            val words = m.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
            // "yesterday" on its own is when, not something done.
            return words.isNotEmpty() && words.count { it in text } * 2 >= words.size && words.any { it !in WHEN_WORDS }
        }
        if (mentions.size == outcomes.size && mentions.isNotEmpty()) {
            return mentions.indices.filter { outcomes[it] == Outcome.UNKNOWN_REF || outcomes[it] == Outcome.NOT_ALLOWED }
                .map { mentions[it] }.filter(::real).distinct()
        }
        // The model split the message its own way, so only what is clearly left over is named:
        // everything when nothing landed, otherwise a mention whose number went nowhere or that
        // names a listed task that got nothing.
        val usedNumbers = coveredValues.filterNotNull().toSet()
        val listedTargets = if (ev == null) emptyList() else listed.mapNotNull(ev::target).filter { t -> covered.none { it.id == t.id } }
        return mentions.filter(::real).distinct().filter { m ->
            covered.isEmpty() || numbersIn(withoutTimes(m), words = false).any { it !in usedNumbers } ||
                (ev != null && listedTargets.any { LogCandidates.mentions(ev, it, m) })
        }.filter { m ->
            val mentionWords = m.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }
            val numbers = numbersIn(m, words = false)
            covered.indices.none { i ->
                val t = covered[i]
                val titleWords = (t.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")) + t.unit.lowercase()).filter { it.length >= 3 }
                titleWords.any { w -> mentionWords.any { Units.same(it, w) || it.startsWith(w) || w.startsWith(it) } } ||
                    (coveredValues[i] != null && coveredValues[i] in numbers)
            }
        }
    }

    private val WHEN_WORDS = setOf(
        "yesterday", "today", "tonight", "tomorrow", "morning", "evening", "night", "afternoon", "now", "just", "and", "also",
        "aaj", "kal", "subah", "shaam", "raat", "abhi"
    )

    // ------------------------------------------------------------------ ASK

    /**
     * True when an ASK answer rests on its facts: not empty, and every clock time and number
     * in it is one the facts (or the question) give. A wrong count is the usual slip.
     */
    fun askGrounded(reply: String, facts: AskFacts, message: String): Boolean {
        if (reply.isBlank()) return false
        val source = facts.lines.joinToString("\n") + "\n" + message
        val times = timesIn(source)
        // Each time in the answer must be one the facts give, read either way when it has no am or pm.
        val clocks = CLOCK.findAll(asciiDigits(reply)).filter(::isClock)
        if (clocks.any { m -> timesIn(m.value).none { it in times } }) return false
        val allowed = numbersIn(withoutTimes(source))
        val used = numbersIn(withoutTimes(reply), words = false) + countWordsIn(reply)
        return used.all { it in allowed }
    }

    /**
     * Number words that state a count in an answer. "One", "ek" and the Hindi "do" are left out:
     * they are as often a pronoun or a verb ("the next one", "bata do") as a number.
     */
    private fun countWordsIn(reply: String): Set<Double> {
        val skip = setOf("one", "once", "single", "half", "ek", "do", "aadha")
        val tokens = asciiDigits(reply).lowercase().split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() && it !in skip }
        return tokens.mapNotNull { NUMBER_WORDS[it] ?: HINDI_NUMBER_WORDS[it] }.toSet()
    }
}
