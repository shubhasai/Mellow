package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.round
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable

@Serializable
enum class FindingKind {
    /** Done against due, recently and before that. */
    FOLLOW_THROUGH,

    /** Weekdays most often missed, or most reliably done. */
    WEEKDAY,

    /** When logs actually arrive, against the reminder. */
    TIME_OF_DAY,

    /** Nothing logged for a while, or never started. */
    QUIET,

    /** A total with an end date: ahead, on or behind an even pace. */
    PACE,

    /** A limit: how often it went over, and where this period is heading. */
    LIMIT,

    /** The goal against what is actually logged. */
    GOAL_FIT,

    /** The typical logged amount, or the latest reading, over time. */
    VALUE_TREND,

    /** Which coming day carries the most due items. */
    LOAD,

    /** Where things stand right now. */
    SNAPSHOT,

    /** Too little history to say anything yet. */
    NOT_ENOUGH
}

@Serializable
enum class ChangeKind { REMINDER_TIMES, TARGET_VALUE, DAYS_OF_WEEK, PAUSE }

/** A machine-readable edit a finding suggests. Never applied without the user's tap. */
@Serializable
data class SuggestedChange(
    val kind: ChangeKind,
    val targetId: String,
    /** Short button text, e.g. "Move the reminder to 19:00". */
    val label: String,
    val reminderTimes: List<String> = emptyList(),
    val targetValue: Double? = null,
    val daysOfWeek: List<DayOfWeek> = emptyList()
)

/**
 * One thing the logs show. [fact] is a plain sentence with the real numbers in it; [suggestion]
 * is at most one optional next step; [change] is that step as an edit, when it is one.
 */
@Serializable
data class Finding(
    val kind: FindingKind,
    val targetId: String? = null,
    val fact: String,
    val suggestion: String? = null,
    val change: SuggestedChange? = null,
    /** How much it matters, for ranking: higher first. */
    val weight: Double = 0.0
)

/**
 * Works out findings from targets and logs alone: no model call, nothing leaves the device.
 * Everything is computed from a target's own fields (tracking mode, schedule, goal, unit,
 * reminders, dates), so it reads the same for any kind of target. Each finding needs a minimum
 * sample and is simply left out when the data is too thin.
 */
object InsightEngine {

    const val MAX_FINDINGS = 5

    /** Below this much history only the honest "not enough yet" answer is given. */
    private const val MIN_HISTORY_DAYS = 7
    private const val LOOKBACK_DAYS = 240

    /** Findings for one target, and for its parts when it has some, most useful first. */
    fun forTarget(
        ev: TargetEvaluator,
        targetId: String,
        today: LocalDate,
        zone: TimeZone,
        limit: Int = MAX_FINDINGS,
        /** False looks at the target alone, which is much cheaper for a rundown of many. */
        includeParts: Boolean = true
    ): List<Finding> {
        val t = ev.target(targetId) ?: return emptyList()
        val parts = if (!includeParts) emptyList() else descendants(ev, t).filter { isLive(ev, it, today) }.take(12)
        val found = (findingsOf(ev, t, today, zone) + parts.flatMap { findingsOf(ev, it, today, zone) }).toMutableList()

        val age = t.startDate.daysUntil(today)
        if (age < MIN_HISTORY_DAYS && found.isEmpty()) {
            found += Finding(
                FindingKind.NOT_ENOUGH, t.id,
                fact = "${t.title} started ${days(age)}, which is too soon to see a pattern.",
                suggestion = "After about a week of logs Milo can say how often it gets done and when. After a few weeks, how that is changing.",
                weight = 1.0
            )
        }
        snapshot(ev, t, today)?.let { found += it }
        return rank(found, limit)
    }

    /** One line per live top-level target, the ones with most to say first, and how many there are in all. */
    data class Rundown(val lines: List<Finding>, val total: Int)

    /**
     * A line for each live top-level target: where it stands now joined with its most useful
     * finding. Capped at [limit]; [Rundown.total] says how many there were.
     */
    fun rundown(ev: TargetEvaluator, today: LocalDate, zone: TimeZone, limit: Int = 8): Rundown {
        val roots = ev.targets.filter { (it.parentId == null || ev.target(it.parentId) == null) && isLive(ev, it, today) }
        val lines = roots.mapNotNull { t ->
            val found = forTarget(ev, t.id, today, zone, limit = 3, includeParts = false)
            val top = found.firstOrNull { it.kind != FindingKind.SNAPSHOT }
            val snap = found.firstOrNull { it.kind == FindingKind.SNAPSHOT }
            val prefix = "${t.title}: "
            when {
                top != null && snap != null && snap.fact.startsWith(prefix) && top.fact.startsWith(prefix) ->
                    top.copy(fact = snap.fact.trimEnd('.') + "; " + top.fact.removePrefix(prefix))
                top != null && snap != null -> top.copy(fact = snap.fact + " " + top.fact)
                top != null -> top
                snap != null -> snap
                else -> null
            }
        }.sortedByDescending { if (it.kind == FindingKind.NOT_ENOUGH) 0.2 else it.weight }
        return Rundown(lines.take(limit), lines.size)
    }

