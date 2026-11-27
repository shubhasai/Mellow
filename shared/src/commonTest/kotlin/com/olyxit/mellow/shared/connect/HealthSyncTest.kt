package com.olyxit.mellow.shared.connect

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

class HealthSyncTest {
    private val today = LocalDate(2026, 11, 30)

    private fun seededStore(): LocalStore {
        val store = LocalStore(InMemorySnapshotStorage())
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    @Test
    fun hourlyStepsLandOnTheBoundTargetAndResyncIsIdempotent() {
        val store = seededStore()
        // The seed already has 07..10 buckets for today (3300 steps); a real read replaces them.
        val samples = listOf(
            HealthSample(DataSource.HEALTH_STEPS, today, 7, 900.0),
            HealthSample(DataSource.HEALTH_STEPS, today, 8, 1500.0),
            HealthSample(DataSource.HEALTH_STEPS, today, 13, 2100.0),
            HealthSample(DataSource.HEALTH_STEPS, today, 14, 0.0)
        )
        val first = HealthSync.apply(store, samples, T0, UTC)
        assertEquals(3, first.logsWritten)
        assertEquals(1, first.targetsTouched)
        // 900 + 1500 replace the seeded 07 and 08 buckets, 09 and 10 stay, 13 is new.
        assertEquals(900.0 + 1500.0 + 640.0 + 380.0 + 2100.0, store.evaluator().evaluate("seed-steps", today).currentValue)

        val logsAfterFirst = store.logsFor("seed-steps").size
        HealthSync.apply(store, samples, T0, UTC)
        assertEquals(logsAfterFirst, store.logsFor("seed-steps").size)
        assertEquals("health_steps_2026-11-30_13", HealthSync.externalId(samples[2]))
    }

    @Test
    fun connectorDataReplacesHandEnteredLogsOnSummedTargetsOnly() {
        val store = seededStore()
        val yesterday = today.minus(1, DateTimeUnit.DAY)
        // Yesterday's steps were seeded as one hand-entered log of 11240.
        val result = HealthSync.apply(
            store,
            listOf(
                HealthSample(DataSource.HEALTH_STEPS, yesterday, 18, 9000.0),
                HealthSample(DataSource.HEALTH_WEIGHT, today, null, 72.4)
            ),
            T0, UTC
        )
        assertEquals(1, result.manualLogsReplaced)
        assertEquals(9000.0, store.evaluator().evaluate("seed-steps", yesterday, today).currentValue)

        // Weight is LATEST: earlier hand-entered readings stay, the new one wins.
        val weightLogs = store.logsFor("seed-weight")
        assertTrue(weightLogs.any { it.value == 73.1 })
        assertEquals(72.4, store.evaluator().evaluate("seed-weight", today).currentValue)
        assertEquals("health_weight_2026-11-30", weightLogs.single { it.value == 72.4 }.externalId)
    }

    @Test
    fun samplesWithNoBoundTargetAreIgnored() {
        val store = seededStore()
        val result = HealthSync.apply(store, listOf(HealthSample(DataSource.HEALTH_WATER, today, null, 500.0)), T0, UTC)
        assertEquals(0, result.logsWritten)
    }
}
