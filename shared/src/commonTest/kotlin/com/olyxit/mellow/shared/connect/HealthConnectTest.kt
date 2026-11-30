package com.olyxit.mellow.shared.connect

import com.olyxit.mellow.shared.ai.ActionExecutor
import com.olyxit.mellow.shared.ai.AiActionDto
import com.olyxit.mellow.shared.ai.AiActionType
import com.olyxit.mellow.shared.ai.AiResponseParser
import com.olyxit.mellow.shared.ai.AiSchema
import com.olyxit.mellow.shared.ai.ExecContext
import com.olyxit.mellow.shared.ai.PromptBuilder
import com.olyxit.mellow.shared.ai.PromptRequest
import com.olyxit.mellow.shared.ai.RiskTier
import com.olyxit.mellow.shared.ai.TargetDraft
import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.TargetValidator
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant

class HealthConnectTest {

    private val today = date("2026-11-30")
    private val now = today.atTime(10, 30).toInstant(UTC)
    private val ctx = ExecContext(today, now, timeZone = UTC)

    // ------------------------------------------------------------------ measure table

    @Test
    fun everyMeasureIsValidForEachModeItOffers() {
        val sources = HealthMeasures.all.map { it.source }
        assertEquals(sources.size, sources.toSet().size, "one row per source")
        assertFalse(DataSource.MANUAL in sources)
        for (measure in HealthMeasures.all) {
            assertTrue(measure.modes.isNotEmpty(), measure.label)
            assertTrue(measure.unit.isNotBlank() && measure.label.isNotBlank())
            for (mode in measure.modes) {
                val bound = HealthMeasures.bind(target("t", "2026-11-01", mode = mode, value = 5.0, type = RecurrenceType.DAILY), measure.source)
                assertEquals(measure.aggregation, bound.aggregation)
                assertEquals(measure.unit, bound.unit)
                assertEquals(emptyList(), TargetValidator.validate(bound, mapOf("t" to bound)), "${measure.label} with $mode")
            }
            // A tick cannot be filled from a number.
            val tick = HealthMeasures.bind(target("t", "2026-11-01", type = RecurrenceType.DAILY), measure.source)
            assertTrue(TargetValidator.validate(tick, mapOf("t" to tick)).isNotEmpty())
        }
        // Hourly buckets only make sense summed.
        HealthMeasures.all.filter { it.hourly }.forEach { assertEquals(Aggregation.SUM, it.aggregation) }
    }

    @Test
    fun parseAcceptsMeasuresAndManualOnly() {
        assertNull(HealthMeasures.parse(null).getOrThrow())
        assertNull(HealthMeasures.parse(" ").getOrThrow())
        assertEquals(DataSource.MANUAL, HealthMeasures.parse("manual").getOrThrow())
        assertEquals(DataSource.HEALTH_STEPS, HealthMeasures.parse("health_steps").getOrThrow())
        assertTrue(HealthMeasures.parse("HEALTH_WATER").isFailure) // a DataSource, but not readable yet
        assertTrue(HealthMeasures.parse("FITBIT").isFailure)
    }

    @Test
    fun unbindingKeepsUnitAggregationAndLogs() {
        val bound = HealthMeasures.bind(target("w", "2026-11-01", mode = TrackingMode.REACH_DOWN_TO, value = 70.0), DataSource.HEALTH_WEIGHT)
        val manual = HealthMeasures.bind(bound, DataSource.MANUAL)
        assertEquals(DataSource.MANUAL, manual.dataSource)
        assertEquals("kg", manual.unit)
        assertEquals(Aggregation.LATEST, manual.aggregation)
    }

    // ------------------------------------------------------------------ Milo drafts