    /** Findings across everything that is live, most useful first. */
    fun overall(ev: TargetEvaluator, today: LocalDate, zone: TimeZone, limit: Int = MAX_FINDINGS): List<Finding> {
        val live = ev.targets.filter { isLive(ev, it, today) }
        if (live.isEmpty()) {
            return listOf(
                Finding(
                    FindingKind.NOT_ENOUGH,
                    fact = "Nothing is being tracked right now, so there is nothing to look back on yet.",
                    suggestion = "Once something has been tracked for about a week, Milo can say what gets done and when.",
                    weight = 1.0
                )
            )
        }

        val perTarget = LinkedHashMap<String, List<Finding>>()
        live.forEach { t -> findingsOf(ev, t, today, zone).takeIf { it.isNotEmpty() }?.let { perTarget[t.id] = it } }
        // A parent only speaks when none of its parts has something more specific to say.
        val withParts = perTarget.keys.filter { id -> descendants(ev, ev.target(id)!!).any { it.id in perTarget } }.toSet()
        // The strongest finding per target, then a second one if room is left.
        val firsts = perTarget.filterKeys { it !in withParts }.values.map { it.maxBy { f -> f.weight } }
        val seconds = perTarget.filterKeys { it !in withParts }.values.mapNotNull { list -> list.sortedByDescending { it.weight }.getOrNull(1)?.let { it.copy(weight = it.weight * 0.6) } }
        val found = ArrayList<Finding>(firsts + seconds)
        load(ev, live, today)?.let { found += it }

        val earliest = (live.map { it.startDate } + live.flatMap { ev.logsFor(it.id) }.map { it.localDate }).min()
        val age = earliest.daysUntil(today)
        if (age < MIN_HISTORY_DAYS && found.none { it.kind != FindingKind.LOAD }) {
            found += Finding(
                FindingKind.NOT_ENOUGH,
                fact = "The oldest thing being tracked started ${days(age)}, which is too soon to see patterns.",
                suggestion = "After about a week Milo can say what gets done and when. After a few weeks, how that is changing.",
                weight = 1.0
            )
        }
        todaySnapshot(ev, live, today)?.let { found += it }
        return rank(varied(ev, found), limit)
    }

    /**
     * Keeps an overall answer from being five of the same thing: at most two findings of a kind,
     * and the quiet ones past that folded into a single line that names them.
     */
    private fun varied(ev: TargetEvaluator, found: List<Finding>): List<Finding> {
        val out = ArrayList<Finding>()
        found.sortedByDescending { it.weight }.groupBy { it.kind }.forEach { (kind, list) ->
            out += list.take(2)
            val rest = list.drop(2)
            if (kind == FindingKind.QUIET && rest.isNotEmpty()) {
                val titles = rest.mapNotNull { f -> f.targetId?.let(ev::target)?.title }
                if (titles.isNotEmpty()) {
                    out += Finding(
                        FindingKind.QUIET, null,
                        "Also quiet lately: ${joinTitles(titles)}.",
                        weight = rest.first().weight * 0.7
                    )
                }
            }
        }
        return out
    }

    private fun joinTitles(titles: List<String>): String {
        val shown = titles.take(4)
        val more = titles.size - shown.size
        val list = if (shown.size == 1) shown.single() else shown.dropLast(1).joinToString(", ") + " and " + shown.last()
        return if (more > 0) "$list, plus $more more" else list
    }

    // ---------------------------------------------------------------- per target

    private fun findingsOf(ev: TargetEvaluator, t: Target, today: LocalDate, zone: TimeZone): List<Finding> {
        if (!isLive(ev, t, today)) return emptyList()
        val out = ArrayList<Finding>()
        val recurring = ev.recurrenceOf(t) != RecurrenceType.ONCE
        val history = if (recurring) closedOccurrences(ev, t, maxOf(t.startDate, today.minus(LOOKBACK_DAYS, DateTimeUnit.DAY)), today.minus(1, DateTimeUnit.DAY), today) else emptyList()

        val quiet = quiet(ev, t, history, today)
        var recentRate: Double? = null
        if (recurring && t.trackingMode != TrackingMode.STAY_UNDER) {
            followThrough(ev, t, history, today)?.let { (finding, rate) ->
                // A quiet target's follow-through only repeats that nothing was logged.
                if (quiet == null) out += finding
                recentRate = rate
            }
            weekday(ev, t, history, today)?.let { out += it }
            goalFit(ev, t, history)?.let { out += it }
        }
        if (recurring && t.trackingMode == TrackingMode.STAY_UNDER) out += limits(ev, t, history, today)
        timeOfDay(ev, t, today, zone, recentRate)?.let { out += it }
        quiet?.let { out += it }
        pace(ev, t, today)?.let { out += it }
        valueTrend(ev, t, today)?.let { out += it }
        return out
    }

