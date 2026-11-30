package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.material3.Text
import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SecondaryButton
import com.olyxit.mellow.ui.components.SegmentedSwitch
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.monthShort
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.progressText
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

// Pieces shared by the progress, log and notes screens (workstream B2).

internal enum class ProgressPeriodKind { WEEK, MONTH }

/** A calendar week (Monday to Sunday) or month containing [anchor]. */
internal data class ProgressPeriod(val kind: ProgressPeriodKind, val anchor: LocalDate) {
    val start: LocalDate = when (kind) {
        ProgressPeriodKind.WEEK -> anchor.minus(anchor.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        ProgressPeriodKind.MONTH -> LocalDate(anchor.year, anchor.month, 1)
    }
    val end: LocalDate = when (kind) {
        ProgressPeriodKind.WEEK -> start.plus(6, DateTimeUnit.DAY)
        ProgressPeriodKind.MONTH -> start.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
    }

    operator fun contains(date: LocalDate): Boolean = date >= start && date <= end

    fun step(by: Int): ProgressPeriod = when (kind) {
        ProgressPeriodKind.WEEK -> copy(anchor = start.plus(by * 7, DateTimeUnit.DAY))
        ProgressPeriodKind.MONTH -> copy(anchor = start.plus(by, DateTimeUnit.MONTH))
    }

    fun withKind(newKind: ProgressPeriodKind, today: LocalDate): ProgressPeriod {
        // Keep looking at the same stretch of time: today when it is inside, otherwise the start.
        val keep = if (today in this) today else start
        return ProgressPeriod(newKind, keep)
    }

    /** Every day in the period, in order. */
    fun days(): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        var d = start
        while (d <= end) {
            out += d
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    /** "23–29 November", "30 Nov – 6 Dec", "November", "October 2025". */
    fun label(today: LocalDate): String = when (kind) {
        ProgressPeriodKind.WEEK -> {
            val year = if (end.year != today.year) " ${end.year}" else ""
            if (start.month == end.month) "${start.day}–${end.day} ${progressMonthName(end)}$year"
            else "${start.day} ${monthShort(start)} – ${end.day} ${monthShort(end)}$year"
        }
        ProgressPeriodKind.MONTH -> progressMonthName(start) + if (start.year != today.year) " ${start.year}" else ""
    }

    /** "this week", "last week", "the week of 9 Nov", "this month", "in October". */
    fun phrase(today: LocalDate): String = when (kind) {
        ProgressPeriodKind.WEEK -> when {
            today in this -> "this week"
            today in step(1) -> "last week"
            else -> "the week of ${start.day} ${monthShort(start)}"
        }
        ProgressPeriodKind.MONTH -> if (today in this) "this month" else "in ${label(today)}"
    }

    /** A title for the period on its own: "This week", "Last week", "Week of 9 Nov", "This month", "October". */
    fun title(today: LocalDate): String = when (kind) {
        ProgressPeriodKind.WEEK -> when {
            today in this -> "This week"
            today in step(1) -> "Last week"
            else -> "Week of ${start.day} ${monthShort(start)}"
        }
        ProgressPeriodKind.MONTH -> if (today in this) "This month" else label(today)
    }
}

internal fun progressMonthName(date: LocalDate): String = date.month.name.lowercase().replaceFirstChar { it.uppercase() }

/** Week / Month switch with the period name between previous and next. */
@Composable
internal fun ProgressPeriodBar(
    period: ProgressPeriod,
    today: LocalDate,
    onChange: (ProgressPeriod) -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        SegmentedSwitch(
            options = listOf(ProgressPeriodKind.WEEK to "Week", ProgressPeriodKind.MONTH to "Month"),
            selected = period.kind,
            onSelect = { onChange(period.withKind(it, today)) }
        )
        trailing?.invoke()
    }
    val canGoNext = period.end < today
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        CircleAction(
            modifier = Modifier.rotate(180f),
            icon = MellowIcons.ChevronRight,
            style = CircleStyle.Plain,
            contentDescription = "Previous",
            onClick = { onChange(period.step(-1)) }
        )
        Text(period.label(today), style = MellowTheme.type.rowTitle)
        CircleAction(
            modifier = Modifier.alpha(if (canGoNext) 1f else 0.3f),
            icon = MellowIcons.ChevronRight,
            style = CircleStyle.Plain,
            contentDescription = "Next",
            onClick = if (canGoNext) ({ onChange(period.step(1)) }) else null
        )
    }
}

