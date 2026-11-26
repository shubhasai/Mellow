package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.RecurrenceRule
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

data class SeedData(val targets: List<Target>, val logs: List<TargetLog>)

/**
 * Guest / demo data covering the six acceptance examples, positioned relative to [today] so the
 * Today screen is always populated. Ids are fixed strings, so re-seeding is idempotent.
 */
object DemoSeedData {

    fun build(today: LocalDate, now: Instant, timeZone: TimeZone = TimeZone.currentSystemDefault()): SeedData {
        val targets = ArrayList<Target>()
        val logs = ArrayList<TargetLog>()

        fun day(offset: Int): LocalDate = today.plus(offset, DateTimeUnit.DAY)
        fun at(date: LocalDate, hour: Int, minute: Int = 0): Instant = date.atTime(hour, minute).toInstant(timeZone)
        fun weekday(offsetFromToday: Int): DayOfWeek = day(offsetFromToday).dayOfWeek

        fun add(target: Target) {
            targets += target.copy(sortOrder = targets.size)
        }

        fun log(targetId: String, value: Double, date: LocalDate, hour: Int = 12, metrics: Map<String, Double> = emptyMap(), notes: String = "") {
            logs += TargetLog(
                id = "seed-log-${logs.size}",
                targetId = targetId,
                value = value,
                loggedAt = at(date, hour),
                localDate = date,
                metrics = metrics,
                notes = notes,
                updatedAt = now
            )
        }

        val monday = today.minus(today.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
        val monthStart = LocalDate(today.year, today.month, 1)

        // 1. Daily steps (health sensor, hourly buckets)
        add(
            Target(
                id = "seed-steps", title = "Daily Steps", tags = listOf("Fitness", "Health"),
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 10000.0, unit = "steps",
                recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = day(-30),
                dataSource = DataSource.HEALTH_STEPS, updatedAt = now
            )
        )
        val pastSteps = listOf(11240.0, 8650.0, 10480.0, 12010.0, 7320.0, 10950.0)
        pastSteps.forEachIndexed { i, steps -> log("seed-steps", steps, day(-(i + 1)), hour = 18) }
        listOf(7 to 820.0, 8 to 1460.0, 9 to 640.0, 10 to 380.0).forEach { (hour, steps) ->
            val externalId = "health_steps_${today}_${hour.toString().padStart(2, '0')}"
            logs += TargetLog(
                id = LogIds.external("seed-steps", externalId), targetId = "seed-steps", value = steps,
                loggedAt = at(today, hour), localDate = today, externalId = externalId, updatedAt = now
            )
        }

        // 2. Monthly budget with sub-budgets
        add(
            Target(
                id = "seed-budget", title = "Monthly Budget", tags = listOf("Finance"),
                trackingMode = TrackingMode.STAY_UNDER, targetValue = 1500.0, unit = "$",
                recurrence = RecurrenceRule(RecurrenceType.MONTHLY), startDate = monthStart.minus(2, DateTimeUnit.MONTH), updatedAt = now
            )
        )
        listOf(Triple("seed-budget-food", "Food & Dining", 500.0), Triple("seed-budget-transport", "Transport", 200.0), Triple("seed-budget-fun", "Fun & Misc", 300.0))
            .forEach { (id, title, limit) ->
                add(
                    Target(
                        id = id, parentId = "seed-budget", title = title, tags = listOf("Finance"),
                        trackingMode = TrackingMode.STAY_UNDER, targetValue = limit, unit = "$",
                        recurrence = RecurrenceRule(RecurrenceType.MONTHLY), startDate = monthStart.minus(2, DateTimeUnit.MONTH), updatedAt = now
                    )
                )
            }
        if (today > monthStart) {
            log("seed-budget-food", 212.5, monthStart, notes = "Groceries")
            log("seed-budget-transport", 64.0, monthStart, notes = "Metro card")
            log("seed-budget-fun", 89.0, maxOf(monthStart, day(-3)), notes = "Concert tickets")
            log("seed-budget-food", 31.0, day(-1), notes = "Dinner")
        }

        // 3. 13-week DSA interview plan, started this week
        val planEnd = monday.plus(13 * 7 - 1, DateTimeUnit.DAY)
        add(
            Target(
                id = "seed-dsa", title = "DSA Interview Plan", tags = listOf("Study"),
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 14.0, overallTargetValue = 180.0, unit = "questions",
                recurrence = RecurrenceRule(RecurrenceType.WEEKLY), startDate = monday, endDate = planEnd, updatedAt = now
            )
        )
        val phases = listOf(
            Triple("Arrays", 2, 28.0), Triple("Sliding Window", 2, 28.0), Triple("Trees", 3, 42.0),
            Triple("Graphs", 3, 42.0), Triple("DP", 3, 40.0)
        )
        var phaseStart = monday
        phases.forEach { (name, weeks, total) ->
            val id = "seed-dsa-" + name.lowercase().replace(' ', '-')
            add(
                Target(
                    id = id, parentId = "seed-dsa", title = name, tags = listOf("Study"),
                    trackingMode = TrackingMode.REACH_TARGET, targetValue = 2.0, overallTargetValue = total, unit = "questions",
                    recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = phaseStart,
                    endDate = phaseStart.plus(weeks * 7 - 1, DateTimeUnit.DAY), updatedAt = now
                )
            )
            phaseStart = phaseStart.plus(weeks * 7, DateTimeUnit.DAY)
        }
        listOf("Two Sum", "Best Time to Buy and Sell Stock", "Contains Duplicate", "Product of Array Except Self")
            .forEachIndexed { i, title ->
                add(
                    Target(
                        id = "seed-dsa-arrays-q${i + 1}", parentId = "seed-dsa-arrays", title = title, tags = listOf("Study"),
                        startDate = monday, updatedAt = now
                    )
                )
            }
        if (today > monday) {
            log("seed-dsa-arrays-q1", 1.0, day(-1))
            log("seed-dsa-arrays-q2", 1.0, day(-1))
        }

        // 4. Gym split. Pull Day is placed on today's weekday so Lat Pulldown is due for the demo.
        val gymStart = monday.minus(21, DateTimeUnit.DAY)
        add(
            Target(
                id = "seed-gym", title = "Gym Plan", tags = listOf("Fitness"),
                trackingMode = TrackingMode.REACH_TARGET, rollupMode = RollupMode.COMPLETED_CHILDREN, targetValue = 4.0, unit = "days",
                recurrence = RecurrenceRule(RecurrenceType.WEEKLY), startDate = gymStart, updatedAt = now
            )
        )
        listOf("seed-gym-pull" to "Pull Day", "seed-gym-legs" to "Leg Day", "seed-gym-push" to "Push Day", "seed-gym-core" to "Core Day")
            .forEachIndexed { i, (id, title) ->
                val offset = listOf(0, 2, 4, 5)[i]
                add(
                    Target(
                        id = id, parentId = "seed-gym", title = title, tags = listOf("Fitness"),
                        recurrence = RecurrenceRule(RecurrenceType.WEEKLY, daysOfWeek = setOf(weekday(offset))),
                        startDate = gymStart, updatedAt = now
                    )
                )
            }
        add(
            Target(
                id = "seed-gym-lat-pulldown", parentId = "seed-gym-pull", title = "Lat Pulldown", tags = listOf("Fitness"),
                details = "## Form cues\n- Chest up, slight lean back\n- Pull elbows down to your pockets\n- Control the way up",
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 3.0, unit = "sets",
                recurrence = RecurrenceRule(RecurrenceType.INHERIT), startDate = gymStart, updatedAt = now
            )
        )
        listOf(10.0 to 12.0, 10.0 to 15.0, 15.0 to 15.0).forEachIndexed { i, (kg, reps) ->
            logs += TargetLog(
                id = "seed-log-lat-$i", targetId = "seed-gym-lat-pulldown", value = 1.0,
                loggedAt = at(day(-7), 18, i), localDate = day(-7),
                metrics = mapOf("weight_kg" to kg, "reps" to reps), updatedAt = now
            )
        }

        // 5. Medications with different schedules
        add(
            Target(
                id = "seed-meds", title = "Medications", tags = listOf("Health"),
                recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = day(-14), updatedAt = now
            )
        )
        add(
            Target(
                id = "seed-meds-vitamin-d", parentId = "seed-meds", title = "Vitamin D", tags = listOf("Health"),
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 1.0, unit = "doses",
                recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = day(-14), reminderTimes = listOf("09:00"), updatedAt = now
            )
        )
        add(
            Target(
                id = "seed-meds-antibiotic", parentId = "seed-meds", title = "Antibiotic", tags = listOf("Health"),
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 3.0, unit = "doses",
                recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = today, endDate = day(6),
                reminderTimes = listOf("08:00", "14:00", "20:00"), updatedAt = now
            )
        )
        add(
            Target(
                id = "seed-meds-iron", parentId = "seed-meds", title = "Iron Tablet", tags = listOf("Health"),
                trackingMode = TrackingMode.REACH_TARGET, targetValue = 1.0, unit = "doses",
                recurrence = RecurrenceRule(RecurrenceType.N_DAYS, interval = 2), startDate = today, reminderTimes = listOf("21:00"), updatedAt = now
            )
        )

        // 6. Weight, sleep, a monthly bill and a one-time task
        add(
            Target(
                id = "seed-weight", title = "Target Weight", tags = listOf("Health"),
                trackingMode = TrackingMode.REACH_DOWN_TO, aggregation = Aggregation.LATEST, targetValue = 70.0, unit = "kg",
                startDate = day(-30), dataSource = DataSource.HEALTH_WEIGHT, updatedAt = now
            )
        )
        log("seed-weight", 74.2, day(-21), hour = 7)
        log("seed-weight", 73.1, day(-7), hour = 7)
        add(
            Target(
                id = "seed-sleep", title = "Weekly Sleep", tags = listOf("Health"),
                trackingMode = TrackingMode.REACH_TARGET, aggregation = Aggregation.AVERAGE, targetValue = 7.5, unit = "hrs",
                recurrence = RecurrenceRule(RecurrenceType.WEEKLY), startDate = day(-30), dataSource = DataSource.HEALTH_SLEEP, updatedAt = now
            )
        )
        listOf(7.8, 7.1, 8.0).forEachIndexed { i, hours -> log("seed-sleep", hours, day(-i), hour = 7) }
        add(
            Target(
                id = "seed-bill", title = "Credit Card Bill", tags = listOf("Finance"),
                recurrence = RecurrenceRule(RecurrenceType.MONTHLY, daysOfMonth = setOf(31)),
                startDate = monthStart.minus(2, DateTimeUnit.MONTH), updatedAt = now
            )
        )
        add(
            Target(
                id = "seed-hackathon", title = "Submit Hackathon Video", tags = listOf("Work"),
                startDate = day(-2), endDate = day(3), reminderTimes = listOf("18:00"), updatedAt = now
            )
        )

        return SeedData(targets, logs)
    }
}
