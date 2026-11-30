package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** Stand-in for "no end": the window end of a ONCE task. */
val FAR_FUTURE: LocalDate = LocalDate(9999, 12, 31)

data class EvaluationResult(
    val targetId: String,
    val date: LocalDate,
    val windowStart: LocalDate,
    val windowEnd: LocalDate,
    /** null when the occurrence is flexible. For ONCE this is the deadline. */
    val dueDate: LocalDate?,
    val isDueOnDate: Boolean,
    val isOverdue: Boolean,
    /** null = NO_DATA or NOT_DUE. */
    val currentValue: Double?,
    val targetValue: Double?,
    /** target - current, for STAY_UNDER only. */
    val remaining: Double?,
    val status: PeriodStatus,
    val cycleCompleted: Int,
    val cycleScheduled: Int,
    val overallCurrentValue: Double?,
    val overallTargetValue: Double?,
    val currentStreak: Int
)

/** One scheduled instance of a target: the dates whose logs count towards it. */
data class Occurrence(
    val windowStart: LocalDate,
    val windowEnd: LocalDate,
    val dueDate: LocalDate?,
    val flexible: Boolean
) {
    operator fun contains(date: LocalDate): Boolean = date >= windowStart && date <= windowEnd
}

/** One occurrence with its value and status, from [TargetEvaluator.occurrenceOn]. */
data class OccurrenceStatus(
    val occurrence: Occurrence,
    val value: Double?,
    val target: Double?,
    val status: PeriodStatus
) {
    val windowStart: LocalDate get() = occurrence.windowStart
    val windowEnd: LocalDate get() = occurrence.windowEnd
    val dueDate: LocalDate? get() = occurrence.dueDate
    val flexible: Boolean get() = occurrence.flexible
}

private data class OccurrenceEval(val value: Double?, val target: Double?, val status: PeriodStatus)

/**
 * Pure, offline evaluation of targets against their logs.
 *
 * Build one instance per snapshot of data; it caches results internally and must not be reused
 * after targets or logs change. Soft-deleted rows are ignored.
 */
class TargetEvaluator(targets: Collection<Target>, logs: Collection<TargetLog>) {

    val targets: List<Target> = targets.filter { !it.isDeleted }

    private val byId: Map<String, Target> = this.targets.associateBy { it.id }
    private val childrenByParent: Map<String, List<Target>> = this.targets
        .filter { t -> t.parentId?.let(byId::containsKey) == true }
        .groupBy { it.parentId!! }
        .mapValues { (_, kids) -> kids.sortedBy { it.sortOrder } }
    private val logsByTarget: Map<String, List<TargetLog>> = logs
        .filter { !it.isDeleted && byId.containsKey(it.targetId) }
        .groupBy { it.targetId }

    private val evalCache = HashMap<String, OccurrenceEval>()
    private val subtreeLogCache = HashMap<String, List<TargetLog>>()
    private var depth = 0

    fun target(id: String): Target? = byId[id]
    fun childrenOf(id: String): List<Target> = childrenByParent[id].orEmpty()
    fun logsFor(id: String): List<TargetLog> = logsByTarget[id].orEmpty()

    // ---------------------------------------------------------------- public API

    /**
     * Evaluates [targetId] for the occurrence whose window contains [date].
     * [today] decides whether that window is still open; pass a later [today] to judge history.
     */
    fun evaluate(targetId: String, date: LocalDate, today: LocalDate = date): EvaluationResult {
        val t = byId[targetId] ?: return notDue(targetId, date, null, 0, 0, 0)
        val cycle = cycleOf(t, date)
        val inCycle = occurrencesInCycle(t, cycle).filter { effectiveType(t) != RecurrenceType.ONCE || occurrenceAt(t, date) != null }
        val scheduled = inCycle.size
        val completed = inCycle.count { evalOccurrence(t, it, today).status == PeriodStatus.COMPLETED }
        val streak = streak(t, date, today)

        val occ = occurrenceAt(t, date) ?: return notDue(targetId, date, t, completed, scheduled, streak)
        val ev = evalOccurrence(t, occ, today)

        val isOnce = effectiveType(t) == RecurrenceType.ONCE
        val overdue = isOnce && t.archivedAt == null && t.endDate != null && today > t.endDate &&
            ev.status != PeriodStatus.COMPLETED && t.trackingMode != TrackingMode.STAY_UNDER
        val remaining = if (t.trackingMode == TrackingMode.STAY_UNDER && ev.value != null && ev.target != null) {
            round2(ev.target - ev.value)
        } else {
            null
        }

        return EvaluationResult(
            targetId = targetId,
            date = date,
            windowStart = occ.windowStart,
            windowEnd = occ.windowEnd,
            dueDate = occ.dueDate,
            isDueOnDate = occ.flexible || occ.dueDate == date,
            isOverdue = overdue,
            currentValue = ev.value?.let(::round2),
            targetValue = ev.target,
            remaining = remaining,
            status = ev.status,
            cycleCompleted = completed,
            cycleScheduled = scheduled,
            overallCurrentValue = overallValue(t),
            overallTargetValue = t.overallTargetValue,
            currentStreak = streak
        )
    }

