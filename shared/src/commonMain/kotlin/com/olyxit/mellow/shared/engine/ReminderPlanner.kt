package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.TargetStatus
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

data class PlannedReminder(
    /** Stable per (target, date, time); matches the id of the slot log that satisfies it. */
    val id: String,
    val targetId: String,
    val title: String,
    val date: LocalDate,
    /** Local "HH:mm". */
    val time: String
)

/** Decides which local notifications a device should have scheduled for the coming days. */
object ReminderPlanner {

    /**
     * @param nowTime local "HH:mm"; today's reminders at or before it are dropped. null keeps all.
     */
    fun plan(
        evaluator: TargetEvaluator,
        today: LocalDate,
        nowTime: String? = null,
        days: Int = 7
    ): List<PlannedReminder> {
        val out = ArrayList<PlannedReminder>()
        for (target in evaluator.targets) {
            if (target.reminderTimes.isEmpty() || target.status != TargetStatus.ACTIVE) continue
            val logs = evaluator.logsFor(target.id)
            for (offset in 0 until days) {
                val date = today.plus(offset, DateTimeUnit.DAY)
                val result = evaluator.evaluate(target.id, date, today)
                if (!result.isDueOnDate || result.status == PeriodStatus.COMPLETED) continue
                for (time in target.reminderTimes) {
                    if (offset == 0 && nowTime != null && time <= nowTime) continue
                    if (logs.any { it.localDate == date && it.slot == time }) continue
                    out += PlannedReminder(
                        id = LogIds.slot(target.id, date, time),
                        targetId = target.id,
                        title = target.title,
                        date = date,
                        time = time
                    )
                }
            }
        }
        return out.sortedWith(compareBy({ it.date }, { it.time }, { it.title }))
    }
}