    @Test
    fun miloCreatesADailyStepsTaskBoundToHealth() {
        // What the model returns for "Track my steps, 10,000 a day".
        val parsed = AiResponseParser.parse(
            """{"mentions":["track my steps"],"actions":[{"type":"CREATE_TARGET","draft":{"title":"Daily steps",
               "trackingMode":"REACH_TARGET","targetValue":10000,"recurrenceType":"DAILY","dataSource":"HEALTH_STEPS"}}],"reply":"Done."}"""
        ).response
        val store = LocalStore()
        val plan = ActionExecutor(store).plan(parsed.actions, ctx)
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        val created = plan.auto.single().targetWrites.single()
        assertEquals(DataSource.HEALTH_STEPS, created.dataSource)
        assertEquals(TrackingMode.REACH_TARGET, created.trackingMode)
        assertEquals(RecurrenceType.DAILY, created.recurrence.type)
        assertEquals(10000.0, created.targetValue)
        assertEquals("steps", created.unit)
        assertEquals(Aggregation.SUM, created.aggregation)
    }

    @Test
    fun miloTakesTheMeasuresUnitAndAggregationOverTheDrafts() {
        val action = AiActionDto(
            AiActionType.CREATE_TARGET,
            draft = TargetDraft(title = "Weight", targetValue = 70.0, unit = "pounds", aggregation = Aggregation.SUM, dataSource = "HEALTH_WEIGHT")
        )
        val created = ActionExecutor(LocalStore()).plan(listOf(action), ctx).auto.single().targetWrites.single()
        assertEquals(TrackingMode.REACH_DOWN_TO, created.trackingMode) // the measure's default mode
        assertEquals("kg", created.unit)
        assertEquals(Aggregation.LATEST, created.aggregation)
    }

