package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus

/**
 * The reply for a turn that only logged things, written from what was actually done rather than
 * from the model's sentence: "Ticked Vitamin D for 09:00; done for today." or "Logged $40 on
 * Food & Dining; $62 left this month." Progress comes from the evaluator, after the logs landed.
 */
object LogReply {

    fun describe(actions: List<PlannedAction>, ev: TargetEvaluator, today: LocalDate): String {
        val sentences = actions.take(3).mapNotNull { one(it, ev, today) }
        val more = actions.size - 3
        return (sentences + listOfNotNull(if (more > 0) "And $more more." else null)).joinToString(" ").ifBlank { "Done." }
    }

    private fun one(a: PlannedAction, ev: TargetEvaluator, today: LocalDate): String? {
        val log = a.logWrites.firstOrNull() ?: return null
        val t = ev.target(log.targetId) ?: return a.summary.trimEnd('.') + "."
        val day = when {
            log.localDate == today -> ""
            log.localDate == today.minus(1, DateTimeUnit.DAY) -> " for yesterday"
            else -> " for ${log.localDate.day} ${log.localDate.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}"
        }
        val amount = InsightEngine.amount(log.value, t.unit)
        return when (a.action.type) {
            AiActionType.ADD_LOG -> {
                val what = when {
                    log.slot != null -> "Ticked ${t.title} for ${log.slot}"
                    t.trackingMode == TrackingMode.CHECKLIST -> "Ticked off ${t.title}"
                    else -> "Logged $amount on ${t.title}"
                } + day
                what + (progress(ev, log.targetId, log.localDate, today)?.let { "; $it" } ?: "") + "."
            }
            AiActionType.EDIT_LOG -> "Changed a ${t.title} log to $amount$day."
            AiActionType.DELETE_LOG -> "Removed a $amount log from ${t.title}."
            else -> a.summary.trimEnd('.') + "."
        }
    }

    /** Where the target stands after the log, in a few words, or null when there is nothing useful to add. */
    internal fun progress(ev: TargetEvaluator, targetId: String, date: LocalDate, today: LocalDate): String? {
        val t = ev.target(targetId) ?: return null
        val e = ev.evaluate(targetId, date, today)
        if (e.status == PeriodStatus.NOT_DUE) return null
        val cur = e.currentValue ?: return null
        val goal = e.targetValue ?: return null
        val len = e.windowStart.daysUntil(e.windowEnd) + 1
        val period = when {
            len == 1 && date == today -> "today"
            len == 1 && date == today.minus(1, DateTimeUnit.DAY) -> "yesterday"
            len == 1 -> "that day"
            len in 6..8 -> "this week"
            len in 27..31 -> "this month"
            else -> "so far"
        }
        return when (t.trackingMode) {
            TrackingMode.STAY_UNDER ->
                if (cur > goal) "over by ${InsightEngine.amount(cur - goal, t.unit)} $period"
                else "${InsightEngine.amount(goal - cur, t.unit)} left $period"
            TrackingMode.REACH_TARGET, TrackingMode.CHECKLIST ->
                if (goal == 1.0) (if (cur >= goal) "done for $period".replace("for so far", "so far") else null)
                else "${InsightEngine.number(cur)} of ${InsightEngine.amount(goal, t.unit)} $period"
            TrackingMode.REACH_DOWN_TO -> "the goal is ${InsightEngine.amount(goal, t.unit)}"
        }
    }
}
