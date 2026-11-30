package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.SceneKind
import com.olyxit.mellow.shared.model.ScenePicker
import com.olyxit.mellow.shared.model.Target
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class ScenePickerTest {

    private fun target(title: String, id: String = title, parent: String? = null, tags: List<String> = emptyList(), source: DataSource = DataSource.MANUAL) =
        Target(id = id, parentId = parent, title = title, tags = tags, dataSource = source, startDate = LocalDate(2026, 11, 1), updatedAt = Instant.fromEpochSeconds(0))

    private fun room(title: String, tags: List<String> = emptyList(), source: DataSource = DataSource.MANUAL) =
        ScenePicker.forTarget(target(title, tags = tags, source = source)) { null }

    @Test
    fun aTaskGetsTheRoomItsWordsPointAt() {
        mapOf(
            "Sleep 8 hours" to SceneKind.BEDROOM,
            "Bedtime by 11" to SceneKind.BEDROOM,
            "Wind down, no screens" to SceneKind.BEDROOM,
            "Meditation" to SceneKind.BEDROOM,
            "Morning run" to SceneKind.OUTDOOR,
            "Running 5k" to SceneKind.OUTDOOR,
            "Walk the dog" to SceneKind.OUTDOOR,
            "10,000 steps" to SceneKind.OUTDOOR,
            "Gym" to SceneKind.GYM,
            "Pull day" to SceneKind.GYM,
            "Bench Press" to SceneKind.GYM,
            "Evening workout" to SceneKind.GYM,
            "Yoga" to SceneKind.GYM,
            "Read 20 pages" to SceneKind.OFFICE,
            "Reading" to SceneKind.OFFICE,
            "Study for exam" to SceneKind.OFFICE,
            "Pay bills" to SceneKind.OFFICE,
            "Monthly budget" to SceneKind.OFFICE,
            "Call friends" to SceneKind.CLUB,
            "Family dinner" to SceneKind.CLUB,
            "Antibiotic" to SceneKind.HOME,
            "Drink water" to SceneKind.HOME,
            "Vitamins" to SceneKind.HOME
        ).forEach { (title, expected) -> assertEquals(expected, room(title), title) }
    }

    @Test
    fun aWordInsideAnotherWordDoesNotCount() {
        // "run" in brunch and prune, "read" in bread and ready, "bed" in embedded, "bill" in billiards,
        // "code" in barcode, "work" in fireworks, "lift" in shoplifting.
        listOf("Brunch with mum", "Eat prunes", "Bake bread", "Get ready early", "Embedded notes", "Billiards", "Scan barcode", "Watch fireworks", "Network less")
            .forEach { title -> assertEquals(SceneKind.HOME, room(title), title) }
    }

    @Test
    fun whereTheNumbersComeFromOutranksTheWords() {
        assertEquals(SceneKind.OUTDOOR, room("Daily movement", source = DataSource.HEALTH_STEPS))
        assertEquals(SceneKind.BEDROOM, room("Rest", source = DataSource.HEALTH_SLEEP))
        assertEquals(SceneKind.GYM, room("Read while cycling", source = DataSource.HEALTH_EXERCISE_MINS))
        assertEquals(SceneKind.GYM, room("Chest", tags = listOf("fitness")))
    }

    @Test
    fun aPartTakesItsPlansRoom() {
        val plan = target("Gym Plan", id = "plan")
        val day = target("Tuesday", id = "day", parent = "plan")
        val set = target("Lat pulldown", id = "set", parent = "day")
        val all = listOf(plan, day, set).associateBy { it.id }
        assertEquals(SceneKind.GYM, ScenePicker.forTarget(set, all::get))
    }

    @Test
    fun homeShowsTheNextTasksRoomElseTheHour() {
        val none: (String) -> Target? = { null }
        // A task with a room of its own decides, day or night.
        assertEquals(SceneKind.GYM, ScenePicker.forNow(target("Gym"), hour = 10, none))
        assertEquals(SceneKind.GYM, ScenePicker.forNow(target("Gym"), hour = 23, none))
        // A task with no room, or no task at all: the hour decides.
        assertEquals(SceneKind.HOME, ScenePicker.forNow(target("Antibiotic"), hour = 14, none))
        assertEquals(SceneKind.BEDROOM, ScenePicker.forNow(target("Antibiotic"), hour = 23, none))
        assertEquals(SceneKind.HOME, ScenePicker.forNow(null, hour = 6, none))
        assertEquals(SceneKind.HOME, ScenePicker.forNow(null, hour = 21, none))
        assertEquals(SceneKind.BEDROOM, ScenePicker.forNow(null, hour = 22, none))
        assertEquals(SceneKind.BEDROOM, ScenePicker.forNow(null, hour = 5, none))
    }
}
