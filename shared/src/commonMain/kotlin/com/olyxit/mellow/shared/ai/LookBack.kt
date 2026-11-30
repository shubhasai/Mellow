package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.TrackingMode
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

/** Reads the logs back, newest first, without a model. */
object LogDigest {

    fun lines(ev: TargetEvaluator, range: LogRange, today: LocalDate, zone: TimeZone, limit: Int): Pair<List<LogLine>, Int> {
        val from = when (range) {
            LogRange.TODAY -> today
            LogRange.YESTERDAY -> today.minus(1, DateTimeUnit.DAY)
            LogRange.WEEK -> today.minus(6, DateTimeUnit.DAY)
            LogRange.RECENT -> LocalDate(1, 1, 1)
        }
        val to = if (range == LogRange.YESTERDAY) from else today
        val all = ev.targets.flatMap { t -> ev.logsFor(t.id).map { t to it } }
            .filter { (_, log) -> log.localDate in from..to }
            .sortedWith(compareByDescending<Pair<*, com.olyxit.mellow.shared.model.TargetLog>> { it.second.localDate }.thenByDescending { it.second.loggedAt })
        val lines = all.take(limit).map { (t, log) ->
            val local = log.loggedAt.toLocalDateTime(zone)
            val time = if (local.date == log.localDate) local.hour.toString().padStart(2, '0') + ":" + local.minute.toString().padStart(2, '0') else null
            val base = when {
                t.trackingMode == TrackingMode.CHECKLIST -> if (log.slot != null) "${log.slot} done" else "done"
                else -> InsightEngine.amount(log.value, t.unit)
            }
            val metrics = log.metrics.entries.joinToString(", ") { "${it.key.replace('_', ' ')} ${InsightEngine.number(it.value)}" }
            LogLine(t.id, log.localDate, time, t.title, if (metrics.isEmpty()) base else "$base ($metrics)")
        }
        return lines to all.size
    }

    /** [earlier] = these lines follow ones already shown ("more"). */
    fun reply(range: LogRange, lines: List<LogLine>, total: Int, earlier: Boolean = false): String {
        if (earlier && lines.isEmpty()) return "There are no earlier logs to show."
        if (lines.isEmpty()) {
            return when (range) {
                LogRange.TODAY -> "Nothing has been logged today yet."
                LogRange.YESTERDAY -> "Nothing was logged yesterday."
                LogRange.WEEK -> "Nothing has been logged in the last 7 days."
                LogRange.RECENT -> "Nothing has been logged yet."
            }
        }
        val titles = lines.map { it.title }.distinct()
        val across = if (titles.size == 1) "all on ${titles.single()}" else "across ${titles.size} items: ${names(titles)}"
        val n = lines.size
        val logs = if (n == 1) "1 log" else "$n logs"
        val head = if (earlier) "$logs before those, $across." else when (range) {
            LogRange.TODAY -> "$logs today, $across."
            LogRange.YESTERDAY -> "$logs yesterday, $across."
            LogRange.WEEK -> "$logs in the last 7 days, $across."
            LogRange.RECENT -> if (n == 1) "Your most recent log, $across." else "Your $n most recent logs, $across."
        }
        return if (total > n) "$head ${total - n} earlier ${if (total - n == 1) "one is" else "ones are"} not shown." else head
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