    private fun followThrough(ev: TargetEvaluator, t: Target, history: List<OccurrenceStatus>, today: LocalDate): Pair<Finding, Double>? {
        if (history.isEmpty()) return null
        // Readings from a connected source only count from the first one: before it nothing was connected.
        val firstReading = if (t.dataSource != DataSource.MANUAL) ev.logsFor(t.id).minOfOrNull { it.localDate } else null
        val usable = if (firstReading != null) history.filter { it.windowEnd >= firstReading } else history
        if (usable.isEmpty()) return null
        val trimmed = usable.size < history.size
        val span = spanFor(usable)
        val recent = within(usable, today, span, 0)
        if (recent.size < 4) return null
        val prior = if (trimmed) emptyList() else within(usable, today, span, 1)
        val done = recent.count { it.status == PeriodStatus.COMPLETED }
        val rate = done.toDouble() / recent.size
        val noun = occurrenceNoun(t, recent)

        val sb = StringBuilder(
            if (trimmed && recent.size == usable.size) "${t.title}: done $done of the ${recent.size} $noun since the first reading"
            else "${t.title}: done $done of the last ${recent.size} $noun"
        )
        var weight: Double
        if (prior.size >= 4) {
            val before = prior.count { it.status == PeriodStatus.COMPLETED }
            val diff = rate - before.toDouble() / prior.size
            when {
                diff >= 0.15 -> {
                    sb.append(", up from $before of ${prior.size} before that")
                    weight = 0.55
                }
                diff <= -0.15 -> {
                    sb.append(", down from $before of ${prior.size} before that")
                    weight = 0.75 + 0.2 * minOf(1.0, -diff)
                }
                else -> {
                    sb.append(", about the same as before ($before of ${prior.size})")
                    weight = if (rate >= 0.8) 0.35 else if (rate < 0.5) 0.55 else 0.4
                }
            }
        } else {
            weight = if (rate < 0.5) 0.45 else 0.35
        }
        sb.append('.')
        return Finding(FindingKind.FOLLOW_THROUGH, t.id, sb.toString(), weight = weight) to rate
    }

    private fun weekday(ev: TargetEvaluator, t: Target, history: List<OccurrenceStatus>, today: LocalDate): Finding? {
        val from = today.minus(56, DateTimeUnit.DAY)
        val dated = history.filter { !it.flexible && it.dueDate != null && it.windowEnd >= from }
        if (dated.size < 14) return null
        val groups = dated.groupBy { it.dueDate!!.dayOfWeek }.filterValues { it.size >= 3 }
        if (groups.size < 2) return null
        val total = dated.size
        val totalDone = dated.count { it.status == PeriodStatus.COMPLETED }
        val overallRate = totalDone.toDouble() / total

        data class Day(val day: DayOfWeek, val due: Int, val done: Int) {
            val rate get() = done.toDouble() / due
        }
        val days = groups.map { (d, list) -> Day(d, list.size, list.count { it.status == PeriodStatus.COMPLETED }) }
        val worst = days.minBy { it.rate }
        val best = days.maxBy { it.rate }

        if (worst.rate <= overallRate - 0.25 && worst.due - worst.done >= 3) {
            val otherDue = total - worst.due
            val otherDone = totalDone - worst.done
            val fact = "${t.title}: most misses fall on ${plural(worst.day)}, done ${worst.done} of ${worst.due} there against $otherDone of $otherDue on other days."
            val type = ev.recurrenceOf(t)
            val current = t.recurrence.daysOfWeek.ifEmpty { if (type == RecurrenceType.DAILY) DayOfWeek.entries.toSet() else emptySet() }
            val remaining = current - worst.day
            val canDrop = worst.rate <= 0.25 &&
                (type == RecurrenceType.DAILY || type == RecurrenceType.WEEKLY) && worst.day in current && remaining.isNotEmpty()
            return if (canDrop) {
                Finding(
                    FindingKind.WEEKDAY, t.id, fact,
                    suggestion = "If ${plural(worst.day)} don't suit it, ${worst.day.label()} could come out of its schedule.",
                    change = SuggestedChange(
                        ChangeKind.DAYS_OF_WEEK, t.id, "Take ${plural(worst.day)} out",
                        daysOfWeek = remaining.sortedBy { it.isoDayNumber }
                    ),
                    weight = 0.6 + 0.2 * (overallRate - worst.rate)
                )
            } else {
                Finding(FindingKind.WEEKDAY, t.id, fact, weight = 0.55 + 0.2 * (overallRate - worst.rate))
            }
        }
        if (best.rate >= 0.9 && best.due >= 4 && overallRate <= 0.75 && best.rate - overallRate >= 0.2) {
            val otherDue = total - best.due
            val otherDone = totalDone - best.done
            return Finding(
                FindingKind.WEEKDAY, t.id,
                "${t.title}: ${plural(best.day)} are the most reliable, done ${best.done} of ${best.due}, against $otherDone of $otherDue on other days.",
                weight = 0.4
            )
        }
        return null
    }

