package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.math.floor
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/**
 * Which picture a target's progress gets. Chosen only from the target's own fields (tracking
 * mode, aggregation, roll-up, reminder slots) and the shape of its logs, never from its title,
 * unit or data source.
 */
enum class ProgressKind {
    /** Something ticked off: a calendar of dots. */
    TICKS,

    /** A number that adds up toward a goal: bars against the goal, and a ring for the period. */
    AMOUNT,

    /** A latest reading heading to a value: a line through the readings. */
    READING,

    /** An average: points per day with the running average. */
    AVERAGE,

    /** A limit: the running total against the limit. */
    LIMIT,

    /** Made of parts that are counted when done: a segmented ring. */
    PARTS
}

/** How one calendar day looks in a calendar of dots. */
enum class DayMark {
    /** Done (or something was logged that day). */
    DONE,

    /** Some of the day's slots ticked, not all. */
    PARTIAL,

    /** Due today and not done yet. */
    DUE,

    /** Was due on a past day and was not done. */
    MISSED,

    /** Inside an open, flexible window: could be done today, nothing logged. */
    OPEN,

    /** Nothing scheduled that day. */
    NOT_DUE,

    /** Inside a pause. */
    PAUSED,

    /** A day still to come on which something is due. */
    FUTURE_DUE,

    /** A day still to come with nothing fixed on it. */
    FUTURE
}

data class DayDot(
    val date: LocalDate,
    val mark: DayMark,
    /** Ticks counted towards the day's slots. */
    val done: Int,
    /** Slots on this day (1 for a simple tick). */
    val slots: Int,
    val isToday: Boolean
)

data class ReadingPoint(val date: LocalDate, val value: Double)

/** Readings inside a period, with the one before it to lead in and the first and latest overall. */
data class ReadingSeries(
    val points: List<ReadingPoint>,
    /** Last reading before the period, if any: the line starts from here. */
    val carriedIn: ReadingPoint?,
    /** The very first reading, for "since you started". */
    val first: ReadingPoint?,
    /** The latest reading at or before the end of the period. */
    val latest: ReadingPoint?,
    val goal: Double?
)

data class AverageDay(
    val date: LocalDate,
    /** The day's total, or null for a day with no entries (not zero). */
    val value: Double?,
    /** Mean of the days with entries so far in this day's window. */
    val running: Double?,
    /** Start of the window the running average belongs to; it starts again with each window. */
    val windowStart: LocalDate? = null
)

data class LimitDay(
    val date: LocalDate,
    /** Total used in this day's window up to and including the day; null for days to come or not scheduled. */
    val running: Double?,
    val limit: Double?,
    val windowStart: LocalDate?,
    val windowEnd: LocalDate?
)

data class LimitGauge(val windowStart: LocalDate, val windowEnd: LocalDate, val used: Double, val limit: Double, val isCurrent: Boolean) {
    val over: Boolean get() = used > limit + 1e-9
}

/** Cumulative progress toward an overall total against the even pace to the end date. */
data class PaceSeries(
    val start: LocalDate,
    val end: LocalDate,
    val total: Double,
    /** Cumulative value per day from [start] through the last day shown (today or [end]). */
    val cumulative: List<Double>,
    /** What even pace would have reached by the last day shown. */
    val expected: Double
) {
    val days: Int get() = start.daysUntil(end) + 1
    val current: Double get() = cumulative.lastOrNull() ?: 0.0
    fun expectedAt(index: Int): Double = total * (index + 1).coerceIn(0, days) / days
}

/** One direct part of a parent, for the period around a date. */
data class PartState(val target: Target, val due: Int, val done: Int) {
    val complete: Boolean get() = due > 0 && done >= due
}

/** How many parts were completed on a day, and how many were due on it. */
data class PartsDay(val date: LocalDate, val done: Int, val due: Int)

/** For the overview: what was due across tasks on a day, what of it got done, and other activity. */
data class DayTally(val date: LocalDate, val due: Int, val done: Int, val extra: Int)

/** A small summary picture of a target, for a list row. */
sealed interface ProgressGlyph {
    /** Share of the current period's goal. */
    data class Ring(val fraction: Double, val reached: Boolean) : ProgressGlyph

    /** This week as dots. */
    data class Dots(val dots: List<DayDot>) : ProgressGlyph

    /** Recent values as a small line, with an optional goal. */
    data class Spark(val values: List<Double>, val goal: Double?) : ProgressGlyph

    /** Used of a limit. */
    data class Gauge(val used: Double, val limit: Double) : ProgressGlyph

