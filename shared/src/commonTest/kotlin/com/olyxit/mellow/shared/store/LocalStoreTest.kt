package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.log
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.util.uuid5
import com.olyxit.mellow.shared.util.uuid5Dns
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class LocalStoreTest {

    @Test
    fun uuid5_matchesTheRfcTestVector_andIsDeterministic() {
        assertEquals("886313e1-3b8a-5372-9b90-0c9aee199e5d", uuid5Dns("python.org"))
        assertEquals(uuid5("a|b"), uuid5("a|b"))
        assertNotEquals(uuid5("a|b"), uuid5("a|c"))
    }

    @Test
    fun snapshot_survivesARestart_includingTheOutbox() {
        val storage = InMemorySnapshotStorage()
        val first = LocalStore(storage)
        first.upsertTarget(target("task", "2026-11-26"))
        first.upsertLog(log("task", "2026-11-26"))

        val reopened = LocalStore(storage)
        assertEquals(1, reopened.targets().size)
        assertEquals(1, reopened.logs().size)
        assertTrue(reopened.hasPendingChanges())
        assertEquals(PeriodStatus.COMPLETED, reopened.evaluator().evaluate("task", date("2026-11-26")).status)
    }

    @Test
    fun sync_clearsTheOutbox_andMergesLastWriteWins() {
        val store = LocalStore()
        val local = target("task", "2026-11-26")
        store.upsertTarget(local)

        val sent = store.pendingSync("device-1")
        assertEquals(listOf("task"), sent.targets.map { it.id })
        assertEquals(0, sent.cursor)

        val newer = local.copy(title = "Renamed on another device", updatedAt = T0 + 5.minutes)
        val older = target("other", "2026-11-26").copy(updatedAt = T0 - 5.minutes)
        store.upsertTarget(target("other", "2026-11-26"))
        store.applySyncResponse(sent, SyncResponse(cursor = 42, targets = listOf(newer, older)))

        assertEquals("Renamed on another device", store.target("task")?.title)
        assertEquals("other", store.target("other")?.title) // the stale remote row lost
        val next = store.pendingSync("device-1")
        assertEquals(42, next.cursor)
        // "task" was acknowledged; "other" was edited after the request was built, so it stays queued.
        assertEquals(listOf("other"), next.targets.map { it.id })
    }

    @Test
    fun deletingATarget_softDeletesItsSubtreeAndLogs() {
        val store = LocalStore()
        store.upsertTargets(listOf(target("parent", "2026-11-26"), target("child", "2026-11-26", parent = "parent")))
        store.upsertLog(log("child", "2026-11-26"))

        store.deleteTargetTree("parent", T0)
        assertTrue(store.targets().isEmpty())
        assertTrue(store.logs().isEmpty())
        assertNull(store.target("child"))
        // The tombstones are still there to sync.
        assertEquals(2, store.pendingSync("d").targets.count { it.isDeleted })
        assertEquals(1, store.pendingSync("d").logs.count { it.isDeleted })
    }

    @Test
    fun demoSeed_buildsAConsistentTree() {
        val today = date("2026-11-30")
        val seed = DemoSeedData.build(today, T0, UTC)
        val ids = seed.targets.map { it.id }.toSet()
        assertEquals(seed.targets.size, ids.size)
        assertTrue(seed.targets.all { it.parentId == null || it.parentId in ids })
        assertTrue(seed.logs.all { it.targetId in ids })
        assertEquals(seed.logs.size, seed.logs.map { it.id }.toSet().size)

        val store = LocalStore()
        store.replaceAll(seed.targets, seed.logs)
        val evaluator = store.evaluator()
        // Lat Pulldown is due on demo day, with last week's session ready to repeat.
        assertTrue(evaluator.evaluate("seed-gym-lat-pulldown", today).isDueOnDate)
        assertEquals(3, store.lastSession("seed-gym-lat-pulldown", today).size)
        assertEquals(PeriodStatus.ON_TRACK, evaluator.evaluate("seed-budget-food", today).status)
        assertEquals(3.0, evaluator.evaluate("seed-meds", today).targetValue)
        assertFalse(evaluator.evaluate("seed-hackathon", today).isOverdue)
    }
}