    private fun timeOfDay(ev: TargetEvaluator, t: Target, today: LocalDate, zone: TimeZone, recentRate: Double?): Finding? {
        // Readings from a connected source arrive when it syncs, not when the user acts.
        if (ev.childrenOf(t.id).isNotEmpty() || t.dataSource != DataSource.MANUAL) return null
        val from = today.minus(28, DateTimeUnit.DAY)
        // Only logs made at the moment they describe: no back-dated entries, no connector buckets.
        val minutes = ev.logsFor(t.id)
            .filter { it.externalId == null && it.localDate >= from && it.localDate < today.plus(1, DateTimeUnit.DAY) }
            .mapNotNull { log ->
                val local = log.loggedAt.toLocalDateTime(zone)
                if (local.date != log.localDate) null else local.hour * 60 + local.minute
            }
        if (minutes.size < 6) return null
        val typical = median(minutes.map { it.toDouble() }).toInt()
        val proposed = clock((((typical - 30).coerceAtLeast(0)) / 30) * 30)

        if (t.reminderTimes.size == 1) {
            val reminder = parseClock(t.reminderTimes.single()) ?: return null
            val delta = typical - reminder
            if (abs(delta) < 90) return null
            val sameSide = minutes.count { m -> (m - reminder) * delta > 0 && abs(m - reminder) >= 45 }
            if (sameSide < minutes.size * 0.7) return null
            if (proposed == t.reminderTimes.single()) return null
            return Finding(
                FindingKind.TIME_OF_DAY, t.id,
                "${t.title}: usually logged around ${clock(typical)}, while its reminder is at ${t.reminderTimes.single()}.",
                suggestion = "Moving the reminder to $proposed would match when it usually happens.",
                change = SuggestedChange(ChangeKind.REMINDER_TIMES, t.id, "Move the reminder to $proposed", reminderTimes = listOf(proposed)),
                weight = 0.55
            )
        }
        if (t.reminderTimes.isEmpty() && ev.recurrenceOf(t) != RecurrenceType.ONCE && recentRate != null && recentRate < 0.8) {
            val clustered = minutes.count { abs(it - typical) <= 60 }
            if (clustered < minutes.size * 0.7) return null
            return Finding(
                FindingKind.TIME_OF_DAY, t.id,
                "${t.title}: most logs come in around ${clock(typical)}, and it has no reminder.",
                suggestion = "A reminder at $proposed could help on the days it slips.",
                change = SuggestedChange(ChangeKind.REMINDER_TIMES, t.id, "Remind me at $proposed", reminderTimes = listOf(proposed)),
                weight = 0.45
            )
        }
        return null
    }

    private fun quiet(ev: TargetEvaluator, t: Target, history: List<OccurrenceStatus>, today: LocalDate): Finding? {
        if (ev.childrenOf(t.id).isNotEmpty() || t.trackingMode == TrackingMode.STAY_UNDER) return null
        val age = t.startDate.daysUntil(today)
        if (age < MIN_HISTORY_DAYS) return null
        val lastLog = ev.logsFor(t.id).maxOfOrNull { it.localDate }
        val since = (lastLog ?: t.startDate).daysUntil(today)
        val manual = t.dataSource == DataSource.MANUAL
        val pause = SuggestedChange(ChangeKind.PAUSE, t.id, "Pause it")

        if (ev.recurrenceOf(t) == RecurrenceType.ONCE) {
            if (t.trackingMode == TrackingMode.CHECKLIST || since < 14) return null
            if (ev.evaluate(t.id, today).status == PeriodStatus.COMPLETED) return null
            val deadline = t.endDate?.takeIf { it >= today }?.let { "; it is due by ${dayMonth(it)}" } ?: ""
            return if (lastLog == null) {
                Finding(
                    FindingKind.QUIET, t.id, "${t.title} started ${days(age)} and nothing has been logged yet$deadline.",
                    suggestion = if (manual) "If it is on hold, pausing it would take it off your list until you are ready." else null,
                    change = if (manual) pause else null,
                    weight = 0.6
                )
            } else {
                Finding(FindingKind.QUIET, t.id, "Nothing has been logged for ${t.title} in $since days$deadline.", weight = 0.45)
            }
        }

        if (since < MIN_HISTORY_DAYS) return null
        val dueSince = history.count { lastLog == null || it.windowEnd > lastLog }
        if (dueSince < 2) return null
        val fact = if (lastLog == null) {
            "${t.title} started ${days(age)} and nothing has been logged yet; it has been due $dueSince times."
        } else {
            "Nothing has been logged for ${t.title} in $since days; it was due $dueSince times in that stretch."
        }
        return if (manual) {
            Finding(
                FindingKind.QUIET, t.id, fact,
                suggestion = "If it does not fit right now, pausing it would take it off your list until you are ready.",
                change = pause,
                weight = if (lastLog == null) 0.8 else 0.7
            )
        } else {
            Finding(
                FindingKind.QUIET, t.id, fact,
                suggestion = "Its readings come from a connected source, so that connection may need a look.",
                weight = 0.6
            )
        }
    }

