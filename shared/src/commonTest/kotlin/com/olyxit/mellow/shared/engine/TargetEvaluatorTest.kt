package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DateRange
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The six acceptance examples from the architecture spec (§9), plus streak, pause and
 * partial-cycle rules. November 2, 2026 is a Monday.
 */
class TargetEvaluatorTest {

    private fun eval(targets: List<Target>, logs: List<TargetLog>, id: String, day: String, today: String = day) =
        TargetEvaluator(targets, logs).evaluate(id, date(day), date(today))

    // ------------------------------------------------------------------ Example 1

    private val steps = target("steps", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10000.0, type = RecurrenceType.DAILY)

    @Test
    fun example1_dailySteps_statusAcrossTheDay() {
        val morning = listOf(log("steps", "2026-11-26", 3000.0, hour = 8), log("steps", "2026-11-26", 4000.0, hour = 12))
        val r1 = eval(listOf(steps), morning, "steps", "2026-11-26")
        assertEquals(PeriodStatus.IN_PROGRESS, r1.status)
        assertEquals(7000.0, r1.currentValue)
        assertEquals(10000.0, r1.targetValue)
        assertTrue(r1.isDueOnDate)

        val evening = morning + log("steps", "2026-11-26", 3500.0, hour = 18)
        assertEquals(PeriodStatus.COMPLETED, eval(listOf(steps), evening, "steps", "2026-11-26").status)

        // The same 7,000 steps judged the next day is a miss.
        assertEquals(PeriodStatus.MISSED, eval(listOf(steps), morning, "steps", "2026-11-26", today = "2026-11-27").status)
    }

    @Test
    fun example1_healthBuckets_areIdempotent() {
        val store = LocalStore()
        store.upsertTarget(steps)
        val day = date("2026-11-26")
        val at14 = day.atTime(14, 0).toInstant(UTC)
        store.upsertExternalLog("steps", "health_steps_2026-11-26_14", 900.0, at14, day, T0)
        store.upsertExternalLog("steps", "health_steps_2026-11-26_14", 1250.0, at14, day, T0)

        assertEquals(1, store.logsFor("steps").size)
        assertEquals(1250.0, store.evaluator().evaluate("steps", day).currentValue)
        assertEquals(LogIds.external("steps", "health_steps_2026-11-26_14"), store.logsFor("steps").single().id)
    }

