package com.olyxit.mellow

import com.olyxit.mellow.shared.connect.HealthSample
import com.olyxit.mellow.shared.model.DataSource
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToLong
import kotlinx.datetime.LocalDate

/**
 * The pure half of the Health Connect read: turns readings into the [HealthSample]s the shared
 * `HealthSync` expects, bucketed exactly like the iOS bridge (SwiftHealthKitBridge.swift) so both
 * platforms write the same logs.
 */
internal object HealthConnectMapping {

    /** A stretch of time asleep. */
    data class Stretch(val start: Instant, val end: Instant)

    /** One stage of a sleep session; [asleep] is false for awake, out of bed and unknown stages. */
    data class Stage(val start: Instant, val end: Instant, val asleep: Boolean)

    /** Start of the read: local midnight [days] - 1 days before today, like iOS. */
    fun windowStart(now: Instant, days: Int, zone: ZoneId): Instant =
        ZonedDateTime.ofInstant(now, zone).truncatedTo(ChronoUnit.DAYS).minusDays((days.coerceAtLeast(1) - 1).toLong()).toInstant()

    /** Sleep that ends on the first day began the evening before, so sessions are read from 12 hours earlier. */
    fun sleepQueryStart(windowStart: Instant): Instant = windowStart.minus(12, ChronoUnit.HOURS)

    /**
     * An hourly bucket (steps, calories), stamped with the local date and hour it starts in.
     * Empty buckets are dropped; values are rounded to one decimal.
     */
    fun hourly(source: DataSource, bucketStart: Instant, value: Double, zone: ZoneId): HealthSample? {
        if (value.isNaN() || value <= 0.0) return null
        val local = ZonedDateTime.ofInstant(bucketStart, zone)
        return HealthSample(source, local.toLocalDate().toKotlin(), local.hour, round(value, 1))
    }

    /** The latest weight reading per local day, in kg rounded to one decimal. */
    fun latestPerDay(readings: List<Pair<Instant, Double>>, zone: ZoneId): List<HealthSample> =
        readings.filter { it.second > 0.0 }
            .groupBy { ZonedDateTime.ofInstant(it.first, zone).toLocalDate() }
            .toSortedMap()
            .map { (day, forDay) ->
                HealthSample(DataSource.HEALTH_WEIGHT, day.toKotlin(), null, round(forDay.maxBy { it.first }.second, 1))
            }

    /**
     * The time asleep in one session: its asleep stages when it has stages, else the whole session
     * (many sources record only start and end).
     */
    fun asleepStretches(sessionStart: Instant, sessionEnd: Instant, stages: List<Stage>): List<Stretch> =
        if (stages.isEmpty()) {
            listOf(Stretch(sessionStart, sessionEnd))
        } else {
            stages.filter { it.asleep }.map { Stretch(it.start, it.end) }
        }.filter { it.end > it.start }

    /**
     * Hours asleep per day, attributed to the local day each stretch ended (the morning you woke
     * up), rounded to two decimals. Overlapping stretches (a watch and a phone recording the same
     * night) are merged first so the time is counted once. Stretches that ended before
     * [windowStart] are left out.
     */
    fun sleepByDay(stretches: List<Stretch>, windowStart: Instant, zone: ZoneId): List<HealthSample> {
        val merged = ArrayList<Stretch>()
        for (stretch in stretches.filter { it.end >= windowStart }.sortedBy { it.start }) {
            val last = merged.lastOrNull()
            if (last != null && stretch.start < last.end) {
                merged[merged.size - 1] = last.copy(end = maxOf(last.end, stretch.end))
            } else {
                merged += stretch
            }
        }
        val hoursByDay = sortedMapOf<java.time.LocalDate, Double>()
        for (stretch in merged) {
            val day = ZonedDateTime.ofInstant(stretch.end, zone).toLocalDate()
            hoursByDay[day] = (hoursByDay[day] ?: 0.0) + (stretch.end.toEpochMilli() - stretch.start.toEpochMilli()) / 3_600_000.0
        }
        return hoursByDay.map { (day, hours) -> HealthSample(DataSource.HEALTH_SLEEP, day.toKotlin(), null, round(hours, 2)) }
    }

    fun round(value: Double, places: Int): Double {
        var factor = 1.0
        repeat(places) { factor *= 10 }
        return (value * factor).roundToLong() / factor
    }

    private fun java.time.LocalDate.toKotlin(): LocalDate = LocalDate(year, monthValue, dayOfMonth)
}