    private fun pace(ev: TargetEvaluator, t: Target, today: LocalDate): Finding? {
        val overall = t.overallTargetValue ?: return null
        val end = t.endDate ?: return null
        if (end < today || overall <= 0) return null
        if (t.trackingMode != TrackingMode.REACH_TARGET && t.trackingMode != TrackingMode.STAY_UNDER) return null
        val elapsed = t.startDate.daysUntil(today)
        if (elapsed < MIN_HISTORY_DAYS) return null
        val totalDays = t.startDate.daysUntil(end) + 1
        val timeFrac = elapsed.toDouble() / totalDays
        val current = ev.evaluate(t.id, today).overallCurrentValue ?: 0.0
        val expected = overall * timeFrac
        val daysLeft = today.daysUntil(end) + 1
        val (periodLen, periodWord) = when (ev.recurrenceOf(t)) {
            RecurrenceType.DAILY -> 1 to "a day"
            RecurrenceType.MONTHLY -> 30 to "a month"
            else -> 7 to "a week"
        }
        val periodsLeft = max(1, ceil(daysLeft.toDouble() / periodLen).toInt())
        val pct = round(timeFrac * 100).toInt()
        val head = "${t.title}: ${number(current)} of ${amount(overall, t.unit)} so far, with $pct% of the time gone"

        if (t.trackingMode == TrackingMode.STAY_UNDER) {
            if (current <= expected * 1.1) {
                return Finding(FindingKind.PACE, t.id, "$head, which is within an even pace.", weight = 0.3)
            }
            val left = overall - current
            val per = left / periodsLeft
            return Finding(
                FindingKind.PACE, t.id, "$head; an even pace would be about ${number(expected)} by now.",
                suggestion = if (left > 0) "Keeping to about ${amount(per, t.unit)} $periodWord from here stays within ${amount(overall, t.unit)}." else null,
                weight = 0.65
            )
        }

        if (current >= overall) {
            return Finding(FindingKind.PACE, t.id, "${t.title}: ${amount(current, t.unit)} so far, which already reaches the total of ${amount(overall, t.unit)}.", weight = 0.4)
        }
        val ratio = if (expected > 0) current / expected else 1.0
        return when {
            ratio >= 1.1 -> Finding(FindingKind.PACE, t.id, "$head, ahead of an even pace (about ${number(expected)} by now).", weight = 0.4)
            ratio > 0.9 -> Finding(FindingKind.PACE, t.id, "$head, which is about an even pace.", weight = 0.3)
            else -> {
                val needed = ceil((overall - current) / periodsLeft * 10) / 10
                val neededNice = if (isWhole(t.targetValue ?: overall)) ceil(needed) else needed
                val type = ev.recurrenceOf(t)
                val perOccurrence = t.aggregation == Aggregation.SUM && t.targetValue != null && t.rollupMode != RollupMode.COMPLETED_CHILDREN &&
                    t.recurrence.daysOfWeek.isEmpty() && t.recurrence.daysOfMonth.isEmpty() &&
                    (type == RecurrenceType.DAILY || type == RecurrenceType.WEEKLY || type == RecurrenceType.MONTHLY)
                val change = if (perOccurrence && neededNice > t.targetValue!!) {
                    SuggestedChange(ChangeKind.TARGET_VALUE, t.id, "Set the goal to ${number(neededNice)} $periodWord", targetValue = neededNice)
                } else null
                Finding(
                    FindingKind.PACE, t.id, "$head; an even pace would be about ${number(expected)} by now.",
                    suggestion = "About ${amount(neededNice, t.unit)} $periodWord from here would still reach ${number(overall)} by ${dayMonth(end)}.",
                    change = change,
                    weight = 0.7 + 0.2 * (1 - ratio)
                )
            }
        }
    }

    private fun limits(ev: TargetEvaluator, t: Target, history: List<OccurrenceStatus>, today: LocalDate): List<Finding> {
        val out = ArrayList<Finding>()
        val limit = t.targetValue ?: return out

        // Closed periods that have anything logged: an empty period says nothing about a limit.
        val closed = history.filter { (it.value ?: 0.0) > 0.0 }.takeLast(6)
        if (closed.size >= 3) {
            val len = median(closed.map { (it.windowStart.daysUntil(it.windowEnd) + 1).toDouble() }).toInt()
            val noun = periodNoun(len)
            val over = closed.filter { it.status == PeriodStatus.EXCEEDED }
            if (over.isEmpty()) {
                out += Finding(FindingKind.LIMIT, t.id, "${t.title}: stayed under its ${amount(limit, t.unit)} limit in all of the last ${closed.size} ${noun}s.", weight = 0.25)
            } else {
                val crossings = if (t.aggregation == Aggregation.SUM && len >= 7) over.mapNotNull { crossingDay(ev, t, it, limit) } else emptyList()
                val typicalCross = crossings.takeIf { it.isNotEmpty() }?.let { round(median(it.map(Int::toDouble))).toInt() }
                val fact = "${t.title}: over its ${amount(limit, t.unit)} limit in ${over.size} of the last ${closed.size} ${noun}s" +
                    (typicalCross?.let { ", usually passing it around day $it" } ?: "") + "."
                val checkDay = typicalCross?.let { it - 5 }?.takeIf { it >= 2 }
                out += Finding(
                    FindingKind.LIMIT, t.id, fact,
                    suggestion = checkDay?.let { "A look at it around day $it would leave time to adjust before it runs out." },
                    weight = 0.5 + 0.4 * over.size / closed.size
                )
            }
        }

        // Where the open period is heading.
        val now = ev.occurrenceOn(t.id, today, today) ?: return out
        val len = now.windowStart.daysUntil(now.windowEnd) + 1
        if (t.aggregation == Aggregation.SUM && now.windowEnd != FAR_FUTURE && len >= 7) {
            val cur = now.value ?: 0.0
            val goal = now.target ?: limit
            val elapsed = now.windowStart.daysUntil(today) + 1
            val frac = elapsed.toDouble() / len
            val noun = periodNoun(len)
            when {
                cur > goal -> out += Finding(
                    FindingKind.LIMIT, t.id,
                    "${t.title}: ${amount(cur, t.unit)} this $noun, over its ${amount(goal, t.unit)} limit.",
                    weight = 0.6
                )
                frac in 0.25..0.95 && cur / frac > goal * 1.05 -> {
                    val daysLeft = len - elapsed
                    out += Finding(
                        FindingKind.LIMIT, t.id,
                        "${t.title}: ${amount(cur, t.unit)} of ${amount(goal, t.unit)} used with ${round(frac * 100).toInt()}% of the $noun gone; at this rate it would end near ${amount(cur / frac, t.unit)}.",
                        suggestion = if (daysLeft > 0) "About ${amount((goal - cur) / daysLeft, t.unit)} a day for the remaining $daysLeft days keeps it under." else null,
                        weight = 0.7
                    )
                }
            }
        }
        return out
    }