    /** One segment per part: 0..1 filled, or null when the part is not due. */
    data class Segments(val parts: List<Double?>) : ProgressGlyph
}

object ProgressShapes {

    private const val MAX_SLOTS = 8

    // ------------------------------------------------------------------ kind

    /** Same rule as the evaluator's roll-up: does [target] count its completed children? */
    fun countsChildren(target: Target, evaluator: TargetEvaluator): Boolean =
        target.rollupMode == RollupMode.COMPLETED_CHILDREN ||
            (target.rollupMode == null && target.trackingMode == TrackingMode.CHECKLIST && evaluator.childrenOf(target.id).isNotEmpty())

    fun kindOf(target: Target, evaluator: TargetEvaluator): ProgressKind = when {
        countsChildren(target, evaluator) -> ProgressKind.PARTS
        target.trackingMode == TrackingMode.STAY_UNDER -> ProgressKind.LIMIT
        target.aggregation == Aggregation.LATEST -> ProgressKind.READING
        target.aggregation == Aggregation.AVERAGE -> ProgressKind.AVERAGE
        target.trackingMode == TrackingMode.CHECKLIST -> ProgressKind.TICKS
        target.trackingMode == TrackingMode.REACH_TARGET && isTickCount(target, evaluator) -> ProgressKind.TICKS
        else -> ProgressKind.AMOUNT
    }

    /**
     * A count goal met by ticks: a small whole goal with reminder slots, or one whose every log
     * so far is a single tick of one.
     */
    private fun isTickCount(target: Target, evaluator: TargetEvaluator): Boolean {
        if (target.aggregation != Aggregation.SUM) return false
        val goal = target.targetValue ?: return false
        if (goal < 1.0 || goal > MAX_SLOTS || goal != floor(goal)) return false
        if (target.reminderTimes.isNotEmpty()) return true
        val logs = subtreeLogs(target, evaluator)
        return logs.isNotEmpty() && logs.all { it.value == 1.0 }
    }

    /** An overall total with an end date: worth a pace picture. */
    fun hasPace(target: Target): Boolean =
        (target.overallTargetValue ?: 0.0) > 0.0 && target.endDate != null && target.endDate >= target.startDate

    // ------------------------------------------------------------------ dots

    fun dayDots(evaluator: TargetEvaluator, target: Target, days: List<LocalDate>, today: LocalDate): List<DayDot> {
        val logs = subtreeLogs(target, evaluator).groupBy { it.localDate }.mapValues { (_, l) -> l.sumOf { it.value } }
        return days.map { d -> dayDot(evaluator, target, d, today, logs[d] ?: 0.0) }
    }

    private fun dayDot(evaluator: TargetEvaluator, target: Target, d: LocalDate, today: LocalDate, logged: Double): DayDot {
        val isToday = d == today
        val future = d > today
        val occ = evaluator.occurrenceOn(target.id, d, today)
        if (occ == null) {
            val mark = when {
                logged > 0.0 && !future -> DayMark.DONE
                isPaused(evaluator, target, d) -> DayMark.PAUSED
                future -> DayMark.FUTURE
                else -> DayMark.NOT_DUE
            }
            return DayDot(d, mark, if (mark == DayMark.DONE) 1 else 0, 1, isToday)
        }
        val goal = occ.target ?: 1.0
        val slots = if (!occ.flexible && goal >= 1.0 && goal <= MAX_SLOTS && goal == floor(goal)) goal.toInt() else 1
        val completed = occ.status == PeriodStatus.COMPLETED || occ.status == PeriodStatus.ON_TRACK

        if (!occ.flexible) {
            if (occ.dueDate == d) {
                val value = (occ.value ?: 0.0).coerceAtLeast(0.0)
                val done = if (completed) slots else minOf(slots, value.toInt())
                val mark = when {
                    completed -> DayMark.DONE
                    future -> DayMark.FUTURE_DUE
                    done > 0 -> DayMark.PARTIAL
                    isToday -> DayMark.DUE
                    else -> DayMark.MISSED
                }
                return DayDot(d, mark, done, slots, isToday)
            }
            // Inside the window but not the due day: only show what was logged.
            return when {
                logged > 0.0 && !future -> DayDot(d, DayMark.DONE, 1, 1, isToday)
                future -> DayDot(d, DayMark.FUTURE, 0, 1, isToday)
                else -> DayDot(d, DayMark.NOT_DUE, 0, 1, isToday)
            }
        }

        // A flexible window: done on the days something was logged.
        val dueDate = occ.dueDate
        val mark = when {
            logged > 0.0 && !future -> DayMark.DONE
            future -> if (dueDate == d && !completed) DayMark.FUTURE_DUE else DayMark.FUTURE
            completed -> DayMark.NOT_DUE
            dueDate == d -> if (isToday) DayMark.DUE else DayMark.MISSED
            dueDate != null && d > dueDate -> DayMark.MISSED
            else -> DayMark.OPEN
        }
        return DayDot(d, mark, if (mark == DayMark.DONE) 1 else 0, 1, isToday)
    }

