package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.TodayPlan
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.log
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "What is left today": found from the question, answered from Today's own rows, never by a model. */
class LeftTodayTest {

    private val today = date("2026-11-30")
    private val now = today.atTime(18, 0).toInstant(UTC)

    private class NoModel : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            error("not called")
        }
    }

    private fun daily(id: String, title: String, order: Int, mode: TrackingMode = TrackingMode.CHECKLIST, value: Double? = null, unit: String = "", reminders: List<String> = emptyList()): Target =
        target(id, "2026-11-01", mode = mode, value = value, type = RecurrenceType.DAILY, reminders = reminders)
            .copy(title = title, unit = unit, sortOrder = order)

    /** Two doses (one taken), an evening tablet, steps under way, a stretch to do, reading done, and a limit. */
    private fun store(storage: InMemorySnapshotStorage = InMemorySnapshotStorage()): LocalStore {
        val store = LocalStore(storage)
        store.replaceAll(
            listOf(
                daily("stretch", "Stretch", 1),
                daily("steps", "Steps", 2, TrackingMode.REACH_TARGET, 10000.0, "steps"),
                daily("abx", "Antibiotic", 3, TrackingMode.REACH_TARGET, 2.0, "doses", listOf("08:00", "20:00")),
                daily("iron", "Iron Tablet", 4, TrackingMode.REACH_TARGET, 1.0, "doses", listOf("21:00")),
                daily("read", "Read", 5),
                daily("food", "Food", 6, TrackingMode.STAY_UNDER, 40.0, "$")
            ),
            listOf(
                log("abx", "2026-11-30", slot = "08:00"),
                log("steps", "2026-11-30", 2620.0),
                log("read", "2026-11-30"),
                log("food", "2026-11-30", 12.0)
            )
        )
        return store
    }

    @Test
    fun detection_realMessagesAndHindi() {
        listOf(
            "Kuch Bacha Hai", "Abhi kuch task bacha he kya ?", "My tasks for today?", "Can u show my task",
            "can u tell me my todays pending tasks", "show my tasks", "what do I have today", "anything left",
            "what's pending", "What is left today?", "how many tasks are left", "how many tasks do I have left today",
            "kuch bacha he", "kya bacha hai", "aaj kya karna hai", "aaj ka kaam", "kya baaki hai", "what's due today",
            "what do I still have to do today"
        ).forEach { assertTrue(ReviewQuestion.leftTodayRequest(it), it) }
    }

    @Test
    fun detection_leavesInstructionsStatementsAndOtherQuestionsAlone() {
        listOf(
            "add a task for today", "mark my tasks done", "I finished my tasks", "create a task",
            "show my logs", "how am I doing", "how much did I spend today", "what did I log today",
            "I still have 3 tasks left", "turn left", "when is my passport due?", "how many days left?",
            "how much budget is left", "aaj gym add karna hai", "what's the best way to organize my tasks",
            "Spent 40 on lunch", "more", "every task"
        ).forEach { assertFalse(ReviewQuestion.leftTodayRequest(it), it) }
        // The amount question stays an amount question.
        assertEquals(LogRange.TODAY, ReviewQuestion.amountRequest("how much did I spend today"))
        assertEquals(null, ReviewQuestion.amountRequest("how many tasks do I have left today"))
    }

    @Test
    fun itemsLeft_areAnsweredHere_timedOnesFirst_onDeviceAndInTheCloud() = runTest {
        for (cloud in listOf(false, true)) {
            val storage = InMemorySnapshotStorage()
            val s = store(storage)
            val bridge = NoModel()
            val milo = Milo(s, bridge, if (cloud) Platform.ANDROID else Platform.IOS, now = { now }, timeZone = UTC)
            milo.consent = if (cloud) CloudConsent.ALWAYS else CloudConsent.NEVER
            if (cloud) milo.modelChoice = ModelChoice.CLOUD

            val turn = milo.send("Abhi kuch task bacha he kya ?")
            assertTrue(bridge.requests.isEmpty())
            assertTrue(turn.answeredLocally)
            assertEquals(LookBackKind.TODAY, turn.lookBack)
            assertEquals(Milo.LOCAL_NOTE, turn.localNote)
            assertEquals(
                "4 things are left for today: Antibiotic at 8:00 pm, Iron Tablet at 9:00 pm, Stretch, and 1 more. 2 are already done.",
                turn.reply
            )
            assertEquals(listOf("Antibiotic", "Iron Tablet", "Stretch", "Steps"), turn.dayLines.map { it.title })
            assertEquals(listOf("20:00", "21:00", null, null), turn.dayLines.map { it.time })
            assertEquals("To do", turn.dayLines[2].detail)
            assertEquals("2,620 of 10,000 steps", turn.dayLines[3].detail)

            // Kept, so a reopened conversation shows the same card.
            val record = LocalStore(storage).chatHistory("global").single()
            assertEquals(LookBackKind.TODAY, record.lookBack)
            assertEquals(turn.dayLines, record.dayLines)
        }
    }

    @Test
    fun theCountMatchesTodaysRows() {
        val s = store()
        val rows = TodayPlan.rows(s.evaluator(), today).filter { it.counts }
        val r = LeftToday.work(s.evaluator(), today)
        assertEquals(rows.count { !it.done }, r.left.size)
        assertEquals(rows.count { it.done }, r.done)
    }

    @Test
    fun oneThingLeft_isSingular() = runTest {
        val s = LocalStore()
        s.replaceAll(listOf(daily("a", "Stretch", 1), daily("b", "Read", 2)), listOf(log("b", "2026-11-30")))
        val milo = Milo(s, NoModel(), Platform.IOS, now = { now }, timeZone = UTC)
        assertEquals("1 thing is left for today: Stretch. 1 is already done.", milo.send("anything left").reply)
    }

    @Test
    fun nothingLeft_andNothingDue() = runTest {
        val done = LocalStore()
        done.replaceAll(listOf(daily("a", "Stretch", 1), daily("b", "Read", 2)), listOf(log("a", "2026-11-30"), log("b", "2026-11-30")))
        val milo = Milo(done, NoModel(), Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("My tasks for today?")
        assertEquals("Nothing is left for today. All 2 things due today are done.", turn.reply)
        assertTrue(turn.dayLines.isEmpty())

        val one = LocalStore()
        one.replaceAll(listOf(daily("a", "Stretch", 1)), listOf(log("a", "2026-11-30")))
        assertEquals(
            "Nothing is left for today. The one thing due today is done.",
            Milo(one, NoModel(), Platform.IOS, now = { now }, timeZone = UTC).send("kya baaki hai").reply
        )

        val empty = LocalStore()
        empty.replaceAll(listOf(target("later", "2026-12-05", type = RecurrenceType.DAILY).copy(title = "Later")), emptyList())
        val bridge = NoModel()
        assertEquals("Nothing is due today.", Milo(empty, bridge, Platform.IOS, now = { now }, timeZone = UTC).send("Kuch Bacha Hai").reply)
        assertTrue(bridge.requests.isEmpty())
    }

    @Test
    fun aLongDay_isCapped_andMoreShowsTheRest() = runTest {
        val s = LocalStore()
        s.replaceAll((1..14).map { daily("t$it", "Task $it", it) }, emptyList())
        val bridge = NoModel()
        val milo = Milo(s, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        val first = milo.send("what's pending")
        assertEquals(LeftToday.CARD_LIMIT, first.dayLines.size)
        assertEquals(
            "14 things are left for today: Task 1, Task 2, Task 3, and 11 more. 2 more are not shown; ask for more to see them.",
            first.reply
        )
        val more = milo.send("more")
        assertEquals(LookBackKind.TODAY, more.lookBack)
        assertEquals(listOf("Task 13", "Task 14"), more.dayLines.map { it.title })
        assertEquals("2 more things left for today.", more.reply)
        assertEquals("That is everything left for today.", milo.send("more").reply)
        assertTrue(bridge.requests.isEmpty())
    }

    @Test
    fun theDemoDay_isAnsweredWithoutAModel() = runTest {
        val s = LocalStore()
        val seed = DemoSeedData.build(today, T0, UTC)
        s.replaceAll(seed.targets, seed.logs)
        val bridge = NoModel()
        val turn = Milo(s, bridge, Platform.IOS, now = { now }, timeZone = UTC).send("Can u show my task")
        assertTrue(bridge.requests.isEmpty())
        assertEquals(LookBackKind.TODAY, turn.lookBack)
        assertTrue(turn.dayLines.isNotEmpty(), turn.reply)
        assertTrue(Regex("^\\d+ things? (is|are) left for today: ").containsMatchIn(turn.reply), turn.reply)
    }

    @Test
    fun aChatAboutOneTask_stillGoesToTheModel() = runTest {
        val s = store()
        val bridge = object : InferenceBridge {
            var calls = 0
            override suspend fun generate(request: InferenceRequest): InferenceResult {
                calls++
                return InferenceResult(if (request.plainText && request.prompt.startsWith("Classify a message")) "ASK" else "One dose is left.", InferenceSource.ON_DEVICE)
            }
        }
        val milo = Milo(s, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        milo.consent = CloudConsent.NEVER
        val turn = milo.send("anything left today?", scope = ChatScope.TARGET_SCOPED, targetId = "abx")
        // The router and the answer: two calls on the on-device pipeline.
        assertEquals(2, bridge.calls)
        assertTrue(turn.lookBack != LookBackKind.TODAY)
    }

    @Test
    fun aWeeklyPlan_isNotLeft_onceTodaysPartIsDone() {
        fun plan(logs: List<com.olyxit.mellow.shared.model.TargetLog>): LocalStore {
            val s = LocalStore(InMemorySnapshotStorage())
            s.replaceAll(
                listOf(
                    target("gym", "2026-11-02", mode = TrackingMode.REACH_TARGET, rollup = com.olyxit.mellow.shared.model.RollupMode.COMPLETED_CHILDREN, value = 4.0, type = RecurrenceType.WEEKLY)
                        .copy(title = "Gym Plan", unit = "days", sortOrder = 1),
                    target("legs", "2026-11-02", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(kotlinx.datetime.DayOfWeek.MONDAY))
                        .copy(title = "Leg Day", sortOrder = 2),
                    target("push", "2026-11-02", parent = "gym", type = RecurrenceType.WEEKLY, daysOfWeek = setOf(kotlinx.datetime.DayOfWeek.WEDNESDAY))
                        .copy(title = "Push Day", sortOrder = 3)
                ),
                logs
            )
            return s
        }
        fun left(s: LocalStore) = TodayPlan.rows(s.evaluator(), today)
            .filter { it.counts && !it.done }.map { it.target.title }

        // Monday 30 Nov: Leg Day is today's only part.
        assertEquals(listOf("Gym Plan"), left(plan(emptyList())))
        assertEquals(emptyList(), left(plan(listOf(log("legs", "2026-11-30")))))
    }
}
