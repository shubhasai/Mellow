package com.olyxit.mellow.ui.target

import com.olyxit.mellow.shared.engine.FAR_FUTURE
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.countWord
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

internal enum class ProgressWeekState { ON_TRACK, BEHIND, QUIET }

/** One row of the Progress overview: where a top-level target stands this week. */
internal data class ProgressWeekRow(
    val target: Target,
    val line: String,
    val fraction: Float?,
    val over: Boolean,
    val state: ProgressWeekState
)

internal fun progressWeekRow(target: Target, evaluator: TargetEvaluator, today: LocalDate): ProgressWeekRow {
    if (target.recurrence.type == RecurrenceType.DAILY) {
        val evs = ProgressPeriod(ProgressPeriodKind.WEEK, today).days().map { evaluator.evaluate(target.id, it, today) }
        val due = evs.filter { it.status != PeriodStatus.NOT_DUE }
        if (due.isEmpty()) return ProgressWeekRow(target, "Nothing due this week", null, false, ProgressWeekState.QUIET)
        val done = due.count { it.status == PeriodStatus.COMPLETED || it.status == PeriodStatus.ON_TRACK }
        val exceededToday = evs.any { it.date == today && it.status == PeriodStatus.EXCEEDED }
        val duePast = due.count { it.date < today }
        val donePast = due.count { it.date < today && it.status == PeriodStatus.COMPLETED }
        val onTrack = !exceededToday && donePast * 2 >= duePast
        val line = if (target.trackingMode == TrackingMode.STAY_UNDER) {
            "Under the limit on $done of ${due.size} days"
        } else {
            "$done of ${due.size} days done"
        }
        return ProgressWeekRow(
            target, line, done.toFloat() / due.size, exceededToday,
            if (onTrack) ProgressWeekState.ON_TRACK else ProgressWeekState.BEHIND
        )
    }

    val ev = evaluator.evaluate(target.id, today, today)
    val state = when (ev.status) {
        PeriodStatus.NOT_DUE -> ProgressWeekState.QUIET
        PeriodStatus.COMPLETED, PeriodStatus.ON_TRACK -> ProgressWeekState.ON_TRACK
        PeriodStatus.NO_DATA, PeriodStatus.EXCEEDED, PeriodStatus.MISSED -> ProgressWeekState.BEHIND
        PeriodStatus.IN_PROGRESS -> {
            val cur = ev.currentValue
            val goal = ev.targetValue
            val onTrack = when {
                ev.windowEnd == FAR_FUTURE || target.trackingMode == TrackingMode.REACH_DOWN_TO -> !ev.isOverdue
                cur == null || goal == null || goal <= 0.0 -> false
                else -> {
                    // On pace: at least the share of the window that has already gone by.
                    val length = ev.windowStart.daysUntil(ev.windowEnd) + 1
                    val gone = ev.windowStart.daysUntil(today).coerceIn(0, length)
                    cur / goal >= gone.toDouble() / length - 1e-9
                }
            }
            if (onTrack) ProgressWeekState.ON_TRACK else ProgressWeekState.BEHIND
        }
    }
    val line = if (ev.status == PeriodStatus.NOT_DUE) "Nothing due this week" else progressStateLine(target, ev)
    return ProgressWeekRow(target, line, progressFraction(target, ev), ev.status == PeriodStatus.EXCEEDED, state)
}

/** "Four of nine on track this week". */
internal fun progressWeekHeadline(rows: List<ProgressWeekRow>): String {
    if (rows.isEmpty()) return "Nothing to track yet"
    val counted = rows.count { it.state != ProgressWeekState.QUIET }
    val on = rows.count { it.state == ProgressWeekState.ON_TRACK }
    return when {
        counted == 0 -> "A quiet week so far"
        on == counted && counted == 1 -> "On track this week"
        on == counted -> "All ${countWord(counted).lowercase()} on track this week"
        on == 0 -> "None on track yet this week"
        else -> "${countWord(on)} of ${countWord(counted).lowercase()} on track this week"
    }
}
