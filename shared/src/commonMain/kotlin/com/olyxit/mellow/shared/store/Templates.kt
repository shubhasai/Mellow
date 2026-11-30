package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.RecurrenceRule
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/**
 * A ready-made set of targets offered in the template library. Templates are examples only:
 * the UI renders them purely from this data and never treats one differently from another.
 *
 * [build] returns the targets as the create flow would write them: the first target is the root
 * (no parent, sortOrder 0, to be moved after the user's own targets when saved), the rest are its
 * parts in order. Every call gives fresh ids from [newId], so a template can be used twice.
 */
class Template(
    val id: String,
    val title: String,
    val category: String,
    /** One line for the library row: "8 glasses a day · count up". */
    val summary: String,
    /** A sentence or two for the preview. */
    val description: String,
    private val make: (today: LocalDate, now: Instant, newId: () -> String) -> List<Target>
) {
    fun build(today: LocalDate, now: Instant, newId: () -> String = LogIds::random): List<Target> = make(today, now, newId)
}

object Templates {

    val all: List<Template> = listOf(
        Template(
            id = "gym-plan",
            title = "Gym plan",
            category = "Fitness",
            summary = "4 times a week · Leg, Push, Pull, Core days",
            description = "4 times a week, any days. Rename or swap the days whenever you like."
        ) { today, now, newId ->
            plan(
                today, now, newId,
                root = Target(
                    id = "", title = "Gym plan", tags = listOf("Fitness"),
                    trackingMode = TrackingMode.CHECKLIST, targetValue = 4.0,
                    recurrence = RecurrenceRule(RecurrenceType.WEEKLY), startDate = today, updatedAt = now
                ),
                // Each day is once in the week, on any day; its exercises follow the day.
                parts = listOf(
                    "Leg day" to listOf("Squat", "Leg press", "Calf raise"),
                    "Push day" to listOf("Bench press", "Shoulder press", "Dips"),
                    "Pull day" to listOf("Lat pulldown", "Seated row", "Curls"),
                    "Core day" to listOf("Plank", "Leg raise", "Twists")
                ).map { (day, exercises) ->
                    Part(day, RecurrenceRule(RecurrenceType.WEEKLY), exercises.map { Part(it) })
                }
            )
        },
        Template(
            id = "drink-water",
            title = "Drink water",
            category = "Health",
            summary = "8 glasses a day · count up",
            description = "Add a glass each time you have one. The day is done at eight."
        ) { today, now, newId ->
            listOf(
                Target(
                    id = newId(), title = "Drink water", tags = listOf("Health"),
                    trackingMode = TrackingMode.REACH_TARGET, targetValue = 8.0, unit = "glasses",
                    recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = today, updatedAt = now
                )
            )
        },
        Template(
            id = "sleep-by-11",
            title = "Sleep by 11",
            category = "Sleep",
            summary = "Every night · tick it off",
            description = "Tick it off on the nights you are in bed by 11. Nothing to count."
        ) { today, now, newId ->
            listOf(
                Target(
                    id = newId(), title = "Sleep by 11", tags = listOf("Sleep"),
                    trackingMode = TrackingMode.CHECKLIST,
                    recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = today, updatedAt = now
                )
            )
        },
        Template(
            id = "dsa-practice",
            title = "DSA practice",
            category = "Study",
            summary = "2 problems a day · a list to work through",
            description = "Two problems a day from a starter list. Tick each one off as you solve it, and add your own."
        ) { today, now, newId ->
            plan(
                today, now, newId,
                root = Target(
                    id = "", title = "DSA practice", tags = listOf("Study"),
                    trackingMode = TrackingMode.REACH_TARGET, targetValue = 2.0, unit = "problems",
                    recurrence = RecurrenceRule(RecurrenceType.DAILY), startDate = today, updatedAt = now
                ),
                // One-off problems: each tick adds one to the day's count.
                parts = listOf("Two Sum", "Valid Parentheses", "Binary Search", "Merge Intervals", "Number of Islands", "Climbing Stairs")
                    .map { Part(it, RecurrenceRule(RecurrenceType.ONCE)) }
            )
        },
        Template(
            id = "monthly-budget",
            title = "Monthly budget",
            category = "Money",
            summary = "Stay under a limit · by category",
            description = "One limit for the month, split into a few categories. Change the amounts to suit you."
        ) { today, now, newId ->
            plan(
                today, now, newId,
                root = Target(
                    id = "", title = "Monthly budget", tags = listOf("Finance"),
                    trackingMode = TrackingMode.STAY_UNDER, targetValue = 1000.0, unit = "$",
                    recurrence = RecurrenceRule(RecurrenceType.MONTHLY), startDate = today, updatedAt = now
                ),
                parts = listOf("Food" to 500.0, "Transport" to 200.0, "Fun" to 300.0).map { (name, limit) ->
                    Part(name, mode = TrackingMode.STAY_UNDER, value = limit, unit = "$")
                }
            )
        }
    )

    fun byId(id: String): Template? = all.firstOrNull { it.id == id }

    /** The categories in the order they first appear. */
    val categories: List<String> get() = all.map { it.category }.distinct()

    /** A part of a plan; [recurrence] INHERIT follows its parent's days. */
    private class Part(
        val title: String,
        val recurrence: RecurrenceRule = RecurrenceRule(RecurrenceType.INHERIT),
        val parts: List<Part> = emptyList(),
        val mode: TrackingMode = TrackingMode.CHECKLIST,
        val value: Double? = null,
        val unit: String = ""
    )

    /** The root with a fresh id, then its parts depth first, each with sortOrder = its index. */
    private fun plan(today: LocalDate, now: Instant, newId: () -> String, root: Target, parts: List<Part>): List<Target> {
        val out = ArrayList<Target>()
        val rootId = newId()
        out += root.copy(id = rootId, sortOrder = 0)
        fun add(part: Part, parentId: String, index: Int, tags: List<String>) {
            val id = newId()
            out += Target(
                id = id, parentId = parentId, title = part.title, tags = tags,
                trackingMode = part.mode, targetValue = part.value, unit = part.unit,
                recurrence = part.recurrence, startDate = today, sortOrder = index, updatedAt = now
            )
            part.parts.forEachIndexed { i, sub -> add(sub, id, i, tags) }
        }
        parts.forEachIndexed { i, part -> add(part, rootId, i, root.tags) }
        return out
    }
}
