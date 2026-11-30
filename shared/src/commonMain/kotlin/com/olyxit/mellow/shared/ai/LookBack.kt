package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.model.Units
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

/** What kind of look-back a turn was, kept in the history so a follow-up can carry on from it. */
@Serializable
enum class LookBackKind {
    /** Findings for everything, or for [com.olyxit.mellow.shared.store.ChatRecord.focusTargetId]. */
    REVIEW,

    /** A line on each tracked item. */
    RUNDOWN,

    /** A list of logs. */
    LOGS
}

/** One logged entry as shown in a "show my logs" answer. */
@Serializable
data class LogLine(
    val targetId: String,
    val date: LocalDate,
    /** "HH:mm" when the log was made on that day; null for a back-dated entry. */
    val time: String? = null,
    val title: String,
    /** "500 steps", "$15", "done". */
    val amount: String
)

/**
 * What a "show my logs for X" question was about, worked out from the targets' own fields:
 * a title, a tag, a unit, or money (any target whose unit is a currency).
 */
data class LogSubject(
    /** How the reply names it: a title, "Health", "steps", "what you spent". */
    val label: String,
    val targetIds: Set<String>,
    /** The word that was heard when it only matched loosely ("Spence" for "spends"). */
    val heard: String? = null
)

object LogSubjects {

    /** Words that mean money, in any task whose unit is a currency. */
    val MONEY_WORDS = listOf(
        "spend", "spends", "spent", "spending", "expense", "expenses", "money", "cost", "costs",
        "paid", "pay", "payment", "payments", "budget", "budgets"
    )
    private const val MONEY_LABEL = "spending"

    /**
     * Resolves [subject] (the X in "logs for X") against the targets, in order: a title the
     * message names (with its parts), a tag, a unit, money words, then a close misspelling of any
     * of those. Null when nothing matches.
     */
    fun resolve(ev: TargetEvaluator, message: String, subject: String?): LogSubject? {
        val live = ev.targets.filter { it.status != TargetStatus.ARCHIVED }
        // A title named anywhere in the message, the longest one.
        live.filter { PromptBuilder.namedIn(message, it.title) }.maxByOrNull { it.title.length }?.let { t ->
            return LogSubject(t.title, withParts(ev, t.id))
        }
        val words = subject?.lowercase()?.split(' ')?.filter { it.length >= 2 }.orEmpty()
        if (words.isEmpty()) return null

        fun byTag(tag: String) = live.filter { t -> t.tags.any { it.equals(tag, ignoreCase = true) } }
        fun byUnit(unit: String) = live.filter { it.unit.isNotBlank() && !Units.isCurrency(it.unit) && Units.same(it.unit, unit) }
        val money = live.filter { Units.isCurrency(it.unit) }

        for (w in words) {
            byTag(w).takeIf { it.isNotEmpty() }?.let { found -> return LogSubject(found.first().tags.first { it.equals(w, true) }, ids(ev, found)) }
        }
        for (w in words) {
            byUnit(w).takeIf { it.isNotEmpty() }?.let { found -> return LogSubject(found.first().unit, ids(ev, found)) }
        }
        if (words.any { it in MONEY_WORDS } && money.isNotEmpty()) return LogSubject(MONEY_LABEL, ids(ev, money))
        // A verb for the thing itself: "run" for Running, "read" for Reading (a title word it starts).
        for (w in words.filter { it.length >= 3 }) {
            live.filter { t -> t.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).any { it.length > w.length && it.startsWith(w) } }
                .takeIf { it.size == 1 }?.single()?.let { t -> return LogSubject(t.title, withParts(ev, t.id)) }
        }

        // A misheard or misspelt word: close to exactly one kind of thing, starting with the same letter.
        for (w in words.filter { it.length >= 4 }) {
            if (money.isNotEmpty() && MONEY_WORDS.any { close(w, it) }) return LogSubject(MONEY_LABEL, ids(ev, money), heard = w)
            live.flatMap { t -> t.tags }.distinct().firstOrNull { close(w, it.lowercase()) }?.let { tag ->
                return LogSubject(tag, ids(ev, byTag(tag)), heard = w)
            }
            live.map { it.unit }.filter { it.isNotBlank() && !Units.isCurrency(it) }.distinct().firstOrNull { close(w, it.lowercase()) }?.let { unit ->
                return LogSubject(unit, ids(ev, byUnit(unit)), heard = w)
            }
            live.firstOrNull { t -> t.title.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).any { it.length >= 4 && close(w, it) } }?.let { t ->
                return LogSubject(t.title, withParts(ev, t.id), heard = w)
            }
        }
        return null
    }

    /**
     * Close enough to be a mishearing: same first letter, and at most one edit for words up to
     * five letters, two for longer ones. Identical words are not "close" (they matched already).
     */
    internal fun close(a: String, b: String): Boolean {
        if (a == b || a.isEmpty() || b.isEmpty() || a[0] != b[0]) return false
        if (minOf(a.length, b.length) < 4) return false
        val limit = if (maxOf(a.length, b.length) <= 5) 1 else 2
        return editDistance(a, b) <= limit
    }

    internal fun editDistance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }

    private fun ids(ev: TargetEvaluator, targets: List<Target>): Set<String> = targets.flatMap { withParts(ev, it.id) }.toSet()

    private fun withParts(ev: TargetEvaluator, id: String): Set<String> {
        val out = LinkedHashSet<String>()
        fun walk(x: String, depth: Int) {
            if (depth > 8 || !out.add(x)) return
            ev.childrenOf(x).forEach { walk(it.id, depth + 1) }
        }
        walk(id, 0)
        return out
    }
}