    @Test
    fun miloRejectsUnknownSourcesAndModesAMeasureCannotFill() {
        val executor = ActionExecutor(LocalStore())
        val unknown = AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(title = "Water", targetValue = 2.0, dataSource = "HEALTH_WATER"))
        val tick = AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(title = "Walk", trackingMode = TrackingMode.CHECKLIST, dataSource = "HEALTH_STEPS"))
        val down = AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(title = "Fewer steps", trackingMode = TrackingMode.REACH_DOWN_TO, targetValue = 5.0, dataSource = "HEALTH_STEPS"))
        val plan = executor.plan(listOf(unknown, tick, down), ctx)
        assertEquals(3, plan.rejected.size)
        assertTrue(plan.auto.isEmpty() && plan.pending.isEmpty())
    }

    @Test
    fun miloIgnoresASourceWhereHealthCannotBeRead() {
        val action = AiActionDto(AiActionType.CREATE_TARGET, draft = TargetDraft(title = "Steps", trackingMode = TrackingMode.REACH_TARGET, targetValue = 8000.0, dataSource = "HEALTH_STEPS"))
        val created = ActionExecutor(LocalStore()).plan(listOf(action), ctx.copy(healthAvailable = false)).auto.single().targetWrites.single()
        assertEquals(DataSource.MANUAL, created.dataSource)
    }

    @Test
    fun miloBindsAndUnbindsAnExistingTask() {
        val store = LocalStore()
        store.upsertTarget(target("walk", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 8000.0, type = RecurrenceType.DAILY).copy(unit = "paces"))
        val executor = ActionExecutor(store)
        val bind = executor.plan(listOf(AiActionDto(AiActionType.UPDATE_TARGET, ref = "walk", draft = TargetDraft(dataSource = "HEALTH_STEPS"))), ctx)
        val bound = bind.pending.single()
        assertEquals(RiskTier.PREVIEW, bound.tier)
        assertEquals(DataSource.HEALTH_STEPS, bound.targetWrites.single().dataSource)
        assertEquals("steps", bound.targetWrites.single().unit)
        assertEquals(8000.0, bound.targetWrites.single().targetValue)
        executor.apply(bind.pending, now)

        val unbind = executor.plan(listOf(AiActionDto(AiActionType.UPDATE_TARGET, ref = "walk", draft = TargetDraft(dataSource = "MANUAL"))), ctx)
        val manual = unbind.pending.single().targetWrites.single()
        assertEquals(DataSource.MANUAL, manual.dataSource)
        assertEquals("steps", manual.unit)

        val bad = executor.plan(listOf(AiActionDto(AiActionType.UPDATE_TARGET, ref = "walk", draft = TargetDraft(dataSource = "GARMIN"))), ctx)
        assertEquals(1, bad.rejected.size)
    }

    @Test
    fun healthRuleIsInThePromptAndSchemaOnlyWhereItApplies() {
        val store = LocalStore()
        val request = PromptRequest(ChatScope.GLOBAL, "Track my steps, 10,000 a day", today, 6000)
        val without = PromptBuilder.build(store.evaluator(), request).text
        val with = PromptBuilder.build(store.evaluator(), request.copy(healthAvailable = true)).text
        assertFalse("dataSource" in without)
        assertTrue(PromptBuilder.HEALTH_RULE in with)
        HealthMeasures.all.forEach { assertTrue(it.source.name in PromptBuilder.HEALTH_RULE) }
        // One short line: keep the on-device budget in mind.
        assertTrue(PromptBuilder.estimateTokens(PromptBuilder.HEALTH_RULE) <= 60)
        HealthMeasures.all.forEach { assertTrue("\"${it.source.name}\"" in AiSchema.RESPONSE_JSON_SCHEMA) }
    }

    // ------------------------------------------------------------------ ADD_LOG on a task with doses

    @Test
    fun plainTickFillsTheEarliestOpenDoseThenFallsBackToALooseLog() {
        val store = LocalStore()
        store.upsertTarget(target("abx", "2026-11-01", type = RecurrenceType.DAILY, reminders = listOf("20:00", "08:00", "14:00")))
        store.logSlot("abx", today, "08:00", now)
        val executor = ActionExecutor(store)
        val tick = AiActionDto(AiActionType.ADD_LOG, ref = "abx")
        // Two ticks in one reply: the second sees the first one's planned slot.
        val plan = executor.plan(listOf(tick, tick), ctx)
        assertTrue(plan.rejected.isEmpty(), plan.rejected.toString())
        assertEquals(listOf("14:00", "20:00"), plan.auto.map { it.logWrites.single().slot })
        executor.apply(plan.auto, now)

        // Every dose ticked: today's behaviour, a log without a slot.
        val extra = executor.plan(listOf(tick), ctx).auto.single().logWrites.single()
        assertNull(extra.slot)

        // A value other than 1 or an exercise set never takes a slot.
        val store2 = LocalStore()
        store2.upsertTarget(target("abx", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.DAILY, reminders = listOf("08:00")))
        val two = ActionExecutor(store2).plan(listOf(AiActionDto(AiActionType.ADD_LOG, ref = "abx", value = 2.0)), ctx).auto.single().logWrites.single()
        assertNull(two.slot)
    }

    @Test
    fun aLogAimedAtAGroupGoesToThePartTheUserNamed_orIsRefused() {
        val store = LocalStore()
        store.upsertTarget(target("Medications", "2026-11-01", type = RecurrenceType.DAILY))
        store.upsertTarget(target("Antibiotic", "2026-11-01", parent = "Medications", mode = TrackingMode.REACH_TARGET, value = 3.0, type = RecurrenceType.DAILY, reminders = listOf("08:00", "14:00", "20:00")))
        store.upsertTarget(target("Vitamin D", "2026-11-01", parent = "Medications", type = RecurrenceType.DAILY))
        val executor = ActionExecutor(store)
        val onGroup = AiActionDto(AiActionType.ADD_LOG, ref = "Medications")

        // What the on-device model did on a real phone: the group instead of the part.
        val said = ctx.copy(userMessage = "Can you add I have taken my antibiotic")
        val log = executor.plan(listOf(onGroup), said).auto.single().logWrites.single()
        assertEquals("Antibiotic", log.targetId)
        assertEquals("08:00", log.slot)

        // No part named, or more than one: nothing is logged; Milo asks which part, one option each.
        val vague = executor.plan(listOf(onGroup), ctx.copy(userMessage = "I took my meds"))
        assertTrue(vague.auto.isEmpty() && vague.rejected.isEmpty())
        assertEquals(listOf("Antibiotic", "Vitamin D"), vague.choices.single().options.map { it.title })
        val both = executor.plan(listOf(onGroup), ctx.copy(userMessage = "took the antibiotic and vitamin d"))
        assertTrue(both.auto.isEmpty())
        assertEquals(2, both.choices.single().options.size)
    }

    // ------------------------------------------------------------------ auto sync

    @Test
    fun autoSyncNeedsHealthAndABoundTaskAndIsThrottled() {
        assertFalse(HealthAutoSync.shouldSync(available = false, boundCount = 2, lastAttempt = null, now = now, force = true))
        assertFalse(HealthAutoSync.shouldSync(available = true, boundCount = 0, lastAttempt = null, now = now, force = true))
        assertTrue(HealthAutoSync.shouldSync(available = true, boundCount = 1, lastAttempt = null, now = now, force = false))
        assertFalse(HealthAutoSync.shouldSync(true, 1, now - 14.minutes, now, force = false))
        assertTrue(HealthAutoSync.shouldSync(true, 1, now - 14.minutes, now, force = true))
        assertTrue(HealthAutoSync.shouldSync(true, 1, now - 15.minutes, now, force = false))
    }

    @Test
    fun boundTargetsSkipManualArchivedAndUnknownSources() {
        val base = target("a", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 1.0)
        val targets = listOf(
            base.copy(id = "steps", dataSource = DataSource.HEALTH_STEPS),
            base.copy(id = "manual"),
            base.copy(id = "archived", dataSource = DataSource.HEALTH_SLEEP, status = TargetStatus.ARCHIVED, archivedAt = today),
            base.copy(id = "water", dataSource = DataSource.HEALTH_WATER),
            base.copy(id = "paused", dataSource = DataSource.HEALTH_WEIGHT, status = TargetStatus.PAUSED)
        )
        assertEquals(listOf("steps", "paused"), HealthAutoSync.boundTargets(targets).map { it.id })
    }

    // ------------------------------------------------------------------ HealthSync behaviour the UI relies on

    @Test
    fun unboundTaskKeepsImportedLogsAndIsNotWrittenAgain() {
        val store = LocalStore(InMemorySnapshotStorage())
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        val sample = HealthSample(DataSource.HEALTH_STEPS, today, 15, 1234.0)
        HealthSync.apply(store, listOf(sample), T0, UTC)
        assertTrue(store.logsFor("seed-steps").any { it.externalId == HealthSync.externalId(sample) })

        val steps = store.target("seed-steps")!!
        store.upsertTarget(HealthMeasures.bind(steps, DataSource.MANUAL))
        val before = store.logsFor("seed-steps").map { it.id to it.value }.toSet()
        val again = HealthSync.apply(store, listOf(sample.copy(value = 9999.0)), T0, UTC)
        assertEquals(0, again.targetsTouched)
        assertEquals(before, store.logsFor("seed-steps").map { it.id to it.value }.toSet())
    }

    @Test
    fun aReadingReplacesHandEntriesOnAnAveragedTargetToo() {
        val store = LocalStore()
        val sleep = HealthMeasures.bind(
            target("sleep", "2026-11-01", mode = TrackingMode.REACH_TARGET, value = 7.5, type = RecurrenceType.WEEKLY),
            DataSource.HEALTH_SLEEP
        )
        store.upsertTarget(sleep)
        store.addLog("sleep", 6.0, today, now)
        val result = HealthSync.apply(store, listOf(HealthSample(DataSource.HEALTH_SLEEP, today, null, 8.0)), now, UTC)
        // AVERAGE averages per-day totals: keeping the hand entry would make that night 14 hours.
        assertEquals(1, result.manualLogsReplaced)
        assertEquals(8.0, store.logsFor("sleep").single().value)
    }
}
