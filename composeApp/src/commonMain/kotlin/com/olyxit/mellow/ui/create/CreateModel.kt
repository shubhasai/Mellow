package com.olyxit.mellow.ui.create

import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.engine.TargetValidator
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.RecurrenceRule
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.relativeDay
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber

// ------------------------------------------------------------------ kind

/** The plain-language kinds offered in the create flow, and how each maps to the engine. */
enum class Kind(val label: String, val hint: String) {
    TICK("Something to tick off", "Done or not done"),
    REACH("Reach a number", "Steps, pages, glasses"),
    UNDER("Stay under a limit", "A budget, screen time"),
    DOWN_TO("Get down to a number", "A weight, a balance"),
    PLAN("A plan with parts", "Made of days or smaller tasks");

    val needsNumber: Boolean get() = this == REACH || this == UNDER || this == DOWN_TO

    val mode: TrackingMode
        get() = when (this) {
            TICK, PLAN -> TrackingMode.CHECKLIST
            REACH -> TrackingMode.REACH_TARGET
            UNDER -> TrackingMode.STAY_UNDER
            DOWN_TO -> TrackingMode.REACH_DOWN_TO
        }

    /** Same default as ActionExecutor.createTarget: LATEST for a get-down-to, SUM otherwise. */
    val aggregation: Aggregation get() = if (this == DOWN_TO) Aggregation.LATEST else Aggregation.SUM

    /** Label above the number field. */
    val numberQuestion: String
        get() = when (this) {
            REACH -> "How many?"
            UNDER -> "What is the limit?"
            DOWN_TO -> "Down to what?"
            else -> ""
        }
}

fun kindOf(mode: TrackingMode): Kind = when (mode) {
    TrackingMode.CHECKLIST -> Kind.TICK
    TrackingMode.REACH_TARGET -> Kind.REACH
    TrackingMode.STAY_UNDER -> Kind.UNDER
    TrackingMode.REACH_DOWN_TO -> Kind.DOWN_TO
}

/** "10,000" or "72.5" → number; blank or junk → null. */
fun parseNumber(text: String): Double? = text.replace(",", "").trim().toDoubleOrNull()?.takeIf { it >= 0 }

// ------------------------------------------------------------------ schedule

enum class Often(val label: String) {
    INHERIT("Same days"),
    ONCE("Once"),
    DAILY("Every day"),
    WEEKLY("Every week"),
    MONTHLY("Every month"),
    EVERY_N("Every few days")
}

/** Everything the "How often" step edits. [end] is the deadline for a one-time target. */
data class ScheduleDraft(
    val often: Often,
    val start: LocalDate,
    val weekDays: Set<DayOfWeek> = emptySet(),
    val monthDays: Set<Int> = emptySet(),
    /** Flexible "x times a week / month", for things that are ticked off. */
    val times: Int = 1,
    val interval: Int = 2,
    val end: LocalDate? = null,
    val reminders: List<String> = emptyList()
) {
    val flexible: Boolean
        get() = (often == Often.WEEKLY && weekDays.isEmpty()) || (often == Often.MONTHLY && monthDays.isEmpty())

    fun rule(): RecurrenceRule = when (often) {
        Often.INHERIT -> RecurrenceRule(RecurrenceType.INHERIT)
        Often.ONCE -> RecurrenceRule(RecurrenceType.ONCE)
        Often.DAILY -> RecurrenceRule(RecurrenceType.DAILY, daysOfWeek = weekDays)
        Often.WEEKLY -> RecurrenceRule(RecurrenceType.WEEKLY, daysOfWeek = weekDays)
        Often.MONTHLY -> RecurrenceRule(RecurrenceType.MONTHLY, daysOfMonth = monthDays)
        Often.EVERY_N -> RecurrenceRule(RecurrenceType.N_DAYS, interval = interval)
    }

    /**
     * The per-window goal for something ticked off: x times a week/month when flexible. A plan
     * always gets one when flexible (like the gym plan's "4 days"), a single task only above 1.
     */
    fun tickGoal(isPlan: Boolean): Double? = when {
        !flexible -> null
        isPlan -> times.toDouble()
        times > 1 -> times.toDouble()
        else -> null
    }

    companion object {
        fun fromTarget(t: Target, childCount: Int = 0): ScheduleDraft {
            val r = t.recurrence
            val often = when (r.type) {
                RecurrenceType.INHERIT -> Often.INHERIT
                RecurrenceType.ONCE -> Often.ONCE
                RecurrenceType.DAILY -> Often.DAILY
                RecurrenceType.WEEKLY -> Often.WEEKLY
                RecurrenceType.MONTHLY -> Often.MONTHLY
                RecurrenceType.N_DAYS -> Often.EVERY_N
            }
            val times = if (t.trackingMode == TrackingMode.CHECKLIST) {
                t.targetValue?.toInt() ?: if (childCount > 0) childCount else 1
            } else 1
            return ScheduleDraft(
                often = often,
                start = t.startDate,
                weekDays = r.daysOfWeek,
                monthDays = r.daysOfMonth,
                times = times.coerceAtLeast(1),
                interval = if (r.type == RecurrenceType.N_DAYS) r.interval.coerceAtLeast(1) else 2,
                end = t.endDate,
                reminders = t.reminderTimes
            )
        }
    }
}