/** The logs one answer shows, and what they add up to. */
data class LogDigestResult(
    val lines: List<LogLine>,
    /** All the matching logs in the range, not just the ones shown. */
    val total: Int,
    /** The sum over all matching logs when they share one unit and are amounts, else null. */
    val sum: Double? = null,
    val unit: String = ""
)

/** One item's total in an amount answer. */
data class AmountItem(val targetId: String, val title: String, val unit: String, val sum: Double)

/** Reads the logs back, newest first, without a model. */
object LogDigest {

    /** The first and last day a range covers. */
    fun span(range: LogRange, today: LocalDate): Pair<LocalDate, LocalDate> {
        val from = when (range) {
            LogRange.TODAY -> today
            LogRange.YESTERDAY -> today.minus(1, DateTimeUnit.DAY)
            LogRange.WEEK -> today.minus(6, DateTimeUnit.DAY)
            LogRange.MONTH -> LocalDate(today.year, today.month, 1)
            LogRange.RECENT -> LocalDate(1, 1, 1)
        }
        return from to (if (range == LogRange.YESTERDAY) from else today)
    }

    /** How a reply names a range: "today", "in the last 7 days", "this month". */
    fun spanWords(range: LogRange): String = when (range) {
        LogRange.TODAY -> "today"
        LogRange.YESTERDAY -> "yesterday"
        LogRange.WEEK -> "in the last 7 days"
        LogRange.MONTH -> "this month"
        LogRange.RECENT -> "so far"
    }

    /** Per-item totals in the range, largest first: only targets whose logs add up (summed amounts). */
    fun breakdown(ev: TargetEvaluator, range: LogRange, today: LocalDate, only: Set<String>? = null): List<AmountItem> {
        val (from, to) = span(range, today)
        return ev.targets
            .filter { (only == null || it.id in only) && it.trackingMode != TrackingMode.CHECKLIST && it.aggregation == Aggregation.SUM }
            .mapNotNull { t ->
                val sum = ev.logsFor(t.id).filter { it.localDate in from..to }.sumOf { it.value }
                if (sum == 0.0) null else AmountItem(t.id, t.title, t.unit.trim(), sum)
            }
            .sortedByDescending { it.sum }
    }

    /** "$396.5 this month: Food & Dining $243.5, Fun & Misc $89, Transport $64." */
    fun breakdownText(items: List<AmountItem>, range: LogRange, label: String?): String {
        val span = spanWords(range)
        if (items.isEmpty()) return "Nothing that adds up was logged${label?.let { " for $it" } ?: ""} $span."
        fun list(xs: List<AmountItem>): String {
            val shown = xs.take(6).joinToString(", ") { "${it.title} ${InsightEngine.amount(it.sum, it.unit)}" }
            return if (xs.size > 6) "$shown, and ${xs.size - 6} more" else shown
        }
        val units = items.map { it.unit.lowercase() }.distinct()
        return when {
            items.size == 1 -> "${InsightEngine.amount(items.single().sum, items.single().unit)} on ${items.single().title} $span."
            units.size == 1 -> "${InsightEngine.amount(items.sumOf { it.sum }, items.first().unit)} $span: ${list(items)}."
            else -> "${span.replaceFirstChar { it.uppercase() }}, in different units, so there is no single total: ${list(items)}."
        }
    }

    fun lines(ev: TargetEvaluator, range: LogRange, today: LocalDate, zone: TimeZone, limit: Int): Pair<List<LogLine>, Int> =
        digest(ev, range, today, zone, limit).let { it.lines to it.total }

