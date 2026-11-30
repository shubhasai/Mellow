package com.olyxit.mellow.ui.target

import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.FAR_FUTURE
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.monthShort
import com.olyxit.mellow.ui.plusDays
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.progressText
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.weekdayName
import kotlin.math.roundToLong
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime

/** Pure text and classification helpers for the task screens. No Compose here. */
internal object TargetCopy {

    internal fun isCurrency(unit: String): Boolean = unit == "$" || unit == "€" || unit == "£" || unit == "₹"

    /** The recurrence that actually applies, following INHERIT up the parents. */
    internal fun effectiveType(t: Target, ev: TargetEvaluator): RecurrenceType {
        var x: Target? = t
        var guard = 0
        while (x != null && guard++ < 16) {
            if (x.recurrence.type != RecurrenceType.INHERIT) return x.recurrence.type
            x = x.parentId?.let(ev::target)
        }
        return RecurrenceType.ONCE
    }

    internal fun isResting(t: Target, today: LocalDate): Boolean =
        t.status != TargetStatus.ACTIVE || t.pauses.any { today in it }

    /** "Gym Plan · Pull Day · Lat Pulldown", keeping the last three. */
    internal fun chainOf(t: Target, ev: TargetEvaluator): String {
        val titles = ArrayList<String>()
        var x: Target? = t
        var guard = 0
        while (x != null && guard++ < 16) {
            titles += x.title
            x = x.parentId?.let(ev::target)
        }
        return titles.reversed().takeLast(3).joinToString(" · ")
    }

    /** relativeDay, lower-cased for use mid-sentence: "today", "yesterday", "Friday", "12 Nov". */
    internal fun dayPhrase(date: LocalDate, today: LocalDate): String {
        val s = relativeDay(date, today)
        return if (s == "Today" || s == "Yesterday" || s == "Tomorrow") s.lowercase() else s
    }

    internal fun longDate(date: LocalDate): String = "${weekdayName(date)} ${date.day} ${monthShort(date)}"

    internal fun dueText(date: LocalDate, today: LocalDate): String {
        val delta = today.daysUntil(date)
        return when {
            delta == 0 -> "Due today"
            delta == 1 -> "Due tomorrow"
            delta in 2..13 -> "Due in $delta days"
            else -> "Due ${relativeDay(date, today)}"
        }
    }

    internal fun doneOn(date: LocalDate?, today: LocalDate): String = when {
        date == null -> "Done"
        date == today -> "Done today"
        date == today.plusDays(-1) -> "Done yesterday"
        else -> "Done on ${relativeDay(date, today)}"
    }

    private fun nextPhrase(date: LocalDate, today: LocalDate): String =
        if (date == today.plusDays(1)) "Next up tomorrow" else "Next on ${relativeDay(date, today)}"

    /** The next day this target is due, looking up to a month ahead. */
    internal fun nextDue(ev: TargetEvaluator, t: Target, today: LocalDate): LocalDate? {
        for (i in 1..31) {
            val d = today.plusDays(i)
            val r = ev.evaluate(t.id, d)
            if (r.status != PeriodStatus.NOT_DUE && (r.dueDate == null || r.dueDate == d)) return d
        }
        return null
    }

    internal fun periodWord(type: RecurrenceType): String = when (type) {
        RecurrenceType.DAILY -> "today"
        RecurrenceType.WEEKLY -> "this week"
        RecurrenceType.MONTHLY -> "this month"
        else -> ""
    }

    internal fun usesCompletedChildren(t: Target, ev: TargetEvaluator): Boolean =
        t.rollupMode == RollupMode.COMPLETED_CHILDREN ||
            (t.rollupMode == null && t.trackingMode == TrackingMode.CHECKLIST && ev.childrenOf(t.id).isNotEmpty())

    internal fun hasMetrics(t: Target, ev: TargetEvaluator): Boolean = ev.logsFor(t.id).any { it.metrics.isNotEmpty() }

    internal fun lastLogDate(t: Target, ev: TargetEvaluator): LocalDate? = ev.logsFor(t.id).maxOfOrNull { it.localDate }

    internal fun latestLog(logs: List<TargetLog>): TargetLog? =
        logs.maxWithOrNull(compareBy<TargetLog>({ it.localDate }, { it.loggedAt }))