    private fun isPaused(evaluator: TargetEvaluator, target: Target, d: LocalDate): Boolean {
        var t: Target? = target
        var guard = 0
        while (t != null && guard++ < 32) {
            if (t.pauses.any { d in it }) return true
            t = t.parentId?.let(evaluator::target)
        }
        return false
    }

    /**
     * Calendar rows, Monday first, for the dots of one month (in order). Days outside the month
     * are null, so each row has exactly seven cells.
     */
    fun monthGrid(dots: List<DayDot>): List<List<DayDot?>> {
        if (dots.isEmpty()) return emptyList()
        val lead = dots.first().date.dayOfWeek.isoDayNumber - 1
        val cells: List<DayDot?> = List(lead) { null } + dots
        val padded = cells + List((7 - cells.size % 7) % 7) { null }
        return padded.chunked(7)
    }

    // ------------------------------------------------------------------ readings and averages

    fun readingSeries(evaluator: TargetEvaluator, target: Target, from: LocalDate, to: LocalDate): ReadingSeries {
        // One reading per day: the last one logged that day.
        val byDay = subtreeLogs(target, evaluator)
            .groupBy { it.localDate }
            .map { (day, logs) -> ReadingPoint(day, logs.maxWith(compareBy<TargetLog> { it.loggedAt }).value) }
            .sortedBy { it.date }
        return ReadingSeries(
            points = byDay.filter { it.date in from..to },
            carriedIn = byDay.lastOrNull { it.date < from },
            first = byDay.firstOrNull(),
            latest = byDay.lastOrNull { it.date <= to },
            goal = target.targetValue
        )
    }

    /** Recent readings (one per day, the last of the day), oldest first, for a small line. */
    fun recentReadings(evaluator: TargetEvaluator, target: Target, upTo: LocalDate, count: Int = 8): List<Double> =
        subtreeLogs(target, evaluator).filter { it.localDate <= upTo }
            .groupBy { it.localDate }.toList().sortedBy { it.first }
            .map { (_, logs) -> logs.maxWith(compareBy<TargetLog> { it.loggedAt }).value }
            .takeLast(count)

    fun averageSeries(evaluator: TargetEvaluator, target: Target, days: List<LocalDate>, today: LocalDate): List<AverageDay> {
        val totals = dayTotals(evaluator, target)
        val out = ArrayList<AverageDay>()
        var window: LocalDate? = null
        var sum = 0.0
        var n = 0
        for (d in days) {
            val occ = evaluator.occurrenceOn(target.id, d, today)
            val ws = occ?.windowStart
            if (ws != window) {
                window = ws
                sum = 0.0
                n = 0
                // Days of this window before the period count towards its running average.
                if (ws != null && ws < d) {
                    totals.forEach { (day, v) -> if (day >= ws && day < d) { sum += v; n++ } }
                }
            }
            val v = if (d > today) null else totals[d]
            if (v != null) {
                sum += v
                n++
            }
            out += AverageDay(d, v, if (n > 0 && d <= today && occ != null) round2(sum / n) else null, ws)
        }
        return out
    }

    /** Total logged per day, only for days with entries (a missing day is not a zero). */
    private fun dayTotals(evaluator: TargetEvaluator, target: Target): Map<LocalDate, Double> =
        subtreeLogs(target, evaluator).groupBy { it.localDate }.mapValues { (_, l) -> round2(l.sumOf { it.value }) }

    /** The day totals logged in the last [count] days up to [upTo], oldest first, skipping empty days. */
    fun recentDayTotals(evaluator: TargetEvaluator, target: Target, upTo: LocalDate, count: Int = 14): List<Double> {
        val totals = dayTotals(evaluator, target)
        return (count - 1 downTo 0).mapNotNull { totals[upTo.minus(it, DateTimeUnit.DAY)] }
    }

    // ------------------------------------------------------------------ limits

