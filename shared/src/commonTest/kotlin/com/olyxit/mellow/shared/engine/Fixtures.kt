package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.RecurrenceRule
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

val UTC: TimeZone = TimeZone.UTC
val T0: Instant = Instant.fromEpochMilliseconds(1_795_000_000_000)

fun date(iso: String): LocalDate = LocalDate.parse(iso)

fun target(
    id: String,
    start: String,
    parent: String? = null,
    mode: TrackingMode = TrackingMode.CHECKLIST,
    aggregation: Aggregation = Aggregation.SUM,
    rollup: RollupMode? = null,
    value: Double? = null,
    overall: Double? = null,
    type: RecurrenceType = RecurrenceType.ONCE,
    interval: Int = 1,
    daysOfWeek: Set<DayOfWeek> = emptySet(),
    daysOfMonth: Set<Int> = emptySet(),
    end: String? = null,
    reminders: List<String> = emptyList(),
    seriesId: String? = null
): Target = Target(
    id = id,
    parentId = parent,
    title = id,
    trackingMode = mode,
    aggregation = aggregation,
    rollupMode = rollup,
    targetValue = value,
    overallTargetValue = overall,
    recurrence = RecurrenceRule(type, interval, daysOfWeek, daysOfMonth),
    startDate = date(start),
    endDate = end?.let(::date),
    reminderTimes = reminders,
    seriesId = seriesId,
    updatedAt = T0
)

private var logCounter = 0

fun log(
    targetId: String,
    day: String,
    value: Double = 1.0,
    hour: Int = 12,
    metrics: Map<String, Double> = emptyMap(),
    slot: String? = null
): TargetLog {
    val localDate = date(day)
    return TargetLog(
        id = "log-${logCounter++}",
        targetId = targetId,
        value = value,
        loggedAt = localDate.atTime(hour, 0).toInstant(UTC),
        localDate = localDate,
        slot = slot,
        metrics = metrics,
        updatedAt = T0
    )
}
