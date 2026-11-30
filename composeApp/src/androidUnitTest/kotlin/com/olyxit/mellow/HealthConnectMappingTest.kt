package com.olyxit.mellow

import com.olyxit.mellow.HealthConnectMapping.Stage
import com.olyxit.mellow.HealthConnectMapping.Stretch
import com.olyxit.mellow.shared.connect.HealthSample
import com.olyxit.mellow.shared.model.DataSource
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate

class HealthConnectMappingTest {
    private val zone = ZoneId.of("Europe/Berlin")
    private fun at(text: String): Instant = LocalDateTime.parse(text).atZone(zone).toInstant()

    @Test
    fun windowStartsAtLocalMidnightDaysMinusOneBack() {
        assertEquals(at("2026-11-24T00:00"), HealthConnectMapping.windowStart(at("2026-11-30T15:20"), 7, zone))
        assertEquals(at("2026-11-30T00:00"), HealthConnectMapping.windowStart(at("2026-11-30T15:20"), 1, zone))
        assertEquals(at("2026-11-30T00:00"), HealthConnectMapping.windowStart(at("2026-11-30T15:20"), 0, zone))
    }

    @Test
    fun hourlyBucketIsStampedWithItsLocalStartHourAndEmptyOnesDrop() {
        assertEquals(
            HealthSample(DataSource.HEALTH_STEPS, LocalDate(2026, 11, 29), 23, 1234.6),
            HealthConnectMapping.hourly(DataSource.HEALTH_STEPS, at("2026-11-29T23:00"), 1234.56, zone)
        )
        assertNull(HealthConnectMapping.hourly(DataSource.HEALTH_CALORIES, at("2026-11-29T23:00"), 0.0, zone))
    }

    @Test
    fun weightKeepsTheLatestReadingOfEachLocalDay() {
        val samples = HealthConnectMapping.latestPerDay(
            listOf(
                at("2026-11-28T21:00") to 71.24,
                at("2026-11-28T07:00") to 72.0,
                at("2026-11-29T00:30") to 70.96, // just after local midnight: the next day
                at("2026-11-29T08:00") to 0.0
            ),
            zone
        )
        assertEquals(
            listOf(
                HealthSample(DataSource.HEALTH_WEIGHT, LocalDate(2026, 11, 28), null, 71.2),
                HealthSample(DataSource.HEALTH_WEIGHT, LocalDate(2026, 11, 29), null, 71.0)
            ),
            samples
        )
    }

    @Test
    fun sessionWithoutStagesCountsWhole_withStagesCountsOnlyAsleep() {
        val start = at("2026-11-28T23:00")
        val end = at("2026-11-29T07:00")
        assertEquals(listOf(Stretch(start, end)), HealthConnectMapping.asleepStretches(start, end, emptyList()))
        val stages = listOf(
            Stage(at("2026-11-28T23:00"), at("2026-11-28T23:30"), asleep = false),
            Stage(at("2026-11-28T23:30"), at("2026-11-29T03:00"), asleep = true),
            Stage(at("2026-11-29T03:00"), at("2026-11-29T03:15"), asleep = false),
            Stage(at("2026-11-29T03:15"), at("2026-11-29T07:00"), asleep = true)
        )
        assertEquals(
            listOf(Stretch(at("2026-11-28T23:30"), at("2026-11-29T03:00")), Stretch(at("2026-11-29T03:15"), at("2026-11-29T07:00"))),
            HealthConnectMapping.asleepStretches(start, end, stages)
        )
    }

    @Test
    fun sleepGoesToTheDayItEnded_overlapsCountOnce_oldNightsDrop() {
        val windowStart = at("2026-11-29T00:00")
        val samples = HealthConnectMapping.sleepByDay(
            listOf(
                // Ended before the window: left out.
                Stretch(at("2026-11-28T01:00"), at("2026-11-28T08:00")),
                // Phone and watch recording the same night: 23:00 to 07:00 counted once (8h).
                Stretch(at("2026-11-28T23:00"), at("2026-11-29T06:00")),
                Stretch(at("2026-11-29T01:00"), at("2026-11-29T07:00")),
                // A nap that afternoon adds to the same day.
                Stretch(at("2026-11-29T14:00"), at("2026-11-29T14:20")),
                Stretch(at("2026-11-29T22:30"), at("2026-11-30T06:15"))
            ),
            windowStart,
            zone
        )
        assertEquals(
            listOf(
                HealthSample(DataSource.HEALTH_SLEEP, LocalDate(2026, 11, 29), null, 8.33),
                HealthSample(DataSource.HEALTH_SLEEP, LocalDate(2026, 11, 30), null, 7.75)
            ),
            samples
        )
    }

    @Test
    fun sleepQueryStartsTwelveHoursEarlier() {
        assertEquals(at("2026-11-28T12:00"), HealthConnectMapping.sleepQueryStart(at("2026-11-29T00:00")))
    }
}
