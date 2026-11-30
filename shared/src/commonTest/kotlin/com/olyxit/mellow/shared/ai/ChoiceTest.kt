package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChoiceTest {

    private val today = date("2026-11-30")
    private val now = today.atTime(10, 30).toInstant(UTC)

    private fun seeded(storage: InMemorySnapshotStorage = InMemorySnapshotStorage()): LocalStore {
        val store = LocalStore(storage)
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    /** Routes every message to LOG, then answers the log prompt with [text]. */
    private class Bridge(private val text: String) : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            return InferenceResult(if (request.plainText && request.prompt.startsWith("Classify a message")) "LOG" else text, InferenceSource.ON_DEVICE)
        }
    }

    /**
     * What a small model does with "took my meds": it puts the log on one part it was shown, and
     * says it was done. Nothing in the message names that part, so the app asks which one.
     */
    private val onGroup = """{"mentions":["took my meds"],"actions":[{"type":"ADD_LOG","ref":"vitamin_d"}],"reply":"Logged your meds."}"""

    @Test
    fun anUnclearGroupLog_asksWhichPart_andPickingAppliesThatOneWithItsDose() = runTest {
        val storage = InMemorySnapshotStorage()
        val store = seeded(storage)
        val milo = Milo(store, Bridge(onGroup), Platform.IOS, now = { now }, timeZone = UTC)
        val logsBefore = store.logs().size

        val turn = milo.send("I took my meds")
        assertEquals("Which part of Medications?", turn.reply)
        assertTrue(turn.applied.isEmpty() && turn.pending.isEmpty() && turn.rejected.isEmpty())
        val choice = turn.choices.single()
        assertEquals(listOf("Vitamin D", "Antibiotic", "Iron Tablet"), choice.options.map { it.title })
        assertEquals(logsBefore, store.logs().size)

        val antibiotic = choice.options.first { it.title == "Antibiotic" }
        val batch = assertNotNull(milo.choose(turn.historyId, antibiotic))
        val log = store.logsFor("seed-meds-antibiotic").single()
        assertEquals("08:00", log.slot)
        assertEquals(logsBefore + 1, store.logs().size)

        // The history keeps what was asked and what was picked, across a restart.
        val kept = LocalStore(storage).chatHistory("global").single()
        assertEquals("Which part of Medications?", kept.asked)
        assertEquals(listOf("Vitamin D", "Antibiotic", "Iron Tablet"), kept.askedOptions)
        assertEquals("Antibiotic", kept.picked)
        assertEquals(ChatOutcome.ADDED, kept.outcome)

        // Undo works like any other change.
        milo.undo(batch.id)
        assertTrue(store.logsFor("seed-meds-antibiotic").isEmpty())
    }

    @Test
    fun noneOfThese_leavesEverythingAsItWas() = runTest {
        val store = seeded()
        val milo = Milo(store, Bridge(onGroup), Platform.IOS, now = { now }, timeZone = UTC)
        val logsBefore = store.logs().size
        val turn = milo.send("I took my meds")
        milo.dismissChoice(turn.historyId)
        assertEquals(logsBefore, store.logs().size)
        val kept = store.chatHistory("global").single()
        assertEquals(ChatOutcome.DISMISSED, kept.outcome)
        assertNull(kept.picked)
    }

    @Test
    fun aTypedAnswer_settlesTheOpenQuestion() = runTest {
        val store = seeded()
        val bridge = Bridge(onGroup)
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        val asked = milo.send("I took my meds")
        val answer = milo.send("the antibiotic")
        // The router and the log prompt for the first message; the typed answer needs no model.
        assertEquals(2, bridge.requests.size)
        assertEquals(asked.historyId, answer.answersChoiceOf)
        assertEquals("08:00", store.logsFor("seed-meds-antibiotic").single().slot)
        assertNotNull(answer.undoBatchId)
        assertEquals("Antibiotic", store.chatHistory("global").first().picked)
    }

    @Test
    fun twoTargetsWithTheSameTitle_areAskedAbout_whileClearOnesAreNot() {
        val store = LocalStore()
        store.upsertTarget(target("A", "2026-11-01", type = RecurrenceType.DAILY).copy(title = "Morning"))
        store.upsertTarget(target("B", "2026-11-01", type = RecurrenceType.DAILY).copy(title = "Evening"))
        store.upsertTarget(target("r1", "2026-11-01", parent = "A", type = RecurrenceType.DAILY).copy(title = "Reading"))
        store.upsertTarget(target("r2", "2026-11-01", parent = "B", type = RecurrenceType.DAILY).copy(title = "Reading"))
        store.upsertTarget(target("w", "2026-11-01", type = RecurrenceType.DAILY).copy(title = "Walk"))
        val executor = ActionExecutor(store)
        val ctx = ExecContext(today, now, timeZone = UTC, userMessage = "did my reading")

        val dup = executor.plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "reading")), ctx)
        assertTrue(dup.auto.isEmpty() && dup.rejected.isEmpty())
        assertEquals("Which “Reading” do you mean?", dup.choices.single().question)
        assertEquals(listOf("Reading (in Morning)", "Reading (in Evening)"), dup.choices.single().options.map { it.title })
        assertEquals(listOf("r1", "r2"), dup.choices.single().options.map { it.action.logWrites.single().targetId })

        // A title that matches once, or an id, is as clear as before: logged straight away.
        val clear = executor.plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "walk")), ctx)
        assertEquals("w", clear.auto.single().logWrites.single().targetId)
        assertTrue(clear.choices.isEmpty())
        val byId = executor.plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "r2")), ctx)
        assertEquals("r2", byId.auto.single().logWrites.single().targetId)
        val unknown = executor.plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "swim")), ctx)
        assertTrue(unknown.choices.isEmpty() && unknown.rejected.single().reason.startsWith("Unknown target"))
    }
}