    fun limitSeries(evaluator: TargetEvaluator, target: Target, days: List<LocalDate>, today: LocalDate): List<LimitDay> {
        val totals = dayTotals(evaluator, target)
        val out = ArrayList<LimitDay>()
        var window: LocalDate? = null
        var running = 0.0
        for (d in days) {
            val occ = evaluator.occurrenceOn(target.id, d, today)
            if (occ == null) {
                window = null
                out += LimitDay(d, null, null, null, null)
                continue
            }
            if (occ.windowStart != window) {
                window = occ.windowStart
                val ws = occ.windowStart
                running = totals.entries.filter { it.key >= ws && it.key < d }.sumOf { it.value }
            }
            running += if (d > today) 0.0 else totals[d] ?: 0.0
            out += LimitDay(d, if (d > today) null else round2(running), occ.target, occ.windowStart, occ.windowEnd)
        }
        return out
    }

    /** The last [count] limit windows up to the one holding [today], oldest first. */
    fun limitHistory(evaluator: TargetEvaluator, target: Target, today: LocalDate, count: Int = 6): List<LimitGauge> {
        val out = ArrayList<LimitGauge>()
        var d = today
        var guard = 0
        while (out.size < count && d >= target.startDate && guard++ < count * 40) {
            val occ = evaluator.occurrenceOn(target.id, d, today)
            if (occ == null) {
                d = d.minus(1, DateTimeUnit.DAY)
                continue
            }
            val limit = occ.target
            if (limit != null && occ.windowEnd != FAR_FUTURE) {
                out += LimitGauge(occ.windowStart, occ.windowEnd, occ.value ?: 0.0, limit, today in occ.windowStart..occ.windowEnd)
            }
            if (occ.windowEnd == FAR_FUTURE) break
            d = occ.windowStart.minus(1, DateTimeUnit.DAY)
        }
        return out.reversed()
    }

    // ------------------------------------------------------------------ pace

    fun paceSeries(evaluator: TargetEvaluator, target: Target, today: LocalDate): PaceSeries? {
        if (!hasPace(target)) return null
        val start = target.startDate
        val end = target.endDate!!
        val total = target.overallTargetValue!!
        val last = minOf(today, end)
        val byDay = subtreeLogs(target, evaluator).filter { it.localDate in start..end }
            .groupBy { it.localDate }.mapValues { (_, l) -> l.sumOf { it.value } }
        val cumulative = ArrayList<Double>()
        var acc = 0.0
        var d = start
        while (d <= last) {
            acc += byDay[d] ?: 0.0
            cumulative += round2(acc)
            d = d.plus(1, DateTimeUnit.DAY)
        }
        val series = PaceSeries(start, end, total, cumulative, 0.0)
        val expected = if (cumulative.isEmpty()) 0.0 else series.expectedAt(cumulative.lastIndex)
        return series.copy(expected = round2(expected))
    }

    // ------------------------------------------------------------------ parts

    /** Each direct part of [parent] in the parent's window around [ref]: how many times it was due and done. */
    fun parts(evaluator: TargetEvaluator, parent: Target, ref: LocalDate, today: LocalDate): List<PartState> {
        val window = evaluator.occurrenceOn(parent.id, ref, today)
        val from = window?.windowStart ?: ref
        val to = window?.windowEnd?.let { if (it == FAR_FUTURE) maxOf(today, from) else it } ?: ref
        val range = from..to
        return evaluator.childrenOf(parent.id)
            .filter { it.status != TargetStatus.ARCHIVED && !it.isDeleted }
            .map { child ->
                val seen = HashMap<LocalDate, OccurrenceStatus>()
                var d = from
                var guard = 0
                while (d <= to && guard++ < 62) {
                    evaluator.occurrenceOn(child.id, d, today)?.let { occ ->
                        if (anchorOf(evaluator, child, occ) in range) seen.getOrPut(occ.windowStart) { occ }
                    }
                    d = d.plus(1, DateTimeUnit.DAY)
                }
                PartState(child, seen.size, seen.values.count { it.status == PeriodStatus.COMPLETED })
            }
    }

    /** The day an occurrence of a part counts on: its due day, the day it was finished, or when it starts. */
    private fun anchorOf(evaluator: TargetEvaluator, child: Target, occ: OccurrenceStatus): LocalDate {
        val due = occ.dueDate
        if (!occ.flexible && due != null) return due
        if (occ.status == PeriodStatus.COMPLETED) return completionDay(evaluator, child, occ)
        return if (occ.windowEnd == FAR_FUTURE) child.startDate else occ.windowEnd
    }

