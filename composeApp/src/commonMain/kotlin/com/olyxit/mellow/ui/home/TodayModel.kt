package com.olyxit.mellow.ui.home

import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.engine.TodayPlan
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.countWord
import com.olyxit.mellow.ui.nav.Navigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.progressText
import com.olyxit.mellow.ui.relativeDay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

/** What one tap on a row's round action does. */
enum class TodayAction {
    /** CHECKLIST leaf: add a log of 1. */
    TICK,
    /** CHECKLIST leaf done today: delete today's logs. */
    UNTICK,
    /** Reminder slot: `app.logSlot`. */
    SLOT_TICK,
    /** Reminder slot ticked: `app.unlogSlot`. */
    SLOT_UNTICK,
    /** Simple count: log +1 straight away. */
    PLUS_ONE,
    /** Counted: open the add-amount screen. */
    ADD_AMOUNT,
    /** Open the target (plans, health-sourced, done counted). */
    OPEN
}

/** One row on Today (and the Next card on Home). */
data class TodayItem(
    /** Stable key: the target id, plus the slot for a reminder row. */
    val key: String,
    val target: Target,
    val result: EvaluationResult,
    /** Reminder slot "HH:mm" when this row is one dose / one reminder. */
    val slot: String?,
    /** Full second line for a list row, e.g. "Gym Plan · 0 of 3 sets". */
    val subtitle: String,
    /** Short second line without the parent's name, for the Next card. */
    val detail: String,
    val action: TodayAction,
    val done: Boolean,
    val overdue: Boolean,
    /** Counts towards "N left" / "N done". Limits and open-ended goals do not. */
    val counts: Boolean,
    /** True when the row stands for a plan with parts (opens instead of logging). */
    val isGroup: Boolean
) {
    val title: String get() = target.title
    /** The time of day this row belongs to, "HH:mm", or null for any time. */
    val time: String? get() = slot
}

data class TodaySection(val label: String, val items: List<TodayItem>)

data class TodayModel(
    val items: List<TodayItem>,
    val sections: List<TodaySection>,
    val doneCount: Int,
    val leftCount: Int,
    val next: TodayItem?
) {
    val isEmpty: Boolean get() = items.isEmpty()
}

/** "Eleven left today", or a calm line when nothing is left. */
fun TodayModel.headline(): String = when {
    leftCount == 1 -> "One left today"
    leftCount > 0 -> "${countWord(leftCount)} left today"
    doneCount > 0 -> "All done for today"
    else -> "A quiet day"
}

/** "HH:mm" for [now]. */
fun hhmm(now: LocalDateTime): String =
    "${now.hour.toString().padStart(2, '0')}:${now.minute.toString().padStart(2, '0')}"

/**
 * Works out what is due [today] at [nowHhmm] ("HH:mm"). Pure: reads only [evaluator].
 *
 * Which rows there are, and whether each is done and counts, comes from [TodayPlan.rows], the
 * same rules Milo answers "what is left today" from. This only words them and picks the action.
 */
fun buildToday(evaluator: TargetEvaluator, today: LocalDate, nowHhmm: String): TodayModel {
    val rows = TodayPlan.rows(evaluator, today).map { r ->
        val t = r.target
        val ev = r.result
        val slot = r.slot
        when {
            slot != null -> {
                val action = when {
                    r.slotLogged -> TodayAction.SLOT_UNTICK
                    r.done -> TodayAction.OPEN
                    else -> TodayAction.SLOT_TICK
                }
                val detail = if (ev.isOverdue) overdueText(t, today) else clockLabel(slot)
                TodayItem(
                    key = "${t.id}|$slot", target = t, result = ev, slot = slot,
                    subtitle = detail, detail = detail, action = action, done = r.done,
                    overdue = r.overdue, counts = r.counts, isGroup = false
                )
            }
            r.isGroup -> {
                val detail = groupDetail(t, ev, r.dueParts)
                TodayItem(
                    key = t.id, target = t, result = ev, slot = null,
                    subtitle = withContext(r.context, detail), detail = detail, action = TodayAction.OPEN,
                    done = r.done, overdue = r.overdue, counts = r.counts, isGroup = true
                )
            }
            else -> {
                val detail = leafDetail(t, ev, today, r.context)
                val action = when {
                    t.dataSource != DataSource.MANUAL -> TodayAction.OPEN
                    t.trackingMode == TrackingMode.CHECKLIST ->
                        when {
                            !r.done -> TodayAction.TICK
                            evaluator.logsFor(t.id).any { it.localDate == today } -> TodayAction.UNTICK
                            else -> TodayAction.OPEN
                        }
                    r.done -> TodayAction.OPEN
                    isSimpleCount(t) -> TodayAction.PLUS_ONE
                    else -> TodayAction.ADD_AMOUNT
                }
                TodayItem(
                    key = t.id, target = t, result = ev, slot = null,
                    subtitle = withContext(r.context, detail), detail = detail, action = action, done = r.done,
                    overdue = r.overdue, counts = r.counts, isGroup = false
                )
            }
        }
    }
    return arrange(rows, nowHhmm)
}

