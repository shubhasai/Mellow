package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The on-device pipeline: a router, one short prompt per job, and the checks in between. */
class OnDevicePipelineTest {

    private val today = date("2026-11-30")
    private val now = today.atTime(10, 30).toInstant(UTC)

    private fun seeded(): LocalStore {
        val store = LocalStore()
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    /** Answers the router with [route] and every later call with [answer]. */
    private class Bridge(
        private val route: String,
        private val source: InferenceSource = InferenceSource.ON_DEVICE,
        private val answer: (InferenceRequest) -> String
    ) : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            val routing = request.plainText && request.prompt.startsWith("Classify a message")
            return InferenceResult(if (routing) route else answer(request), source)
        }
    }

    private fun milo(store: LocalStore, bridge: InferenceBridge) =
        Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC).also { it.consent = CloudConsent.NEVER }

    private fun aliasIn(prompt: String, title: String): String = prompt.lines().first { it.contains("| $title") }.substringBefore(" |")

    /** Every log and target as it stands, to show a turn changed nothing. */
    private fun snapshot(store: LocalStore) = store.targets().map { it.copy(updatedAt = T0) }.toSet() to store.logs().size

    // ------------------------------------------------------------------ router

    @Test
    fun theRoutersAnswer_isReadFromItsFirstWord_andAnythingElseIsChat() {
        assertEquals(TurnIntent.LOG, TurnIntent.parse("LOG"))
        assertEquals(TurnIntent.ASK, TurnIntent.parse(" ask.\n"))
        assertEquals(TurnIntent.EDIT, TurnIntent.parse("\"EDIT\""))
        assertEquals(TurnIntent.NEW, TurnIntent.parse("**NEW**"))
        assertEquals(TurnIntent.CHAT, TurnIntent.parse("Sure! I can help with that."))
        assertEquals(TurnIntent.CHAT, TurnIntent.parse(""))
        assertEquals(TurnIntent.CHAT, TurnIntent.parse("Answer: LOG"))
    }

    @Test
    fun anUnreadableRoute_isChat_andChangesNothingEvenWhenTheModelReturnsActions() = runTest {
        val store = seeded()
        val before = snapshot(store)
        // "Hi" once archived Weekly Sleep and rewrote its note on the old single prompt.
        val bridge = Bridge("I think this is a greeting") {
            """{"mentions":["hi"],"actions":[{"type":"SET_STATUS","ref":"weekly_sleep","status":"ARCHIVED"},{"type":"UPDATE_MARKDOWN","ref":"weekly_sleep","markdown":"x","markdownMode":"REPLACE"}],"reply":"Milo: Hello! I archived it 😊"}"""
        }
        val turn = milo(store, bridge).send("Hi")
        assertEquals(2, bridge.requests.size)
        assertTrue("CHAT" in turn.rawModelText.orEmpty())
        assertTrue(turn.applied.isEmpty() && turn.pending.isEmpty() && turn.choices.isEmpty())
        assertEquals(before, snapshot(store))
        assertFalse('!' in turn.reply)
        assertEquals("⚡ On-device · Apple Intelligence", turn.badge?.label)
        // The chat prompt carries no task list at all.
        assertFalse("weekly_sleep" in bridge.requests[1].prompt)
    }

    @Test
    fun theRouterAndTheChatAnswer_askForPlainText_andTheLogPromptForJson() = runTest {
        val chat = Bridge("CHAT") { "Hello. What would you like to log?" }
        milo(seeded(), chat).send("hello there")
        assertEquals(listOf(true, true), chat.requests.map { it.plainText })
        assertTrue(chat.requests[0].prompt.endsWith("Message: \"hello there\"\nAnswer:"))

        val log = Bridge("LOG") { r -> """{"mentions":["spent 40 on lunch"],"actions":[{"type":"ADD_LOG","ref":"${aliasIn(r.prompt, "Food & Dining")}","value":40}],"reply":"Done."}""" }
        milo(seeded(), log).send("spent 40 on lunch")
        assertEquals(listOf(true, false), log.requests.map { it.plainText })
        // The JSON call is still constrained to the aliases its prompt lists.
        assertTrue(log.requests[1].responseJsonSchema.contains("\"food_dining\""))
        assertFalse(log.requests[1].prompt.contains("CREATE_TARGET"))
    }

    @Test
    fun aCloudTurn_stillSendsTheOneFullPrompt() = runTest {
        val bridge = Bridge("LOG", InferenceSource.IN_CLOUD) { """{"mentions":[],"actions":[],"reply":"Hello."}""" }
        val milo = Milo(seeded(), bridge, Platform.IOS, now = { now }, timeZone = UTC)
        milo.modelChoice = ModelChoice.CLOUD
        milo.send("Hi")
        val request = bridge.requests.single()
        assertEquals(InferenceMode.ONLY_IN_CLOUD, request.mode)
        assertFalse(request.plainText)
        assertTrue(request.prompt.startsWith("You are Milo, the calm assistant inside the Mellow tracker. Reply with ONE JSON object"))
        assertTrue("- CREATE_TARGET: draft" in request.prompt && "Targets due today (alias | title | progress | status):" in request.prompt)
        assertTrue(request.prompt.endsWith("User: Hi\nJSON:"))
    }

    // ------------------------------------------------------------------ ASK

    @Test
    fun anAnswer_neverChangesAnything_evenWhenTheModelWritesActions() = runTest {
        val store = seeded()
        val before = snapshot(store)
        val bridge = Bridge("ASK") { """{"actions":[{"type":"ADD_LOG","ref":"daily_steps","value":100}],"reply":"Not yet."}""" }
        val turn = milo(store, bridge).send("did I take my antibiotic")
        assertTrue(turn.applied.isEmpty() && turn.pending.isEmpty())
        assertEquals(before, snapshot(store))
        // The facts name the task the question is about, in plain yes or no.
        assertTrue("Antibiotic, done today: no." in bridge.requests[1].prompt, bridge.requests[1].prompt)
    }

    @Test
    fun anAnswerWithACountOrTimeNotInTheFacts_isSetAside_forTheFacts() = runTest {
        val store = seeded()
        val wrong = Bridge("ASK") { "You have walked 7,500 steps so far." }
        val turn = milo(store, wrong).send("how many steps so far")
        val facts = AskFactsBuilder.build(store.evaluator(), LocalDateTime(2026, 11, 30, 10, 30), "how many steps so far", null)
        assertEquals(facts.fallback, turn.reply)
        assertTrue(turn.reply.startsWith("Daily Steps: 3,300 of 10,000 steps today"), turn.reply)
        assertTrue(turn.answeredLocally)
        assertNull(turn.badge)
        assertEquals(Milo.FACTS_SET_ASIDE_NOTE, turn.localNote)

        val wrongTime = Bridge("ASK") { "Your next one is at 4:15 pm." }
        assertTrue(milo(seeded(), wrongTime).send("how many steps so far").answeredLocally)

        // A blank answer, and a model that fails outright, fall back the same way.
        assertTrue(milo(seeded(), Bridge("ASK") { "" }).send("how many steps so far").answeredLocally)
        val failing = Bridge("ASK") { throw InferenceException(InferenceException.Kind.OTHER, "guardrail") }
        assertTrue(milo(seeded(), failing).send("how many steps so far").answeredLocally)

        // An answer that quotes the facts stands, in the model's words.
        val right = Bridge("ASK") { "Milo: \"You have 3,300 of 10,000 steps so far!\"" }
        val kept = milo(seeded(), right).send("how many steps so far")
        assertEquals("You have 3,300 of 10,000 steps so far.", kept.reply)
        assertFalse(kept.answeredLocally)
        assertEquals("⚡ On-device · Apple Intelligence", kept.badge?.label)
    }

    @Test
    fun askGuard_checksNumbersTimesAndCountWords() {
        val facts = AskFacts(listOf("Now: Monday 30 Nov, 6:00 pm", "Still to do today (4): Antibiotic at 8:00 pm; Iron Tablet at 9:00 pm; Steps (2,620 of 10,000 steps); Stretch", "Done today (2), and nothing else: Read; Antibiotic at 8:00 am"), "x")
        assertTrue(TurnVerifier.askGrounded("4 things are left: Antibiotic at 8 pm first.", facts, "what is left"))
        assertTrue(TurnVerifier.askGrounded("2,620 of 10,000 steps.", facts, "steps?"))
        assertFalse(TurnVerifier.askGrounded("3 things are left.", facts, "what is left"))
        assertFalse(TurnVerifier.askGrounded("Three things are left.", facts, "what is left"))
        assertFalse(TurnVerifier.askGrounded("Abhi teen kaam baaki hain.", facts, "kya baaki hai"))
        assertFalse(TurnVerifier.askGrounded("Take it at 7:30 pm.", facts, "when"))
        assertFalse(TurnVerifier.askGrounded("", facts, "when"))
        // "One" and the Hindi "do" are too often not numbers to count against an answer.
        assertTrue(TurnVerifier.askGrounded("Stretch is the one left without a time. Ise abhi kar do.", facts, "kya karu"))
    }

    // ------------------------------------------------------------------ LOG: the verify rules

    private fun verifyLog(store: LocalStore, message: String, vararg actions: AiActionDto): TurnVerifier.Verified {
        val prompt = NarrowPrompts.log(store.evaluator(), today, message)
        return TurnVerifier.verify(TurnIntent.LOG, actions.toList(), prompt.targetAliases, store.evaluator(), message)
    }

    @Test
    fun verify_dropsRefsThatWereNotListed_andActionsOfAnotherKind() {
        val store = seeded()
        val v = verifyLog(
            store, "meditated for 10 minutes and spent 15 on coffee",
            AiActionDto(AiActionType.ADD_LOG, ref = "meditation", value = 10.0),
            AiActionDto(AiActionType.SET_STATUS, ref = "weekly_sleep", status = TargetStatus.ARCHIVED),
            AiActionDto(AiActionType.ADD_LOG, ref = "food_dining", value = 15.0)
        )
        assertEquals(listOf(TurnVerifier.Outcome.UNKNOWN_REF, TurnVerifier.Outcome.NOT_ALLOWED, TurnVerifier.Outcome.KEPT), v.outcomes)
        assertEquals(listOf("food_dining"), v.actions.map { it.ref })
        // A listed task's title written out is the same task.
        assertEquals(listOf(TurnVerifier.Outcome.KEPT), verifyLog(store, "done with two sum", AiActionDto(AiActionType.ADD_LOG, ref = "Two Sum")).outcomes)
    }

    @Test
    fun verify_keepsOnlyTheTasksOwnSlots_andOnlyATimeTheUserSaid() {
        val store = seeded()
        val v = verifyLog(
            store, "took my 8am antibiotic and walked 2000 steps",
            AiActionDto(AiActionType.ADD_LOG, ref = "antibiotic", slot = "08:00", value = 8.0),
            AiActionDto(AiActionType.ADD_LOG, ref = "daily_steps", value = 2000.0, slot = "HH:mm")
        )
        assertEquals("08:00", v.actions[0].slot)
        // "8am" is a time, not an amount of 8.
        assertNull(v.actions[0].value)
        assertNull(v.actions[1].slot)
        assertEquals(2000.0, v.actions[1].value)
        // No time said: the slot is left to the executor, which ticks the earliest one still open.
        assertNull(verifyLog(store, "took my antibiotic", AiActionDto(AiActionType.ADD_LOG, ref = "antibiotic", slot = "20:00")).actions.single().slot)
    }

    @Test
    fun verify_dropsNumbersTheUserNeverSaid_andReadsNumberWords() {
        val store = seeded()
        val bill = verifyLog(store, "paid the credit card bill", AiActionDto(AiActionType.ADD_LOG, ref = "credit_card_bill", value = 100.0))
        assertNull(bill.actions.single().value)
        val sets = verifyLog(store, "did three sets of lat pulldown", AiActionDto(AiActionType.ADD_LOG, ref = "lat_pulldown", value = 3.0))
        assertEquals(3.0, sets.actions.single().value)
        val k = verifyLog(store, "walked 2k steps", AiActionDto(AiActionType.ADD_LOG, ref = "daily_steps", value = 2000.0))
        assertEquals(2000.0, k.actions.single().value)
        // A set's weight and reps stay when said; the set count the model added does not.
        val set = verifyLog(
            store, "lat pulldown 10kg x 12",
            AiActionDto(AiActionType.ADD_LOG, ref = "lat_pulldown", value = 12.0, metrics = listOf(Metric("weight_kg", 10.0), Metric("reps", 12.0), Metric("reps", 99.0)))
        )
        assertEquals(listOf(Metric("weight_kg", 10.0), Metric("reps", 12.0)), set.actions.single().metrics)
        assertNull(set.actions.single().value)
    }

    @Test
    fun verify_takesTheDayFromTheMessage() {
        val store = seeded()
        val invented = verifyLog(store, "walked 6000 steps", AiActionDto(AiActionType.ADD_LOG, ref = "daily_steps", value = 6000.0, dayOffset = -1))
        assertNull(invented.actions.single().dayOffset)
        val missed = verifyLog(store, "yesterday I walked 6000 steps", AiActionDto(AiActionType.ADD_LOG, ref = "daily_steps", value = 6000.0))
        assertEquals(-1, missed.actions.single().dayOffset)
        val farBack = verifyLog(store, "yesterday I walked 6000 steps", AiActionDto(AiActionType.ADD_LOG, ref = "daily_steps", value = 6000.0, dayOffset = -5))
        assertEquals(-1, farBack.actions.single().dayOffset)
    }

    @Test
    fun aLogWithoutAnAmount_onATaskCountedInAUnit_logsNothing_andAsks() = runTest {
        val store = seeded()
        val logsBefore = store.logs().size
        val bridge = Bridge("LOG") { r ->
            val food = aliasIn(r.prompt, "Food & Dining")
            val value = if ("40" in r.prompt.substringAfterLast("User:")) ""","value":40""" else ""
            """{"mentions":["drank milk"],"actions":[{"type":"ADD_LOG","ref":"$food"$value}],"reply":"Logged your milk."}"""
        }
        val milo = milo(store, bridge)
        val turn = milo.send("I have drank milk")
        assertTrue(turn.applied.isEmpty())
        assertEquals(logsBefore, store.logs().size)
        assertEquals("How much for Food & Dining? Nothing is logged until you say.", turn.reply)
        // The amount on its own completes it, read together with the first message.
        val done = milo.send("40")
        assertTrue(bridge.requests.last().prompt.endsWith("User: I have drank milk 40\nJSON:"))
        assertEquals("Logged $40 on Food & Dining; $216.5 left this month.", done.reply)
    }

    @Test
    fun aReply_neverClaimsMoreThanLanded_andNamesWhatHadNoTask() = runTest {
        val store = seeded()
        val bridge = Bridge("LOG") { r ->
            val steps = aliasIn(r.prompt, "Daily Steps")
            """{"mentions":["walked 2000 steps","fed the cat"],"actions":[{"type":"ADD_LOG","ref":"$steps","value":2000},{"type":"ADD_LOG","ref":"cat"}],"reply":"Logged both!"}"""
        }
        val turn = milo(store, bridge).send("walked 2000 steps and fed the cat")
        assertEquals(1, turn.applied.size)
        assertEquals(1, turn.droppedActions)
        assertEquals("Logged 2,000 steps on Daily Steps; 5,300 of 10,000 steps today. No task matches “fed the cat”, so it was not logged.", turn.reply)

        // Everything dropped: said plainly, nothing claimed.
        val none = Bridge("LOG") { """{"mentions":["meditated"],"actions":[{"type":"ADD_LOG","ref":"meditation","value":10}],"reply":"Logged it."}""" }
        // Nothing else happened, so the one thing with no task is offered as a new task, not added.
        val offered = milo(seeded(), none).send("meditated for 10 minutes")
        assertEquals("No task matches “meditated”, so nothing was logged. Add it as a task?", offered.reply)
        assertTrue(offered.applied.isEmpty())
        assertEquals(listOf("Create “Meditated”"), offered.pending.map { it.summary })
        val silent = Bridge("LOG") { """{"actions":[],"reply":"Done."}""" }
        assertEquals("I couldn't match “la la la” to one of your tasks, so nothing was logged.", milo(seeded(), silent).send("la la la").reply)
    }

    @Test
    fun aLogTheMessageDoesNotTieToItsTask_isAsked_notApplied() = runTest {
        val store = seeded()
        val logsBefore = store.logs().size
        // Credit Card Bill is a task of its own: "Log it on Credit Card Bill?", one tap or none.
        val bridge = Bridge("LOG") { r -> """{"mentions":["sorted the house"],"actions":[{"type":"ADD_LOG","ref":"${aliasIn(r.prompt, "Credit Card Bill")}"}],"reply":"Done."}""" }
        val turn = milo(store, bridge).send("sorted the house")
        assertEquals(logsBefore, store.logs().size)
        assertEquals("Log it on Credit Card Bill?", turn.reply)
        assertEquals(listOf("Credit Card Bill"), turn.choices.single().options.map { it.title })
        // A part of a group that is done when its parts are: the group's parts are offered.
        val meds = Bridge("LOG") { r -> """{"mentions":["took my pills"],"actions":[{"type":"ADD_LOG","ref":"${aliasIn(r.prompt, "Iron Tablet")}"}],"reply":"Done."}""" }
        val asked = milo(seeded(), meds).send("took my pills")
        assertEquals("Which part of Medications?", asked.reply)
        assertEquals(listOf("Vitamin D", "Antibiotic", "Iron Tablet"), asked.choices.single().options.map { it.title })
    }

    @Test
    fun theLogPrompt_listsLoggableTasks_notTheGroupsAboveThem() {
        val store = seeded()
        val prompt = NarrowPrompts.log(store.evaluator(), today, "took my iron tablet").text
        val tasks = prompt.substringAfter("Tasks (alias | title | unit | times):\n").substringBefore("\n\n").lines()
        assertTrue(tasks.size <= LogCandidates.LIMIT)
        assertTrue(tasks.any { it.startsWith("iron_tablet | Iron Tablet (in Medications) | doses | 21:00") }, tasks.joinToString("\n"))
        assertTrue(tasks.none { it.startsWith("medications |") || it.startsWith("gym_plan |") || it.startsWith("dsa_interview_plan |") })
        // Named first.
        assertTrue(tasks.first().startsWith("iron_tablet |"))
        assertTrue(prompt.length < 3000, "${prompt.length} characters")
    }

    // ------------------------------------------------------------------ NEW and EDIT

    @Test
    fun aNewTask_keepsOnlyTheGoalAndTimesTheUserGave() = runTest {
        val store = seeded()
        val bridge = Bridge("NEW") {
            """{"mentions":["meditate daily"],"actions":[{"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Meditate","trackingMode":"REACH_TARGET","targetValue":20,"unit":"minutes","recurrenceType":"DAILY","reminderTimes":["07:00"]}}],"reply":"Added Meditate, 20 minutes every day at 7 am."}"""
        }
        val turn = milo(store, bridge).send("add a habit to meditate daily")
        val created = store.targets().single { it.title == "Meditate" }
        assertEquals(TrackingMode.CHECKLIST, created.trackingMode)
        assertNull(created.targetValue)
        assertTrue(created.reminderTimes.isEmpty())
        // The model's sentence promised what was taken out, so the reply is the app's own.
        assertEquals("Added “Meditate”.", turn.reply)
        assertFalse("EDIT_LOG" in bridge.requests[1].prompt)

        // A title in words the user never wrote waits for a tap.
        val odd = Bridge("NEW") { """{"actions":[{"type":"CREATE_TARGET","draft":{"title":"Swipe Assistant"}}],"reply":"Added."}""" }
        val unsure = milo(seeded(), odd).send("the uh okay")
        assertTrue(unsure.applied.isEmpty())
        assertEquals(1, unsure.pending.size)
        assertEquals("Here is the task. Nothing is saved until you say yes.", unsure.reply)
    }

    @Test
    fun aChange_keepsOnlyTheFieldsThatChange() = runTest {
        val store = seeded()
        val stepsBefore = store.target("seed-steps")!!
        // A small model copies every field back, some of them empty or wrong.
        val bridge = Bridge("EDIT") {
            """{"mentions":["steps goal"],"actions":[{"type":"UPDATE_TARGET","ref":"daily_steps","draft":{"title":"Daily Steps","targetValue":8000,"overallTargetValue":10000,"unit":"steps","recurrenceType":"DAILY","interval":1,"daysOfWeek":["MONDAY","TUESDAY","WEDNESDAY","THURSDAY","FRIDAY","SATURDAY","SUNDAY"],"durationDays":[],"details":""}}],"reply":"Updated."}"""
        }
        val turn = milo(store, bridge).send("change steps goal to 8000")
        assertFalse("ADD_LOG:" in bridge.requests[1].prompt)
        val update = turn.pending.single().targetWrites.single()
        assertEquals(8000.0, update.targetValue)
        assertEquals(stepsBefore.details, update.details)
        assertEquals(stepsBefore.recurrence, update.recurrence)
        assertEquals(stepsBefore.endDate, update.endDate)
        assertEquals("Here is the change. Nothing is saved until you say yes.", turn.reply)
    }

    @Test
    fun aChange_goesOnlyToATaskTheUserNamed() = runTest {
        val store = seeded()
        // "Pause leg day" once came back as a pause of Daily Steps as well.
        val bridge = Bridge("EDIT") {
            """{"mentions":["pause leg day"],"actions":[{"type":"SET_STATUS","ref":"daily_steps","status":"PAUSED"},{"type":"SET_STATUS","ref":"leg_day","status":"PAUSED"}],"reply":"Paused both."}"""
        }
        val turn = milo(store, bridge).send("pause leg day")
        assertEquals(listOf("Pause Leg Day"), turn.pending.map { it.summary })
        assertEquals(1, turn.droppedActions)
        assertEquals("Here is the change. Nothing is saved until you say yes.", turn.reply)
    }

    @Test
    fun aFieldOfTheWrongShape_costsThatField_notTheAction() {
        val text = """{"actions":[{"type":"CREATE_TARGET","draft":{"title":"Yoga","recurrenceType":"DAILY","daysOfWeek":"MONDAY..SUNDAY"}}],"reply":"x"}"""
        assertTrue(AiResponseParser.parse(text).response.actions.isEmpty())
        val salvaged = AiResponseParser.parse(text, dropBlanks = true).response.actions.single()
        assertEquals("Yoga", salvaged.draft?.title)
        assertTrue(salvaged.draft!!.daysOfWeek.isEmpty())
    }

    // ------------------------------------------------------------------ replies

    @Test
    fun replies_loseLabelsQuotesEmojiAndExclamationMarks() {
        assertEquals("Hello. Good to see you.", TurnVerifier.cleanReply("Milo: \"Hello! Good to see you!\" 😊"))
        assertEquals("Haan, main Hindi mein baat kar sakta hoon.", TurnVerifier.cleanReply("Reply: Haan, main Hindi mein baat kar sakta hoon!!"))
        assertEquals("One. Two. Three.", TurnVerifier.cleanReply("One. Two. Three. Four. Five."))
        assertEquals("Main madad kar sakta hoon. Bataiye.", TurnVerifier.cleanReply("Main madad kar sakta hoon. Main madad kar sakta hoon. Bataiye."))
        assertEquals("You have $256.5 left. That is fine. Keep going.", TurnVerifier.cleanReply("You have $256.5 left. That is fine. Keep going. Bye."))
    }

    @Test
    fun theReplyLanguage_followsTheMessage() {
        assertEquals(ReplyLanguage.ENGLISH, ReplyLanguage.of("what can you do"))
        assertEquals(ReplyLanguage.HINGLISH, ReplyLanguage.of("Kya kya kar sakte ho"))
        assertEquals(ReplyLanguage.HINGLISH, ReplyLanguage.of("Can u talk in Hindi"))
        assertEquals(ReplyLanguage.HINDI, ReplyLanguage.of("आप क्या कर सकते हो"))
        assertTrue(NarrowPrompts.chat("Kya kya kar sakte ho").contains(ReplyLanguage.HINGLISH.hint))
    }

    @Test
    fun aNewTaskNobodyAskedFor_waitsForATap() = runTest {
        // Heard on a phone: "left today" became "Lab today", was routed as NEW and created a task.
        val store = seeded()
        val before = snapshot(store)
        val misheard = milo(store, Bridge("NEW") {
            """{"mentions":["lab today"],"actions":[{"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Lab today","trackingMode":"CHECKLIST","recurrenceType":"ONCE"}}],"reply":"Created Lab today."}"""
        }).send("Lab today")
        assertTrue(misheard.applied.isEmpty(), misheard.reply)
        assertEquals(1, misheard.pending.size)
        assertEquals(before, snapshot(store))

        // Asked for in so many words, the same kind of task still lands straight away.
        val asked = milo(store, Bridge("NEW") {
            """{"mentions":["add lab visit"],"actions":[{"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Lab visit","trackingMode":"CHECKLIST","recurrenceType":"ONCE"}}],"reply":"Added Lab visit."}"""
        }).send("add a lab visit today")
        assertEquals(1, asked.applied.size, asked.reply)
    }

    @Test
    fun aReminderForTomorrow_isOnceTomorrow_notADailyHabit() = runTest {
        // On an iPhone "Remind me to drink water at 9 PM tomorrow" came back daily, starting today.
        val daily = """{"mentions":["drink water"],"actions":[{"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Drink water","trackingMode":"CHECKLIST","recurrenceType":"DAILY","reminderTimes":["21:00"]}}],"reply":"Added Drink water, every day at 9 pm."}"""
        val store = seeded()
        val turn = milo(store, Bridge("NEW") { daily }).send("Remind me to drink water at 9 PM tomorrow")
        val made = (turn.applied + turn.pending).single().targetWrites.single()
        assertEquals(com.olyxit.mellow.shared.model.RecurrenceType.ONCE, made.recurrence.type)
        assertEquals(date("2026-12-01"), made.startDate)
        assertEquals(listOf("21:00"), made.reminderTimes)
        assertFalse("every day" in turn.reply, turn.reply)

        // Asked to repeat, the same draft stays daily.
        val again = milo(seeded(), Bridge("NEW") { daily }).send("Remind me to drink water every day at 9 PM")
        assertEquals(com.olyxit.mellow.shared.model.RecurrenceType.DAILY, (again.applied + again.pending).single().targetWrites.single().recurrence.type)
    }
}