    /** The target's value for a single calendar day, for charts. null when there is no data. */
    fun valueOn(targetId: String, date: LocalDate): Double? {
        val t = byId[targetId] ?: return null
        val day = Occurrence(date, date, date, flexible = false)
        val source = if (rollupOf(t) == RollupMode.SUM_LOGS) subtreeLogs(t) else logsFor(t.id)
        return aggregate(source, t.aggregation, day)
    }

    /**
     * The occurrence whose window contains [date] and how it stands as of [today], without the
     * streak and cycle counts [evaluate] works out. Null when nothing is scheduled then.
     */
    fun occurrenceOn(targetId: String, date: LocalDate, today: LocalDate = date): OccurrenceStatus? {
        val t = byId[targetId] ?: return null
        val occ = occurrenceAt(t, date) ?: return null
        val ev = evalOccurrence(t, occ, today)
        return OccurrenceStatus(occ, ev.value?.let(::round2), ev.target, ev.status)
    }

    /** The schedule type that applies: INHERIT without a parent behaves as ONCE. */
    fun recurrenceOf(t: Target): RecurrenceType = effectiveType(t)

    /** True when at least one direct child has an occurrence in the window containing [date]. */
    fun hasChildOccurrences(targetId: String, date: LocalDate, today: LocalDate = date): Boolean {
        val t = byId[targetId] ?: return false
        val occ = occurrenceAt(t, date) ?: return false
        return childOccurrences(t, occ, today).isNotEmpty()
    }

    /** Whether [t] and all of its ancestors are scheduled on [date] (started, not ended, not paused). */
    fun isSchedulable(t: Target, date: LocalDate, ignoreEnd: Boolean = false): Boolean {
        if (!selfActive(t, date, ignoreEnd)) return false
        var p = parentOf(t)
        var guard = 0
        while (p != null && guard++ < MAX_DEPTH) {
            if (!selfActive(p, date, ignoreEnd = false)) return false
            p = parentOf(p)
        }
        return true
    }

    // ---------------------------------------------------------------- scheduling

    private fun parentOf(t: Target): Target? = t.parentId?.let(byId::get)

    private fun effectiveType(t: Target): RecurrenceType =
        if (t.recurrence.type == RecurrenceType.INHERIT && parentOf(t) == null) RecurrenceType.ONCE else t.recurrence.type

    private fun selfActive(t: Target, date: LocalDate, ignoreEnd: Boolean): Boolean {
        if (date < t.startDate) return false
        if (t.archivedAt != null && date > t.archivedAt) return false
        val end = t.endDate
        if (!ignoreEnd && end != null && date > end && effectiveType(t) != RecurrenceType.ONCE) return false
        if (t.pauses.any { date in it }) return false
        return true
    }

    private fun cycleOf(t: Target, date: LocalDate, guard: Int = 0): Pair<LocalDate, LocalDate> =
        when (effectiveType(t)) {
            RecurrenceType.DAILY -> date to date
            RecurrenceType.WEEKLY -> {
                val monday = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                monday to monday.plus(6, DateTimeUnit.DAY)
            }
            RecurrenceType.MONTHLY -> {
                val first = LocalDate(date.year, date.month, 1)
                first to first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
            }
            RecurrenceType.N_DAYS -> {
                val k = max(1, t.recurrence.interval)
                val index = t.startDate.daysUntil(date).floorDiv(k)
                val start = t.startDate.plus(index * k, DateTimeUnit.DAY)
                start to start.plus(k - 1, DateTimeUnit.DAY)
            }
            RecurrenceType.ONCE -> {
                val end = t.endDate
                t.startDate to (if (t.trackingMode == TrackingMode.STAY_UNDER && end != null) end else FAR_FUTURE)
            }
            RecurrenceType.INHERIT -> {
                val parent = parentOf(t)
                if (parent == null || guard > MAX_DEPTH) t.startDate to FAR_FUTURE else cycleOf(parent, date, guard + 1)
            }
        }