    /** Logs of the most recent day before [today], in the order they were logged. */
    internal fun lastSessionOf(logs: List<TargetLog>, today: LocalDate): List<TargetLog> {
        val earlier = logs.filter { it.localDate < today }
        val day = earlier.maxOfOrNull { it.localDate } ?: return emptyList()
        return earlier.filter { it.localDate == day }.sortedBy { it.loggedAt }
    }

    /** One reminder slot per tick: recurring, manual, no per-set metrics. */
    internal fun usesSlots(t: Target, ev: TargetEvaluator): Boolean =
        t.reminderTimes.isNotEmpty() && effectiveType(t, ev) != RecurrenceType.ONCE &&
            t.dataSource == DataSource.MANUAL && t.trackingMode != TrackingMode.STAY_UNDER && !hasMetrics(t, ev)

    internal enum class LeafKind { CHECK, SLOTS, SETS, LATEST, HEALTH, COUNTED }

    internal fun leafKind(t: Target, ev: TargetEvaluator): LeafKind = when {
        // A connected task never offers a way to add by hand, whether or not readings have come in yet.
        t.dataSource != DataSource.MANUAL -> LeafKind.HEALTH
        hasMetrics(t, ev) -> LeafKind.SETS
        t.aggregation == Aggregation.LATEST -> LeafKind.LATEST
        usesSlots(t, ev) -> LeafKind.SLOTS
        t.trackingMode == TrackingMode.CHECKLIST -> LeafKind.CHECK
        else -> LeafKind.COUNTED
    }

    /** How a child row can be ticked in place, if at all. */
    internal enum class QuickTick { NONE, CHECK, SLOT }

    internal fun quickTickOf(t: Target, ev: TargetEvaluator): QuickTick = when {
        ev.childrenOf(t.id).isNotEmpty() || t.dataSource != DataSource.MANUAL || hasMetrics(t, ev) -> QuickTick.NONE
        usesSlots(t, ev) && t.reminderTimes.size == 1 && (t.targetValue ?: 1.0) <= 1.0 -> QuickTick.SLOT
        t.trackingMode == TrackingMode.CHECKLIST && !usesSlots(t, ev) -> QuickTick.CHECK
        else -> QuickTick.NONE
    }

    internal fun metricOrder(key: String): Int = when (key) {
        "weight_kg" -> 0
        "reps" -> 1
        else -> 2
    }

