package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.FindingKind
import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.Units
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Lines from a real iPhone transcript (on-device model), each as a case. */
class TranscriptFixesTest {

    private val today = date("2026-11-30") // the last day of the month
    private val now = today.atTime(10, 30).toInstant(UTC)

    private fun seeded(): LocalStore {
        val store = LocalStore()
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    private class Bridge(private val reply: (InferenceRequest) -> String) : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            return InferenceResult(reply(request), InferenceSource.ON_DEVICE)
        }
    }

    private val noModel = Bridge { error("this turn must not reach the model") }

    private fun aliasIn(prompt: String, title: String): String = prompt.lines().first { it.contains("| $title") }.substringBefore(" |")

    private fun isRouter(request: InferenceRequest) = request.plainText && request.prompt.startsWith("Classify a message")

    // ------------------------------------------------------------------ A. logs with a subject

    @Test
    fun misheardMoneyWord_showsWhatWasSpent_andSaysWhatItHeard() = runTest {
        val store = seeded()
        val milo = Milo(store, noModel, Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("Can you show me all logs for my Spence")
        assertEquals(LookBackKind.LOGS, turn.lookBack)
        assertTrue(turn.reply.startsWith("I heard “Spence” and took it as spending. "), turn.reply)
        assertTrue("across 4 entries" in turn.reply, turn.reply)
        assertFalse("No log entries" in turn.reply)
        val money = store.targets().filter { Units.isCurrency(it.unit) }.map { it.id }.toSet()
        assertTrue(turn.logs.isNotEmpty() && turn.logs.all { it.targetId in money })

        // "More" keeps to spending, and nothing is heard again.
        val more = milo.send("more")
        assertTrue(more.logs.all { it.targetId in money })
    }

    @Test
    fun aSubjectThatMatchesNothing_saysSo_andShowsRecentLogs() = runTest {
        val milo = Milo(seeded(), noModel, Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("show me the logs for zebra")
        assertTrue(turn.reply.startsWith("No task matches “zebra”, so here are your recent logs instead. "), turn.reply)
        assertEquals(10, turn.logs.size)
    }

    @Test
    fun unitAndTagSubjects() = runTest {
        val milo = Milo(seeded(), noModel, Platform.IOS, now = { now }, timeZone = UTC)
        val steps = milo.send("show my steps logs")
        assertTrue(steps.logs.isNotEmpty() && steps.logs.all { it.targetId == "seed-steps" })
        assertTrue(" for steps" in steps.reply && " steps across " in steps.reply, steps.reply)

        val health = milo.send("show all my Health logs")
        assertTrue(" for Health" in health.reply, health.reply)
        assertTrue(health.logs.none { it.targetId.startsWith("seed-budget") })
        assertFalse(" across " in health.reply.substringAfter(", across").substringBefore("."), "mixed units get no total")

        val named = milo.send("what did I log for Food & Dining")
        assertTrue(named.logs.all { it.targetId == "seed-budget-food" })
        assertTrue("$243.5 across 2 entries" in named.reply, named.reply)
    }

    @Test
    fun theMishearingCheckIsTight() {
        assertTrue(LogSubjects.close("spence", "spends"))
        assertTrue(LogSubjects.close("spence", "spent"))
        assertTrue(LogSubjects.close("stepps", "steps"))
        assertFalse(LogSubjects.close("spend", "spend"))
        assertFalse(LogSubjects.close("money", "honey"))
        assertFalse(LogSubjects.close("cat", "car"))
        assertFalse(LogSubjects.close("notes", "nodes12"))
        assertFalse(LogSubjects.close("weekly", "weight"))
        assertNull(ReviewQuestion.logsSubject("show my logs"))
        assertEquals("spence", ReviewQuestion.logsSubject("Can you show me all logs for my Spence"))
        assertEquals("steps", ReviewQuestion.logsSubject("show my steps logs"))
        assertEquals("food dining", ReviewQuestion.logsSubject("what did I log for Food & Dining this week"))
    }

    // ------------------------------------------------------------------ B. a bare verb asks

    @Test
    fun aBareVerb_asks_withoutTheModel_andTheNextMessageCompletesIt() = runTest {
        val store = seeded()
        val bridge = Bridge { request ->
            if (isRouter(request)) return@Bridge "LOG"
            val food = aliasIn(request.prompt, "Food & Dining")
            """{"mentions":["spent 40 on lunch"],"actions":[{"type":"ADD_LOG","ref":"$food","value":40,"notes":"lunch"}],"reply":"Noted your spending."}"""
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)

        val asked = milo.send("I spent")
        assertTrue(bridge.requests.isEmpty())
        assertEquals("How much, and on what? For example Food & Dining, Transport or Fun & Misc.", asked.reply)

        val done = milo.send("40 on lunch")
        assertEquals(2, bridge.requests.size)
        assertTrue(bridge.requests.last().prompt.endsWith("User: I spent 40 on lunch\nJSON:"))
        assertEquals("Logged $40 on Food & Dining; $216.5 left this month.", done.reply)
        assertEquals(1, done.applied.size)

        // A full sentence is not a bare verb, and "I did" is.
        assertNull(ReviewQuestion.bareLogVerb("I have taken vitamin D"))
        assertNull(ReviewQuestion.bareLogVerb("spent 15 on lunch"))
        assertEquals("did", ReviewQuestion.bareLogVerb("I did"))
        assertEquals("log", ReviewQuestion.bareLogVerb("log"))
        assertEquals("What was it, and how much?", Milo(seeded(), noModel, Platform.IOS, now = { now }, timeZone = UTC).send("I took").reply)
    }

    // ------------------------------------------------------------------ C. log-only replies

    @Test
    fun logOnlyReplies_sayWhatWasDone() = runTest {
        val store = seeded()
        val bridge = Bridge { request ->
            if (isRouter(request)) return@Bridge "LOG"
            val ref = when {
                "vitamin" in request.prompt.substringAfterLast("User:").lowercase() -> aliasIn(request.prompt, "Vitamin D")
                else -> aliasIn(request.prompt, "Food & Dining")
            }
            val value = if ("lunch" in request.prompt.substringAfterLast("User:")) ""","value":15""" else ""
            """{"mentions":["x"],"actions":[{"type":"ADD_LOG","ref":"$ref"$value}],"reply":"Logged that intake."}"""
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)

        val vitamin = milo.send("I have taken vitamin D")
        assertEquals("Ticked Vitamin D for 09:00; done for today.", vitamin.reply)
        assertEquals("09:00", store.logsFor("seed-meds-vitamin-d").single().slot)

        val lunch = milo.send("Spent 15 on lunch")
        assertEquals("Logged $15 on Food & Dining; $241.5 left this month.", lunch.reply)
    }

    // ------------------------------------------------------------------ D. limits

    @Test
    fun aLimitSaysWhatIsLeftAndHowLongRemains() = runTest {
        val store = seeded()
        val snap = InsightEngine.forTarget(store.evaluator(), "seed-budget-food", today, UTC).first { it.kind == FindingKind.SNAPSHOT }
        assertEquals("Food & Dining: $243.5 of $500 used this month; $256.5 left with 1 day to go.", snap.fact)

        val milo = Milo(store, noModel, Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("How am I doing on this?", scope = ChatScope.TARGET_SCOPED, targetId = "seed-budget-food")
        assertTrue("$256.5 left with 1 day to go" in turn.reply, turn.reply)

        // Over the limit reads as "over by".
        store.addLog("seed-budget-food", 300.0, today, now)
        val over = InsightEngine.forTarget(store.evaluator(), "seed-budget-food", today, UTC).first { it.kind == FindingKind.SNAPSHOT }
        assertTrue(over.fact.endsWith("; over by $43.5."), over.fact)
    }

    // ------------------------------------------------------------------ amounts on a subject

    @Test
    fun amountQuestions_areAnsweredHere_asABreakdown() = runTest {
        val store = seeded()
        val milo = Milo(store, noModel, Platform.IOS, now = { now }, timeZone = UTC)

        val where = milo.send("Can you tell me where I have spent")
        assertEquals(
            "$396.5 this month: Food & Dining $243.5, Fun & Misc $89, Transport $64. $1,104 is left of the $1,500 limit on Monthly Budget this month.",
            where.reply
        )
        assertEquals(LookBackKind.LOGS, where.lookBack)
        assertEquals(4, where.logs.size)

        assertEquals("$120 in the last 7 days: Fun & Misc $89, Food & Dining $31.", milo.send("How much have I spent this week").reply)
        assertEquals(
            "$243.5 on Food & Dining this month. $256.5 is left of the $500 limit on Food & Dining this month.",
            milo.send("What did I spend on Food & Dining").reply
        )
        assertEquals("63,950 steps on Daily Steps in the last 7 days.", milo.send("total steps this week").reply)

        // Nothing matches: said plainly, and the mixed units get no single total.
        val walk = milo.send("how much did I walk")
        assertTrue(walk.reply.startsWith("No task matches “walk”, so here is everything that adds up. This month, in different units, so there is no single total: "), walk.reply)
        assertEquals("3,300 steps on Daily Steps today.", milo.send("How much have I done today").reply)
    }

    @Test
    fun amountQuestions_areNotLogs_andLogsAreNotAmountQuestions() = runTest {
        assertNotNull(ReviewQuestion.amountRequest("where have I spent"))
        assertNull(ReviewQuestion.bareLogVerb("where have I spent"))
        assertNull(ReviewQuestion.amountRequest("I spent 40 on lunch"))
        assertNull(ReviewQuestion.amountRequest("How much is left in Food"))
        assertNull(ReviewQuestion.amountRequest("What is due today?"))
        assertEquals(LogRange.MONTH, ReviewQuestion.amountRequest("Can you tell me where I have spent"))
        assertEquals(LogRange.WEEK, ReviewQuestion.amountRequest("total steps this week"))

        // "I spent 40 on lunch" is still a log, through the model and the executor.
        val store = seeded()
        val bridge = Bridge { request ->
            if (isRouter(request)) return@Bridge "LOG"
            val food = aliasIn(request.prompt, "Food & Dining")
            """{"mentions":["spent 40 on lunch"],"actions":[{"type":"ADD_LOG","ref":"$food","value":40}],"reply":"Noted."}"""
        }
        val turn = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC).send("I spent 40 on lunch")
        assertEquals(2, bridge.requests.size)
        assertEquals("Logged $40 on Food & Dining; $216.5 left this month.", turn.reply)
    }

    // ------------------------------------------------------------------ aliases never reach the user

    @Test
    fun promptAliasesInAModelReply_becomeTitles() = runTest {
        val store = seeded()
        // The full prompt lists every alias: the cloud model is the one that can echo one back.
        val bridge = Bridge { """{"mentions":[],"actions":[],"reply":"No changes made. Check your daily_steps target for progress."}""" }
        val turn = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC).also { it.modelChoice = ModelChoice.CLOUD }.send("Anything new today?")
        assertEquals("No changes made. Check your Daily Steps target for progress.", turn.reply)
        assertEquals(turn.reply, store.chatHistory("global").single().reply)
    }
}