    private fun completionDay(evaluator: TargetEvaluator, child: Target, occ: OccurrenceStatus): LocalDate =
        subtreeLogs(child, evaluator).filter { it.localDate in occ.windowStart..occ.windowEnd }.maxOfOrNull { it.localDate }
            ?: occ.windowStart

    /** Per day: how many parts were finished that day and how many were due on it. */
    fun partsPerDay(evaluator: TargetEvaluator, parent: Target, days: List<LocalDate>, today: LocalDate): List<PartsDay> {
        val children = evaluator.childrenOf(parent.id).filter { it.status != TargetStatus.ARCHIVED }
        return days.map { d ->
            if (d > today) {
                val due = children.count { c -> evaluator.occurrenceOn(c.id, d, today)?.let { !it.flexible && it.dueDate == d } == true }
                return@map PartsDay(d, 0, due)
            }
            var done = 0
            var due = 0
            for (c in children) {
                val occ = evaluator.occurrenceOn(c.id, d, today) ?: continue
                if (!occ.flexible && occ.dueDate == d) due++
                if (occ.status == PeriodStatus.COMPLETED && completionDay(evaluator, c, occ) == d) done++
            }
            PartsDay(d, done, maxOf(due, done))
        }
    }

    // ------------------------------------------------------------------ overview

    /**
     * Across [targets], per day: occurrences due that day and how many of those were done, plus
     * days with activity on tasks that are not due on a fixed day.
     */
    fun dayTally(evaluator: TargetEvaluator, targets: List<Target>, days: List<LocalDate>, today: LocalDate): List<DayTally> =
        days.map { d ->
            var due = 0
            var done = 0
            var extra = 0
            for (t in targets) {
                val occ = evaluator.occurrenceOn(t.id, d, today) ?: continue
                val finished = occ.status == PeriodStatus.COMPLETED || occ.status == PeriodStatus.ON_TRACK
                if (occ.dueDate == d) {
                    due++
                    if (finished && d <= today) done++
                } else if (d <= today && hasLogOn(evaluator, t, d)) {
                    extra++
                }
            }
            DayTally(d, due, done, extra)
        }

    private fun hasLogOn(evaluator: TargetEvaluator, t: Target, d: LocalDate): Boolean =
        subtreeLogs(t, evaluator).any { it.localDate == d && it.value != 0.0 }

    // ------------------------------------------------------------------ glyph

    /**
     * A small picture of where [target] stands at [ref] (judged as of [today]), matching its
     * [kindOf]. [week] is the run of days a dot picture shows.
     */
    fun glyph(evaluator: TargetEvaluator, target: Target, today: LocalDate, week: List<LocalDate>, ref: LocalDate = today): ProgressGlyph =
        when (kindOf(target, evaluator)) {
            ProgressKind.TICKS -> ProgressGlyph.Dots(dayDots(evaluator, target, week, today))
            ProgressKind.READING -> ProgressGlyph.Spark(recentReadings(evaluator, target, ref), target.targetValue)
            ProgressKind.AVERAGE -> ProgressGlyph.Spark(recentDayTotals(evaluator, target, ref), target.targetValue)
            ProgressKind.LIMIT -> {
                val occ = evaluator.occurrenceOn(target.id, ref, today)
                ProgressGlyph.Gauge(occ?.value ?: 0.0, occ?.target ?: target.targetValue ?: 0.0)
            }
            ProgressKind.PARTS -> ProgressGlyph.Segments(
                parts(evaluator, target, ref, today).map { p -> if (p.due == 0) null else minOf(1.0, p.done.toDouble() / p.due) }
            )
            ProgressKind.AMOUNT -> {
                val occ = evaluator.occurrenceOn(target.id, ref, today)
                val goal = occ?.target
                val value = occ?.value ?: 0.0
                if (goal == null || goal <= 0.0) ProgressGlyph.Ring(0.0, false)
                else ProgressGlyph.Ring((value / goal).coerceIn(0.0, 1.0), value >= goal)
            }
        }

    // ------------------------------------------------------------------ helpers

    /** [target]'s own logs and those of all its descendants. */
    fun subtreeLogs(target: Target, evaluator: TargetEvaluator): List<TargetLog> {
        val out = ArrayList<TargetLog>()
        val seen = HashSet<String>()
        fun walk(t: Target) {
            if (!seen.add(t.id)) return
            out.addAll(evaluator.logsFor(t.id))
            evaluator.childrenOf(t.id).forEach(::walk)
        }
        walk(target)
        return out
    }
}
