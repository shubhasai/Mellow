package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DateRange
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** November 2, 2026 is a Monday. */
class ProgressShapesTest {

    private fun days(from: String, count: Int): List<LocalDate> = (0 until count).map { date(from).plus(it, DateTimeUnit.DAY) }

    // ------------------------------------------------------------------ kind chooser

    @Test
    fun kind_followsTheShapeOfTheData() {
        val tick = target("tick", "2026-11-01", type = RecurrenceType.DAILY)
        val amount = target("amount", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10000.0, type = RecurrenceType.DAILY)
        val reading = target("reading", "2026-11-01", mode = TrackingMode.REACH_DOWN_TO, aggregation = Aggregation.LATEST, value = 70.0)
        val readingUp = target("readingUp", "2026-11-01", mode = TrackingMode.REACH_TARGET, aggregation = Aggregation.LATEST, value = 5.0)
        val average = target("average", "2026-11-01", mode = TrackingMode.REACH_TARGET, aggregation = Aggregation.AVERAGE, value = 7.5, type = RecurrenceType.WEEKLY)
        val limit = target("limit", "2026-11-01", mode = TrackingMode.STAY_UNDER, value = 1500.0, type = RecurrenceType.MONTHLY)
        val limitPart = target("limitPart", "2026-11-01", parent = "limit", mode = TrackingMode.STAY_UNDER, value = 500.0, type = RecurrenceType.MONTHLY)
        val parts = target("parts", "2026-11-01", type = RecurrenceType.DAILY)
        val part = target("part", "2026-11-01", parent = "parts", type = RecurrenceType.DAILY)
        val counted = target("counted", "2026-11-01", mode = TrackingMode.REACH_TARGET, rollup = RollupMode.COMPLETED_CHILDREN, value = 4.0, type = RecurrenceType.WEEKLY)
        val slots = target("slots", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.DAILY, reminders = listOf("08:00", "14:00", "20:00"))
        val ticked = target("ticked", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.WEEKLY)
        val bigCount = target("bigCount", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 14.0, type = RecurrenceType.WEEKLY)
        val all = listOf(tick, amount, reading, readingUp, average, limit, limitPart, parts, part, counted, slots, ticked, bigCount)
        val ev = TargetEvaluator(all, listOf(log("ticked", "2026-11-02"), log("ticked", "2026-11-03"), log("bigCount", "2026-11-02")))

        assertEquals(ProgressKind.TICKS, ProgressShapes.kindOf(tick, ev))
        assertEquals(ProgressKind.AMOUNT, ProgressShapes.kindOf(amount, ev))
        assertEquals(ProgressKind.READING, ProgressShapes.kindOf(reading, ev))
        assertEquals(ProgressKind.READING, ProgressShapes.kindOf(readingUp, ev))
        assertEquals(ProgressKind.AVERAGE, ProgressShapes.kindOf(average, ev))
        assertEquals(ProgressKind.LIMIT, ProgressShapes.kindOf(limit, ev))
        assertEquals(ProgressKind.LIMIT, ProgressShapes.kindOf(limitPart, ev))
        assertEquals(ProgressKind.PARTS, ProgressShapes.kindOf(parts, ev))
        assertEquals(ProgressKind.TICKS, ProgressShapes.kindOf(part, ev))
        assertEquals(ProgressKind.PARTS, ProgressShapes.kindOf(counted, ev))
        assertEquals(ProgressKind.TICKS, ProgressShapes.kindOf(slots, ev))
        assertEquals(ProgressKind.TICKS, ProgressShapes.kindOf(ticked, ev))
        // A goal too large to show as ticks stays an amount, even when logged one at a time.
        assertEquals(ProgressKind.AMOUNT, ProgressShapes.kindOf(bigCount, ev))
    }

    @Test
    fun pace_needsAnOverallTotalAndAnEndDate() {
        assertTrue(ProgressShapes.hasPace(target("a", "2026-11-02", mode = TrackingMode.REACH_TARGET, overall = 100.0, end = "2026-11-30")))
        assertTrue(!ProgressShapes.hasPace(target("b", "2026-11-02", mode = TrackingMode.REACH_TARGET, overall = 100.0)))
        assertTrue(!ProgressShapes.hasPace(target("c", "2026-11-02", mode = TrackingMode.REACH_TARGET, end = "2026-11-30")))
    }

    // ------------------------------------------------------------------ dots and month grid