// ------------------------------------------------------------------ parts

/** A part of a plan in the create flow. Sub-parts always follow their part's days. */
data class PartDraft(
    val id: String = LogIds.random(),
    val title: String = "",
    val kind: Kind = Kind.TICK,
    val number: Double? = null,
    val unit: String = "",
    /** true = INHERIT; false = its own weekly days ([weekDays] empty = any day that week). */
    val sameDays: Boolean = true,
    val weekDays: Set<DayOfWeek> = emptySet(),
    val parts: List<PartDraft> = emptyList(),
    /** Where its numbers come from; only used for a number goal. */
    val source: DataSource = DataSource.MANUAL
)

// ------------------------------------------------------------------ building targets

/** What the create flow has collected; turned into targets by [buildTargets]. */
data class CreateDraft(
    val title: String,
    val kind: Kind,
    val number: Double?,
    val unit: String,
    val schedule: ScheduleDraft,
    val parts: List<PartDraft>,
    /** Where its numbers come from; only used for a number goal. */
    val source: DataSource = DataSource.MANUAL
)

/** [t] filled in from [source] when it is a number goal; the measure sets unit and aggregation. */
private fun connected(t: Target, kind: Kind, source: DataSource): Target =
    if (kind.needsNumber && source != DataSource.MANUAL) HealthMeasures.bind(t, source) else t

/** A source that still fits [kind]: switching to a kind the measure cannot fill goes back to by hand. */
fun sourceFor(kind: Kind, source: DataSource): DataSource {
    val measure = HealthMeasures.of(source) ?: return DataSource.MANUAL
    return if (kind.needsNumber && kind.mode in measure.modes) source else DataSource.MANUAL
}

fun buildTargets(draft: CreateDraft, parent: Target?, siblings: List<Target>, now: Instant): List<Target> {
    val out = ArrayList<Target>()
    val s = draft.schedule
    val rootId = LogIds.random()
    val isPlan = draft.kind == Kind.PLAN
    out += connected(Target(
        id = rootId,
        parentId = parent?.id,
        title = draft.title.trim(),
        tags = parent?.tags.orEmpty(),
        trackingMode = draft.kind.mode,
        aggregation = draft.kind.aggregation,
        targetValue = if (draft.kind.needsNumber) draft.number else s.tickGoal(isPlan),
        unit = if (draft.kind.needsNumber) draft.unit.trim() else "",
        recurrence = s.rule(),
        startDate = s.start,
        endDate = s.end,
        reminderTimes = s.reminders.distinct().sorted(),
        sortOrder = (siblings.maxOfOrNull { it.sortOrder } ?: -1) + 1,
        updatedAt = now
    ), draft.kind, draft.source)
    if (isPlan) {
        fun addPart(p: PartDraft, parentId: String, index: Int, nested: Boolean) {
            out += connected(Target(
                id = p.id,
                parentId = parentId,
                title = p.title.trim(),
                trackingMode = p.kind.mode,
                aggregation = p.kind.aggregation,
                targetValue = if (p.kind.needsNumber) p.number else null,
                unit = if (p.kind.needsNumber) p.unit.trim() else "",
                recurrence = if (nested || p.sameDays) RecurrenceRule(RecurrenceType.INHERIT)
                else RecurrenceRule(RecurrenceType.WEEKLY, daysOfWeek = p.weekDays),
                startDate = s.start,
                sortOrder = index,
                updatedAt = now
            ), p.kind, p.source)
            p.parts.forEachIndexed { i, sub -> addPart(sub, p.id, i, nested = true) }
        }
        draft.parts.forEachIndexed { i, p -> addPart(p, rootId, i, nested = false) }
    }
    return out
}

/** Runs every written target through [TargetValidator] and returns calm, distinct messages. */
fun problemsFor(written: List<Target>, existing: List<Target>): List<String> {
    val all = existing.associateBy { it.id } + written.associateBy { it.id }
    return written.flatMap { t -> TargetValidator.validate(t, all).map { calmProblem(it, t, written.size > 1) } }.distinct()
}

/** The validator speaks in engine terms; say the same thing in the app's words. */
fun calmProblem(message: String, target: Target, many: Boolean): String {
    val name = target.title.ifBlank { "This part" }
    return when {
        message.startsWith("A target needs a title") -> if (many) "Every part needs a name." else "Give it a name first."
        message.contains("SUM aggregation") ->
            "$name adds up the numbers of its parts, so none of them can be a get-down-to number."
        message.startsWith("Counting completed sub-targets") ->
            "$name counts finished parts, so it cannot also be a limit or a get-down-to number."
        message.startsWith("This tracking mode needs a target value") -> "$name needs a number to aim for."
        message.startsWith("INHERIT needs a parent") -> "Only a part can follow its plan's days."
        message.startsWith("A one-time budget needs an end date") -> "A one-time limit needs an end date."
        message.startsWith("The end date is before") -> "The end date is before the start."
        message.startsWith("The parent target does not exist") -> "The plan this belongs to is no longer here."
        else -> message
    }
}

