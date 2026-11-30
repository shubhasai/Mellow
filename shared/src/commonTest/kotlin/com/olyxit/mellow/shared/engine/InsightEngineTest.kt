package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InsightEngineTest {

    private val today = date("2026-11-30") // a Monday

    private fun days(from: String, to: String): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        var d = date(from)
        while (d <= date(to)) {
            out += d
            d = d.plus(1, DateTimeUnit.DAY)
        }
        return out
    }

    private fun forTarget(targets: List<Target>, logs: List<TargetLog>, id: String, limit: Int = 10): List<Finding> =
        InsightEngine.forTarget(TargetEvaluator(targets, logs), id, today, UTC, limit)

    private fun List<Finding>.of(kind: FindingKind): Finding = assertNotNull(firstOrNull { it.kind == kind }, "no $kind in $this")

    private fun assertCalm(findings: List<Finding>) {
        findings.forEach { f ->
            listOfNotNull(f.fact, f.suggestion, f.change?.label).forEach { text ->
                assertFalse('!' in text, "no exclamation marks: $text")
                assertFalse(text.any { it.code > 0x2000 && it != '’' }, "no emoji or symbols: $text")
            }
        }
    }

    @Test
    fun followThrough_comparesTheLastTwoWeeksWithTheTwoBefore() {
        val t = target("reading", "2026-10-01", type = RecurrenceType.DAILY)
        val logs = days("2026-11-16", "2026-11-24").map { log("reading", it.toString()) } +
            days("2026-11-02", "2026-11-06").map { log("reading", it.toString()) }
        val found = forTarget(listOf(t), logs, "reading")
        assertEquals(
            "reading: done 9 of the last 14 days it was due, up from 5 of 14 before that.",
            found.of(FindingKind.FOLLOW_THROUGH).fact
        )
        assertCalm(found)
    }

    @Test
    fun weekday_findsTheDayThatIsUsuallyMissedAndOffersToDropIt() {
        val t = target("stretch", "2026-10-05", type = RecurrenceType.DAILY)
        val logs = days("2026-10-05", "2026-11-29").filter { it.dayOfWeek != DayOfWeek.WEDNESDAY }.map { log("stretch", it.toString()) }
        val finding = forTarget(listOf(t), logs, "stretch").of(FindingKind.WEEKDAY)
        assertTrue(finding.fact.contains("most misses fall on Wednesdays, done 0 of 8"), finding.fact)
        val change = assertNotNull(finding.change)
        assertEquals(ChangeKind.DAYS_OF_WEEK, change.kind)
        assertEquals(DayOfWeek.entries - DayOfWeek.WEDNESDAY, change.daysOfWeek)
    }

    @Test
    fun timeOfDay_suggestsMovingTheReminderToWhenItIsDone() {
        val t = target("journal", "2026-11-01", type = RecurrenceType.DAILY, reminders = listOf("09:00"))
        val logs = days("2026-11-20", "2026-11-29").map { log("journal", it.toString(), hour = 19) }
        val finding = forTarget(listOf(t), logs, "journal").of(FindingKind.TIME_OF_DAY)
        assertEquals("journal: usually logged around 19:00, while its reminder is at 09:00.", finding.fact)
        assertEquals(listOf("18:30"), finding.change?.reminderTimes)
    }

    @Test
    fun quiet_notesALiveTargetThatWasNeverStartedAndOffersAPause() {
        val t = target("practice", "2026-11-10", type = RecurrenceType.DAILY)
        val finding = forTarget(listOf(t), emptyList(), "practice").of(FindingKind.QUIET)
        assertEquals("practice started 20 days ago and nothing has been logged yet; it has been due 20 times.", finding.fact)
        assertEquals(ChangeKind.PAUSE, finding.change?.kind)
    }

    @Test
    fun pace_saysWhatPerPeriodAmountStillReachesTheTotal() {
        val t = target("pages", "2026-10-05", mode = TrackingMode.REACH_TARGET, value = 10.0, overall = 130.0, type = RecurrenceType.WEEKLY, end = "2027-01-03")
            .copy(unit = "pages")
        val logs = listOf("2026-10-06", "2026-10-13", "2026-10-20", "2026-10-27").map { log("pages", it, 10.0) }
        val finding = forTarget(listOf(t), logs, "pages").of(FindingKind.PACE)
        assertTrue(finding.fact.startsWith("pages: 40 of 130 pages so far, with 62% of the time gone"), finding.fact)
        assertEquals("About 18 pages a week from here would still reach 130 by 3 Jan.", finding.suggestion)
        assertEquals(18.0, finding.change?.targetValue)
    }

    @Test
    fun limits_countPeriodsOverAndWhenTheyRunOut() {
        val t = target("spend", "2026-06-01", mode = TrackingMode.STAY_UNDER, value = 100.0, type = RecurrenceType.MONTHLY).copy(unit = "$")
        val logs = listOf(
            log("spend", "2026-07-05", 60.0), log("spend", "2026-07-20", 60.0),
            log("spend", "2026-08-10", 50.0),
            log("spend", "2026-09-03", 70.0), log("spend", "2026-09-18", 40.0),
            log("spend", "2026-10-10", 150.0)
        )
        val found = forTarget(listOf(t), logs, "spend")
        assertEquals(
            "spend: over its $100 limit in 3 of the last 4 months, usually passing it around day 18.",
            found.of(FindingKind.LIMIT).fact
        )
        assertCalm(found)
    }

    @Test
    fun limits_projectTheOpenPeriod() {
        val t = target("spend", "2026-11-01", mode = TrackingMode.STAY_UNDER, value = 300.0, type = RecurrenceType.MONTHLY).copy(unit = "$")
        val logs = listOf(log("spend", "2026-11-02", 150.0), log("spend", "2026-11-08", 100.0))
        val atMid = InsightEngine.forTarget(TargetEvaluator(listOf(t), logs), "spend", date("2026-11-15"), UTC)
        val finding = atMid.of(FindingKind.LIMIT)
        assertTrue(finding.fact.contains("at this rate it would end near $500"), finding.fact)
        assertEquals("About $3.3 a day for the remaining 15 days keeps it under.", finding.suggestion)
    }

    @Test
    fun goalFit_suggestsRaisingAGoalThatIsAlwaysFarExceeded() {
        val t = target("pages", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10.0, type = RecurrenceType.DAILY)
        val logs = days("2026-11-20", "2026-11-29").map { log("pages", it.toString(), 20.0) }
        val finding = forTarget(listOf(t), logs, "pages").of(FindingKind.GOAL_FIT)
        assertEquals(ChangeKind.TARGET_VALUE, finding.change?.kind)
        assertEquals(18.0, finding.change?.targetValue)
    }

    @Test
    fun goalFit_suggestsTheLevelThatIsActuallyReached() {
        val t = target("pages", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10.0, type = RecurrenceType.DAILY)
        val logs = days("2026-11-20", "2026-11-29").map { log("pages", it.toString(), 6.0) }
        val finding = forTarget(listOf(t), logs, "pages").of(FindingKind.GOAL_FIT)
        assertEquals("pages: usually lands around 6 against a goal of 10, which it reached in 0 of the last 8 days it was due.", finding.fact)
        assertEquals(6.0, finding.change?.targetValue)
    }

    @Test
    fun valueTrend_readsTheLatestValuesAndTheRateTowardsTheGoal() {
        val t = target("reading_level", "2026-10-01", mode = TrackingMode.REACH_DOWN_TO, aggregation = Aggregation.LATEST, value = 70.0).copy(unit = "kg")
        val logs = listOf(log("reading_level", "2026-11-09", 74.2), log("reading_level", "2026-11-23", 73.1))
        val finding = forTarget(listOf(t), logs, "reading_level").of(FindingKind.VALUE_TREND)
        assertEquals("reading_level: 73.1 kg on 23 Nov, from 74.2 kg on 9 Nov; at that rate the goal of 70 kg is about 6 weeks away.", finding.fact)
    }

    @Test
    fun valueTrend_comparesTheTypicalLoggedDay() {
        val t = target("minutes", "2026-10-01", mode = TrackingMode.REACH_TARGET, value = 1.0, type = RecurrenceType.WEEKLY).copy(unit = "min")
        val logs = days("2026-11-02", "2026-11-08").map { log("minutes", it.toString(), 20.0) } +
            days("2026-11-16", "2026-11-22").map { log("minutes", it.toString(), 30.0) }
        val finding = forTarget(listOf(t), logs, "minutes").of(FindingKind.VALUE_TREND)
        assertEquals("minutes: a typical logged day was 30 min over the last two weeks, up from 20 min the two weeks before.", finding.fact)
    }

    @Test
    fun load_pointsAtALopsidedDay() {
        val weekly = (1..6).map { target("w$it", "2026-11-01", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.WEDNESDAY)) }
        val daily = target("d", "2026-11-01", type = RecurrenceType.DAILY)
        val found = InsightEngine.overall(TargetEvaluator(weekly + daily, emptyList()), today, UTC, limit = 20)
        val finding = found.of(FindingKind.LOAD)
        assertTrue(finding.fact.startsWith("Wednesday is the busiest day in the next week, with 7 things due"), finding.fact)
        assertCalm(found)
    }

    @Test
    fun tooLittleHistory_givesTheHonestNotEnoughAnswer() {
        val t = target("fresh", "2026-11-27", type = RecurrenceType.DAILY)
        val logs = listOf(log("fresh", "2026-11-28"))
        val found = forTarget(listOf(t), logs, "fresh")
        assertEquals(FindingKind.NOT_ENOUGH, found.first().kind)
        assertEquals("fresh started 3 days ago, which is too soon to see a pattern.", found.first().fact)
        assertNotNull(found.first().suggestion)
        assertTrue(found.none { it.kind == FindingKind.FOLLOW_THROUGH || it.kind == FindingKind.QUIET })

        val overall = InsightEngine.overall(TargetEvaluator(listOf(t), logs), today, UTC)
        assertEquals(FindingKind.NOT_ENOUGH, overall.first().kind)
        assertEquals(FindingKind.NOT_ENOUGH, InsightEngine.overall(TargetEvaluator(emptyList(), emptyList()), today, UTC).single().kind)
    }

    @Test
    fun overall_isRankedAndCapped() {
        val targets = (1..8).map { target("t$it", "2026-11-01", type = RecurrenceType.DAILY) }
        val found = InsightEngine.overall(TargetEvaluator(targets, emptyList()), today, UTC)
        assertTrue(found.size <= InsightEngine.MAX_FINDINGS)
        assertEquals(found.sortedByDescending { it.weight }, found)
        // Eight quiet targets read as two findings and one line naming the rest, not eight of the same.
        assertEquals(3, found.count { it.kind == FindingKind.QUIET })
        assertTrue(found.any { it.fact.startsWith("Also quiet lately: ") && it.fact.contains("plus 2 more") }, found.toString())
    }
}