    internal fun metricLabel(key: String): String = when (key) {
        "weight_kg" -> "Weight, kg"
        "reps" -> "Reps"
        else -> key.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    /** "15 kg × 12". */
    internal fun setLabel(m: Map<String, Double>): String {
        val w = m["weight_kg"]
        val reps = m["reps"]
        return when {
            w != null && reps != null -> "${w.pretty()} kg × ${reps.pretty()}"
            w != null -> "${w.pretty()} kg"
            reps != null -> "${reps.pretty()} reps"
            else -> m.entries.sortedBy { metricOrder(it.key) }.joinToString(" · ") { "${metricLabel(it.key)} ${it.value.pretty()}" }
        }
    }

    internal fun timeOf(instant: Instant, tz: TimeZone): String {
        val l = instant.toLocalDateTime(tz)
        return clockLabel("${l.hour.toString().padStart(2, '0')}:${l.minute.toString().padStart(2, '0')}")
    }

    /** A number for an input field: "42.5", "12", no grouping. */
    internal fun plain(value: Double?): String {
        if (value == null) return ""
        val r = (value * 100.0).roundToLong() / 100.0
        return if (r == r.roundToLong().toDouble()) r.roundToLong().toString() else r.toString()
    }

    internal fun parseAmount(text: String): Double? = text.replace(",", "").trim().toDoubleOrNull()

    internal data class StateCopy(val headline: String, val summary: String?)

    /** The headline and muted line at the top of a task sheet: where things stand today. */
    internal fun describe(t: Target, r: EvaluationResult, ev: TargetEvaluator, today: LocalDate): StateCopy {
        when {
            t.status == TargetStatus.ARCHIVED -> return StateCopy("Archived", "Kept for the record. Nothing is due.")
            t.status == TargetStatus.PAUSED -> return StateCopy("Paused for now", "Nothing is due while it rests.")
        }
        t.pauses.firstOrNull { today in it }?.let { p ->
            val back = p.end?.let { "Picks up again ${dayPhrase(it.plusDays(1), today)}" } ?: "Nothing is due while it rests."
            return StateCopy("Paused for now", back)
        }

        val type = effectiveType(t, ev)
        val health = t.dataSource != DataSource.MANUAL
        val unit = t.unit
        val extras = ArrayList<String>()
        if (health) extras += "From Health"

        if (r.status == PeriodStatus.NOT_DUE) {
            val end = t.endDate
            val headline = when {
                today < t.startDate -> "Starts ${dayPhrase(t.startDate, today)}"
                type != RecurrenceType.ONCE && end != null && today > end -> "Finished"
                else -> nextDue(ev, t, today)?.let { nextPhrase(it, today) } ?: "Not due today"
            }
            if (headline == "Finished" && end != null) extras += "Ended ${dayPhrase(end, today)}"
            r.overallTargetValue?.let { extras += "${progressText(r.overallCurrentValue, it, unit)} overall" }
            return StateCopy(headline, extras.take(3).joinToString(" · ").ifBlank { null })
        }

        val cur = r.currentValue
        val goal = r.targetValue
        val period = if (r.dueDate == today && type != RecurrenceType.ONCE) "today" else periodWord(type)
        val windowOpen = r.windowEnd != FAR_FUTURE && today <= r.windowEnd
        val leaf = ev.childrenOf(t.id).isEmpty()

        val headline: String = when {
            t.trackingMode == TrackingMode.STAY_UNDER -> {
                val spent = cur ?: 0.0
                if (goal != null) extras += "${amount(spent, unit)} of ${amount(goal, unit)} so far"
                if (windowOpen) {
                    val left = today.daysUntil(r.windowEnd)
                    extras += when (left) {
                        0 -> "Last day"
                        1 -> "1 day to go"
                        else -> "$left days to go"
                    }
                }
                val rem = r.remaining ?: goal?.let { it - spent }
                when {
                    rem == null -> "${amount(spent, unit)} spent $period".trim()
                    rem >= 0 -> "${amount(rem, unit)} left $period".trim()
                    else -> "${amount(-rem, unit)} over $period".trim()
                }
            }

            t.aggregation == Aggregation.LATEST -> {
                goal?.let { extras += "Goal ${amount(it, unit)}" }
                lastLogDate(t, ev)?.let { extras += "Logged ${dayPhrase(it, today)}" }
                if (cur == null) {
                    "No reading yet"
                } else {
                    val gap = goal?.let { if (t.trackingMode == TrackingMode.REACH_DOWN_TO) cur - it else it - cur }
                    when {
                        r.status == PeriodStatus.COMPLETED -> "${amount(cur, unit)}, goal reached"
                        gap != null && gap > 0 -> "${amount(cur, unit)}, ${amount(gap, unit)} to go"
                        else -> amount(cur, unit)
                    }
                }
            }

            t.aggregation == Aggregation.AVERAGE -> {
                goal?.let { extras += "Aiming for ${amount(it, unit)}" }
                if (cur == null) "Nothing logged $period".trim() else "${amount(cur, unit)} on average $period".trim()
            }

            type == RecurrenceType.ONCE && leaf && t.trackingMode == TrackingMode.CHECKLIST -> {
                val end = t.endDate
                when {
                    r.status == PeriodStatus.COMPLETED -> doneOn(lastLogDate(t, ev), today)
                    r.isOverdue && end != null -> "Overdue since ${dayPhrase(end, today)}"
                    end != null -> {
                        extras += longDate(end)
                        dueText(end, today)
                    }
                    else -> "Still open"
                }
            }

            !leaf && usesCompletedChildren(t, ev) -> {
                val done = (cur ?: 0.0).pretty()
                val of = (goal ?: 0.0).pretty()
                val noun = unit.ifBlank { "done" }
                "$done of $of $noun $period".trim()
            }

            leaf && t.trackingMode == TrackingMode.CHECKLIST -> {
                val due = r.dueDate
                when {
                    r.status == PeriodStatus.COMPLETED -> "Done $period".trim()
                    due != null && due > today -> dueText(due, today)
                    due != null && due < today -> "Was due ${dayPhrase(due, today)}"
                    else -> "Still to do $period".trim()
                }
            }

            else -> {
                val base = if (goal != null) progressText(cur, goal, unit) else amount(cur ?: 0.0, unit)
                val due = r.dueDate
                if (due != null && due != today && r.status != PeriodStatus.COMPLETED) extras += dueText(due, today)
                if (period == "today") {
                    extras.add(0, "Today")
                    base
                } else {
                    "$base $period".trim()
                }
            }
        }

        if (type == RecurrenceType.ONCE && t.endDate != null && !leaf && r.status != PeriodStatus.COMPLETED) {
            extras += if (r.isOverdue) "Overdue since ${dayPhrase(t.endDate!!, today)}" else dueText(t.endDate!!, today)
        }
        r.overallTargetValue?.let { extras += "${progressText(r.overallCurrentValue, it, unit)} overall" }
        if (r.currentStreak >= 2 && type != RecurrenceType.ONCE) extras += "${r.currentStreak} in a row"
        return StateCopy(headline, extras.take(3).joinToString(" · ").ifBlank { null })
    }

    /** The one-line state under a child row's title. */
    internal fun childLine(c: Target, ev: TargetEvaluator, today: LocalDate): String {
        if (c.status == TargetStatus.ARCHIVED) return "Archived"
        if (isResting(c, today)) return "Paused"
        val r = ev.evaluate(c.id, today)
        val type = effectiveType(c, ev)
        val leaf = ev.childrenOf(c.id).isEmpty()
        val end = c.endDate

        if (r.status == PeriodStatus.NOT_DUE) {
            return when {
                today < c.startDate -> "Starts ${dayPhrase(c.startDate, today)}"
                type != RecurrenceType.ONCE && end != null && today > end -> "Finished"
                else -> nextDue(ev, c, today)?.let { nextPhrase(it, today) } ?: "Not due today"
            }
        }

        val parts = ArrayList<String>()
        val due = r.dueDate
        if (type != RecurrenceType.ONCE && due != null && r.status != PeriodStatus.COMPLETED) {
            parts += when {
                due == today -> "Today"
                due > today -> relativeDay(due, today)
                else -> "Was due ${dayPhrase(due, today)}"
            }
        }
        val cur = r.currentValue
        val goal = r.targetValue
        val unit = c.unit
        val state = when {
            c.trackingMode == TrackingMode.STAY_UNDER -> if (goal != null) "${amount(cur ?: 0.0, unit)} of ${amount(goal, unit)}" else amount(cur ?: 0.0, unit)
            c.aggregation == Aggregation.LATEST -> cur?.let { amount(it, unit) } ?: "No reading yet"
            c.aggregation == Aggregation.AVERAGE -> cur?.let { "${amount(it, unit)} on average" } ?: "Nothing yet"
            !leaf && usesCompletedChildren(c, ev) -> "${(cur ?: 0.0).pretty()} of ${(goal ?: 0.0).pretty()} done"
            leaf && c.trackingMode == TrackingMode.CHECKLIST -> when {
                r.status == PeriodStatus.COMPLETED -> if (type == RecurrenceType.ONCE) doneOn(lastLogDate(c, ev), today) else "Done"
                type == RecurrenceType.ONCE && r.isOverdue && end != null -> "Overdue since ${dayPhrase(end, today)}"
                type == RecurrenceType.ONCE && end != null -> dueText(end, today)
                else -> "Not yet"
            }
            else -> progressText(cur, goal, unit)
        }
        parts += if (parts.isEmpty()) state else state.replaceFirstChar { it.lowercase() }

        if (r.overallTargetValue != null && !leaf) parts += "${progressText(r.overallCurrentValue, r.overallTargetValue, unit)} overall"
        if (hasMetrics(c, ev)) {
            val last = lastSessionOf(ev.logsFor(c.id), today).lastOrNull { it.metrics.isNotEmpty() }
            parts += if (last != null) "last time ${setLabel(last.metrics)}" else "first time"
        }
        return parts.joinToString(" · ")
    }

    /** First few lines of a markdown note, without the markup. */
    internal fun notePreview(details: String): String =
        details.lines()
            .map { it.trim().trimStart('#', '-', '*', '>', ' ').trim() }
            .filter { it.isNotBlank() }
            .take(3)
            .joinToString("\n")
}
