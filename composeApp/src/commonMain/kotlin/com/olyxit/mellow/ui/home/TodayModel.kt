package com.olyxit.mellow.ui.home

import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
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
 * - Only ACTIVE targets that are due today (and whose parents are ACTIVE).
 * - A done target whose window spans several days and that got nothing logged today is left
 *   out: there is nothing to do about it today.
 * - A plan with due parts is one row that opens it. When it has exactly one due part, that
 *   part is shown instead when it is a plan too (Gym Plan → Pull Day). Parts with reminder times (medications) are
 *   listed per reminder slot at their time; their parent gets no row of its own.
 */
fun buildToday(evaluator: TargetEvaluator, today: LocalDate, nowHhmm: String): TodayModel {
    val rows = ArrayList<TodayItem>()

    fun eval(t: Target) = evaluator.evaluate(t.id, today)

    fun isDue(t: Target, ev: EvaluationResult) =
        t.status == TargetStatus.ACTIVE && ev.isDueOnDate && ev.status != PeriodStatus.NOT_DUE

    fun loggedToday(id: String, guard: Int = 0): Boolean =
        evaluator.logsFor(id).any { it.localDate == today } ||
            (guard < 16 && evaluator.childrenOf(id).any { loggedToday(it.id, guard + 1) })

    fun visible(t: Target, ev: EvaluationResult): Boolean {
        if (!isDue(t, ev)) return false
        val multiDay = ev.windowStart != ev.windowEnd
        return !(isDoneStatus(ev.status) && multiDay && !loggedToday(t.id))
    }

    fun leaf(t: Target, ev: EvaluationResult, context: String?) {
        val manual = t.dataSource == DataSource.MANUAL
        val counts = countsTowardsToday(t)
        val done = isDoneStatus(ev.status)
        if (t.reminderTimes.isNotEmpty() && manual) {
            t.reminderTimes.distinct().sorted().forEach { slot ->
                val slotLogged = evaluator.logsFor(t.id).any { it.localDate == today && it.slot == slot }
                val slotDone = slotLogged || done
                val action = when {
                    slotLogged -> TodayAction.SLOT_UNTICK
                    slotDone -> TodayAction.OPEN
                    else -> TodayAction.SLOT_TICK
                }
                val detail = if (ev.isOverdue) overdueText(t, today) else clockLabel(slot)
                rows += TodayItem(
                    key = "${t.id}|$slot", target = t, result = ev, slot = slot,
                    subtitle = detail, detail = detail, action = action, done = slotDone,
                    overdue = ev.isOverdue && !slotDone, counts = counts, isGroup = false
                )
            }
            return
        }
        val detail = leafDetail(t, ev, today, context)
        val action = when {
            !manual -> TodayAction.OPEN
            t.trackingMode == TrackingMode.CHECKLIST ->
                when {
                    !done -> TodayAction.TICK
                    evaluator.logsFor(t.id).any { it.localDate == today } -> TodayAction.UNTICK
                    else -> TodayAction.OPEN
                }
            done -> TodayAction.OPEN
            isSimpleCount(t) -> TodayAction.PLUS_ONE
            else -> TodayAction.ADD_AMOUNT
        }
        rows += TodayItem(
            key = t.id, target = t, result = ev, slot = null,
            subtitle = withContext(context, detail), detail = detail, action = action, done = done,
            overdue = ev.isOverdue, counts = counts, isGroup = false
        )
    }

    fun group(t: Target, ev: EvaluationResult, dueKids: List<Pair<Target, EvaluationResult>>, context: String?) {
        val detail = groupDetail(t, ev, dueKids)
        rows += TodayItem(
            key = t.id, target = t, result = ev, slot = null,
            subtitle = withContext(context, detail), detail = detail, action = TodayAction.OPEN,
            done = isDoneStatus(ev.status), overdue = ev.isOverdue,
            counts = countsTowardsToday(t), isGroup = true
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
        .filter { t -> t.parentId == null || evaluator.target(t.parentId!!) == null }
        .sortedBy { it.sortOrder }
        .forEach { visit(it, null, 0) }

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

internal fun isDoneStatus(s: PeriodStatus) = s == PeriodStatus.COMPLETED || s == PeriodStatus.ON_TRACK

/** Limits (STAY_UNDER) and open-ended counted goals (a ONCE target with no deadline) are not to-dos. */
private fun countsTowardsToday(t: Target): Boolean = when {
    t.trackingMode == TrackingMode.STAY_UNDER -> false
    t.recurrence.type == RecurrenceType.ONCE && t.endDate == null && t.trackingMode != TrackingMode.CHECKLIST -> false
    else -> true
}

private val SIMPLE_UNITS = setOf(
    "", "glass", "glasses", "cup", "cups", "dose", "doses", "set", "sets", "question", "questions",
    "time", "times", "serving", "servings", "tablet", "tablets", "pill", "pills", "session", "sessions",
    "lesson", "lessons", "problem", "problems", "chapter", "chapters", "day", "days"
)

/** A count whose obvious step is one: tapping logs +1 instead of opening the amount screen. */
internal fun isSimpleCount(t: Target): Boolean {
    val goal = t.targetValue ?: return false
    return t.trackingMode == TrackingMode.REACH_TARGET &&
        t.aggregation == Aggregation.SUM &&
        goal >= 1.0 && goal <= 20.0 && goal == kotlin.math.floor(goal) &&
        t.unit.trim().lowercase() in SIMPLE_UNITS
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

private fun partNoun(t: Target, n: Int): String {
    val words = (t.tags + t.title).joinToString(" ").lowercase()
    fun has(vararg keys: String) = keys.any { it in words }
    val noun = when {
        has("gym", "fitness", "workout", "exercise", "pull", "push", "leg", "core", "lift") -> "exercise"
        has("medic", "pill", "tablet") -> "medication"
        has("budget", "spend") -> "budget"
        else -> "part"
    }
    return if (n == 1) noun else noun + "s"
}