    private fun occurrencesInCycle(t: Target, cycle: Pair<LocalDate, LocalDate>, guard: Int = 0): List<Occurrence> {
        val (cycleStart, cycleEnd) = cycle
        val rule = t.recurrence

        val fixed: List<LocalDate>? = when (effectiveType(t)) {
            RecurrenceType.ONCE ->
                return listOf(Occurrence(cycleStart, cycleEnd, t.endDate, flexible = true))

            RecurrenceType.INHERIT -> {
                val parent = parentOf(t)
                if (parent == null || guard > MAX_DEPTH) return emptyList()
                return occurrencesInCycle(parent, cycle, guard + 1).filter { occ ->
                    val due = occ.dueDate
                    if (!occ.flexible && due != null) isSchedulable(t, due) else anyActiveDay(t, occ.windowStart, occ.windowEnd)
                }
            }

            RecurrenceType.DAILY ->
                if (rule.daysOfWeek.isEmpty() || cycleStart.dayOfWeek in rule.daysOfWeek) listOf(cycleStart) else emptyList()

            RecurrenceType.WEEKLY ->
                if (rule.daysOfWeek.isEmpty()) null else daysBetween(cycleStart, cycleEnd).filter { it.dayOfWeek in rule.daysOfWeek }

            RecurrenceType.MONTHLY ->
                if (rule.daysOfMonth.isEmpty()) {
                    null
                } else {
                    rule.daysOfMonth.map { min(max(it, 1), cycleEnd.day) }.distinct().sorted()
                        .map { LocalDate(cycleStart.year, cycleStart.month, it) }
                }

            RecurrenceType.N_DAYS -> listOf(cycleStart)
        }

        if (fixed == null) {
            return if (anyActiveDay(t, cycleStart, cycleEnd)) {
                listOf(Occurrence(cycleStart, cycleEnd, null, flexible = true))
            } else {
                emptyList()
            }
        }

        val regular = fixed.filter { it !in t.excludedDates && isSchedulable(t, it) }
        val extra = t.extraDates.filter { it >= cycleStart && it <= cycleEnd && isSchedulable(t, it, ignoreEnd = true) }
        val due = (regular + extra).distinct().sorted()

        return due.mapIndexed { i, d ->
            Occurrence(
                windowStart = if (i == 0) cycleStart else due[i - 1].plus(1, DateTimeUnit.DAY),
                windowEnd = if (i == due.lastIndex) cycleEnd else d,
                dueDate = d,
                flexible = false
            )
        }
    }

    private fun occurrenceAt(t: Target, date: LocalDate): Occurrence? {
        val isExtra = date in t.extraDates
        if (!isSchedulable(t, date, ignoreEnd = isExtra)) return null
        val cycle = cycleOf(t, date)
        if (date < cycle.first || date > cycle.second) return null
        return occurrencesInCycle(t, cycle).firstOrNull { date in it }
    }

