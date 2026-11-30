package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * From a test on Chrome and an iPhone: a plan typed into the chat, something the user has today
 * with no task, chat replies that introduced Milo, and "Here is the change" for something new.
 */
class TypedPlanAndOfferTest {

    private val today = date("2026-11-30")
    private val now = today.atTime(10, 30).toInstant(UTC)

    private fun seeded(): LocalStore {
        val store = LocalStore()
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    /** The router gets [route]; the full prompt of a deep turn gets [plan]; everything else [answer]. */
    private class Bridge(
        private val route: String,
        private val plan: String = PLAN_JSON,
        private val answer: (InferenceRequest) -> String = { "" }
    ) : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            if (request.plainText && request.prompt.startsWith("Classify a message")) return InferenceResult(route, InferenceSource.ON_DEVICE)
            if (request.mode == InferenceMode.ONLY_IN_CLOUD) return InferenceResult(plan, InferenceSource.IN_CLOUD)
            return InferenceResult(answer(request), InferenceSource.ON_DEVICE)
        }
    }

    private fun milo(store: LocalStore, bridge: InferenceBridge, consent: CloudConsent) =
        Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC).also { it.consent = consent }

    private fun snapshot(store: LocalStore) = store.targets().map { it.copy(updatedAt = T0) }.toSet() to store.logs().size

    // ------------------------------------------------------------------ 1. a plan typed into the chat

    @Test
    fun aRequestToBuildAPlan_isToldFromEverythingElse() {
        val plans = listOf(
            TYPED,
            "13-week interview plan, 14 questions a week",
            "Build a plan with Milo",
            "build me a plan for my exams",
            "Can you make a 12 week reading plan",
            "make me a 4 week workout routine",
            "create a plan to learn guitar",
            "draft a new plan",
            "design a training programme",
            "give me a plan",
            "come up with a plan for the move",
            "I need a study plan",
            "I want a plan for learning Spanish",
            "plan for my exams",
            "a 30 day programme to read more",
            "study plan for finals",
            "training plan, three runs a week"
        )
        val notPlans = listOf(
            "remind me to drink water",
            "add a habit to meditate",
            "I plan to go to the gym today",
            "what's the plan today",
            "whats my plan for today?",
            "show my 13 week plan",
            "how is my study plan going",
            "did I finish my training plan",
            "I finished my study plan",
            "my plan is to rest today",
            "make the plan shorter",
            "pause my 12 week plan",
            "Lab today",
            "I have my chemistry lab today",
            "plan",
            "Plan my week",
            "planned the trip",
            "spent 40 on lunch"
        )
        plans.forEach { assertTrue(ReviewQuestion.planRequest(it), it) }
        notPlans.forEach { assertFalse(ReviewQuestion.planRequest(it), it) }
    }

    @Test
    fun aTypedPlan_withConsentAsk_showsTheCloudCard_andAllowOnceBuildsItInTheCloud() = runTest {
        val store = seeded()
        val before = snapshot(store)
        val bridge = Bridge("NEW")
        val milo = milo(store, bridge, CloudConsent.ASK)
        // The screen asks first, so the exchange is kept and shown as a plan turn.
        assertTrue(milo.startsPlan(TYPED))

        val asked = milo.send(TYPED)
        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, asked.blocked)
        assertEquals(HybridRouter.blockedMessage(RouteBlock.NEEDS_CLOUD_CONSENT), asked.reply)
        assertTrue(bridge.requests.isEmpty(), "nothing is sent before the user allows it")
        assertEquals(before, snapshot(store))

        // "Allow once" re-sends it as the plan turn it is.
        val built = milo.send(TYPED, deep = true, allowCloudOnce = true)
        val request = bridge.requests.single()
        assertEquals(InferenceMode.ONLY_IN_CLOUD, request.mode)
        assertTrue("You are building a complete plan." in request.prompt)
        assertEquals("☁️ Cloud · deep", built.badge?.label)
        assertEquals(2, built.pending.size)
        assertTrue(built.applied.isEmpty())
        assertEquals(CloudConsent.ASK, milo.consent)
        // Even sent without the flag (as an older screen would), it is the same plan turn.
        val again = milo.send(TYPED, allowCloudOnce = true)
        assertEquals(2, again.pending.size)
        assertTrue(store.chatHistory("global").last().deep)
    }

    @Test
    fun aTypedPlan_withConsentAlways_runsInTheCloud_andOfflineSaysSo() = runTest {
        val bridge = Bridge("NEW")
        val milo = milo(seeded(), bridge, CloudConsent.ALWAYS)
        val turn = milo.send(TYPED)
        assertEquals(InferenceMode.ONLY_IN_CLOUD, bridge.requests.single().mode)
        assertTrue("You are building a complete plan." in bridge.requests.single().prompt)
        assertEquals(listOf("13-week interview plan", "Questions"), turn.pending.flatMap { it.targetWrites }.map { it.title })

        milo.online = false
        val offline = milo.send(TYPED)
        assertEquals(RouteBlock.NEEDS_CONNECTION, offline.blocked)
        assertEquals("Plan Builder requires an internet connection.", offline.reply)
        assertEquals(1, bridge.requests.size)
    }

    @Test
    fun aTypedPlan_withCloudOff_triesOnTheDevice_andSaysAFullerPlanNeedsTheCloud() = runTest {
        val store = seeded()
        val before = snapshot(store)
        val bridge = Bridge("NEW") { TWO_NEW }
        val milo = milo(store, bridge, CloudConsent.NEVER)
        assertFalse(milo.startsPlan(TYPED))
        val turn = milo.send(TYPED)
        assertNull(turn.blocked)
        assertTrue(bridge.requests.none { it.mode == InferenceMode.ONLY_IN_CLOUD })
        assertEquals(
            "Here is the plan. Nothing is saved until you say yes. A fuller plan needs the cloud model, which is switched off in Milo's settings.",
            turn.reply
        )
        assertEquals(before, snapshot(store))
    }

    @Test
    fun aTypedPlan_withThisDeviceChosen_staysOnTheDevice() = runTest {
        val bridge = Bridge("NEW") { TWO_NEW }
        val milo = milo(seeded(), bridge, CloudConsent.ALWAYS)
        milo.modelChoice = ModelChoice.ON_DEVICE
        assertFalse(milo.startsPlan(TYPED))
        val turn = milo.send(TYPED)
        assertTrue(bridge.requests.all { it.mode == InferenceMode.ONLY_ON_DEVICE })
        assertTrue(turn.reply.endsWith("A fuller plan needs the cloud model, and Milo is set to this device."), turn.reply)
    }

    @Test
    fun aSingleTask_orAChangeToADraft_isNotTakenForAPlan() = runTest {
        val bridge = Bridge("NEW") { """{"mentions":["drink water"],"actions":[{"type":"CREATE_TARGET","draft":{"title":"Drink water","trackingMode":"CHECKLIST"}}],"reply":"Added."}""" }
        val milo = milo(seeded(), bridge, CloudConsent.ASK)
        val turn = milo.send("remind me to drink water")
        assertNull(turn.blocked)
        assertTrue(bridge.requests.none { it.mode == InferenceMode.ONLY_IN_CLOUD })
        assertFalse(milo.startsPlan(TYPED, deep = true))
        assertFalse(milo.startsPlan(TYPED, revising = turn.applied + turn.pending))
    }

    // ------------------------------------------------------------------ 2. something the user has, with no task

    @Test
    fun labToday_offersToAddIt_andAddsNothingUntilTapped() = runTest {
        val store = seeded()
        val before = snapshot(store)
        val milo = milo(store, Bridge("LOG") { """{"mentions":["lab today"],"actions":[],"reply":"No task matches lab today."}""" }, CloudConsent.NEVER)
        val turn = milo.send("Lab today")
        assertEquals("No task matches “lab today”, so nothing was logged. Add it as a task?", turn.reply)
        assertTrue(turn.applied.isEmpty())
        assertEquals(listOf("Create “Lab”"), turn.pending.map { it.summary })
        assertEquals(RiskTier.PREVIEW, turn.pending.single().tier)
        assertEquals(before, snapshot(store))
        assertEquals(listOf("Create “Lab”"), store.chatHistory("global").last().proposed)
    }

    @Test
    fun aChemistryLabToday_isOfferedAsOneTickForToday_andConfirmingAddsItOnce() = runTest {
        val store = seeded()
        val before = snapshot(store)
        val targetsBefore = store.targets().size
        val milo = milo(store, Bridge("LOG") { """{"mentions":["chemistry lab today"],"actions":[],"reply":"No task matches."}""" }, CloudConsent.NEVER)
        val turn = milo.send("I have my chemistry lab today")
        assertEquals("No task matches “chemistry lab today”, so nothing was logged. Add it as a task?", turn.reply)
        assertEquals(before, snapshot(store))

        val batch = milo.confirm(turn.pending)
        assertTrue(batch != null)
        assertEquals(targetsBefore + 1, store.targets().size)
        val made = store.targets().single { it.title == "Chemistry lab" }
        assertEquals(TrackingMode.CHECKLIST, made.trackingMode)
        assertEquals(RecurrenceType.ONCE, made.recurrence.type)
        assertEquals(today, made.startDate)
        assertTrue(made.reminderTimes.isEmpty())
        assertNull(made.parentId)
        // And Undo takes it away again.
        milo.undo(batch!!.id)
        assertEquals(targetsBefore, store.targets().size)
    }

    @Test
    fun theOffer_takesTomorrowAndAClockTime_fromTheMessage() = runTest {
        val milo = milo(seeded(), Bridge("LOG") { """{"mentions":["I have my chemistry lab tomorrow at 3pm"],"actions":[],"reply":"x"}""" }, CloudConsent.NEVER)
        val made = milo.send("I have my chemistry lab tomorrow at 3pm").pending.single().targetWrites.single()
        assertEquals("Chemistry lab", made.title)
        assertEquals(date("2026-12-01"), made.startDate)
        assertEquals(listOf("15:00"), made.reminderTimes)
        assertEquals(RecurrenceType.ONCE, made.recurrence.type)
    }

    @Test
    fun noOffer_whenTheTitleIsTooShort_orTheMessageAsksForARepeat() = runTest {
        val short = milo(seeded(), Bridge("LOG") { """{"mentions":["have a go today"],"actions":[],"reply":"x"}""" }, CloudConsent.NEVER).send("have a go today")
        assertEquals("No task matches “have a go today”, so it was not logged.", short.reply)
        assertTrue(short.pending.isEmpty())
        val weekly = milo(seeded(), Bridge("LOG") { """{"mentions":["chemistry lab every tuesday"],"actions":[],"reply":"x"}""" }, CloudConsent.NEVER).send("chemistry lab every tuesday")
        assertTrue(weekly.pending.isEmpty())
        assertEquals("No task matches “chemistry lab every tuesday”, so it was not logged.", weekly.reply)
    }

    @Test
    fun theOfferTitle_isTidiedGenerically() {
        assertEquals("Chemistry lab", TurnVerifier.offerTitle("I have my chemistry lab today"))
        assertEquals("Chemistry lab", TurnVerifier.offerTitle("chemistry lab today"))
        assertEquals("Lab", TurnVerifier.offerTitle("lab today"))
        assertEquals("Dentist", TurnVerifier.offerTitle("I've got the dentist tomorrow at 4 pm"))
        assertEquals("Fed the cat", TurnVerifier.offerTitle("I fed the cat"))
        assertNull(TurnVerifier.offerTitle("today"))
        assertNull(TurnVerifier.offerTitle("I have a go"))
    }

    // ------------------------------------------------------------------ 3. chat replies

    @Test
    fun aChatReply_losesWhatTheMessageDidNotAskFor() {
        assertEquals(
            "That's wonderful to hear. I'm glad you're feeling good about your day.",
            TurnVerifier.tidyChat("That's wonderful to hear. I'm glad you're feeling good about your day. I'm Milo, the assistant in Mellow.", "I have loved today")
        )
        assertEquals("Hi there.", TurnVerifier.tidyChat("Hi there. I'm Milo, the assistant in Mellow.", "hi"))
        assertEquals("Glad to hear it.", TurnVerifier.tidyChat("Glad to hear it. I am welcome.", "I had a good day"))
        assertEquals("Good night.", TurnVerifier.tidyChat("Good night. Thank you.", "good night"))
        assertEquals("I'm glad to hear that.", TurnVerifier.tidyChat("You're welcome. I'm glad to hear that.", "I have loved today"))
        // A thank-you is met with "You're welcome."
        assertEquals("You're welcome.", TurnVerifier.tidyChat("You're welcome.", "thanks milo"))
        assertEquals("You're welcome.", TurnVerifier.tidyChat("I am welcome.", "thank you"))
        assertEquals("Happy to help. You're welcome.", TurnVerifier.tidyChat("Happy to help. Thank you.", "thanks"))
        // Asked who Milo is: the introduction is the answer.
        assertEquals("I'm Milo, the assistant in Mellow.", TurnVerifier.tidyChat("I'm Milo, the assistant in Mellow.", "who made you"))
        assertEquals("Main Milo hoon, Mellow ka assistant.", TurnVerifier.tidyChat("Main Milo hoon, Mellow ka assistant.", "tum kaun ho"))
        // Never down to nothing.
        assertEquals("I am Milo, the assistant in Mellow.", TurnVerifier.tidyChat("I am Milo, the assistant in Mellow.", "ok"))
    }

    @Test
    fun iHaveLovedToday_getsAWarmReply_withoutAnIntroduction() = runTest {
        val bridge = Bridge("CHAT") { "That's wonderful to hear! I'm glad you're feeling good about your day. I'm Milo, the assistant in Mellow." }
        val turn = milo(seeded(), bridge, CloudConsent.NEVER).send("I have loved today")
        assertEquals("That's wonderful to hear. I'm glad you're feeling good about your day.", turn.reply)
        // The chat prompt no longer tells the model to introduce itself or "say you are welcome".
        val prompt = bridge.requests[1].prompt
        assertFalse("say you are welcome" in prompt)
        assertFalse("If they ask who you are" in prompt)
        assertTrue(prompt.endsWith("Message: \"I have loved today\"\nReply:"))
    }

    // ------------------------------------------------------------------ 4. what a pending card is called

    @Test
    fun aPendingReply_saysTaskPlanOrChange() = runTest {
        val one = milo(seeded(), Bridge("NEW") { """{"actions":[{"type":"CREATE_TARGET","draft":{"title":"Swipe Assistant"}}],"reply":"Added."}""" }, CloudConsent.NEVER)
            .send("the uh okay")
        assertEquals("Here is the task. Nothing is saved until you say yes.", one.reply)
        val two = milo(seeded(), Bridge("NEW") { TWO_NEW }, CloudConsent.NEVER).send("the uh okay")
        assertEquals(2, two.pending.size)
        assertEquals("Here is the plan. Nothing is saved until you say yes.", two.reply)
        val edit = milo(seeded(), Bridge("EDIT") { """{"mentions":["pause leg day"],"actions":[{"type":"SET_STATUS","ref":"leg_day","status":"PAUSED"}],"reply":"x"}""" }, CloudConsent.NEVER)
            .send("pause leg day")
        assertEquals("Here is the change. Nothing is saved until you say yes.", edit.reply)
    }

    companion object {
        const val TYPED = "Build a plan with Milo, e.g. \"13-week interview plan, 14 questions a week\""

        val PLAN_JSON = """{"reply":"Here is a 13-week plan.","actions":[
            {"type":"CREATE_TARGET","draft":{"ref":"n1","title":"13-week interview plan","trackingMode":"CHECKLIST","recurrenceType":"ONCE","durationDays":91}},
            {"type":"CREATE_TARGET","draft":{"ref":"n2","parentRef":"n1","title":"Questions","trackingMode":"REACH_TARGET","targetValue":14,"unit":"questions","recurrenceType":"WEEKLY","durationDays":91}}]}"""

        /** The kind of two-row "plan" the small model made on Chrome. */
        val TWO_NEW = """{"mentions":["interview plan","14 questions"],"actions":[
            {"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Interview prep","trackingMode":"CHECKLIST","recurrenceType":"ONCE"}},
            {"type":"CREATE_TARGET","draft":{"ref":"n2","title":"Practice questions","trackingMode":"REACH_TARGET","targetValue":14,"recurrenceType":"DAILY"}}],"reply":"Added your plan."}"""
    }
}