/** Groups rows into sections and picks the Next item. */
private fun arrange(rows: List<TodayItem>, nowHhmm: String): TodayModel {
    val nowMin = minutesOf(nowHhmm) ?: 0
    fun timeMin(i: TodayItem) = i.time?.let(::minutesOf)
    val inOrder = compareBy<TodayItem>({ timeMin(it) ?: Int.MAX_VALUE }, { it.target.sortOrder })

    val nowItems = rows.filter { i ->
        !i.done && (i.overdue || (timeMin(i)?.let { it <= nowMin + 30 } ?: false))
    }.sortedWith(compareBy<TodayItem>({ !it.overdue }).then(inOrder))
    val taken = nowItems.map { it.key }.toSet()
    val rest = rows.filter { it.key !in taken }

    val sections = ArrayList<TodaySection>()
    if (nowItems.isNotEmpty()) sections += TodaySection("Now", nowItems)
    val timed = rest.filter { it.time != null }.sortedWith(inOrder)
    listOf(
        "This morning" to (0 until 12 * 60),
        "This afternoon" to (12 * 60 until 17 * 60),
        "Evening" to (17 * 60 until 24 * 60)
    ).forEach { (label, range) ->
        val items = timed.filter { (timeMin(it) ?: 0) in range }
        if (items.isNotEmpty()) sections += TodaySection(label, items)
    }
    val anyTime = rest.filter { it.time == null }.sortedWith(compareBy<TodayItem>({ it.done }, { it.target.sortOrder }))
    if (anyTime.isNotEmpty()) sections += TodaySection("Any time", anyTime)

    val flat = sections.flatMap { it.items }
    val open = flat.filter { it.counts && !it.done }
    val next = open.firstOrNull { it.target.dataSource == DataSource.MANUAL } ?: open.firstOrNull()
    return TodayModel(
        items = flat,
        sections = sections,
        doneCount = flat.count { it.counts && it.done },
        leftCount = open.size,
        next = next
    )
}

/** Performs a row's action: logs, unticks, or navigates. */
fun runTodayAction(app: AppState, nav: Navigator, item: TodayItem) {
    val id = item.target.id
    when (item.action) {
        TodayAction.TICK -> app.addLog(id, 1.0)
        TodayAction.UNTICK -> {
            val today = app.today()
            app.mutate {
                logsFor(id).filter { it.localDate == today }.forEach { deleteLog(it.id, app.now()) }
            }
        }
        TodayAction.SLOT_TICK -> item.slot?.let { app.logSlot(id, it) }
        TodayAction.SLOT_UNTICK -> item.slot?.let { app.unlogSlot(id, it) }
        TodayAction.PLUS_ONE -> app.addLog(id, 1.0)
        TodayAction.ADD_AMOUNT -> nav.push(Route.LogEntry(id))
        TodayAction.OPEN -> nav.push(Route.Target(id))
    }
}

// ------------------------------------------------------------------ rules and copy

internal fun isDoneStatus(s: PeriodStatus) = TodayPlan.isDone(s)

/** A small whole-number goal, whatever its unit: tapping logs +1 instead of opening the amount screen. */
internal fun isSimpleCount(t: Target): Boolean {
    val goal = t.targetValue ?: return false
    return t.trackingMode == TrackingMode.REACH_TARGET &&
        t.aggregation == Aggregation.SUM &&
        goal >= 1.0 && goal <= 20.0 && goal == kotlin.math.floor(goal)
}