    private fun anyActiveDay(t: Target, from: LocalDate, to: LocalDate): Boolean {
        var d = maxOf(from, t.startDate)
        if (d > to) return false
        if (to == FAR_FUTURE || d.daysUntil(to) > 62) return isSchedulable(t, d)
        while (d <= to) {
            if (isSchedulable(t, d)) return true
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return false
    }

    // ---------------------------------------------------------------- values & status

    private fun rollupOf(t: Target): RollupMode? {
        if (t.rollupMode == RollupMode.COMPLETED_CHILDREN) return RollupMode.COMPLETED_CHILDREN
        if (childrenOf(t.id).isEmpty()) return null
        return t.rollupMode ?: if (t.trackingMode == TrackingMode.CHECKLIST) RollupMode.COMPLETED_CHILDREN else RollupMode.SUM_LOGS
    }

    private fun subtreeLogs(t: Target): List<TargetLog> = subtreeLogCache.getOrPut(t.id) {
        val out = ArrayList<TargetLog>()
        val seen = HashSet<String>()
        fun walk(x: Target) {
            if (!seen.add(x.id)) return
            out.addAll(logsFor(x.id))
            childrenOf(x.id).forEach(::walk)
        }
        walk(t)
        out
    }

    private fun aggregate(logs: List<TargetLog>, aggregation: Aggregation, occ: Occurrence): Double? =
        when (aggregation) {
            Aggregation.SUM -> logs.filter { it.localDate in occ }.sumOf { it.value }
            Aggregation.AVERAGE -> {
                val dailyTotals = logs.filter { it.localDate in occ }.groupBy { it.localDate }.values.map { day -> day.sumOf { it.value } }
                if (dailyTotals.isEmpty()) null else dailyTotals.sum() / dailyTotals.size
            }
            Aggregation.LATEST -> logs.filter { it.localDate <= occ.windowEnd }
                .maxWithOrNull(compareBy<TargetLog>({ it.localDate }, { it.loggedAt }))?.value
        }

    private fun evalOccurrence(t: Target, occ: Occurrence, today: LocalDate): OccurrenceEval {
        val key = "${t.id}|${occ.windowStart}|${occ.windowEnd}|$today"
        evalCache[key]?.let { return it }
        if (depth > MAX_DEPTH) return OccurrenceEval(null, null, PeriodStatus.NOT_DUE)
        depth++
        try {
            val rollup = rollupOf(t)
            val value: Double?
            var target: Double?
            if (rollup == RollupMode.COMPLETED_CHILDREN) {
                val own = logsFor(t.id).filter { it.localDate in occ }.sumOf { it.value }
                val kids = childOccurrences(t, occ, today)
                value = own + kids.count { it.status == PeriodStatus.COMPLETED }
                target = t.targetValue ?: if (kids.isEmpty()) 1.0 else kids.size.toDouble()
            } else {
                val source = if (rollup == RollupMode.SUM_LOGS) subtreeLogs(t) else logsFor(t.id)
                value = aggregate(source, t.aggregation, occ)
                target = t.targetValue ?: if (t.trackingMode == TrackingMode.CHECKLIST) 1.0 else null
            }
            if (t.targetValue != null && target != null) target = scaleForPartialCycle(t, occ, target)

            val result = OccurrenceEval(value, target, statusOf(t, value, target, closed = today > occ.windowEnd))
            evalCache[key] = result
            return result
        } finally {
            depth--
        }
    }

    private fun statusOf(t: Target, value: Double?, target: Double?, closed: Boolean): PeriodStatus {
        if (value == null || target == null) return PeriodStatus.NO_DATA
        val v = round2(value)
        val goal = round2(target)
        return when (t.trackingMode) {
            TrackingMode.STAY_UNDER -> when {
                v > goal -> PeriodStatus.EXCEEDED
                closed -> PeriodStatus.COMPLETED
                else -> PeriodStatus.ON_TRACK
            }
            TrackingMode.REACH_DOWN_TO -> when {
                v <= goal -> PeriodStatus.COMPLETED
                closed -> PeriodStatus.MISSED
                else -> PeriodStatus.IN_PROGRESS
            }
            TrackingMode.CHECKLIST, TrackingMode.REACH_TARGET -> when {
                v >= goal && t.aggregation == Aggregation.AVERAGE && !closed -> PeriodStatus.ON_TRACK
                v >= goal -> PeriodStatus.COMPLETED
                closed -> PeriodStatus.MISSED
                else -> PeriodStatus.IN_PROGRESS
            }
        }
    }

    /** A flexible REACH_TARGET + SUM target that starts or ends mid-cycle gets a proportional target, rounded up. */
    private fun scaleForPartialCycle(t: Target, occ: Occurrence, base: Double): Double {
        if (t.trackingMode != TrackingMode.REACH_TARGET || t.aggregation != Aggregation.SUM) return base
        if (!occ.flexible || occ.windowEnd == FAR_FUTURE) return base
        val total = occ.windowStart.daysUntil(occ.windowEnd) + 1
        val from = maxOf(occ.windowStart, t.startDate)
        val to = minOf(occ.windowEnd, t.endDate ?: occ.windowEnd)
        val active = from.daysUntil(to) + 1
        return if (active <= 0 || active >= total) base else ceil(base * active / total)
    }

    /** Evaluations of every direct-child occurrence that belongs to the parent window [occ]. */
    private fun childOccurrences(parent: Target, occ: Occurrence, today: LocalDate): List<OccurrenceEval> {
        val out = ArrayList<OccurrenceEval>()
        for (child in childrenOf(parent.id)) {
            if (effectiveType(child) == RecurrenceType.ONCE) {
                val childOcc = occurrencesInCycle(child, cycleOf(child, child.startDate)).first()
                val ev = evalOccurrence(child, childOcc, today)
                val done = ev.status == PeriodStatus.COMPLETED
                if (!done && child.status == TargetStatus.ARCHIVED) continue
                // A ONCE child counts in the window where it was completed, or where it starts until then.
                val anchor = if (done) completionDate(child, childOcc) else child.startDate
                if (anchor in occ) out += ev
                continue
            }

            val seen = HashSet<LocalDate>()
            var d = maxOf(occ.windowStart, child.startDate)
            val last = if (occ.windowEnd == FAR_FUTURE) maxOf(today, occ.windowStart) else occ.windowEnd
            var guard = 0
            while (d <= last && guard++ < 400) {
                val cycle = cycleOf(child, d)
                for (childOcc in occurrencesInCycle(child, cycle)) {
                    val ev = evalOccurrence(child, childOcc, today)
                    val due = childOcc.dueDate
                    val anchor = when {
                        !childOcc.flexible && due != null -> due
                        ev.status == PeriodStatus.COMPLETED -> completionDate(child, childOcc)
                        else -> childOcc.windowEnd
                    }
                    if (anchor in occ && seen.add(childOcc.windowStart)) out += ev
                }
                if (cycle.second == FAR_FUTURE) break
                d = cycle.second.plus(1, DateTimeUnit.DAY)
            }
        }
        return out
    }

    /** Day of the last log that counted towards [occ]; approximates when it was completed. */
    private fun completionDate(t: Target, occ: Occurrence): LocalDate =
        subtreeLogs(t).filter { it.localDate in occ }.maxOfOrNull { it.localDate } ?: occ.windowStart

    private fun overallValue(t: Target): Double? {
        if (t.overallTargetValue == null) return null
        val end = t.endDate ?: FAR_FUTURE
        return round2(subtreeLogs(t).filter { it.localDate >= t.startDate && it.localDate <= end }.sumOf { it.value })
    }

    // ---------------------------------------------------------------- streaks

    /**
     * Consecutive COMPLETED occurrences walking back from [date], following [Target.seriesId].
     * NOT_DUE / NO_DATA and a still-open unfinished occurrence are skipped; MISSED / EXCEEDED end it.
     */
    private fun streak(t: Target, date: LocalDate, today: LocalDate): Int {
        val series = if (t.seriesId != null) targets.filter { it.seriesId == t.seriesId } else listOf(t)
        val earliest = series.minOf { it.startDate }
        var count = 0
        var d = date
        var steps = 0
        while (d >= earliest && steps++ < 1000) {
            val member = series
                .filter { it.startDate <= d && (it.endDate == null || d <= it.endDate || effectiveType(it) == RecurrenceType.ONCE) }
                .maxByOrNull { it.startDate }
            val occ = member?.let { occurrenceAt(it, d) }
            if (member == null || occ == null) {
                d = d.minus(1, DateTimeUnit.DAY)
                continue
            }
            when (evalOccurrence(member, occ, today).status) {
                PeriodStatus.COMPLETED -> count++
                PeriodStatus.MISSED, PeriodStatus.EXCEEDED -> return count
                PeriodStatus.IN_PROGRESS, PeriodStatus.ON_TRACK -> if (today > occ.windowEnd) return count
                PeriodStatus.NOT_DUE, PeriodStatus.NO_DATA -> Unit
            }
            d = occ.windowStart.minus(1, DateTimeUnit.DAY)
        }
        return count
    }

    // ---------------------------------------------------------------- helpers

    private fun notDue(targetId: String, date: LocalDate, t: Target?, completed: Int, scheduled: Int, streak: Int) =
        EvaluationResult(
            targetId = targetId,
            date = date,
            windowStart = date,
            windowEnd = date,
            dueDate = null,
            isDueOnDate = false,
            isOverdue = false,
            currentValue = null,
            targetValue = t?.targetValue,
            remaining = null,
            status = PeriodStatus.NOT_DUE,
            cycleCompleted = completed,
            cycleScheduled = scheduled,
            overallCurrentValue = t?.let(::overallValue),
            overallTargetValue = t?.overallTargetValue,
            currentStreak = streak
        )

    private fun daysBetween(from: LocalDate, to: LocalDate): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        var d = from
        while (d <= to) {
            out += d
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    private companion object {
        const val MAX_DEPTH = 32
    }
}

internal fun round2(x: Double): Double = round(x * 100.0) / 100.0