    fun digest(ev: TargetEvaluator, range: LogRange, today: LocalDate, zone: TimeZone, limit: Int, only: Set<String>? = null, skip: Int = 0): LogDigestResult {
        val from = when (range) {
            LogRange.TODAY -> today
            LogRange.YESTERDAY -> today.minus(1, DateTimeUnit.DAY)
            LogRange.WEEK -> today.minus(6, DateTimeUnit.DAY)
            LogRange.MONTH -> LocalDate(today.year, today.month, 1)
            LogRange.RECENT -> LocalDate(1, 1, 1)
        }
        val to = if (range == LogRange.YESTERDAY) from else today
        val all = ev.targets.filter { only == null || it.id in only }.flatMap { t -> ev.logsFor(t.id).map { t to it } }
            .filter { (_, log) -> log.localDate in from..to }
            .sortedWith(compareByDescending<Pair<Target, TargetLog>> { it.second.localDate }.thenByDescending { it.second.loggedAt })
        val lines = all.drop(skip).take(limit).map { (t, log) ->
            val local = log.loggedAt.toLocalDateTime(zone)
            val time = if (local.date == log.localDate) local.hour.toString().padStart(2, '0') + ":" + local.minute.toString().padStart(2, '0') else null
            val base = when {
                t.trackingMode == TrackingMode.CHECKLIST -> if (log.slot != null) "${log.slot} done" else "done"
                else -> InsightEngine.amount(log.value, t.unit)
            }
            val metrics = log.metrics.entries.joinToString(", ") { "${it.key.replace('_', ' ')} ${InsightEngine.number(it.value)}" }
            LogLine(t.id, log.localDate, time, t.title, if (metrics.isEmpty()) base else "$base ($metrics)")
        }
        // A total only when it means something: amounts, all in one unit.
        val units = all.map { it.first }.filter { it.trackingMode != TrackingMode.CHECKLIST }.map { it.unit.trim() }.distinct()
        val summable = all.isNotEmpty() && all.none { it.first.trackingMode == TrackingMode.CHECKLIST } &&
            all.none { it.first.aggregation != Aggregation.SUM } && units.size == 1 && units.single().isNotEmpty()
        return LogDigestResult(lines, all.size, if (summable) all.sumOf { it.second.value } else null, if (summable) units.single() else "")
    }

    /**
     * [earlier] = these lines follow ones already shown ("more"). [subject] names what the logs are
     * for, [sum] and [unit] add their total.
     */
    fun reply(
        range: LogRange,
        lines: List<LogLine>,
        total: Int,
        earlier: Boolean = false,
        subject: String? = null,
        sum: Double? = null,
        unit: String = ""
    ): String {
        if (earlier && lines.isEmpty()) return "There are no earlier logs to show."
        val forWhat = subject?.let { " for $it" } ?: ""
        if (lines.isEmpty()) {
            return when (range) {
                LogRange.TODAY -> "Nothing has been logged$forWhat today yet."
                LogRange.YESTERDAY -> "Nothing was logged$forWhat yesterday."
                LogRange.WEEK -> "Nothing has been logged$forWhat in the last 7 days."
                LogRange.MONTH -> "Nothing has been logged$forWhat this month yet."
                LogRange.RECENT -> "Nothing has been logged$forWhat yet."
            }
        }
        val titles = lines.map { it.title }.distinct()
        val across = if (titles.size == 1) "all on ${titles.single()}" else "across ${titles.size} items: ${names(titles)}"
        val n = lines.size
        val logs = if (n == 1) "1 log" else "$n logs"
        val head = if (earlier) "$logs before those, $across." else when (range) {
            LogRange.TODAY -> "$logs$forWhat today, $across."
            LogRange.YESTERDAY -> "$logs$forWhat yesterday, $across."
            LogRange.WEEK -> "$logs$forWhat in the last 7 days, $across."
            LogRange.MONTH -> "$logs$forWhat this month, $across."
            LogRange.RECENT -> if (n == 1) "Your most recent log$forWhat, $across." else "Your $n most recent logs$forWhat, $across."
        }
        val totalLine = if (sum != null && !earlier) {
            val span = when (range) {
                LogRange.TODAY -> " today"
                LogRange.YESTERDAY -> " yesterday"
                LogRange.WEEK -> " in the last 7 days"
                LogRange.MONTH -> " this month"
                LogRange.RECENT -> ""
            }
            " ${InsightEngine.amount(sum, unit)} across $total ${if (total == 1) "entry" else "entries"}$span."
        } else ""
        val rest = if (total > n && !earlier) " ${total - n} earlier ${if (total - n == 1) "one is" else "ones are"} not shown." else ""
        return head + totalLine + rest
    }

    private fun names(titles: List<String>): String {
        val shown = titles.take(3)
        val list = if (shown.size == 1) shown.single() else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        return if (titles.size > 3) "$list, and ${titles.size - 3} more" else list
    }
}

/** Checks that a model's look-back reply rests on the findings it was given. */
object ReviewGuard {

    private val NUMBER = Regex("\\d[\\d,]*(?:\\.\\d+)?")

    /**
     * True when [reply] quotes a number from [findings] of two digits or more, or two smaller
     * ones (as in "4 of 6"). Titles alone are not enough: a reply can name the right items and
     * still invent how they are going. Only when the findings carry no numbers at all does naming
     * one of their [titles] count.
     */
    fun grounded(reply: String, findings: List<Finding>, titles: Collection<String>): Boolean {
        if (findings.isEmpty()) return true
        val text = reply.lowercase()
        val facts = findings.joinToString(" ") { it.fact + " " + (it.suggestion ?: "") }.lowercase()
        val numbers = NUMBER.findAll(facts).map { it.value.replace(",", "") }.toSet()
        val matched = NUMBER.findAll(reply).map { it.value.replace(",", "") }.filter { it in numbers }.toSet()
        // One number of two digits or more, or two small ones ("4 of 6"): a single digit alone is too easy to hit.
        if (matched.any { it.length >= 2 } || matched.size >= 2) return true
        if (NUMBER.containsMatchIn(facts)) return false
        return titles.filter { it.length >= 3 && it.lowercase() in facts }.any { it.lowercase() in text }
    }
}
