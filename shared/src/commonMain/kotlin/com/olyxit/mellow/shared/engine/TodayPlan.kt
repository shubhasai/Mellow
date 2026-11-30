package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.LocalDate

/** One row of the day: a task, one reminder slot of it, or a plan that stands for its parts. */
data class DayRow(
    val target: Target,
    val result: EvaluationResult,
    /** Reminder slot "HH:mm" when this row is one dose / one reminder. */
    val slot: String?,
    /** For a slot row: that slot has a log of its own today. */
    val slotLogged: Boolean,
    val done: Boolean,
    val overdue: Boolean,
    /** Counts towards "N left" / "N done". Limits and open-ended goals do not. */
    val counts: Boolean,
    /** A plan with due parts, shown as one row. */
    val isGroup: Boolean,
    /** The plan's title when the row is shown under it. */
    val context: String?,
    /** For a group row: its parts due today. */
    val dueParts: List<Pair<Target, EvaluationResult>> = emptyList()
)

/**
 * What is due today, row by row: the one definition behind Today, Home's "N left today" and
 * Milo's "what is left today". Pure: reads only the evaluator.
 *
 * - Only ACTIVE targets that are due today (and whose parents are ACTIVE).
 * - A done target whose window spans several days and that got nothing logged today is left
 *   out: there is nothing to do about it today.
 * - A plan with due parts is one row that opens it. When it has exactly one due part, that
 *   part is shown instead when it is a plan too (Gym Plan → Pull Day). Parts with reminder times
 *   are listed per reminder slot at their time; their parent gets no row of its own.
 */
object TodayPlan {

    fun rows(evaluator: TargetEvaluator, today: LocalDate): List<DayRow> {
        val rows = ArrayList<DayRow>()

        fun eval(t: Target) = evaluator.evaluate(t.id, today)

        fun isDue(t: Target, ev: EvaluationResult) =
            t.status == TargetStatus.ACTIVE && ev.isDueOnDate && ev.status != PeriodStatus.NOT_DUE

        fun loggedToday(id: String, guard: Int = 0): Boolean =
            evaluator.logsFor(id).any { it.localDate == today } ||
                (guard < 16 && evaluator.childrenOf(id).any { loggedToday(it.id, guard + 1) })

        fun visible(t: Target, ev: EvaluationResult): Boolean {
            if (!isDue(t, ev)) return false
            val multiDay = ev.windowStart != ev.windowEnd
            return !(isDone(ev.status) && multiDay && !loggedToday(t.id))
        }

        fun leaf(t: Target, ev: EvaluationResult, context: String?) {
            val counts = countsTowardsToday(t)
            val done = isDone(ev.status)
            if (t.reminderTimes.isNotEmpty() && t.dataSource == DataSource.MANUAL) {
                t.reminderTimes.distinct().sorted().forEach { slot ->
                    val slotLogged = evaluator.logsFor(t.id).any { it.localDate == today && it.slot == slot }
                    val slotDone = slotLogged || done
                    rows += DayRow(
                        target = t, result = ev, slot = slot, slotLogged = slotLogged, done = slotDone,
                        overdue = ev.isOverdue && !slotDone, counts = counts, isGroup = false, context = context
                    )
                }
                return
            }
            rows += DayRow(
                target = t, result = ev, slot = null, slotLogged = false, done = done,
                overdue = ev.isOverdue, counts = counts, isGroup = false, context = context
            )
        }

        fun group(t: Target, ev: EvaluationResult, dueKids: List<Pair<Target, EvaluationResult>>, context: String?) {
            // A plan can run past today (four gym days a week). Once every part due today is
            // done there is nothing left to do about it today, whatever the week still holds.
            val partsDone = dueKids.isNotEmpty() && dueKids.all { (_, kev) -> isDone(kev.status) }
            val done = isDone(ev.status) || partsDone
            rows += DayRow(
                target = t, result = ev, slot = null, slotLogged = false, done = done,
                overdue = ev.isOverdue && !done, counts = countsTowardsToday(t), isGroup = true, context = context, dueParts = dueKids
            )
        }

        fun visit(t: Target, context: String?, depth: Int) {
            if (depth > 12) return
            val ev = eval(t)
            if (!visible(t, ev)) return
            val children = evaluator.childrenOf(t.id)
            if (children.isEmpty()) {
                leaf(t, ev, context)
                return
            }
            val dueKids = children.map { it to eval(it) }.filter { (c, cev) -> isDue(c, cev) }
            val (slotKids, rest) = dueKids.partition { (c, _) ->
                c.reminderTimes.isNotEmpty() && evaluator.childrenOf(c.id).isEmpty()
            }
            slotKids.forEach { (c, cev) -> if (visible(c, cev)) leaf(c, cev, t.title) }
            when {
                rest.isEmpty() -> if (slotKids.isEmpty() && ev.isOverdue) group(t, ev, dueKids, context)
                // A plan whose only due part is itself a plan (Gym Plan → Pull Day): show that part.
                rest.size == 1 && slotKids.isEmpty() && evaluator.childrenOf(rest[0].first.id).isNotEmpty() ->
                    visit(rest[0].first, t.title, depth + 1)
                else -> group(t, ev, rest, context)
            }
        }

        evaluator.targets
            .filter { t -> t.parentId == null || evaluator.target(t.parentId) == null }
            .sortedBy { it.sortOrder }
            .forEach { visit(it, null, 0) }
        return rows
    }

    fun isDone(s: PeriodStatus) = s == PeriodStatus.COMPLETED || s == PeriodStatus.ON_TRACK

    /** Limits (STAY_UNDER) and open-ended counted goals (a ONCE target with no deadline) are not to-dos. */
    fun countsTowardsToday(t: Target): Boolean = when {
        t.trackingMode == TrackingMode.STAY_UNDER -> false
        t.recurrence.type == RecurrenceType.ONCE && t.endDate == null && t.trackingMode != TrackingMode.CHECKLIST -> false
        else -> true
    }

    /** Minutes since midnight for "HH:mm", or null. */
    fun minutesOf(hhmm: String): Int? {
        val p = hhmm.split(":")
        val h = p.getOrNull(0)?.toIntOrNull() ?: return null
        val m = p.getOrNull(1)?.toIntOrNull() ?: return null
        return h * 60 + m
    }
}
