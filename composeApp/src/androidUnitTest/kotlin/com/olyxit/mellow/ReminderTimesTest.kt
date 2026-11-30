package com.olyxit.mellow

import com.olyxit.mellow.shared.engine.PlannedReminder
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate

class ReminderTimesTest {
    private val zone = ZoneId.of("Asia/Kolkata")

    private fun reminder(id: String, date: String, time: String) =
        PlannedReminder(id = id, targetId = "t", title = "Water", date = LocalDate.parse(date), time = time)

    private fun millis(text: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(text), zone).toInstant().toEpochMilli()

    @Test
    fun localTimeBecomesEpochMillisInTheGivenZone() {
        assertEquals(millis("2026-11-30T08:05"), ReminderTimes.triggerAt(LocalDate.parse("2026-11-30"), "08:05", zone))
    }

    @Test
    fun unreadableTimesAreNull() {
        val date = LocalDate.parse("2026-11-30")
        assertNull(ReminderTimes.triggerAt(date, "later", zone))
        assertNull(ReminderTimes.triggerAt(date, "25:00", zone))
    }

    @Test
    fun pastTimesAreSkippedAndTheRestSorted() {
        val now = millis("2026-11-30T12:00")
        val plan = ReminderTimes.plan(
            listOf(
                reminder("b", "2026-12-01", "09:00"),
                reminder("past", "2026-11-30", "08:00"),
                reminder("exactlyNow", "2026-11-30", "12:00"),
                reminder("a", "2026-11-30", "18:30")
            ),
            now, zone
        )
        assertEquals(listOf("a", "b"), plan.armed.map { it.reminder.id })
        assertEquals(2, plan.past)
        assertEquals(0, plan.leftOut)
    }

    @Test
    fun onlyTheEarliestUpToTheLimitAreKept() {
        val now = millis("2026-11-30T00:00")
        val many = (0 until 70).map { reminder("r$it", "2026-12-01", "%02d:%02d".format(it / 60, it % 60)) }
        val plan = ReminderTimes.plan(many.reversed(), now, zone)
        assertEquals(ReminderTimes.LIMIT, plan.armed.size)
        assertEquals("r0", plan.armed.first().reminder.id)
        assertEquals(6, plan.leftOut)
    }
}
