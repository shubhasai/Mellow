package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.TargetValidator
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.log
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.Engine
import com.olyxit.mellow.shared.model.MarkdownEditMode
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Route
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AiLayerTest {

    private val today = date("2026-11-30") // a Monday
    private val now = today.atTime(10, 30).toInstant(UTC)

    private fun seededStore(storage: InMemorySnapshotStorage = InMemorySnapshotStorage()): LocalStore {
        val store = LocalStore(storage)
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    /** Aliases exactly as a GLOBAL prompt would hand them to the model. */
    private fun globalContext(store: LocalStore): Pair<ExecContext, Map<String, String>> {
        val prompt = PromptBuilder.build(store.evaluator(), PromptRequest(ChatScope.GLOBAL, "hi", today, 6000))
        val aliasOf = prompt.targetAliases.entries.associate { (alias, id) -> id to alias }
        return ExecContext(today, now, prompt.targetAliases, prompt.logAliases, timeZone = UTC) to aliasOf
    }

    // ------------------------------------------------------------------ parser

    @Test
    fun parser_toleratesFencesProseAndBadActions() {
        val raw = """
            Sure! Here you go:
            ```json
            {"reply": "Logged lunch.", "actions": [
              {"type": "add_log", "ref": "t1", "value": 15, "notes": "Lunch", "somethingNew": true},
              {"type": "LAUNCH_ROCKET", "ref": "t2"},
              {"type": "ADD_LOG", "ref": "t3", "metrics": [{"key": "reps", "value": 12}]}
            ]}
            ```
        """.trimIndent()
        val parsed = AiResponseParser.parse(raw)
        assertEquals("Logged lunch.", parsed.response.reply)
        assertEquals(2, parsed.response.actions.size)
        assertEquals(1, parsed.droppedActions)
        assertEquals(AiActionType.ADD_LOG, parsed.response.actions[0].type)
        assertEquals(15.0, parsed.response.actions[0].value)
        assertEquals(listOf(Metric("reps", 12.0)), parsed.response.actions[1].metrics)

        val plain = AiResponseParser.parse("I can't help with that.")
        assertEquals("I can't help with that.", plain.response.reply)
        assertTrue(plain.response.actions.isEmpty())
    }

    // ------------------------------------------------------------------ router

    @Test
    fun router_cloudOnlyWithConsent() {
        fun quick(consent: CloudConsent, online: Boolean = true) = HybridRouter.decide(false, consent, online, Platform.WEB)
        assertEquals(InferenceMode.PREFER_ON_DEVICE, quick(CloudConsent.ALWAYS).mode)
        assertEquals("gemini-4-hydrogen", quick(CloudConsent.ALWAYS).cloudModel)
        assertEquals(6000, quick(CloudConsent.ALWAYS).inputTokenBudget)
        assertEquals(InferenceMode.ONLY_ON_DEVICE, quick(CloudConsent.NEVER).mode)
        assertEquals(InferenceMode.ONLY_ON_DEVICE, quick(CloudConsent.ASK).mode)
        assertEquals(InferenceMode.ONLY_ON_DEVICE, quick(CloudConsent.ALWAYS, online = false).mode)
        assertEquals(2500, HybridRouter.decide(false, CloudConsent.ALWAYS, true, Platform.IOS).inputTokenBudget)

        fun deep(consent: CloudConsent, online: Boolean = true) = HybridRouter.decide(true, consent, online, Platform.IOS)
        assertEquals(InferenceMode.ONLY_IN_CLOUD, deep(CloudConsent.ALWAYS).mode)
        assertEquals("gemini-4-hydrogen", deep(CloudConsent.ALWAYS).cloudModel)
        assertEquals(RouteBlock.CLOUD_DISABLED, deep(CloudConsent.NEVER).blocked)
        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, deep(CloudConsent.ASK).blocked)
        assertEquals(RouteBlock.NEEDS_CONNECTION, deep(CloudConsent.ALWAYS, online = false).blocked)
        assertNull(deep(CloudConsent.NEVER).mode)
    }

    @Test
    fun router_badgesComeFromTheReportedSource() {
        val apple = HybridRouter.badge(InferenceSource.ON_DEVICE, Platform.IOS, deep = false, trimmed = false)
        assertEquals(Engine.APPLE_FOUNDATION_MODELS, apple.engine)
        assertEquals("⚡ On-device · Apple Intelligence", apple.label)
        assertEquals("⚡ On-device · Gemini Nano", HybridRouter.badge(InferenceSource.ON_DEVICE, Platform.WEB, false, false).label)
        val trimmed = HybridRouter.badge(InferenceSource.ON_DEVICE, Platform.ANDROID, false, true)
        assertEquals(Route.ON_DEVICE_TRIMMED, trimmed.route)
        // A shortened prompt is for the Debug screen; the label stays the plain engine name.
        assertEquals("⚡ On-device · Gemini Nano", trimmed.label)
        assertEquals("⚡ On-device · Apple Intelligence", HybridRouter.badge(InferenceSource.ON_DEVICE, Platform.IOS, false, true).label)
        assertEquals(Route.CLOUD_FALLBACK, HybridRouter.badge(InferenceSource.IN_CLOUD, Platform.ANDROID, false, false).route)
        assertEquals("☁️ Cloud · deep", HybridRouter.badge(InferenceSource.IN_CLOUD, Platform.WEB, true, false).label)
    }

    // ------------------------------------------------------------------ prompt builder

    @Test
    fun prompt_globalListsDueTargetsWithAliases() {
        val store = seededStore()
        val prompt = PromptBuilder.build(store.evaluator(), PromptRequest(ChatScope.GLOBAL, "Spent 15 on lunch", today, 6000))
        val byId = prompt.targetAliases.entries.associate { (alias, id) -> id to alias }

        assertEquals("food_dining", byId["seed-budget-food"])
        assertEquals(byId.size, byId.values.toSet().size)
        assertTrue("seed-gym-lat-pulldown" in byId)
        assertTrue("seed-meds-antibiotic" in byId)
        // Later DSA phases are not due yet, so they stay out of the prompt.
        assertFalse("seed-dsa-trees" in byId)
        assertTrue(prompt.text.contains("${byId["seed-budget-food"]} | Food & Dining (in Monthly Budget) | STAY_UNDER 243.5/500 $ | ON_TRACK"))
        assertTrue(prompt.text.contains("slots 08:00,14:00,20:00"))
        assertTrue(prompt.text.contains("Today: 2026-11-30 (MONDAY)"))
        assertTrue(prompt.text.endsWith("User: Spent 15 on lunch\nJSON:"))
        assertFalse(prompt.trimmed)
        assertTrue(prompt.estimatedTokens <= 2500, "the seeded global prompt must fit the iOS budget, was ${prompt.estimatedTokens}")
    }

    @Test
    fun prompt_targetScopedIncludesNotesAndLogAliases() {
        val store = seededStore()
        val prompt = PromptBuilder.build(
            store.evaluator(),
            PromptRequest(ChatScope.TARGET_SCOPED, "How do I progress?", today, 2500, targetId = "seed-gym-lat-pulldown")
        )
        assertEquals("seed-gym-lat-pulldown", prompt.targetAliases["lat_pulldown"])
        assertTrue(prompt.text.contains("## Form cues"))
        assertEquals(3, prompt.logAliases.size)
        assertTrue(prompt.text.contains("weight_kg=15, reps=15"))
        // Newest first: l1 is the last set logged.
        assertEquals("seed-log-lat-2", prompt.logAliases["l1"])
    }

    @Test
    fun prompt_trimsHistoryThenSnapshotToFitTheBudget() {
        val store = seededStore()
        val history = listOf(ChatTurn("a".repeat(3000), "b".repeat(3000)), ChatTurn("c".repeat(3000), "d".repeat(3000)))
        val request = PromptRequest(ChatScope.GLOBAL, "hello", today, 6000, history = history)

        val roomy = PromptBuilder.build(store.evaluator(), request.copy(inputTokenBudget = 100_000))
        assertFalse(roomy.trimmed)
        assertTrue(roomy.text.contains("Already handled earlier"))

        val tight = PromptBuilder.build(store.evaluator(), request.copy(inputTokenBudget = 2500))
        assertTrue(tight.trimmed)
        assertFalse(tight.text.contains("Already handled earlier"))
        assertTrue(tight.estimatedTokens <= 2500)

        val tiny = PromptBuilder.build(store.evaluator(), request.copy(inputTokenBudget = 900))
        assertTrue(tiny.targetAliases.size <= 15)
        assertEquals(34, PromptBuilder.estimateTokens("x".repeat(100)))
        assertEquals(50, PromptBuilder.estimateTokens("日".repeat(100)))
    }

    // ------------------------------------------------------------------ executor

    @Test
    fun executor_quickLogsAutoApplyAndUndoRestores() {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        val executor = ActionExecutor(store)
        val (ctx, alias) = globalContext(store)

        val plan = executor.plan(
            listOf(
                AiActionDto(AiActionType.ADD_LOG, ref = alias["seed-budget-food"], value = 15.0, notes = "Lunch"),
                AiActionDto(AiActionType.ADD_LOG, ref = alias["seed-meds-antibiotic"], slot = "08:00"),
                AiActionDto(AiActionType.ADD_LOG, ref = "t999", value = 1.0)
            ),
            ctx
        )
        assertEquals(listOf("Log $15 on Food & Dining", "Log the 08:00 dose of Antibiotic"), plan.auto.map { it.summary })
        assertTrue(plan.pending.isEmpty())
        assertEquals("Unknown target “t999”.", plan.rejected.single().reason)

        val batch = assertNotNull(executor.apply(plan.auto, now))
        assertEquals(241.5, store.evaluator().evaluate("seed-budget-food", today).remaining)
        assertEquals(1.0, store.evaluator().evaluate("seed-meds-antibiotic", today).currentValue)

        // The journal is persisted: undo works from a fresh store over the same storage.
        val reopened = LocalStore(storage)
        assertEquals(batch.id, reopened.undoJournal().single().id)
        assertNotNull(ActionExecutor(reopened).undo(now))
        assertEquals(256.5, reopened.evaluator().evaluate("seed-budget-food", today).remaining)
        assertEquals(0.0, reopened.evaluator().evaluate("seed-meds-antibiotic", today).currentValue)
        assertTrue(reopened.undoJournal().isEmpty())
        // The reverted rows are queued to sync as tombstones.
        assertTrue(reopened.pendingSync("d").logs.any { it.isDeleted && it.notes == "Lunch" })
    }

    @Test
    fun executor_duplicateDoseAndFutureLogsAreRejected() {
        val store = seededStore()
        val executor = ActionExecutor(store)
        val (ctx, alias) = globalContext(store)
        val dose = AiActionDto(AiActionType.ADD_LOG, ref = alias["seed-meds-antibiotic"], slot = "08:00")

        val plan = executor.plan(listOf(dose, dose, dose.copy(slot = "14:00", dayOffset = 1)), ctx)
        assertEquals(1, plan.auto.size)
        assertEquals(
            listOf("The 08:00 dose of Antibiotic is already logged.", "Logs cannot be dated in the future."),
            plan.rejected.map { it.reason }
        )
    }

    @Test
    fun executor_singleCreateIsAuto_butATreeIsPreviewedAndValidated() {
        val store = LocalStore()
        val executor = ActionExecutor(store)
        val ctx = ExecContext(today, now, timeZone = UTC)

        val single = executor.plan(listOf(AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(title = "Call the bank"))), ctx)
        assertEquals(RiskTier.AUTO, single.auto.single().tier)

        val tree = listOf(
            AiActionDto(
                AiActionType.CREATE_TARGET,
                draft = TargetDraft(
                    ref = "n1", title = "DSA Plan", trackingMode = TrackingMode.REACH_TARGET, targetValue = 14.0,
                    overallTargetValue = 180.0, unit = "questions", recurrenceType = RecurrenceType.WEEKLY, durationDays = 91
                )
            ),
            AiActionDto(
                AiActionType.CREATE_TARGET,
                draft = TargetDraft(
                    ref = "n2", parentRef = "n1", title = "Arrays", trackingMode = TrackingMode.REACH_TARGET, targetValue = 2.0,
                    overallTargetValue = 28.0, unit = "questions", recurrenceType = RecurrenceType.DAILY, durationDays = 14
                )
            ),
            // Invalid: REACH_TARGET without a target value.
            AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(parentRef = "n1", title = "Trees", trackingMode = TrackingMode.REACH_TARGET)),
            // Invalid: a LATEST child under a parent that sums its children.
            AiActionDto(
                AiActionType.CREATE_TARGET,
                draft = TargetDraft(parentRef = "n1", title = "Confidence", trackingMode = TrackingMode.REACH_TARGET, aggregation = Aggregation.LATEST, targetValue = 8.0)
            ),
            // Depends on a previewed draft, so it must wait with it.
            AiActionDto(AiActionType.ADD_LOG, ref = "n2", value = 2.0)
        )
        val plan = executor.plan(tree, ctx)
        assertTrue(plan.auto.isEmpty())
        assertEquals(listOf(RiskTier.PREVIEW, RiskTier.PREVIEW, RiskTier.PREVIEW), plan.pending.map { it.tier })
        assertEquals(listOf("Create “DSA Plan”", "Create “Arrays” under DSA Plan", "Log 2 questions on Arrays"), plan.pending.map { it.summary })
        assertEquals(2, plan.rejected.size)
        assertTrue(plan.rejected[0].reason.contains("needs a target value"))
        assertTrue(plan.rejected[1].reason.contains("SUM aggregation"))
        assertTrue(store.targets().isEmpty(), "nothing is written until the preview is confirmed")

        executor.apply(plan.pending, now)
        val root = store.targets().single { it.title == "DSA Plan" }
        val arrays = store.targets().single { it.title == "Arrays" }
        assertEquals(root.id, arrays.parentId)
        assertEquals(today.plus(90, DateTimeUnit.DAY), root.endDate)
        assertEquals(today.plus(13, DateTimeUnit.DAY), arrays.endDate)
        val evaluation = store.evaluator().evaluate(root.id, today)
        assertEquals(2.0, evaluation.currentValue)
        assertEquals(2.0, evaluation.overallCurrentValue)

        // One undo removes the whole tree and its log.
        executor.undo(now)
        assertTrue(store.targets().isEmpty())
        assertTrue(store.logs().isEmpty())
    }

    @Test
    fun executor_setStatusKeepsPausesAndArchivedAtInStep() {
        val store = LocalStore()
        store.upsertTarget(target("steps", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10000.0, type = RecurrenceType.DAILY))
        store.upsertTarget(target("video", "2026-11-20", end = "2026-11-25"))
        val executor = ActionExecutor(store)
        fun ctx(day: String) = ExecContext(date(day), now, timeZone = UTC)
        fun set(id: String, status: TargetStatus, day: String) {
            val plan = executor.plan(listOf(AiActionDto(AiActionType.SET_STATUS, ref = id, status = status)), ctx(day))
            assertEquals(RiskTier.PREVIEW, plan.pending.single().tier)
            executor.apply(plan.pending, now)
        }

        set("steps", TargetStatus.PAUSED, "2026-11-23")
        val paused = store.target("steps")!!
        assertEquals(TargetStatus.PAUSED, paused.status)
        assertEquals(date("2026-11-23"), paused.pauses.single().start)
        assertNull(paused.pauses.single().end)
        assertEquals(PeriodStatus.NOT_DUE, store.evaluator().evaluate("steps", date("2026-11-24")).status)
        assertEquals("steps is already paused.", executor.plan(listOf(AiActionDto(AiActionType.SET_STATUS, ref = "steps", status = TargetStatus.PAUSED)), ctx("2026-11-24")).rejected.single().reason)

        set("steps", TargetStatus.ACTIVE, "2026-11-26")
        val resumed = store.target("steps")!!
        assertEquals(TargetStatus.ACTIVE, resumed.status)
        assertEquals(date("2026-11-25"), resumed.pauses.single().end)
        assertEquals(PeriodStatus.NOT_DUE, store.evaluator().evaluate("steps", date("2026-11-25")).status)
        assertEquals(PeriodStatus.IN_PROGRESS, store.evaluator().evaluate("steps", date("2026-11-26")).status)

        // Archiving sets archivedAt (which the evaluator reads) and leaves the deadline alone.
        assertTrue(store.evaluator().evaluate("video", date("2026-11-28")).isOverdue)
        set("video", TargetStatus.ARCHIVED, "2026-11-28")
        val archived = store.target("video")!!
        assertEquals(date("2026-11-28"), archived.archivedAt)
        assertEquals(date("2026-11-25"), archived.endDate)
        assertFalse(store.evaluator().evaluate("video", date("2026-11-29")).isOverdue)
        assertEquals(PeriodStatus.NOT_DUE, store.evaluator().evaluate("video", date("2026-11-29")).status)

        set("video", TargetStatus.ACTIVE, "2026-11-29")
        assertNull(store.target("video")!!.archivedAt)
    }

    @Test
    fun executor_markdownRescheduleEditAndDelete() {
        val store = seededStore()
        val executor = ActionExecutor(store)
        val scoped = ExecContext(today, now, scopeTargetId = "seed-gym-lat-pulldown", logAliases = mapOf("l1" to "seed-log-lat-2"), timeZone = UTC)

        val plan = executor.plan(
            listOf(
                AiActionDto(AiActionType.UPDATE_MARKDOWN, markdown = "- Pause 1s at the bottom"),
                AiActionDto(AiActionType.UPDATE_MARKDOWN, markdown = "Rewritten", markdownMode = MarkdownEditMode.REPLACE),
                AiActionDto(AiActionType.EDIT_LOG, logRef = "l1", value = 2.0),
                AiActionDto(AiActionType.RESCHEDULE, skipDayOffset = 0, moveToDayOffset = 1),
                AiActionDto(AiActionType.DELETE_TARGET, ref = "seed-gym-pull")
            ),
            scoped
        )
        assertEquals(
            listOf("Add a note to Lat Pulldown", "Edit a log on Lat Pulldown: 1 → 2", "Move Pull Day from 2026-11-30 to 2026-12-01"),
            plan.auto.map { it.summary }
        )
        assertEquals(listOf(RiskTier.PREVIEW, RiskTier.CONFIRM), plan.pending.map { it.tier })
        assertEquals("Delete Pull Day and its 1 sub-target and 3 logs", plan.pending[1].summary)

        executor.apply(plan.auto, now)
        assertTrue(store.target("seed-gym-lat-pulldown")!!.details.endsWith("- Control the way up\n\n- Pause 1s at the bottom"))
        // The exercise inherits its schedule, so the move lands on Pull Day and carries it along.
        assertFalse(store.evaluator().evaluate("seed-gym-lat-pulldown", today).isDueOnDate)
        assertTrue(store.evaluator().evaluate("seed-gym-lat-pulldown", today.plus(1, DateTimeUnit.DAY)).isDueOnDate)

        executor.apply(listOf(plan.pending[1]), now)
        assertNull(store.target("seed-gym-pull"))
        assertNull(store.target("seed-gym-lat-pulldown"))
        assertTrue(store.logsFor("seed-gym-lat-pulldown").isEmpty())

        executor.undo(now)
        assertNotNull(store.target("seed-gym-lat-pulldown"))
        assertEquals(3, store.logsFor("seed-gym-lat-pulldown").size)
    }

    // ------------------------------------------------------------------ validator

    @Test
    fun validator_enforcesTheSpecRules() {
        val parent = target("p", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 10.0, type = RecurrenceType.WEEKLY)
        val child = target("c", "2026-11-01", parent = "p", mode = TrackingMode.REACH_TARGET, value = 2.0, type = RecurrenceType.DAILY)
        val all = mapOf("p" to parent, "c" to child)
        fun problems(t: com.olyxit.mellow.shared.model.Target, others: Map<String, com.olyxit.mellow.shared.model.Target> = all) =
            TargetValidator.validate(t, others + (t.id to t))

        assertTrue(problems(parent).isEmpty())
        assertTrue(problems(child).isEmpty())

        assertTrue(problems(child.copy(parentId = "missing")).any { "does not exist" in it })
        val looped = parent.copy(parentId = "c")
        assertTrue(problems(looped).any { "under itself" in it })
        assertTrue(problems(target("x", "2026-11-01", type = RecurrenceType.INHERIT)).any { "INHERIT" in it })
        assertTrue(problems(child.copy(aggregation = Aggregation.LATEST)).any { "SUM aggregation" in it })
        assertTrue(problems(parent.copy(trackingMode = TrackingMode.STAY_UNDER, rollupMode = RollupMode.COMPLETED_CHILDREN)).any { "cannot be combined" in it })
        assertTrue(problems(target("w", "2026-11-01", mode = TrackingMode.REACH_DOWN_TO, value = 70.0)).any { "LATEST or AVERAGE" in it })
        assertTrue(problems(target("n", "2026-11-01", mode = TrackingMode.STAY_UNDER, type = RecurrenceType.MONTHLY)).any { "target value" in it })
        // A counted parent may leave its target to the number of children.
        assertTrue(problems(parent.copy(targetValue = null, rollupMode = RollupMode.COMPLETED_CHILDREN)).isEmpty())
        assertTrue(problems(target("r", "2026-11-01", reminders = listOf("8am"))).any { "08:00" in it })
        assertTrue(problems(target("e", "2026-11-10", end = "2026-11-01")).any { "before the start" in it })
        assertTrue(problems(target("trip", "2026-11-01", mode = TrackingMode.STAY_UNDER, value = 500.0)).any { "end date" in it })
    }

    // ------------------------------------------------------------------ Milo end to end

    @Test
    fun allowOnce_runsOneCloudTurn_withoutChangingConsent_andNeverStillWins() = runTest {
        val store = seededStore()
        val cloud = FakeBridge { InferenceResult("""{"reply":"Here is a plan.","actions":[]}""", InferenceSource.IN_CLOUD) }
        val milo = Milo(store, cloud, Platform.IOS, now = { now }, timeZone = UTC)

        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, milo.send("Plan my week", deep = true).blocked)
        assertNull(milo.send("Plan my week", deep = true, allowCloudOnce = true).blocked)
        assertEquals(InferenceMode.ONLY_IN_CLOUD, cloud.requests.single().mode)
        assertEquals(CloudConsent.ASK, milo.consent)
        // The next turn asks again.
        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, milo.send("And next week", deep = true).blocked)

        milo.consent = CloudConsent.NEVER
        assertEquals(RouteBlock.CLOUD_DISABLED, milo.send("Plan my week", deep = true, allowCloudOnce = true).blocked)
        assertEquals(1, cloud.requests.size)
    }

    @Test
    fun deviceSettings_surviveARestartAndSignOut() {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        assertNull(store.setting("cloudConsent"))
        store.setSetting("cloudConsent", "NEVER")
        store.clearForFreshPull()

        val reopened = LocalStore(storage)
        assertEquals("NEVER", reopened.setting("cloudConsent"))
        assertTrue(reopened.isEmpty())
    }

    private class FakeBridge(private val reply: (InferenceRequest) -> InferenceResult) : InferenceBridge {
        val requests = ArrayList<InferenceRequest>()
        override suspend fun generate(request: InferenceRequest): InferenceResult {
            requests += request
            return reply(request)
        }
    }

    private fun aliasIn(prompt: String, title: String): String =
        prompt.lines().first { it.contains("| $title") }.substringBefore(" |")

    /** The first call of an on-device turn: the router, which answers one word in plain text. */
    private fun isRouter(request: InferenceRequest) = request.plainText && request.prompt.startsWith("Classify a message")

    @Test
    fun milo_demoSentence_appliesFourLogsOnDevice() = runTest {
        val store = seededStore()
        val bridge = FakeBridge { request ->
            if (isRouter(request)) return@FakeBridge InferenceResult("LOG", InferenceSource.ON_DEVICE)
            val food = aliasIn(request.prompt, "Food & Dining")
            val lat = aliasIn(request.prompt, "Lat Pulldown")
            val antibiotic = aliasIn(request.prompt, "Antibiotic")
            InferenceResult(
                """{"reply":"Lunch, three sets and your 8am dose are logged.","actions":[
                {"type":"ADD_LOG","ref":"$food","value":15,"notes":"Lunch"},
                {"type":"ADD_LOG","ref":"$lat","value":1,"metrics":[{"key":"weight_kg","value":10},{"key":"reps","value":12}]},
                {"type":"ADD_LOG","ref":"$lat","value":1,"metrics":[{"key":"weight_kg","value":10},{"key":"reps","value":15}]},
                {"type":"ADD_LOG","ref":"$lat","value":1,"metrics":[{"key":"weight_kg","value":15},{"key":"reps","value":15}]},
                {"type":"ADD_LOG","ref":"$antibiotic","slot":"08:00"}]}""",
                InferenceSource.ON_DEVICE
            )
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        milo.consent = CloudConsent.NEVER

        val turn = milo.send("Spent $15 on lunch, Lat Pulldown 10kg×12, 10kg×15, 15kg×15, and took my 8am antibiotic.")

        // The router, then the log prompt: both on the device, only the second asks for JSON.
        assertEquals(listOf(InferenceMode.ONLY_ON_DEVICE, InferenceMode.ONLY_ON_DEVICE), bridge.requests.map { it.mode })
        assertEquals(listOf(true, false), bridge.requests.map { it.plainText })
        assertEquals("⚡ On-device · Apple Intelligence", turn.badge?.label)
        assertEquals(5, turn.applied.size)
        assertTrue(turn.pending.isEmpty() && turn.rejected.isEmpty())
        assertTrue(turn.estimatedPromptTokens <= 2500)

        val evaluator = store.evaluator()
        assertEquals(PeriodStatus.ON_TRACK, evaluator.evaluate("seed-budget-food", today).status)
        assertEquals(241.5, evaluator.evaluate("seed-budget-food", today).remaining)
        assertEquals(PeriodStatus.COMPLETED, evaluator.evaluate("seed-gym-lat-pulldown", today).status)
        assertEquals(PeriodStatus.COMPLETED, evaluator.evaluate("seed-gym-pull", today).status)
        assertEquals(1.0, evaluator.evaluate("seed-meds-antibiotic", today).currentValue)
        assertTrue(store.logsFor("seed-meds-antibiotic").single().slot == "08:00")

        // One undo reverts the whole utterance.
        assertEquals(turn.undoBatchId, milo.undo()?.id)
        assertEquals(256.5, store.evaluator().evaluate("seed-budget-food", today).remaining)
        assertEquals(PeriodStatus.IN_PROGRESS, store.evaluator().evaluate("seed-gym-lat-pulldown", today).status)
    }

    @Test
    fun milo_blankOrDefaultCloudThinking_leavesItToTheModel() = runTest {
        val bridge = FakeBridge {
            InferenceResult("""{"reply":"Here is a plan.","actions":[]}""", InferenceSource.IN_CLOUD)
        }
        val milo = Milo(seededStore(), bridge, Platform.WEB, now = { now }, timeZone = UTC)
        milo.consent = CloudConsent.ALWAYS
        for (setting in listOf("", "DEFAULT", " low ")) {
            milo.config = milo.config.copy(cloudThinking = setting)
            milo.send("Build me a reading plan", deep = true)
        }
        // Blank and DEFAULT send no level, so the model uses its own; a real level still goes through.
        assertEquals(listOf<String?>(null, null, "LOW"), bridge.requests.map { it.thinking })
    }

    @Test
    fun milo_planBuilder_isGatedPreviewedAndFallsBackOnRateLimit() = runTest {
        val store = seededStore()
        val bridge = FakeBridge { request ->
            if (request.cloudModel == "gemini-4-hydrogen") throw InferenceException(InferenceException.Kind.RATE_LIMITED, "429")
            InferenceResult(
                """{"reply":"Here is a 2-phase plan.","actions":[
                {"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Spanish B1","trackingMode":"REACH_TARGET","targetValue":5,"unit":"lessons","recurrenceType":"WEEKLY","durationDays":56}},
                {"type":"CREATE_TARGET","draft":{"ref":"n2","parentRef":"n1","title":"Basics","trackingMode":"REACH_TARGET","targetValue":1,"unit":"lessons","recurrenceType":"DAILY","durationDays":28}}]}""",
                InferenceSource.IN_CLOUD
            )
        }
        val milo = Milo(store, bridge, Platform.WEB, now = { now }, timeZone = UTC)

        // Consent still ASK: nothing is sent.
        val asked = milo.send("Build me a Spanish plan", deep = true)
        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, asked.blocked)
        milo.consent = CloudConsent.NEVER
        assertEquals(RouteBlock.CLOUD_DISABLED, milo.send("Build me a Spanish plan", deep = true).blocked)
        milo.consent = CloudConsent.ALWAYS
        milo.online = false
        assertEquals("Plan Builder requires an internet connection.", milo.send("Build me a Spanish plan", deep = true).reply)
        assertTrue(bridge.requests.isEmpty())

        milo.online = true
        val before = store.targets().size
        val turn = milo.send("Build me a Spanish plan", deep = true)
        assertEquals(listOf("gemini-4-hydrogen", "gemini-3.5-flash-lite"), bridge.requests.map { it.cloudModel })
        // The stand-in after a rate limit runs at its own default thinking.
        assertEquals(listOf<String?>("MEDIUM", null), bridge.requests.map { it.thinking })
        assertTrue(bridge.requests.all { it.mode == InferenceMode.ONLY_IN_CLOUD })
        assertEquals("☁️ Cloud · deep", turn.badge?.label)
        assertTrue(turn.applied.isEmpty())
        assertEquals(2, turn.pending.size)
        assertEquals(before, store.targets().size)

        assertNotNull(milo.confirm(turn.pending))
        assertEquals(before + 2, store.targets().size)
    }

    @Test
    fun milo_reportsCloudFallback_andOnDeviceUnavailable() = runTest {
        val store = seededStore()
        val cloud = FakeBridge { request ->
            InferenceResult(if (isRouter(request)) "ASK" else "Food & Dining is within its limit.", InferenceSource.IN_CLOUD)
        }
        val milo = Milo(store, cloud, Platform.ANDROID, now = { now }, timeZone = UTC)
        milo.consent = CloudConsent.ALWAYS
        val turn = milo.send("How much is left in Food?")
        // Both calls of the on-device pipeline may fall back to the cloud; the badge says where it ran.
        assertEquals(listOf(InferenceMode.PREFER_ON_DEVICE, InferenceMode.PREFER_ON_DEVICE), cloud.requests.map { it.mode })
        assertEquals("☁️ Cloud · fallback", turn.badge?.label)
        assertNull(turn.undoBatchId)

        val none = FakeBridge { throw InferenceException(InferenceException.Kind.ON_DEVICE_UNAVAILABLE, "no model") }
        val locked = Milo(store, none, Platform.WEB, now = { now }, timeZone = UTC)
        locked.consent = CloudConsent.NEVER
        val failed = locked.send("Spent 15 on lunch")
        assertNull(failed.badge)
        assertEquals("no model", failed.error)
        assertTrue(failed.reply.contains("nothing left your device"))
    }

    @Test
    fun timeZoneIsOnlyUsedForToday() {
        // 23:30 UTC on Nov 30 is already Dec 1 in Kolkata.
        val store = seededStore()
        val late = today.atTime(23, 30).toInstant(UTC)
        val executor = ActionExecutor(store)
        val kolkata = TimeZone.of("Asia/Kolkata")
        val ctx = ExecContext(date("2026-12-01"), late, timeZone = kolkata)
        val plan = executor.plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "seed-budget-food", value = 5.0)), ctx)
        assertEquals(date("2026-12-01"), plan.auto.single().logWrites.single().localDate)
        assertEquals(log("seed-budget-food", "2026-12-01").localDate, plan.auto.single().logWrites.single().localDate)
    }

    @Test
    fun schemaLimitsTargetRefsToListedAliases() {
        val schema = AiSchema.forAliases(listOf("t1", "t2"))
        val root = kotlinx.serialization.json.Json.parseToJsonElement(schema) as kotlinx.serialization.json.JsonObject
        // "mood" (Milo's emotion, optional) comes after "reply" so the tuned order before it is unchanged.
        assertEquals(listOf("mentions", "actions", "reply", "mood"), (root["properties"] as kotlinx.serialization.json.JsonObject).keys.toList())
        assertEquals(listOf("mentions", "actions", "reply"), (root["required"] as kotlinx.serialization.json.JsonArray).map { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals(4, Regex("\"additionalProperties\":false").findAll(schema).count())
        assertTrue(schema.contains("\"ref\":{\"type\":\"string\",\"enum\":[\"t1\",\"t2\",\"n1\""))
        assertTrue(schema.contains("\"parentRef\":{\"type\":\"string\",\"enum\":[\"t1\""))
        assertTrue(!schema.contains("latest"))
    }

    @Test
    fun parser_acceptsMetricsWrittenAsAnObject() {
        val parsed = AiResponseParser.parse(
            """{"reply":"ok","actions":[
                {"type":"ADD_LOG","ref":"a","metrics":{"key":"reps","value":12}},
                {"type":"ADD_LOG","ref":"b","metrics":{"weight_kg":40,"reps":12}}]}"""
        )
        assertEquals(0, parsed.droppedActions)
        assertEquals(listOf(Metric("reps", 12.0)), parsed.response.actions[0].metrics)
        assertEquals(listOf(Metric("weight_kg", 40.0), Metric("reps", 12.0)), parsed.response.actions[1].metrics)
    }

    @Test
    fun milo_changingADraftPlan_keepsItsSubPartsAndAddsTheNewOne() = runTest {
        val store = seededStore()
        var call = 0
        val bridge = FakeBridge { request ->
            call++
            if (call == 1) {
                InferenceResult(
                    """{"reply":"Here is a plan.","actions":[
                    {"type":"CREATE_TARGET","draft":{"ref":"n1","title":"Home Reset","recurrenceType":"WEEKLY"}},
                    {"type":"CREATE_TARGET","draft":{"ref":"n2","parentRef":"n1","title":"Kitchen","recurrenceType":"INHERIT"}},
                    {"type":"CREATE_TARGET","draft":{"ref":"n3","parentRef":"n2","title":"Wipe counters","recurrenceType":"INHERIT"}},
                    {"type":"CREATE_TARGET","draft":{"ref":"n4","parentRef":"n1","title":"Bathroom","recurrenceType":"INHERIT"}},
                    {"type":"CREATE_TARGET","draft":{"ref":"n5","parentRef":"n4","title":"Scrub sink","recurrenceType":"INHERIT"}}]}""",
                    InferenceSource.IN_CLOUD
                )
            } else {
                // The follow-up sees the draft tree and its aliases, and is told to return only changes.
                assertTrue("Draft plan, not saved yet" in request.prompt)
                assertTrue("wipe_counters | Wipe counters (in Kitchen)" in request.prompt)
                assertTrue("Return ONLY the changes" in request.prompt)
                InferenceResult(
                    """{"reply":"Added Laundry.","actions":[
                    {"type":"CREATE_TARGET","draft":{"ref":"n1","parentRef":"home_reset","title":"Laundry","recurrenceType":"INHERIT"}},
                    {"type":"DELETE_TARGET","ref":"scrub_sink"}]}""",
                    InferenceSource.IN_CLOUD
                )
            }
        }
        val milo = Milo(store, bridge, Platform.WEB, now = { now }, timeZone = UTC)
        milo.consent = CloudConsent.ALWAYS

        val first = milo.send("Build me a home cleaning plan", deep = true)
        assertEquals(5, first.pending.size)
        val before = store.targets().size

        val second = milo.send("Add laundry and drop the sink scrubbing", deep = true, revising = first.pending)
        assertTrue(second.applied.isEmpty())
        assertEquals(before, store.targets().size)
        // The build and the change both go to the one cloud model, at medium thinking.
        assertEquals(listOf("gemini-4-hydrogen", "gemini-4-hydrogen"), bridge.requests.map { it.cloudModel })
        assertEquals(listOf<String?>("MEDIUM", "MEDIUM"), bridge.requests.map { it.thinking })
        val titles = second.pending.flatMap { it.targetWrites }.map { it.title }
        assertEquals(listOf("Home Reset", "Kitchen", "Wipe counters", "Bathroom", "Laundry"), titles)

        // Confirming the revised plan writes exactly that tree, with the sub-part still in place.
        assertNotNull(milo.confirm(second.pending))
        val root = store.targets().single { it.title == "Home Reset" }
        assertEquals(listOf("Kitchen", "Bathroom", "Laundry"), store.childrenOf(root.id).map { it.title })
        val kitchen = store.targets().single { it.title == "Kitchen" }
        assertEquals(listOf("Wipe counters"), store.childrenOf(kitchen.id).map { it.title })
        assertTrue(store.targets().none { it.title == "Scrub sink" })
        assertEquals(before + 5, store.targets().size)
    }

    @Test
    fun milo_addsASubtaskUnderAPartThatIsNotDueToday() = runTest {
        val store = seededStore()
        // "Sliding Window" is a later phase of the DSA plan: not due today, two levels down is fine.
        val bridge = FakeBridge { request ->
            if (isRouter(request)) return@FakeBridge InferenceResult("NEW", InferenceSource.ON_DEVICE)
            assertTrue("sliding_window | Sliding Window (in DSA Interview Plan)" in request.prompt)
            InferenceResult(
                """{"mentions":["add a subtask"],"actions":[
                {"type":"CREATE_TARGET","draft":{"ref":"n1","parentRef":"sliding_window","title":"Longest Substring","recurrenceType":"INHERIT"}},
                {"type":"CREATE_TARGET","draft":{"ref":"n2","parentRef":"n1","title":"Brute force first","recurrenceType":"INHERIT"}}],"reply":"Added."}""",
                InferenceSource.ON_DEVICE
            )
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("Add a subtask Longest Substring under Sliding Window, with a step Brute force first")
        assertTrue(turn.rejected.isEmpty())
        assertNotNull(milo.confirm(turn.pending))
        val added = store.targets().single { it.title == "Longest Substring" }
        assertEquals("seed-dsa-sliding-window", added.parentId)
        assertEquals(listOf("Brute force first"), store.childrenOf(added.id).map { it.title })
    }

    @Test
    fun milo_keepsItsConversationsOnTheDevice_andNeverSyncsThem() = runTest {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        val bridge = FakeBridge { request -> InferenceResult(if (isRouter(request)) "ASK" else "You are on track.", InferenceSource.ON_DEVICE) }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)

        val turn = milo.send("How much is left in Food?")
        val kept = store.chatHistory("global").single()
        assertEquals(turn.historyId, kept.id)
        assertEquals("How much is left in Food?", kept.message)
        assertEquals("You are on track.", kept.reply)
        assertEquals("On-device · Apple Intelligence", kept.model)

        // It survives a restart, and a new Milo picks the earlier exchange up as context.
        val reopened = LocalStore(storage)
        assertEquals(1, reopened.chatHistory().size)
        // A change takes the earlier exchange along as context (a question or chat needs none).
        val second = FakeBridge { request ->
            if (isRouter(request)) return@FakeBridge InferenceResult("EDIT", InferenceSource.ON_DEVICE)
            assertTrue("The user said \"How much is left in Food?\"" in request.prompt)
            InferenceResult("""{"mentions":[],"actions":[],"reply":"Still on track."}""", InferenceSource.ON_DEVICE)
        }
        Milo(reopened, second, Platform.IOS, now = { now }, timeZone = UTC).send("And now?")
        assertEquals(2, reopened.chatHistory("global").size)

        // Nothing about it is in what gets uploaded, and signing out removes it.
        val upload = reopened.pendingSync("device")
        assertTrue(upload.targets.none { "How much is left in Food" in it.toString() } && upload.logs.none { "How much is left in Food" in it.toString() })
        reopened.setChatOutcome(turn.historyId!!, com.olyxit.mellow.shared.store.ChatOutcome.UNDONE)
        assertEquals(com.olyxit.mellow.shared.store.ChatOutcome.UNDONE, reopened.chatHistory().first().outcome)
        reopened.clearForFreshPull()
        assertTrue(reopened.chatHistory().isEmpty())
    }

    // ------------------------------------------------------------------ review questions

    @Test
    fun reviewQuestion_isToldApartFromQuestionsAndLogs() {
        listOf(
            "How am I doing?", "how’s it going with Vitamin D", "What do you notice?", "Any suggestions?",
            "How can I improve?", "Why do I keep missing Vitamin D?", "Review my week", "Suggest an improvement",
            "How am I doing on this?", "am I on track", "Any patterns in my sleep?",
            // From a real transcript, loose grammar included.
            "Hey Milo tell me your findings", "What do you notice?", "How was my week", "What productive my week was",
            "what did you find", "How productive was I", "summary please", "summarise my month", "give me a report",
            "any insights", "overview", "can u tell me ur findings"
        ).forEach { assertTrue(ReviewQuestion.matches(it), it) }
        listOf("Can u tell my logs", "show my logs", "what did I log today", "recent logs", "What have I logged this week")
            .forEach { assertNotNull(ReviewQuestion.logsRequest(it), it); assertFalse(ReviewQuestion.matches(it), it) }
        assertEquals(LogRange.TODAY, ReviewQuestion.logsRequest("what did I log today"))
        assertEquals(LogRange.WEEK, ReviewQuestion.logsRequest("What have I logged this week"))
        assertEquals(LogRange.RECENT, ReviewQuestion.logsRequest("Can u tell my logs"))
        assertNull(ReviewQuestion.logsRequest("Log 3 pages"))
        assertNull(ReviewQuestion.logsRequest("Delete my last log"))
        assertEquals(FollowUp.MORE, ReviewQuestion.followUp("Can u give me more details"))
        assertEquals(FollowUp.MORE, ReviewQuestion.followUp("tell me more"))
        assertEquals(FollowUp.MORE, ReviewQuestion.followUp("what else?"))
        assertEquals(FollowUp.ALL, ReviewQuestion.followUp("Every task"))
        assertEquals(FollowUp.ALL, ReviewQuestion.followUp("all of them"))
        assertNull(ReviewQuestion.followUp("Spent 15 on lunch"))
        assertNull(ReviewQuestion.followUp("What is due today?"))
        listOf(
            "What is due today?", "Spent 15 on lunch", "Log 3 pages", "Add a note: improve the form",
            "Build me a plan to improve my running", "Did 8 reps of bench at 60 kg", "Move Vitamin D to tomorrow", "hi", ""
        ).forEach { assertFalse(ReviewQuestion.matches(it), it) }
    }

    @Test
    fun milo_cloudReview_putsFindingsInThePromptAndReturnsThem() = runTest {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        val bridge = FakeBridge { request ->
            // A grounded reply: it quotes a number from the first finding.
            val first = request.prompt.substringAfter("FINDINGS (most useful first):\n- ").substringBefore('\n')
            val number = Regex("\\d+").findAll(first).map { it.value }.first { it.length >= 2 }
            InferenceResult("""{"mentions":[],"actions":[],"reply":"About that: $number."}""", InferenceSource.IN_CLOUD)
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        milo.modelChoice = ModelChoice.CLOUD

        val turn = milo.send("How am I doing?")
        val prompt = bridge.requests.single().prompt
        assertEquals(InferenceMode.ONLY_IN_CLOUD, bridge.requests.single().mode)
        assertTrue("Answer only from FINDINGS" in prompt)
        assertTrue(turn.findings.isNotEmpty())
        assertTrue(prompt.contains(turn.findings.first().fact))
        assertTrue(turn.reply.startsWith("About that: "))
        assertEquals("☁️ Cloud", turn.badge?.label)
        assertFalse(turn.answeredLocally)

        // The findings are kept with the exchange and survive a restart.
        val kept = LocalStore(storage).chatHistory("global").single()
        assertEquals(turn.findings, kept.findings)
        assertEquals(LookBackKind.REVIEW, kept.lookBack)
    }

    @Test
    fun milo_cloudReviewThatQuotesNothing_isSetAside() = runTest {
        val store = seededStore()
        val bridge = FakeBridge {
            InferenceResult("""{"mentions":[],"actions":[],"reply":"Your week is steady. Daily Steps and Monthly Budget are both progressing well."}""", InferenceSource.IN_CLOUD)
        }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        milo.modelChoice = ModelChoice.CLOUD
        val turn = milo.send("How was my week")
        assertEquals(1, bridge.requests.size)
        assertEquals(Milo.composeReview(turn.findings), turn.reply)
        assertNull(turn.badge)
        assertEquals(Milo.SET_ASIDE_NOTE, turn.localNote)
        assertEquals(Milo.SET_ASIDE_LABEL, store.chatHistory("global").single().model)
    }

    @Test
    fun reviewGuard_needsANumberFromTheFindings() {
        val findings = listOf(
            com.olyxit.mellow.shared.engine.Finding(
                com.olyxit.mellow.shared.engine.FindingKind.FOLLOW_THROUGH, "x",
                "Daily Steps: done 4 of the 6 days it was due since the first reading."
            ),
            com.olyxit.mellow.shared.engine.Finding(
                com.olyxit.mellow.shared.engine.FindingKind.QUIET, "y",
                "Nothing has been logged for Leg Day in 21 days; it was due 3 times in that stretch."
            )
        )
        val titles = listOf("Daily Steps", "Leg Day")
        assertTrue(ReviewGuard.grounded("Leg Day has been quiet for 21 days.", findings, titles))
        assertTrue(ReviewGuard.grounded("Steps were done 4 of 6 days.", findings, titles))
        assertFalse(ReviewGuard.grounded("Progress is steady. Two targets are still at the start.", findings, titles))
        assertFalse(ReviewGuard.grounded("Daily Steps is progressing well.", findings, titles))
        assertFalse(ReviewGuard.grounded("", findings, titles))
    }

    @Test
    fun milo_loggingMessage_getsNoFindings() = runTest {
        val store = seededStore()
        val bridge = FakeBridge { InferenceResult("""{"mentions":[],"actions":[],"reply":"Nothing to log."}""", InferenceSource.ON_DEVICE) }
        val milo = Milo(store, bridge, Platform.IOS, now = { now }, timeZone = UTC)
        val turn = milo.send("Spent 15 on lunch")
        assertTrue(bridge.requests.none { "FINDINGS" in it.prompt })
        assertTrue(turn.findings.isEmpty())
        milo.send("What is due today?")
        assertTrue(bridge.requests.none { "FINDINGS" in it.prompt })
    }

    @Test
    fun milo_reviewWithoutAModel_answersFromFindingsOnTheDevice() = runTest {
        val store = seededStore()
        val none = FakeBridge { throw InferenceException(InferenceException.Kind.ON_DEVICE_UNAVAILABLE, "no model") }
        val milo = Milo(store, none, Platform.ANDROID, now = { now }, timeZone = UTC)

        val turn = milo.send("What do you notice?")
        assertTrue(turn.answeredLocally)
        assertNull(turn.badge)
        assertNull(turn.error)
        assertTrue(turn.findings.isNotEmpty())
        assertEquals(Milo.composeReview(turn.findings), turn.reply)
        assertTrue(turn.reply.startsWith(turn.findings.first { it.kind != com.olyxit.mellow.shared.engine.FindingKind.SNAPSHOT }.fact))
        assertFalse('!' in turn.reply)
        assertEquals(Milo.LOCAL_LABEL, store.chatHistory("global").single().model)

        // Anything else still says the model is unavailable.
        assertTrue(milo.send("Spent 15 on lunch").reply.contains("nothing left your device"))
    }

    @Test
    fun milo_suggestedChange_goesThroughConfirmAndUndo() {
        val store = seededStore()
        val milo = Milo(store, FakeBridge { error("not called") }, Platform.IOS, now = { now }, timeZone = UTC)
        val change = com.olyxit.mellow.shared.engine.SuggestedChange(
            com.olyxit.mellow.shared.engine.ChangeKind.REMINDER_TIMES, "seed-meds-vitamin-d", "Move the reminder to 19:00",
            reminderTimes = listOf("19:00")
        )
        val turn = milo.proposeChange(change, threadTargetId = "seed-meds-vitamin-d")
        assertEquals(1, turn.pending.size)
        assertEquals(listOf("09:00"), store.target("seed-meds-vitamin-d")!!.reminderTimes)

        val batch = assertNotNull(milo.confirm(turn.pending))
        assertEquals(listOf("19:00"), store.target("seed-meds-vitamin-d")!!.reminderTimes)
        milo.undo(batch.id)
        assertEquals(listOf("09:00"), store.target("seed-meds-vitamin-d")!!.reminderTimes)
        assertEquals("Move the reminder to 19:00", store.chatHistory("target:seed-meds-vitamin-d").single().message)

        val pause = milo.proposeChange(change.copy(kind = com.olyxit.mellow.shared.engine.ChangeKind.PAUSE, label = "Pause it"))
        assertNotNull(milo.confirm(pause.pending))
        assertEquals(TargetStatus.PAUSED, store.target("seed-meds-vitamin-d")!!.status)
    }

    @Test
    fun seededData_reviewFindingsReadCalmly() {
        val store = seededStore()
        val found = com.olyxit.mellow.shared.engine.InsightEngine.overall(store.evaluator(), today, UTC, limit = 20)
        assertTrue(found.isNotEmpty())
        assertTrue(found.none { '!' in it.fact || '!' in (it.suggestion ?: "") })
    }

    // ------------------------------------------------------------------ the iPhone transcript

    @Test
    fun transcript_onDeviceLookBacks_neverCallTheModel_andFollowUpsCarryTheThread() = runTest {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        val device = FakeBridge { error("an on-device review must not reach the model") }
        val milo = Milo(store, device, Platform.IOS, now = { now }, timeZone = UTC)

        // 1, 2 and 4: answered from the findings on the device, the model never asked.
        for (message in listOf("Hey Milo tell me your findings", "What do you notice?", "How was my week")) {
            val turn = milo.send(message)
            assertTrue(turn.answeredLocally, message)
            assertNull(turn.badge, message)
            assertEquals(Milo.LOCAL_NOTE, turn.localNote, message)
            assertTrue(turn.findings.isNotEmpty(), message)
            assertEquals(Milo.composeReview(turn.findings), turn.reply, message)
            assertFalse("steady" in turn.reply || "No findings" in turn.reply, message)
        }

        // 3: the logs, read back from the store.
        val logs = milo.send("Can u tell my logs")
        assertEquals(LookBackKind.LOGS, logs.lookBack)
        assertEquals(10, logs.logs.size)
        assertTrue(logs.reply.startsWith("Your 10 most recent logs, across "), logs.reply)
        assertTrue(logs.logs.zipWithNext().all { (a, b) -> a.date >= b.date })
        assertTrue(device.requests.isEmpty())

        // 5: the cloud words a review, grounded in a finding.
        milo.modelChoice = ModelChoice.CLOUD
        val cloud = FakeBridge { request ->
            val first = request.prompt.substringAfter("FINDINGS (most useful first):\n- ").substringBefore('\n')
            InferenceResult("""{"mentions":[],"actions":[],"reply":"${first.replace("\"", "")}"}""", InferenceSource.IN_CLOUD)
        }
        val cloudMilo = Milo(store, cloud, Platform.IOS, now = { now }, timeZone = UTC).also { it.modelChoice = ModelChoice.CLOUD }
        val productive = cloudMilo.send("What productive my week was")
        assertEquals(1, cloud.requests.size)
        assertFalse(productive.answeredLocally)
        assertNotNull(productive.badge)

        // 6: "more details" carries on from it, here, without asking anyone to clarify.
        val more = cloudMilo.send("Can u give me more details")
        assertEquals(1, cloud.requests.size)
        assertTrue(more.answeredLocally)
        assertEquals(LookBackKind.REVIEW, more.lookBack)
        assertTrue(more.findings.isNotEmpty())
        assertTrue(more.findings.none { f -> productive.findings.any { it.fact == f.fact } })

        // 7: "every task" is a line on each tracked item, made here.
        val every = cloudMilo.send("Every task")
        assertEquals(1, cloud.requests.size)
        assertEquals(LookBackKind.RUNDOWN, every.lookBack)
        assertTrue(every.findings.size in 1..8)
        assertTrue(every.reply.startsWith("A line on "), every.reply)

        // After a restart the thread is still there: "more" continues the rundown.
        val reopened = LocalStore(storage)
        val again = Milo(reopened, FakeBridge { error("not called") }, Platform.IOS, now = { now }, timeZone = UTC)
        val rest = again.send("more")
        assertEquals(LookBackKind.RUNDOWN, rest.lookBack)
        assertTrue(rest.findings.none { f -> every.findings.any { it.fact == f.fact } })

        // Naming a task right after a look-back looks at that task.
        val named = again.send("Vitamin D")
        assertEquals(LookBackKind.REVIEW, named.lookBack)
        assertTrue(named.findings.isNotEmpty() && named.findings.all { it.targetId == "seed-meds-vitamin-d" })
        assertEquals("seed-meds-vitamin-d", reopened.chatHistory("global").last().focusTargetId)
    }

    @Test
    fun logsAnswer_isHonestWhenThereAreNone_andKeptInTheHistory() = runTest {
        val store = LocalStore()
        val milo = Milo(store, FakeBridge { error("not called") }, Platform.ANDROID, now = { now }, timeZone = UTC)
        assertEquals("Nothing was logged yesterday.", milo.send("what did I log yesterday").reply)

        val seeded = seededStore()
        val m = Milo(seeded, FakeBridge { error("not called") }, Platform.ANDROID, now = { now }, timeZone = UTC)
        val today = m.send("what did I log today")
        assertTrue(today.logs.isNotEmpty() && today.logs.all { it.date == this@AiLayerTest.today })
        assertTrue(Regex("^\\d+ logs today, across 2 items: ").containsMatchIn(today.reply), today.reply)
        assertEquals(today.logs, seeded.chatHistory("global").single().logs)
        // "More" after a logs answer shows the earlier ones.
        val recent = m.send("show my logs")
        val earlier = m.send("more")
        assertEquals(LookBackKind.LOGS, earlier.lookBack)
        assertTrue(earlier.logs.isNotEmpty())
        assertTrue(earlier.logs.none { it in recent.logs })
        assertTrue(earlier.logs.first().date <= recent.logs.last().date)
        assertTrue(earlier.reply.contains(" before those, "), earlier.reply)
    }

    @Test
    fun aSlowOrDroppedCloudReplyIsNamedAsSuch() {
        val busy = "The cloud model is busy and didn't answer in time. Nothing was changed. Try again in a moment."
        assertEquals(busy, Milo.failureReply("[original: beyond::dependency::DEADLINE_EXCEEDED] Request deadline exceeded before prefill finished."))
        assertEquals(busy, Milo.failureReply("The model did not answer within 180 seconds."))
        assertEquals(busy, Milo.failureReply("Load failed"))
        val other = "Milo couldn't get an answer just now. Nothing was changed. Try again in a moment."
        assertEquals(other, Milo.failureReply("Unknown error"))
        assertEquals(other, Milo.failureReply(null))
    }

    @Test
    fun undo_leavesARowAloneWhenItWasChangedSince() {
        val store = LocalStore()
        store.upsertTargets(listOf(target("steps", "2026-11-01"), target("video", "2026-11-01")))
        val executor = ActionExecutor(store)
        val ctx = ExecContext(today, now, timeZone = UTC)
        val plan = executor.plan(
            listOf(
                AiActionDto(AiActionType.UPDATE_TARGET, ref = "steps", draft = TargetDraft(title = "Steps by Milo")),
                AiActionDto(AiActionType.UPDATE_TARGET, ref = "video", draft = TargetDraft(title = "Video by Milo")),
                AiActionDto(AiActionType.ADD_LOG, ref = "video")
            ),
            ctx
        )
        executor.apply(plan.pending + plan.auto, now)
        assertEquals(1, store.logs().size)

        // The user then renames one of them by hand.
        val later = today.atTime(11, 0).toInstant(UTC)
        store.upsertTarget(store.target("steps")!!.copy(title = "Steps by hand", updatedAt = later))

        val undone = assertNotNull(executor.undo(today.atTime(11, 5).toInstant(UTC)))
        assertEquals("Steps by hand", store.target("steps")?.title)
        assertEquals("video", store.target("video")?.title)
        assertTrue(store.logs().isEmpty())
        assertEquals(listOf("Steps by hand"), undone.leftAsIs)
        assertEquals("Steps by hand changed since, left as it is.", undone.leftAsIsNote)
        assertTrue(store.undoJournal().isEmpty())
    }

    @Test
    fun undo_ofTwoChangesToTheSameRowStillGoesAllTheWayBack() {
        val store = LocalStore()
        store.upsertTarget(target("steps", "2026-11-01"))
        val executor = ActionExecutor(store)
        fun rename(title: String, at: kotlin.time.Instant) {
            val plan = executor.plan(listOf(AiActionDto(AiActionType.UPDATE_TARGET, ref = "steps", draft = TargetDraft(title = title))), ExecContext(today, at, timeZone = UTC))
            executor.apply(plan.pending, at)
        }
        rename("First", today.atTime(10, 0).toInstant(UTC))
        rename("Second", today.atTime(10, 1).toInstant(UTC))

        assertTrue(assertNotNull(executor.undo(today.atTime(10, 2).toInstant(UTC))).leftAsIs.isEmpty())
        assertEquals("First", store.target("steps")?.title)
        assertNull(assertNotNull(executor.undo(today.atTime(10, 3).toInstant(UTC))).leftAsIsNote)
        assertEquals("steps", store.target("steps")?.title)
    }

    @Test
    fun executor_aLogOnANewTaskWaitsWithIt_howeverTheTaskIsNamed() {
        val store = LocalStore()
        val executor = ActionExecutor(store)
        val plan = executor.plan(
            listOf(
                AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(ref = "n1", title = "Home Reset")),
                AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(ref = "n2", title = "Laundry")),
                // The model names the new task by its title instead of its draft ref.
                AiActionDto(AiActionType.ADD_LOG, ref = "Laundry")
            ),
            ExecContext(today, now, timeZone = UTC)
        )
        assertTrue(plan.auto.isEmpty())
        assertEquals(listOf(RiskTier.PREVIEW, RiskTier.PREVIEW, RiskTier.PREVIEW), plan.pending.map { it.tier })
    }
}