// ------------------------------------------------------------------ words

private fun dayName(d: DayOfWeek): String = d.name.lowercase().replaceFirstChar { it.uppercase() }

fun shortDay(d: DayOfWeek): String = dayName(d).take(1)

/** "Mondays", "Mondays and Thursdays", "Mondays, Wednesdays and Fridays". */
fun daysPlural(days: Set<DayOfWeek>): String {
    val names = days.sortedBy { it.isoDayNumber }.map { dayName(it) + "s" }
    return joinAnd(names)
}

/** "Monday", "Monday and Thursday": the subtitle under a part. */
fun daysSingular(days: Set<DayOfWeek>): String = joinAnd(days.sortedBy { it.isoDayNumber }.map(::dayName))

fun joinAnd(items: List<String>): String = when (items.size) {
    0 -> ""
    1 -> items[0]
    else -> items.dropLast(1).joinToString(", ") + " and " + items.last()
}

private fun ordinal(n: Int): String {
    val suffix = if (n % 100 in 11..13) "th" else when (n % 10) {
        1 -> "st"
        2 -> "nd"
        3 -> "rd"
        else -> "th"
    }
    return "$n$suffix"
}

private fun timesWord(n: Int): String = when (n) {
    1 -> "once"
    2 -> "twice"
    else -> "$n times"
}

/** "every day", "on Mondays and Thursdays", "3 times a week", "every 3 days", "once, by Friday". */
fun scheduleWords(s: ScheduleDraft, today: LocalDate, parentTitle: String? = null, ticked: Boolean = true): String = when (s.often) {
    Often.INHERIT -> if (parentTitle != null) "on the same days as $parentTitle" else "on the same days as the plan"
    Often.ONCE -> if (s.end != null) "once, by ${relativeDay(s.end, today).lowercaseDay()}" else "once, whenever you get to it"
    Often.DAILY -> if (s.weekDays.isEmpty() || s.weekDays.size == 7) "every day" else "on ${daysPlural(s.weekDays)}"
    Often.WEEKLY -> when {
        s.weekDays.isNotEmpty() -> "on ${daysPlural(s.weekDays)}"
        ticked -> "${timesWord(s.times)} a week"
        else -> "each week"
    }
    Often.MONTHLY -> when {
        s.monthDays.isNotEmpty() -> "on the ${joinAnd(s.monthDays.sorted().map(::ordinal))} of each month"
        ticked -> "${timesWord(s.times)} a month"
        else -> "each month"
    }
    Often.EVERY_N -> if (s.interval == 1) "every day" else "every ${s.interval} days"
}

/** relativeDay gives "Today", "Friday", "12 Nov"; inside a sentence the first two read lower-case. */
private fun String.lowercaseDay(): String = when (this) {
    "Today", "Tomorrow", "Yesterday" -> lowercase()
    else -> this
}

/** "today", "tomorrow", "Friday", "on 12 Dec": for "Starts …" / "Ends …". */
fun dayInSentence(date: LocalDate, today: LocalDate): String {
    val word = relativeDay(date, today).lowercaseDay()
    return if (word.first().isDigit()) "on $word" else word
}

/** "reach 10,000 steps", "stay under $500", "get down to 72 kg". */
fun goalWords(kind: Kind, number: Double?, unit: String): String {
    val value = number?.let { amount(it, unit.trim()) } ?: "a number"
    return when (kind) {
        Kind.REACH -> "reach $value"
        Kind.UNDER -> "stay under $value"
        Kind.DOWN_TO -> "get down to $value"
        else -> ""
    }
}

/** The "per what" for a number goal: "a day", "a week", "in all". */
fun perWords(s: ScheduleDraft): String = when (s.often) {
    Often.ONCE -> "in all"
    Often.DAILY -> "a day"
    Often.WEEKLY -> if (s.weekDays.isEmpty()) "a week" else "each time"
    Often.MONTHLY -> if (s.monthDays.isEmpty()) "a month" else "each time"
    Often.EVERY_N -> "each time"
    Often.INHERIT -> "each time"
}

fun remindersWords(times: List<String>): String? =
    times.takeIf { it.isNotEmpty() }?.let { "Reminder at " + joinAnd(it.sorted().map(::clockLabel)) }

/** Subtitle for a part row: "Monday · 3 exercises", "Same days · no parts yet". */
fun partSubtitle(p: PartDraft, childWord: String = "parts"): String {
    val days = when {
        p.sameDays -> "Same days as the plan"
        p.weekDays.isEmpty() -> "Any day of the week"
        else -> daysSingular(p.weekDays)
    }
    val goal = if (p.kind.needsNumber) goalWords(p.kind, p.number, p.unit).replaceFirstChar { it.uppercase() } else null
    val subs = if (p.parts.isEmpty()) null else "${p.parts.size} ${if (p.parts.size == 1) childWord.removeSuffix("s") else childWord}"
    val from = if (p.kind.needsNumber) HealthMeasures.of(p.source)?.let { "From ${it.label.lowercase()}" } else null
    return listOfNotNull(days, goal, from, subs).joinToString(" · ")
}