/** Shown when the target id no longer exists (deleted, undone). */
@Composable
internal fun ProgressMissingTarget() {
    val nav = LocalNavigator.current
    SceneSheetScaffold(Scene.HOME) {
        SheetHeader(title = "This task is gone", subtitle = "It may have been deleted or undone.")
        SecondaryButton("Go back", onClick = { nav.pop() })
    }
}

/** "Pull Day · Lat Pulldown", or just the title for a top-level target. */
internal fun progressKicker(target: Target, evaluator: TargetEvaluator, suffix: String? = null): String {
    val parent = target.parentId?.let(evaluator::target)
    val base = if (parent != null) "${parent.title} · ${target.title}" else target.title
    return if (suffix != null) "$base · $suffix" else base
}

/** Same rule as the engine's private rollup: does this parent count completed children? */
internal fun progressCountsChildren(target: Target, evaluator: TargetEvaluator): Boolean =
    target.rollupMode == RollupMode.COMPLETED_CHILDREN ||
        (target.rollupMode == null && target.trackingMode == TrackingMode.CHECKLIST && evaluator.childrenOf(target.id).isNotEmpty())

private fun isSimpleCheck(target: Target, ev: EvaluationResult): Boolean =
    target.trackingMode == TrackingMode.CHECKLIST && (ev.targetValue ?: 1.0) == 1.0

/** One plain line for where a target stands in one evaluation: "6 of 14 questions", "$103.50 left of $500". */
internal fun progressStateLine(target: Target, ev: EvaluationResult): String {
    val unit = target.unit
    val current = ev.currentValue
    val goal = ev.targetValue
    val remaining = ev.remaining
    val progress = progressText(ev.currentValue, ev.targetValue, unit)
    return when (ev.status) {
        PeriodStatus.NOT_DUE -> if (target.status == TargetStatus.PAUSED) "Paused" else "Not due"
        PeriodStatus.NO_DATA -> "Nothing logged yet"
        PeriodStatus.EXCEEDED -> ev.remaining?.let { "Over by ${amount(-it, unit)}" } ?: progress
        PeriodStatus.ON_TRACK -> when {
            target.trackingMode == TrackingMode.STAY_UNDER && remaining != null && goal != null ->
                "${amount(remaining, unit)} left of ${amount(goal, unit)}"
            else -> "On track · $progress"
        }
        PeriodStatus.COMPLETED -> if (isSimpleCheck(target, ev)) "Done" else "Done · $progress"
        PeriodStatus.MISSED -> if (isSimpleCheck(target, ev)) "Not done" else "Ended at $progress"
        PeriodStatus.IN_PROGRESS -> {
            val base = when {
                isSimpleCheck(target, ev) -> "Not done yet"
                target.trackingMode == TrackingMode.REACH_DOWN_TO && current != null && goal != null ->
                    "${amount(current, unit)} · aiming for ${amount(goal, unit)}"
                else -> progress
            }
            if (ev.isOverdue) "$base · past the deadline" else base
        }
    }
}

/** Fill for a [com.olyxit.mellow.ui.components.ProgressLine], or null when a bar would not mean anything. */
internal fun progressFraction(target: Target, ev: EvaluationResult): Float? {
    if (ev.status == PeriodStatus.COMPLETED) return 1f
    if (ev.status == PeriodStatus.NOT_DUE || ev.status == PeriodStatus.NO_DATA) return null
    if (target.trackingMode == TrackingMode.REACH_DOWN_TO) return null
    val cur = ev.currentValue ?: return null
    val goal = ev.targetValue ?: return null
    if (goal <= 0.0) return null
    return (cur / goal).toFloat().coerceIn(0f, 1f)
}

/** [target] and all of its descendants, parents before children. */
internal fun progressSubtree(target: Target, evaluator: TargetEvaluator): List<Target> {
    val out = ArrayList<Target>()
    val seen = HashSet<String>()
    fun walk(t: Target) {
        if (!seen.add(t.id)) return
        out += t
        evaluator.childrenOf(t.id).sortedBy { it.sortOrder }.forEach(::walk)
    }
    walk(target)
    return out
}

/** "day", "week", "month", or "time", for streaks. */
internal fun progressStreakNoun(target: Target, evaluator: TargetEvaluator): String {
    var t: Target? = target
    var guard = 0
    while (t != null && t.recurrence.type == RecurrenceType.INHERIT && guard++ < 8) t = t.parentId?.let(evaluator::target)
    return when (t?.recurrence?.type) {
        RecurrenceType.DAILY -> "day"
        RecurrenceType.WEEKLY -> "week"
        RecurrenceType.MONTHLY -> "month"
        else -> "time"
    }
}
