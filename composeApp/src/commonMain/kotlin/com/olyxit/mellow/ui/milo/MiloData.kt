package com.olyxit.mellow.ui.milo

import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.monthShort
import com.olyxit.mellow.ui.progressText
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber

/** Statuses that mean "still something to do" for a counted or ticked task. */
internal val OPEN_STATUSES = setOf(PeriodStatus.IN_PROGRESS, PeriodStatus.NO_DATA)

internal fun Target.isLive(): Boolean = status == TargetStatus.ACTIVE && archivedAt == null

/** Leaves due today that are still open, with their evaluation. Limits (STAY_UNDER) are never "open". */
internal fun openDueLeaves(ev: TargetEvaluator, today: LocalDate): List<Pair<Target, EvaluationResult>> =
    ev.targets.asSequence()
        .filter { it.isLive() && it.trackingMode != TrackingMode.STAY_UNDER && ev.childrenOf(it.id).isEmpty() }
        .map { it to ev.evaluate(it.id, today) }
        .filter { (_, e) -> e.isDueOnDate && e.status in OPEN_STATUSES }
        .toList()

/** Reminder slots ("08:00") already ticked on [date]. */
internal fun slotsDone(ev: TargetEvaluator, targetId: String, date: LocalDate): Set<String> =
    ev.logsFor(targetId).filter { it.localDate == date }.mapNotNull { it.slot }.toSet()

private val COUNT_UNITS = setOf(
    "", "x", "glass", "glasses", "cup", "cups", "time", "times", "rep", "reps", "page", "pages",
    "session", "sessions", "serving", "servings", "chapter", "chapters", "lesson", "lessons", "question", "questions"
)

/** One thing that can be logged with a single tap, from Milo's opened bar. */
internal class QuickLog(val target: Target, val subtitle: String, val buttonLabel: String, val log: (AppState) -> Unit)

/**
 * The things due today that one tap can log: a checklist tick (the next reminder slot when it
 * has some) or +1 on something counted in small whole units.
 */
internal fun quickLogs(ev: TargetEvaluator, today: LocalDate, limit: Int = 4): List<QuickLog> =
    openDueLeaves(ev, today).mapNotNull { (t, e) ->
        if (t.dataSource != DataSource.MANUAL) return@mapNotNull null
        when {
            t.trackingMode == TrackingMode.CHECKLIST -> {
                val done = slotsDone(ev, t.id, today)
                val nextSlot = t.reminderTimes.sorted().firstOrNull { it !in done }
                if (t.reminderTimes.isNotEmpty() && nextSlot == null) return@mapNotNull null
                val subtitle = if (t.reminderTimes.size > 1) "${done.size} of ${t.reminderTimes.size} today" else "Not done yet"
                QuickLog(t, subtitle, "Tick") { app ->
                    if (nextSlot != null) app.logSlot(t.id, nextSlot) else app.addLog(t.id, 1.0)
                }
            }
            t.trackingMode == TrackingMode.REACH_TARGET && t.aggregation == Aggregation.SUM &&
                t.unit.trim().lowercase() in COUNT_UNITS && (e.targetValue ?: 0.0) <= 30.0 ->
                QuickLog(t, progressText(e.currentValue, e.targetValue, t.unit), "+1") { app -> app.addLog(t.id, 1.0) }
            else -> null
        }
    }.take(limit)

private fun dayShort(d: kotlinx.datetime.DayOfWeek): String = d.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

/** "Every day", "Mon, Wed, Fri", "By 12 Dec", with the per-occurrence goal when there is one. */
internal fun scheduleLabel(t: Target): String {
    val r = t.recurrence
    val days = r.daysOfWeek.sortedBy { it.isoDayNumber }.joinToString(", ") { dayShort(it) }
    val schedule = when (r.type) {
        RecurrenceType.ONCE -> t.endDate?.let { "By ${it.day} ${monthShort(it)}" } ?: "Once"
        RecurrenceType.DAILY -> if (days.isNotEmpty()) days else "Every day"
        RecurrenceType.WEEKLY -> if (days.isNotEmpty()) days else "Weekly"
        RecurrenceType.MONTHLY -> "Monthly"
        RecurrenceType.N_DAYS -> if (r.interval <= 1) "Every day" else "Every ${r.interval} days"
        RecurrenceType.INHERIT -> ""
    }
    val goal = t.targetValue?.takeIf { t.trackingMode != TrackingMode.CHECKLIST }?.let { amount(it, t.unit) }
    return listOfNotNull(schedule.ifBlank { null }, goal).joinToString(" · ")
}