    /** Day number within the window when the running total first went over [limit]. */
    private fun crossingDay(ev: TargetEvaluator, t: Target, occ: OccurrenceStatus, limit: Double): Int? {
        var sum = 0.0
        var d = occ.windowStart
        var i = 1
        while (d <= occ.windowEnd) {
            sum += ev.valueOn(t.id, d) ?: 0.0
            if (sum > limit) return i
            d = d.plus(1, DateTimeUnit.DAY)
            i++
        }
        return null
    }

    private fun goalFit(ev: TargetEvaluator, t: Target, history: List<OccurrenceStatus>): Finding? {
        if (t.trackingMode != TrackingMode.REACH_TARGET) return null
        if (t.aggregation == Aggregation.LATEST || t.targetValue == null) return null
        if (ev.childrenOf(t.id).isNotEmpty() && (t.rollupMode ?: RollupMode.SUM_LOGS) == RollupMode.COMPLETED_CHILDREN) return null
        val sample = history.takeLast(8).filter { it.target != null }
        if (sample.size < 6) return null
        val noun = occurrenceNoun(t, sample)
        val goal = median(sample.map { it.target!! })
        val values = sample.map { it.value ?: 0.0 }
        val whole = isWhole(t.targetValue)

        val high = values.count { it >= goal * 1.5 }
        if (high >= sample.size * 0.8) {
            val typical = median(values)
            val proposed = nice(typical * 0.9, whole)
            if (proposed <= goal) return null
            return Finding(
                FindingKind.GOAL_FIT, t.id,
                "${t.title}: at least one and a half times the goal in $high of the last ${sample.size} $noun, typically ${amount(typical, t.unit)} against a goal of ${amount(goal, t.unit)}.",
                suggestion = "Raising the goal to ${amount(proposed, t.unit)} would keep it a stretch.",
                change = SuggestedChange(ChangeKind.TARGET_VALUE, t.id, "Set the goal to ${number(proposed)}", targetValue = proposed),
                weight = 0.5
            )
        }

        val logged = values.filter { it > 0 }
        val met = sample.count { it.status == PeriodStatus.COMPLETED }
        if (sample.size - met < sample.size * 0.75 || logged.size < max(4, (sample.size * 0.6).toInt())) return null
        val typical = median(logged)
        if (typical < goal * 0.3 || typical > goal * 0.9) return null
        val near = logged.count { abs(it - typical) <= typical * 0.3 }
        if (near < logged.size * 0.6) return null
        val proposed = nice(typical, whole)
        if (proposed >= goal || proposed <= 0) return null
        return Finding(
            FindingKind.GOAL_FIT, t.id,
            "${t.title}: usually lands around ${amount(typical, t.unit)} against a goal of ${amount(goal, t.unit)}, which it reached in $met of the last ${sample.size} $noun.",
            suggestion = "A goal of ${amount(proposed, t.unit)} for now would match what is happening, and it can go back up later.",
            change = SuggestedChange(ChangeKind.TARGET_VALUE, t.id, "Set the goal to ${number(proposed)}", targetValue = proposed),
            weight = 0.6
        )
    }

    private fun valueTrend(ev: TargetEvaluator, t: Target, today: LocalDate): Finding? {
        if (t.trackingMode == TrackingMode.CHECKLIST || ev.childrenOf(t.id).isNotEmpty()) return null
        val logs = ev.logsFor(t.id).filter { it.localDate <= today }

        if (t.aggregation == Aggregation.LATEST) {
            val latest = logs.maxWithOrNull(compareBy({ it.localDate }, { it.loggedAt })) ?: return null
            if (latest.localDate.daysUntil(today) > 30) return null
            val anchor = latest.localDate.minus(14, DateTimeUnit.DAY)
            val earlier = logs.filter { it.localDate.daysUntil(latest.localDate) >= 7 }
                .minByOrNull { abs(it.localDate.daysUntil(anchor)) } ?: return null
            val delta = latest.value - earlier.value
            if (delta == 0.0) return null
            val span = earlier.localDate.daysUntil(latest.localDate)
            val base = "${t.title}: ${amount(latest.value, t.unit)} on ${dayMonth(latest.localDate)}, from ${amount(earlier.value, t.unit)} on ${dayMonth(earlier.localDate)}"
            val goal = t.targetValue ?: return Finding(FindingKind.VALUE_TREND, t.id, "$base.", weight = 0.35)
            val towards = when (t.trackingMode) {
                TrackingMode.REACH_DOWN_TO, TrackingMode.STAY_UNDER -> delta < 0
                else -> delta > 0
            }
            val gap = goal - latest.value
            val reached = if (t.trackingMode == TrackingMode.REACH_TARGET) gap <= 0 else gap >= 0
            if (reached) return Finding(FindingKind.VALUE_TREND, t.id, "$base, which meets the goal of ${amount(goal, t.unit)}.", weight = 0.35)
            if (!towards) return Finding(FindingKind.VALUE_TREND, t.id, "$base; the goal is ${amount(goal, t.unit)}.", weight = 0.5)
            val perWeek = abs(delta) / span * 7
            val weeks = ceil(abs(gap) / perWeek).toInt()
            val tail = if (weeks in 1..104) "; at that rate the goal of ${amount(goal, t.unit)} is about $weeks week${if (weeks == 1) "" else "s"} away" else ""
            return Finding(FindingKind.VALUE_TREND, t.id, "$base$tail.", weight = 0.45)
        }

        // Counted targets: the typical amount on a day something was logged, recent against before.
        fun daily(from: LocalDate, to: LocalDate): List<Double> =
            logs.filter { it.localDate in from..to }.groupBy { it.localDate }.values.map { day -> day.sumOf { it.value } }
        val yesterday = today.minus(1, DateTimeUnit.DAY)
        val recent = daily(today.minus(14, DateTimeUnit.DAY), yesterday)
        val before = daily(today.minus(28, DateTimeUnit.DAY), today.minus(15, DateTimeUnit.DAY))
        if (recent.size < 4 || before.size < 4) return null
        val r = median(recent)
        val p = median(before)
        if (p == 0.0) return null
        val change = (r - p) / abs(p)
        if (abs(change) < 0.15) return null
        val direction = if (change > 0) "up" else "down"
        return Finding(
            FindingKind.VALUE_TREND, t.id,
            "${t.title}: a typical logged day was ${amount(r, t.unit)} over the last two weeks, $direction from ${amount(p, t.unit)} the two weeks before.",
            weight = 0.35
        )
    }