    @Test
    fun dayDots_markDoneDueMissedNotDueAndPaused() {
        val habit = target("h", "2026-11-03", type = RecurrenceType.DAILY, daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY))
            .copy(pauses = listOf(DateRange(date("2026-11-05"), date("2026-11-05"))))
        val ev = TargetEvaluator(listOf(habit), listOf(log("h", "2026-11-03"), log("h", "2026-11-06")))
        val dots = ProgressShapes.dayDots(ev, habit, days("2026-11-02", 7), today = date("2026-11-06"))
        assertEquals(
            listOf(DayMark.NOT_DUE, DayMark.DONE, DayMark.MISSED, DayMark.PAUSED, DayMark.DONE, DayMark.FUTURE, DayMark.FUTURE),
            dots.map { it.mark }
        )
        assertTrue(dots[4].isToday)

        val laterToday = ProgressShapes.dayDots(ev, habit, days("2026-11-09", 3), today = date("2026-11-09"))
        assertEquals(listOf(DayMark.DUE, DayMark.FUTURE_DUE, DayMark.FUTURE_DUE), laterToday.map { it.mark })
    }

    @Test
    fun dayDots_slotsCountTicksWithinADay() {
        val doses = target("d", "2026-11-02", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.DAILY, reminders = listOf("08:00", "14:00", "20:00"))
        val ev = TargetEvaluator(listOf(doses), listOf(log("d", "2026-11-02", slot = "08:00"), log("d", "2026-11-02", slot = "14:00")) + (0 until 3).map { log("d", "2026-11-03") })
        val dots = ProgressShapes.dayDots(ev, doses, days("2026-11-02", 2), today = date("2026-11-03"))
        assertEquals(DayMark.PARTIAL, dots[0].mark)
        assertEquals(2, dots[0].done)
        assertEquals(3, dots[0].slots)
        assertEquals(DayMark.DONE, dots[1].mark)
        assertEquals(3, dots[1].done)
    }

    @Test
    fun dayDots_flexibleWeekShowsTheDaysItWasDone() {
        val weekly = target("w", "2026-11-02", value = 3.0, type = RecurrenceType.WEEKLY)
        val ev = TargetEvaluator(listOf(weekly), listOf(log("w", "2026-11-02"), log("w", "2026-11-04")))
        val dots = ProgressShapes.dayDots(ev, weekly, days("2026-11-02", 7), today = date("2026-11-05"))
        assertEquals(
            listOf(DayMark.DONE, DayMark.OPEN, DayMark.DONE, DayMark.OPEN, DayMark.FUTURE, DayMark.FUTURE, DayMark.FUTURE),
            dots.map { it.mark }
        )
    }

    @Test
    fun monthGrid_startsOnMondayAndPadsToWholeWeeks() {
        // November 2026 starts on a Sunday and has 30 days.
        val monthly = target("bill", "2026-10-01", type = RecurrenceType.MONTHLY, daysOfMonth = setOf(31))
            .copy(pauses = listOf(DateRange(date("2026-11-10"), date("2026-11-12"))))
        val ev = TargetEvaluator(listOf(monthly), emptyList())
        val dots = ProgressShapes.dayDots(ev, monthly, days("2026-11-01", 30), today = date("2026-11-30"))
        val grid = ProgressShapes.monthGrid(dots)

        assertEquals(6, grid.size)
        assertTrue(grid.all { it.size == 7 })
        assertEquals(List(6) { null }, grid[0].take(6))
        assertEquals(date("2026-11-01"), grid[0][6]?.date)
        assertEquals(date("2026-11-30"), grid[5][0]?.date)
        assertEquals(List(6) { null }, grid[5].drop(1))
        // Day 31 clamps to the 30th, which is today and not done yet.
        assertEquals(DayMark.DUE, grid[5][0]?.mark)
        assertEquals(DayMark.NOT_DUE, grid[1][0]?.mark)
        assertEquals(DayMark.PAUSED, grid[2][1]?.mark)
        assertEquals(DayMark.PAUSED, grid[2][3]?.mark)
        assertEquals(DayMark.NOT_DUE, grid[2][4]?.mark)
    }

    @Test
    fun monthGrid_emptyAndExactWeeks() {
        assertEquals(emptyList(), ProgressShapes.monthGrid(emptyList()))
        // February 2027 starts on a Monday and is exactly four weeks.
        val t = target("t", "2027-01-01", type = RecurrenceType.DAILY)
        val ev = TargetEvaluator(listOf(t), emptyList())
        val grid = ProgressShapes.monthGrid(ProgressShapes.dayDots(ev, t, days("2027-02-01", 28), date("2027-02-10")))
        assertEquals(4, grid.size)
        assertTrue(grid.flatten().none { it == null })
    }

    // ------------------------------------------------------------------ readings and averages

    @Test
    fun readings_oneLatestPerDayWithTheReadingBeforeThePeriod() {
        val weight = target("w", "2026-10-01", mode = TrackingMode.REACH_DOWN_TO, aggregation = Aggregation.LATEST, value = 70.0)
        val ev = TargetEvaluator(
            listOf(weight),
            listOf(log("w", "2026-10-20", 75.0), log("w", "2026-11-03", 74.0, hour = 7), log("w", "2026-11-03", 73.6, hour = 20), log("w", "2026-11-06", 73.1))
        )
        val s = ProgressShapes.readingSeries(ev, weight, date("2026-11-02"), date("2026-11-08"))
        assertEquals(listOf(73.6, 73.1), s.points.map { it.value })
        assertEquals(75.0, s.carriedIn?.value)
        assertEquals(75.0, s.first?.value)
        assertEquals(73.1, s.latest?.value)
        assertEquals(70.0, s.goal)

        val before = ProgressShapes.readingSeries(ev, weight, date("2026-10-26"), date("2026-11-01"))
        assertTrue(before.points.isEmpty())
        assertEquals(75.0, before.latest?.value)
    }

    @Test
    fun average_skipsEmptyDaysAndResetsEachWindow() {
        val sleep = target("s", "2026-10-01", mode = TrackingMode.REACH_TARGET, aggregation = Aggregation.AVERAGE, value = 7.5, type = RecurrenceType.WEEKLY)
        val ev = TargetEvaluator(
            listOf(sleep),
            listOf(log("s", "2026-11-07", 6.0), log("s", "2026-11-08", 8.0), log("s", "2026-11-09", 7.0), log("s", "2026-11-11", 8.0))
        )
        val series = ProgressShapes.averageSeries(ev, sleep, days("2026-11-08", 5), today = date("2026-11-11"))
        // Sunday 8th carries Saturday's 6 into its week's average; Monday 9th starts a new week.
        assertEquals(listOf(8.0, 7.0, null, 8.0, null), series.map { it.value })
        assertEquals(listOf(7.0, 7.0, 7.0, 7.5, null), series.map { it.running })
    }

    // ------------------------------------------------------------------ limits

    @Test
    fun limitSeries_runsUpWithinEachWindow() {
        val budget = target("b", "2026-09-01", mode = TrackingMode.STAY_UNDER, value = 100.0, type = RecurrenceType.MONTHLY)
        val food = target("f", "2026-09-01", parent = "b", mode = TrackingMode.STAY_UNDER, value = 60.0, type = RecurrenceType.MONTHLY)
        val ev = TargetEvaluator(
            listOf(budget, food),
            listOf(log("f", "2026-10-30", 50.0), log("f", "2026-11-01", 20.0), log("b", "2026-11-03", 15.0), log("f", "2026-11-03", 5.0))
        )
        val series = ProgressShapes.limitSeries(ev, budget, days("2026-10-30", 7), today = date("2026-11-04"))
        assertEquals(listOf(50.0, 50.0, 20.0, 20.0, 40.0, 40.0, null), series.map { it.running })
        assertEquals(List(7) { 100.0 }, series.map { it.limit })
        assertEquals(date("2026-11-01"), series[2].windowStart)

        // Starting mid-window counts what was spent earlier in it.
        val mid = ProgressShapes.limitSeries(ev, budget, days("2026-11-03", 1), today = date("2026-11-04"))
        assertEquals(40.0, mid.single().running)
    }

    @Test
    fun limitHistory_oldestFirstWithOverMarked() {
        val budget = target("b", "2026-09-01", mode = TrackingMode.STAY_UNDER, value = 100.0, type = RecurrenceType.MONTHLY)
        val ev = TargetEvaluator(listOf(budget), listOf(log("b", "2026-09-10", 120.0), log("b", "2026-10-10", 80.0), log("b", "2026-11-02", 30.0)))
        val history = ProgressShapes.limitHistory(ev, budget, date("2026-11-04"), count = 6)
        assertEquals(listOf(120.0, 80.0, 30.0), history.map { it.used })
        assertEquals(listOf(true, false, false), history.map { it.over })
        assertEquals(listOf(false, false, true), history.map { it.isCurrent })
        assertEquals(date("2026-09-01"), history.first().windowStart)
    }

    // ------------------------------------------------------------------ pace

    @Test
    fun paceSeries_cumulativeAgainstEvenPace() {
        val plan = target("p", "2026-11-02", mode = TrackingMode.REACH_TARGET, overall = 100.0, end = "2026-11-11")
        val part = target("q", "2026-11-02", parent = "p", mode = TrackingMode.REACH_TARGET)
        val ev = TargetEvaluator(listOf(plan, part), listOf(log("p", "2026-11-02", 5.0), log("q", "2026-11-04", 10.0), log("q", "2026-11-01", 99.0)))
        val pace = assertNotNull(ProgressShapes.paceSeries(ev, plan, date("2026-11-05")))
        assertEquals(10, pace.days)
        assertEquals(listOf(5.0, 5.0, 15.0, 15.0), pace.cumulative)
        assertEquals(40.0, pace.expected)
        assertEquals(15.0, pace.current)
        assertEquals(100.0, pace.expectedAt(9))

        // After the end date the series stops at the end.
        assertEquals(10, ProgressShapes.paceSeries(ev, plan, date("2026-12-01"))!!.cumulative.size)
        assertNull(ProgressShapes.paceSeries(ev, part, date("2026-11-05")))
    }

    // ------------------------------------------------------------------ parts

    @Test
    fun parts_onePerPartWithDueAndDoneThisPeriod() {
        val plan = target("g", "2026-10-01", mode = TrackingMode.REACH_TARGET, rollup = RollupMode.COMPLETED_CHILDREN, value = 2.0, type = RecurrenceType.WEEKLY)
        val a = target("a", "2026-10-01", parent = "g", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.MONDAY))
        val b = target("b", "2026-10-01", parent = "g", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.THURSDAY))
        val c = target("c", "2026-10-01", parent = "g", type = RecurrenceType.DAILY)
        val ev = TargetEvaluator(listOf(plan, a, b, c), listOf(log("a", "2026-11-02"), log("c", "2026-11-02"), log("c", "2026-11-03")))
        val parts = ProgressShapes.parts(ev, plan, date("2026-11-04"), today = date("2026-11-04"))
        assertEquals(listOf("a", "b", "c"), parts.map { it.target.id })
        assertEquals(listOf(1, 1, 7), parts.map { it.due })
        assertEquals(listOf(1, 0, 2), parts.map { it.done })
        assertTrue(parts[0].complete)

        val perDay = ProgressShapes.partsPerDay(ev, plan, days("2026-11-02", 4), today = date("2026-11-04"))
        assertEquals(listOf(2, 1, 0, 0), perDay.map { it.done })
        assertEquals(listOf(2, 1, 1, 2), perDay.map { it.due })
    }

    @Test
    fun dayTally_countsDueAndDoneAcrossTasks() {
        val daily = target("d", "2026-11-01", type = RecurrenceType.DAILY)
        val weekly = target("w", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10.0, type = RecurrenceType.WEEKLY)
        val ev = TargetEvaluator(listOf(daily, weekly), listOf(log("d", "2026-11-02"), log("w", "2026-11-03", 4.0)))
        val tally = ProgressShapes.dayTally(ev, listOf(daily, weekly), days("2026-11-02", 3), today = date("2026-11-03"))
        assertEquals(listOf(1, 1, 1), tally.map { it.due })
        assertEquals(listOf(1, 0, 0), tally.map { it.done })
        assertEquals(listOf(0, 1, 0), tally.map { it.extra })
    }

    @Test
    fun glyph_matchesTheKind() {
        val limit = target("l", "2026-11-01", mode = TrackingMode.STAY_UNDER, value = 100.0, type = RecurrenceType.MONTHLY)
        val amount = target("a", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10.0, type = RecurrenceType.DAILY)
        val ev = TargetEvaluator(listOf(limit, amount), listOf(log("l", "2026-11-02", 30.0), log("a", "2026-11-03", 4.0)))
        val week = days("2026-11-02", 7)
        assertEquals(ProgressGlyph.Gauge(30.0, 100.0), ProgressShapes.glyph(ev, limit, date("2026-11-03"), week))
        assertEquals(ProgressGlyph.Ring(0.4, false), ProgressShapes.glyph(ev, amount, date("2026-11-03"), week))
    }
}
