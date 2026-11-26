package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

enum class ChartGranularity { DAY_BY_HOUR, WEEK_BY_DAY, MONTH_BY_DAY }

data class ChartBucket(
    /** "08:00", "Mon", "14". */
    val label: String,
    val value: Double,
    /** null for DAY_BY_HOUR, and for targets whose goal is not a per-day number. */
    val targetLine: Double?,
    /** null for DAY_BY_HOUR, and for targets that are not evaluated per day. */
    val status: PeriodStatus?
)

object ChartBuilder {

    private val WEEKDAY_LABELS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

    fun build(
        evaluator: TargetEvaluator,
        targetId: String,
        granularity: ChartGranularity,
        date: LocalDate,
        today: LocalDate = date,
        timeZone: TimeZone = TimeZone.currentSystemDefault()
    ): List<ChartBucket> {
        val target = evaluator.target(targetId) ?: return emptyList()
        return when (granularity) {
            ChartGranularity.DAY_BY_HOUR -> dayByHour(evaluator, target, date, timeZone)
            ChartGranularity.WEEK_BY_DAY -> {
                val monday = date.minus(date.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
                (0 until 7).map { i ->
                    dayBucket(evaluator, target, monday.plus(i, DateTimeUnit.DAY), today, WEEKDAY_LABELS[i])
                }
            }
            ChartGranularity.MONTH_BY_DAY -> {
                val first = LocalDate(date.year, date.month, 1)
                val last = first.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
                (1..last.day).map { day ->
                    dayBucket(evaluator, target, LocalDate(date.year, date.month, day), today, day.toString())
                }
            }
        }
    }

    /** 24 hourly sums of the target's own and descendant logs on [date]. */
    private fun dayByHour(evaluator: TargetEvaluator, target: Target, date: LocalDate, timeZone: TimeZone): List<ChartBucket> {
        val totals = DoubleArray(24)
        fun collect(t: Target, seen: MutableSet<String>) {
            if (!seen.add(t.id)) return
            for (log in evaluator.logsFor(t.id)) {
                if (log.localDate == date) totals[log.loggedAt.toLocalDateTime(timeZone).hour] += log.value
            }
            evaluator.childrenOf(t.id).forEach { collect(it, seen) }
        }
        collect(target, HashSet())
        return (0 until 24).map { hour ->
            ChartBucket(
                label = hour.toString().padStart(2, '0') + ":00",
                value = round2(totals[hour]),
                targetLine = null,
                status = null
            )
        }
    }

    private fun dayBucket(evaluator: TargetEvaluator, target: Target, day: LocalDate, today: LocalDate, label: String): ChartBucket {
        val perDayGoal = target.recurrence.type == RecurrenceType.DAILY || target.aggregation != Aggregation.SUM
        val isFuture = day > today
        return ChartBucket(
            label = label,
            value = if (isFuture) 0.0 else round2(evaluator.valueOn(target.id, day) ?: 0.0),
            targetLine = if (perDayGoal) target.targetValue else null,
            status = if (target.recurrence.type == RecurrenceType.DAILY && !isFuture) {
                evaluator.evaluate(target.id, day, today).status
            } else {
                null
            }
        )
    }
}