    // ---------------------------------------------------------------- across targets

    private fun load(ev: TargetEvaluator, live: List<Target>, today: LocalDate): Finding? {
        val leaves = live.filter { ev.childrenOf(it.id).isEmpty() }
        val counts = (0 until 7).map { offset ->
            val d = today.plus(offset, DateTimeUnit.DAY)
            d to leaves.count { t ->
                val occ = ev.occurrenceOn(t.id, d, today)
                occ != null && !occ.flexible && occ.dueDate == d
            }
        }
        val (busiest, most) = counts.maxBy { it.second }
        val typical = median(counts.map { it.second.toDouble() })
        if (most < 4 || most < typical * 2 || most - typical < 3) return null
        val lightest = counts.minBy { it.second }.first
        return Finding(
            FindingKind.LOAD, null,
            "${busiest.dayOfWeek.label()} is the busiest day in the next week, with $most things due against about ${typical.toInt()} on a typical day.",
            suggestion = "If it feels crowded, moving one repeating item to a lighter day such as ${lightest.dayOfWeek.label()} would even it out.",
            weight = 0.4
        )
    }

    private fun todaySnapshot(ev: TargetEvaluator, live: List<Target>, today: LocalDate): Finding? {
        val due = live.filter { ev.childrenOf(it.id).isEmpty() && it.trackingMode != TrackingMode.STAY_UNDER }
            .map { ev.evaluate(it.id, today) }
            .filter { it.isDueOnDate && it.status != PeriodStatus.NOT_DUE }
        if (due.isEmpty()) return null
        val done = due.count { it.status == PeriodStatus.COMPLETED || it.status == PeriodStatus.ON_TRACK }
        return Finding(FindingKind.SNAPSHOT, null, "Today so far: $done of ${due.size} due items done.", weight = 0.15)
    }

    private fun snapshot(ev: TargetEvaluator, t: Target, today: LocalDate): Finding? {
        val e = ev.evaluate(t.id, today)
        if (e.status == PeriodStatus.NOT_DUE) return null
        val len = e.windowStart.daysUntil(e.windowEnd) + 1
        val noun = if (e.windowEnd == FAR_FUTURE) null else periodNoun(len)
        val where = when (noun) {
            null -> "so far"
            "day" -> "today"
            "period" -> "this round"
            else -> "this $noun"
        }
        val fact = when {
            t.trackingMode == TrackingMode.STAY_UNDER && e.currentValue != null && e.targetValue != null -> {
                // What is left, and how much of the period remains to use it in.
                val used = "${t.title}: ${amount(e.currentValue, t.unit)} of ${amount(e.targetValue, t.unit)} used $where"
                val togo = if (e.windowEnd == FAR_FUTURE) null else today.daysUntil(e.windowEnd) + 1
                val gap = e.targetValue - e.currentValue
                when {
                    gap < 0 -> "$used; over by ${amount(-gap, t.unit)}."
                    togo == null || len == 1 -> "$used; ${amount(gap, t.unit)} left."
                    else -> "$used; ${amount(gap, t.unit)} left with $togo ${if (togo == 1) "day" else "days"} to go."
                }
            }
            e.cycleScheduled > 1 -> "${t.title}: ${e.cycleCompleted} of ${e.cycleScheduled} done this ${periodNoun(cycleLength(ev, t))}."
            t.trackingMode == TrackingMode.CHECKLIST && (e.targetValue ?: 1.0) == 1.0 ->
                "${t.title}: ${if (e.status == PeriodStatus.COMPLETED) "done" else "not done yet"} $where."
            e.targetValue != null -> "${t.title}: ${number(e.currentValue ?: 0.0)} of ${amount(e.targetValue, t.unit)} $where."
            else -> return null
        }
        return Finding(FindingKind.SNAPSHOT, t.id, fact, weight = 0.15)
    }