private fun withContext(context: String?, detail: String) = if (context.isNullOrBlank()) detail else "$context · $detail"

private fun minutesOf(hhmm: String): Int? {
    val p = hhmm.split(":")
    val h = p.getOrNull(0)?.toIntOrNull() ?: return null
    val m = p.getOrNull(1)?.toIntOrNull() ?: return null
    return h * 60 + m
}

private fun dayWord(date: LocalDate, today: LocalDate): String {
    val word = relativeDay(date, today)
    return if (word == "Today" || word == "Tomorrow" || word == "Yesterday") word.lowercase() else word
}

private fun overdueText(t: Target, today: LocalDate): String =
    t.endDate?.let { "Was due ${dayWord(it, today)}" } ?: "Overdue"

/** One-line description of a recurrence: "Daily", "Weekly", "Every 2 days". */
internal fun recurrenceWord(t: Target): String? = when (t.recurrence.type) {
    RecurrenceType.ONCE -> "One-off"
    RecurrenceType.DAILY -> if (t.recurrence.daysOfWeek.isEmpty()) "Daily" else "Some days"
    RecurrenceType.WEEKLY -> "Weekly"
    RecurrenceType.MONTHLY -> "Monthly"
    RecurrenceType.N_DAYS -> "Every ${t.recurrence.interval} days"
    RecurrenceType.INHERIT -> null
}

/** Value-only text: "3 of 8 glasses", "Over by $20", "Latest 73.1 kg, aiming for 70 kg". */
internal fun valueText(t: Target, ev: EvaluationResult): String? {
    val current = ev.currentValue
    val goal = ev.targetValue
    return when {
        ev.status == PeriodStatus.NO_DATA && current == null ->
            if (t.dataSource != DataSource.MANUAL) "No data yet" else "Nothing logged yet"
        t.trackingMode == TrackingMode.STAY_UNDER && ev.status == PeriodStatus.EXCEEDED && current != null && goal != null ->
            "Over by ${amount(current - goal, t.unit)}"
        t.trackingMode == TrackingMode.REACH_DOWN_TO && current != null && goal != null ->
            "Latest ${amount(current, t.unit)}, aiming for ${amount(goal, t.unit)}"
        t.aggregation == Aggregation.AVERAGE && current != null && goal != null ->
            "Averaging ${current.pretty()} of ${amount(goal, t.unit)}"
        goal != null || current != null -> progressText(current, goal, t.unit)
        else -> null
    }
}

private fun leafDetail(t: Target, ev: EvaluationResult, today: LocalDate, context: String?): String {
    if (ev.isOverdue) return overdueText(t, today)
    if (t.trackingMode == TrackingMode.CHECKLIST) {
        val end = t.endDate
        return when {
            t.recurrence.type == RecurrenceType.ONCE && end != null -> "Due ${dayWord(end, today)}"
            context != null -> if (isDoneStatus(ev.status)) "Done" else "To do"
            else -> recurrenceWord(t) ?: "To do"
        }
    }
    return valueText(t, ev) ?: recurrenceWord(t) ?: ""
}

private fun groupDetail(t: Target, ev: EvaluationResult, kids: List<Pair<Target, EvaluationResult>>): String {
    val sumsLogs = t.rollupMode != RollupMode.COMPLETED_CHILDREN && t.trackingMode != TrackingMode.CHECKLIST
    if (sumsLogs && ev.targetValue != null) valueText(t, ev)?.let { return it }
    val n = kids.size
    if (n == 0) return recurrenceWord(t) ?: ""
    val done = kids.count { (_, kev) -> kev.status == PeriodStatus.COMPLETED }
    val noun = partNoun(t, n)
    return when {
        done == 0 -> "$n $noun"
        done >= n -> if (n == 1) "Done" else "All $n done"
        else -> "$done of $n done"
    }
}

/** Parts are just "parts": the app does not guess what a plan is about from its name. */
@Suppress("UNUSED_PARAMETER")
private fun partNoun(t: Target, n: Int): String = if (n == 1) "part" else "parts"