    @Test
    fun example1_charts() {
        val logs = listOf(
            log("steps", "2026-11-26", 3000.0, hour = 8),
            log("steps", "2026-11-26", 4000.0, hour = 12),
            log("steps", "2026-11-26", 3500.0, hour = 18),
            log("steps", "2026-11-24", 6000.0)
        )
        val evaluator = TargetEvaluator(listOf(steps), logs)
        val day = date("2026-11-26")

        val byHour = ChartBuilder.build(evaluator, "steps", ChartGranularity.DAY_BY_HOUR, day, day, UTC)
        assertEquals(24, byHour.size)
        assertEquals("08:00", byHour[8].label)
        assertEquals(3000.0, byHour[8].value)
        assertEquals(0.0, byHour[9].value)
        assertTrue(byHour.all { it.targetLine == null && it.status == null })

        val byDay = ChartBuilder.build(evaluator, "steps", ChartGranularity.WEEK_BY_DAY, day, day, UTC)
        assertEquals(listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"), byDay.map { it.label })
        assertEquals(6000.0, byDay[1].value)
        assertEquals(PeriodStatus.MISSED, byDay[1].status)
        assertEquals(10500.0, byDay[3].value)
        assertEquals(PeriodStatus.COMPLETED, byDay[3].status)
        assertTrue(byDay.all { it.targetLine == 10000.0 })

        val byMonth = ChartBuilder.build(evaluator, "steps", ChartGranularity.MONTH_BY_DAY, day, day, UTC)
        assertEquals(30, byMonth.size)
        assertEquals("26", byMonth[25].label)
        assertEquals(10500.0, byMonth[25].value)
        assertEquals(10000.0, byMonth[25].targetLine)
    }

    // ------------------------------------------------------------------ Example 2

    private fun budget(id: String, limit: Double, parent: String? = null) =
        target(id, "2026-11-01", parent = parent, mode = TrackingMode.STAY_UNDER, value = limit, type = RecurrenceType.MONTHLY)

    private val budgetTree = listOf(
        budget("budget", 1500.0),
        budget("food", 500.0, "budget"),
        budget("transport", 200.0, "budget"),
        budget("fun", 300.0, "budget")
    )

    @Test
    fun example2_budget_staysOnTrackAndNeverCompletesEarly() {
        val empty = eval(budgetTree, emptyList(), "budget", "2026-11-01")
        assertEquals(PeriodStatus.ON_TRACK, empty.status)
        assertEquals(1500.0, empty.remaining)

        val lunch = listOf(log("food", "2026-11-05", 15.0))
        val food = eval(budgetTree, lunch, "food", "2026-11-05")
        assertEquals(PeriodStatus.ON_TRACK, food.status)
        assertEquals(485.0, food.remaining)
        val total = eval(budgetTree, lunch, "budget", "2026-11-05")
        assertEquals(PeriodStatus.ON_TRACK, total.status)
        assertEquals(1485.0, total.remaining)

        // Only once the month has closed under the limit does it complete.
        assertEquals(PeriodStatus.COMPLETED, eval(budgetTree, lunch, "food", "2026-11-30", today = "2026-12-01").status)
        assertEquals(PeriodStatus.COMPLETED, eval(budgetTree, lunch, "budget", "2026-11-30", today = "2026-12-01").status)
    }

    @Test
    fun example2_budget_exceedsAndRefundRestores() {
        val overspent = listOf(log("food", "2026-11-05", 15.0), log("food", "2026-11-12", 505.0))
        val food = eval(budgetTree, overspent, "food", "2026-11-12")
        assertEquals(PeriodStatus.EXCEEDED, food.status)
        assertEquals(-20.0, food.remaining)
        // The parent is still under its own limit.
        assertEquals(PeriodStatus.ON_TRACK, eval(budgetTree, overspent, "budget", "2026-11-12").status)
        // Closing the month over the limit stays EXCEEDED.
        assertEquals(PeriodStatus.EXCEEDED, eval(budgetTree, overspent, "food", "2026-11-30", today = "2026-12-01").status)

        val refunded = overspent + log("food", "2026-11-13", -40.0)
        val after = eval(budgetTree, refunded, "food", "2026-11-13")
        assertEquals(PeriodStatus.ON_TRACK, after.status)
        assertEquals(20.0, after.remaining)
    }

    // ------------------------------------------------------------------ Example 3

    private val dsaTree = listOf(
        target(
            "dsa", "2026-11-02", mode = TrackingMode.REACH_TARGET, value = 14.0, overall = 180.0,
            type = RecurrenceType.WEEKLY, end = "2027-01-31"
        ),
        target(
            "arrays", "2026-11-02", parent = "dsa", mode = TrackingMode.REACH_TARGET, value = 2.0, overall = 28.0,
            type = RecurrenceType.DAILY, end = "2026-11-15"
        ),
        target(
            "sliding", "2026-11-16", parent = "dsa", mode = TrackingMode.REACH_TARGET, value = 2.0, overall = 28.0,
            type = RecurrenceType.DAILY, end = "2026-11-29"
        ),
        target("two-sum", "2026-11-02", parent = "arrays"),
        target("best-time", "2026-11-02", parent = "arrays"),
        target("contains-duplicate", "2026-11-02", parent = "arrays")
    )

    @Test
    fun example3_dsa_leafTicksAndDirectLogsRollUp() {
        val ticks = listOf(log("two-sum", "2026-11-03"), log("best-time", "2026-11-03"))

        val arrays = eval(dsaTree, ticks, "arrays", "2026-11-03")
        assertEquals(PeriodStatus.COMPLETED, arrays.status)
        assertEquals(2.0, arrays.currentValue)
        assertEquals(2.0, arrays.overallCurrentValue)
        assertEquals(28.0, arrays.overallTargetValue)

        val plan = eval(dsaTree, ticks, "dsa", "2026-11-03")
        assertEquals(PeriodStatus.IN_PROGRESS, plan.status)
        assertEquals(2.0, plan.currentValue)
        assertEquals(14.0, plan.targetValue)
        assertEquals(2.0, plan.overallCurrentValue)
        assertEquals(180.0, plan.overallTargetValue)

        assertEquals(PeriodStatus.COMPLETED, eval(dsaTree, ticks, "two-sum", "2026-11-03").status)
        assertEquals(PeriodStatus.IN_PROGRESS, eval(dsaTree, ticks, "contains-duplicate", "2026-11-03").status)

        // "Solved 3 extra Arrays problems" logged straight onto the phase.
        val withDirect = ticks + log("arrays", "2026-11-04", 3.0)
        assertEquals(3.0, eval(dsaTree, withDirect, "arrays", "2026-11-04").currentValue)
        assertEquals(5.0, eval(dsaTree, withDirect, "arrays", "2026-11-04").overallCurrentValue)
        val planAfter = eval(dsaTree, withDirect, "dsa", "2026-11-04")
        assertEquals(5.0, planAfter.currentValue)
        assertEquals(5.0, planAfter.overallCurrentValue)
    }

    @Test
    fun example3_dsa_phasesActivateByDate() {
        val ticks = listOf(log("two-sum", "2026-11-03"), log("best-time", "2026-11-03"))

        // During week 1 the next phase is not due yet.
        assertEquals(PeriodStatus.NOT_DUE, eval(dsaTree, ticks, "sliding", "2026-11-03").status)

        // In week 3 the finished phase and its unfinished leaf disappear; the next phase is live.
        assertEquals(PeriodStatus.NOT_DUE, eval(dsaTree, ticks, "arrays", "2026-11-16").status)
        val leftover = eval(dsaTree, ticks, "contains-duplicate", "2026-11-16")
        assertEquals(PeriodStatus.NOT_DUE, leftover.status)
        assertFalse(leftover.isDueOnDate)
        val sliding = eval(dsaTree, ticks, "sliding", "2026-11-16")
        assertEquals(PeriodStatus.IN_PROGRESS, sliding.status)
        assertTrue(sliding.isDueOnDate)

        // History is unchanged when viewed from week 3.
        assertEquals(PeriodStatus.COMPLETED, eval(dsaTree, ticks, "arrays", "2026-11-03", today = "2026-11-16").status)
        assertEquals(PeriodStatus.MISSED, eval(dsaTree, ticks, "arrays", "2026-11-05", today = "2026-11-16").status)
        assertEquals(PeriodStatus.MISSED, eval(dsaTree, ticks, "dsa", "2026-11-03", today = "2026-11-16").status)
    }

    // ------------------------------------------------------------------ Example 4

    private val week1DirectLogs = listOf(
        log("gym", "2026-11-02"), log("gym", "2026-11-04"), log("gym", "2026-11-06"), log("gym", "2026-11-07")
    )
    private val sets = listOf(
        mapOf("weight_kg" to 10.0, "reps" to 12.0),
        mapOf("weight_kg" to 10.0, "reps" to 15.0),
        mapOf("weight_kg" to 15.0, "reps" to 15.0)
    )

    private fun gymTree(): List<Target> = listOf(
        target("gym", "2026-11-02", mode = TrackingMode.REACH_TARGET, rollup = RollupMode.COMPLETED_CHILDREN, value = 4.0, type = RecurrenceType.WEEKLY),
        target("legs", "2026-11-09", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.MONDAY)),
        target("push", "2026-11-09", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.WEDNESDAY)),
        target("pull", "2026-11-09", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.FRIDAY)).copy(
            // Week 3: Friday moved to Saturday. Week 4: Friday replaced by Full Body.
            excludedDates = listOf(date("2026-11-20"), date("2026-11-27")),
            extraDates = listOf(date("2026-11-21"))
        ),
        target("core", "2026-11-09", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.SATURDAY)),
        target("lat-pulldown", "2026-11-09", parent = "pull", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.INHERIT),
        target("full-body", "2026-11-27", parent = "gym")
    )

    @Test
    fun example4_gym_week1DirectLogsSurviveAddingChildren() {
        val r = eval(gymTree(), week1DirectLogs, "gym", "2026-11-08", today = "2026-11-25")
        assertEquals(4.0, r.currentValue)
        assertEquals(4.0, r.targetValue)
        assertEquals(PeriodStatus.COMPLETED, r.status)
        assertFalse(TargetEvaluator(gymTree(), week1DirectLogs).hasChildOccurrences("gym", date("2026-11-08")))
    }

    @Test
    fun example4_gym_week2ChildrenAndInheritedExercise() {
        val week2 = week1DirectLogs + listOf(log("legs", "2026-11-09"), log("push", "2026-11-11")) +
            sets.map { log("lat-pulldown", "2026-11-13", metrics = it) }

        val lat = eval(gymTree(), week2, "lat-pulldown", "2026-11-13")
        assertEquals(PeriodStatus.COMPLETED, lat.status)
        assertEquals(3.0, lat.currentValue)
        assertTrue(lat.isDueOnDate)
        assertFalse(eval(gymTree(), week2, "lat-pulldown", "2026-11-11").isDueOnDate)

        // Pull Day completes through its one exercise.
        val pull = eval(gymTree(), week2, "pull", "2026-11-13")
        assertEquals(PeriodStatus.COMPLETED, pull.status)
        assertEquals(1.0, pull.targetValue)

        val threeDone = eval(gymTree(), week2, "gym", "2026-11-13")
        assertEquals(3.0, threeDone.currentValue)
        assertEquals(PeriodStatus.IN_PROGRESS, threeDone.status)
        assertTrue(TargetEvaluator(gymTree(), week2).hasChildOccurrences("gym", date("2026-11-13")))

        val allDone = eval(gymTree(), week2 + log("core", "2026-11-14"), "gym", "2026-11-14")
        assertEquals(4.0, allDone.currentValue)
        assertEquals(PeriodStatus.COMPLETED, allDone.status)
    }

    @Test
    fun example4_gym_moveFridayToSaturday_andRepeatLastSession() {
        val store = LocalStore()
        store.upsertTargets(gymTree())
        store.upsertLogs(sets.map { log("lat-pulldown", "2026-11-13", metrics = it) })

        val friday = date("2026-11-20")
        val saturday = date("2026-11-21")
        val before = store.evaluator()
        assertFalse(before.evaluate("pull", friday).isDueOnDate)
        assertFalse(before.evaluate("lat-pulldown", friday).isDueOnDate)
        assertTrue(before.evaluate("pull", saturday).isDueOnDate)
        val lat = before.evaluate("lat-pulldown", saturday)
        assertTrue(lat.isDueOnDate)
        // Last week's sets do not leak into this week.
        assertEquals(0.0, lat.currentValue)
        assertEquals(PeriodStatus.IN_PROGRESS, lat.status)

        val copies = store.repeatLastSession("lat-pulldown", saturday, T0)
        assertEquals(sets, copies.map { it.metrics })
        val after = store.evaluator()
        assertEquals(PeriodStatus.COMPLETED, after.evaluate("lat-pulldown", saturday).status)
        assertEquals(PeriodStatus.COMPLETED, after.evaluate("pull", saturday).status)
    }

    @Test
    fun example4_gym_week4FullBodyReplacesPullDay() {
        val tree = gymTree()
        assertEquals(PeriodStatus.NOT_DUE, eval(tree, emptyList(), "pull", "2026-11-27").status)
        assertEquals(PeriodStatus.NOT_DUE, eval(tree, emptyList(), "lat-pulldown", "2026-11-27").status)
        assertTrue(eval(tree, emptyList(), "full-body", "2026-11-27").isDueOnDate)

        val week4 = listOf(
            log("legs", "2026-11-23"), log("push", "2026-11-25"), log("full-body", "2026-11-27"), log("core", "2026-11-28")
        )
        val gym = eval(tree, week4, "gym", "2026-11-28")
        assertEquals(4.0, gym.currentValue)
        assertEquals(PeriodStatus.COMPLETED, gym.status)

        // Pull Day resumes on its own in week 5, and Full Body does not count again.
        assertTrue(eval(tree, week4, "pull", "2026-12-04").isDueOnDate)
        assertEquals(0.0, eval(tree, week4, "gym", "2026-12-04").currentValue)
    }

    // ------------------------------------------------------------------ Example 5

    private val slots = listOf("08:00", "14:00", "20:00")
    private val medsTree = listOf(
        target("meds", "2026-11-26", type = RecurrenceType.DAILY),
        target("vitamin-d", "2026-11-26", parent = "meds", mode = TrackingMode.REACH_TARGET, value = 1.0, type = RecurrenceType.DAILY, reminders = listOf("09:00")),
        target("antibiotic", "2026-11-26", parent = "meds", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.DAILY, end = "2026-12-02", reminders = slots),
        target("iron", "2026-11-26", parent = "meds", mode = TrackingMode.REACH_TARGET, value = 1.0, type = RecurrenceType.N_DAYS, interval = 2, reminders = listOf("21:00"))
    )

    @Test
    fun example5_medications_dynamicDenominator() {
        fun denominator(day: String) = eval(medsTree, emptyList(), "meds", day).targetValue
        assertEquals(3.0, denominator("2026-11-26")) // Iron day, antibiotic running
        assertEquals(2.0, denominator("2026-11-27")) // no Iron
        assertEquals(2.0, denominator("2026-12-04")) // antibiotic finished, Iron day
        assertEquals(1.0, denominator("2026-12-05")) // only Vitamin D

        assertTrue(eval(medsTree, emptyList(), "iron", "2026-11-26").isDueOnDate)
        assertFalse(eval(medsTree, emptyList(), "iron", "2026-11-27").isDueOnDate)
        assertEquals(PeriodStatus.NOT_DUE, eval(medsTree, emptyList(), "antibiotic", "2026-12-03").status)
    }

    @Test
    fun example5_medications_slotTapsAreIdempotentAndRollUp() {
        val store = LocalStore()
        store.upsertTargets(medsTree)
        val day = date("2026-11-26")

        store.logSlot("antibiotic", day, "08:00", T0)
        store.logSlot("antibiotic", day, "08:00", T0) // double tap
        assertEquals(1, store.logsFor("antibiotic").size)
        assertEquals(1.0, store.evaluator().evaluate("antibiotic", day).currentValue)

        store.logSlot("antibiotic", day, "14:00", T0)
        store.logSlot("vitamin-d", day, "09:00", T0)
        store.logSlot("iron", day, "21:00", T0)
        val partial = store.evaluator().evaluate("meds", day)
        assertEquals(2.0, partial.currentValue)
        assertEquals(3.0, partial.targetValue)
        assertEquals(PeriodStatus.IN_PROGRESS, partial.status)

        store.logSlot("antibiotic", day, "20:00", T0)
        val done = store.evaluator().evaluate("meds", day)
        assertEquals(3.0, done.currentValue)
        assertEquals(PeriodStatus.COMPLETED, done.status)

        // Un-ticking a dose soft-deletes its log and reopens the day.
        store.unlogSlot("antibiotic", day, "20:00", T0)
        assertEquals(PeriodStatus.IN_PROGRESS, store.evaluator().evaluate("meds", day).status)
    }

    @Test
    fun example5_reminders_skipLoggedSlotsAndEndedCourses() {
        val store = LocalStore()
        store.upsertTargets(medsTree)
        val today = date("2026-11-30")
        store.logSlot("antibiotic", today, "08:00", T0)

        val plan = ReminderPlanner.plan(store.evaluator(), today, nowTime = "08:30")
        val todays = plan.filter { it.date == today }.map { it.targetId to it.time }
        assertEquals(listOf("vitamin-d" to "09:00", "antibiotic" to "14:00", "antibiotic" to "20:00", "iron" to "21:00"), todays)
        // The antibiotic course ends Dec 2, so nothing is planned for it afterwards.
        assertTrue(plan.none { it.targetId == "antibiotic" && it.date > date("2026-12-02") })
        // Iron is every second day from Nov 26.
        assertEquals(
            listOf("2026-11-30", "2026-12-02", "2026-12-04", "2026-12-06").map(::date),
            plan.filter { it.targetId == "iron" }.map { it.date }
        )
        assertEquals(LogIds.slot("antibiotic", today, "14:00"), plan.first { it.targetId == "antibiotic" }.id)
    }

    // ------------------------------------------------------------------ Example 6

    @Test
    fun example6_weight_reachDownToWithLatest() {
        val weight = listOf(target("weight", "2026-11-01", mode = TrackingMode.REACH_DOWN_TO, aggregation = Aggregation.LATEST, value = 70.0))

        val none = eval(weight, emptyList(), "weight", "2026-11-10")
        assertEquals(PeriodStatus.NO_DATA, none.status)
        assertNull(none.currentValue)

        val heavy = listOf(log("weight", "2026-11-10", 80.0))
        val r = eval(weight, heavy, "weight", "2026-11-12")
        assertEquals(PeriodStatus.IN_PROGRESS, r.status)
        assertEquals(80.0, r.currentValue)

        val reached = heavy + log("weight", "2026-11-20", 69.5)
        assertEquals(PeriodStatus.COMPLETED, eval(weight, reached, "weight", "2026-11-20").status)
        assertEquals(PeriodStatus.COMPLETED, eval(weight, heavy + log("weight", "2026-11-20", 70.0), "weight", "2026-11-20").status)
    }

    @Test
    fun example6_sleep_averagesDailyTotals() {
        val sleep = listOf(
            target("sleep", "2026-11-01", mode = TrackingMode.REACH_TARGET, aggregation = Aggregation.AVERAGE, value = 7.5, type = RecurrenceType.WEEKLY)
        )
        assertEquals(PeriodStatus.NO_DATA, eval(sleep, emptyList(), "sleep", "2026-11-24").status)

        // A split night (4h + 3.5h) is one 7.5h day, not two short ones.
        val logs = listOf(
            log("sleep", "2026-11-23", 4.0, hour = 2), log("sleep", "2026-11-23", 3.5, hour = 14),
            log("sleep", "2026-11-24", 7.5, hour = 7)
        )
        val open = eval(sleep, logs, "sleep", "2026-11-24")
        assertEquals(7.5, open.currentValue)
        assertEquals(7.5, open.targetValue)
        assertEquals(PeriodStatus.ON_TRACK, open.status)
        assertEquals(PeriodStatus.COMPLETED, eval(sleep, logs, "sleep", "2026-11-24", today = "2026-11-30").status)

        val short = logs + log("sleep", "2026-11-25", 6.0)
        assertEquals(PeriodStatus.IN_PROGRESS, eval(sleep, short, "sleep", "2026-11-25").status)
        assertEquals(PeriodStatus.MISSED, eval(sleep, short, "sleep", "2026-11-25", today = "2026-11-30").status)
    }

    @Test
    fun example6_monthlyBill_clampsToMonthEnd() {
        val bill = listOf(target("bill", "2026-01-01", type = RecurrenceType.MONTHLY, daysOfMonth = setOf(31)))
        fun due(day: String) = eval(bill, emptyList(), "bill", day)

        assertEquals(date("2026-02-28"), due("2026-02-10").dueDate)
        assertTrue(due("2026-02-28").isDueOnDate)
        assertFalse(due("2026-02-27").isDueOnDate)
        assertEquals(date("2026-04-30"), due("2026-04-01").dueDate)
        assertEquals(date("2026-12-31"), due("2026-12-31").dueDate)
        assertEquals(date("2028-02-29"), due("2028-02-01").dueDate) // leap year

        val paid = listOf(log("bill", "2026-02-20"))
        assertEquals(PeriodStatus.COMPLETED, eval(bill, paid, "bill", "2026-02-28").status)
        assertEquals(PeriodStatus.MISSED, eval(bill, emptyList(), "bill", "2026-02-28", today = "2026-03-01").status)
    }

    @Test
    fun example6_overdueOnce_stillCompletesAfterDeadline() {
        val video = target("video", "2026-11-26", end = "2026-11-30")

        val before = eval(listOf(video), emptyList(), "video", "2026-11-28")
        assertEquals(PeriodStatus.IN_PROGRESS, before.status)
        assertFalse(before.isOverdue)
        assertEquals(date("2026-11-30"), before.dueDate)

        val late = eval(listOf(video), emptyList(), "video", "2026-12-02")
        assertEquals(PeriodStatus.IN_PROGRESS, late.status)
        assertTrue(late.isOverdue)
        assertTrue(late.isDueOnDate)

        val done = eval(listOf(video), listOf(log("video", "2026-12-02")), "video", "2026-12-02")
        assertEquals(PeriodStatus.COMPLETED, done.status)
        assertFalse(done.isOverdue)

        // Archiving stops the overdue alert but keeps the deadline.
        val archived = video.copy(status = TargetStatus.ARCHIVED, archivedAt = date("2026-12-01"))
        val gone = eval(listOf(archived), emptyList(), "video", "2026-12-02")
        assertEquals(PeriodStatus.NOT_DUE, gone.status)
        assertFalse(gone.isOverdue)
        assertEquals(date("2026-11-30"), archived.endDate)
    }

    // ------------------------------------------------------------------ Cross-cutting rules

    @Test
    fun streak_countsCompletedDays_skipsOpenToday_andStopsAtAMiss() {
        val logs = listOf("2026-11-22", "2026-11-24", "2026-11-25", "2026-11-26").map { log("steps", it, 10000.0) }
        // Nov 23 was missed, so the streak is the three days after it.
        assertEquals(3, eval(listOf(steps), logs, "steps", "2026-11-26").currentStreak)
        // Today (Nov 27) is still open and unfinished: it does not break the streak.
        assertEquals(3, eval(listOf(steps), logs, "steps", "2026-11-27").currentStreak)
        // Two days later, the unfinished Nov 27 has become a miss.
        assertEquals(0, eval(listOf(steps), logs, "steps", "2026-11-28").currentStreak)
    }

    @Test
    fun streak_continuesAcrossSeriesAndPauses() {
        val old = target("steps-v1", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 8000.0, type = RecurrenceType.DAILY, end = "2026-11-24", seriesId = "steps")
        val new = target("steps-v2", "2026-11-25", mode = TrackingMode.REACH_TARGET, value = 10000.0, type = RecurrenceType.DAILY, seriesId = "steps")
        val logs = listOf(
            log("steps-v1", "2026-11-23", 8500.0), log("steps-v1", "2026-11-24", 9000.0),
            log("steps-v2", "2026-11-25", 10500.0), log("steps-v2", "2026-11-26", 11000.0)
        )
        assertEquals(4, eval(listOf(old, new), logs, "steps-v2", "2026-11-26").currentStreak)

        // A pause over a gap is skipped rather than counted as missed days.
        val paused = steps.copy(pauses = listOf(DateRange(date("2026-11-23"), date("2026-11-24"))))
        val around = listOf("2026-11-21", "2026-11-22", "2026-11-25", "2026-11-26").map { log("steps", it, 10000.0) }
        assertEquals(4, eval(listOf(paused), around, "steps", "2026-11-26").currentStreak)
        assertEquals(PeriodStatus.NOT_DUE, eval(listOf(paused), around, "steps", "2026-11-23").status)
    }

    @Test
    fun partialCycle_scalesOnlyAdditiveSumTargets() {
        // Starts on a Thursday: 4 of 7 days left, so 14/week becomes ceil(14 * 4 / 7) = 8.
        val study = target("study", "2026-11-05", mode = TrackingMode.REACH_TARGET, value = 14.0, type = RecurrenceType.WEEKLY)
        assertEquals(8.0, eval(listOf(study), emptyList(), "study", "2026-11-05").targetValue)
        assertEquals(14.0, eval(listOf(study), emptyList(), "study", "2026-11-09").targetValue)

        // Budgets and averages are never scaled.
        val lateBudget = target("b", "2026-11-26", mode = TrackingMode.STAY_UNDER, value = 1500.0, type = RecurrenceType.MONTHLY)
        assertEquals(1500.0, eval(listOf(lateBudget), emptyList(), "b", "2026-11-26").targetValue)
        val lateSleep = target("s", "2026-11-05", mode = TrackingMode.REACH_TARGET, aggregation = Aggregation.AVERAGE, value = 7.5, type = RecurrenceType.WEEKLY)
        val logs = listOf(log("s", "2026-11-05", 7.5))
        assertEquals(7.5, eval(listOf(lateSleep), logs, "s", "2026-11-05").targetValue)
    }

    @Test
    fun weeklyFixedDays_partitionTheWeekIntoWindows() {
        val mwf = target("run", "2026-11-02", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY))
        val tue = eval(listOf(mwf), emptyList(), "run", "2026-11-03")
        assertEquals(date("2026-11-03"), tue.windowStart)
        assertEquals(date("2026-11-04"), tue.windowEnd)
        assertEquals(date("2026-11-04"), tue.dueDate)
        assertFalse(tue.isDueOnDate)
        assertEquals(3, tue.cycleScheduled)

        val sun = eval(listOf(mwf), emptyList(), "run", "2026-11-08")
        assertEquals(date("2026-11-05"), sun.windowStart)
        assertEquals(date("2026-11-08"), sun.windowEnd)

        val logs = listOf(log("run", "2026-11-02"), log("run", "2026-11-04"))
        assertEquals(2, eval(listOf(mwf), logs, "run", "2026-11-06").cycleCompleted)
    }
}