    // ---------------------------------------------------------------- helpers

    private fun rank(found: List<Finding>, limit: Int): List<Finding> =
        found.sortedByDescending { it.weight }.distinctBy { it.fact }.take(limit)

    private fun isLive(ev: TargetEvaluator, t: Target, today: LocalDate): Boolean =
        t.status == TargetStatus.ACTIVE && t.archivedAt == null && ev.isSchedulable(t, today)

    private fun descendants(ev: TargetEvaluator, t: Target): List<Target> {
        val out = ArrayList<Target>()
        val seen = HashSet<String>()
        fun walk(id: String, depth: Int) {
            if (depth > 6) return
            ev.childrenOf(id).forEach { if (seen.add(it.id)) { out += it; walk(it.id, depth + 1) } }
        }
        walk(t.id, 0)
        return out
    }

    /** Occurrences whose window closed in [from]..[to], oldest first. */
    private fun closedOccurrences(ev: TargetEvaluator, t: Target, from: LocalDate, to: LocalDate, today: LocalDate): List<OccurrenceStatus> {
        val out = ArrayList<OccurrenceStatus>()
        val seen = HashSet<LocalDate>()
        var d = from
        while (d <= to) {
            val occ = ev.occurrenceOn(t.id, d, today)
            if (occ != null && occ.windowEnd < today && occ.windowEnd in from..to && seen.add(occ.windowStart)) out += occ
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    /** How far back "recently" reaches: two weeks for daily things, longer for weekly or monthly ones. */
    private fun spanFor(history: List<OccurrenceStatus>): Int {
        val lengths = history.takeLast(8).map { (it.windowStart.daysUntil(it.windowEnd) + 1).toDouble() }
        val avg = lengths.average()
        return when {
            avg <= 2.5 -> 14
            avg <= 10 -> 28
            else -> 120
        }
    }

    /** [index] 0 = the most recent [span] days before today, 1 = the [span] days before that. */
    private fun within(history: List<OccurrenceStatus>, today: LocalDate, span: Int, index: Int): List<OccurrenceStatus> {
        val to = today.minus(1 + span * index, DateTimeUnit.DAY)
        val from = today.minus(span * (index + 1), DateTimeUnit.DAY)
        return history.filter { it.windowEnd in from..to }
    }

    private fun occurrenceNoun(t: Target, sample: List<OccurrenceStatus>): String {
        if (sample.all { !it.flexible }) {
            return if (t.recurrence.type == RecurrenceType.DAILY && t.recurrence.daysOfWeek.isEmpty()) "days it was due" else "times it was due"
        }
        val len = median(sample.map { (it.windowStart.daysUntil(it.windowEnd) + 1).toDouble() }).toInt()
        return periodNoun(len) + "s"
    }

    private fun cycleLength(ev: TargetEvaluator, t: Target): Int = when (ev.recurrenceOf(t)) {
        RecurrenceType.DAILY -> 1
        RecurrenceType.WEEKLY -> 7
        RecurrenceType.MONTHLY -> 30
        RecurrenceType.N_DAYS -> t.recurrence.interval
        else -> t.parentId?.let(ev::target)?.let { cycleLength(ev, it) } ?: 0
    }

    private fun periodNoun(len: Int): String = when {
        len <= 1 -> "day"
        len in 6..8 -> "week"
        len in 27..31 -> "month"
        else -> "period"
    }

    private fun days(n: Int): String = when (n) {
        0 -> "today"
        1 -> "yesterday"
        else -> "$n days ago"
    }

    private fun DayOfWeek.label(): String = name.lowercase().replaceFirstChar { it.uppercase() }
    private fun plural(d: DayOfWeek): String = d.label() + "s"

    private fun dayMonth(d: LocalDate): String = "${d.day} ${d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}"

    private fun clock(minutes: Int): String {
        val m = minutes.coerceIn(0, 24 * 60 - 1)
        return (m / 60).toString().padStart(2, '0') + ":" + (m % 60).toString().padStart(2, '0')
    }

    private fun parseClock(text: String): Int? {
        val parts = text.split(':')
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return h * 60 + m
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        val mid = s.size / 2
        return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2
    }

    private fun isWhole(x: Double?): Boolean = x != null && x == floor(x)

    /** A round number near [x]: two significant figures from 100 up, whole numbers below. */
    private fun nice(x: Double, whole: Boolean): Double = when {
        x >= 100 -> {
            val mag = 10.0.pow(floor(log10(x)) - 1)
            round(x / mag) * mag
        }
        x >= 10 || whole -> max(1.0, round(x))
        else -> round(x * 2) / 2
    }

    internal fun number(x: Double): String {
        val rounded = if (abs(x) >= 1000) round(x) else round(x * 10) / 10
        val a = abs(rounded)
        val whole = a.toLong()
        val tenth = round((a - whole) * 10).toInt()
        val grouped = whole.toString().reversed().chunked(3).joinToString(",").reversed()
        return (if (rounded < 0) "-" else "") + grouped + if (tenth in 1..9) ".$tenth" else ""
    }

    /** "500 steps", or "$500" when the unit is a single symbol. */
    internal fun amount(x: Double, unit: String): String = when {
        unit.isBlank() -> number(x)
        unit.length == 1 && !unit[0].isLetterOrDigit() -> unit + number(x)
        else -> "${number(x)} $unit"
    }
}
