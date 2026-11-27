package com.olyxit.mellow.shared.sync

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.UTC
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.LocalStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

class SyncClientTest {
    private val today = LocalDate(2026, 11, 30)
    private val json = Json { ignoreUnknownKeys = true }

    private fun seededStore(storage: InMemorySnapshotStorage = InMemorySnapshotStorage()): LocalStore {
        val store = LocalStore(storage)
        val seed = DemoSeedData.build(today, T0, UTC)
        store.replaceAll(seed.targets, seed.logs)
        return store
    }

    @Test
    fun aSuccessfulSyncEmptiesTheOutboxAndMergesRemoteRows() = runTest {
        val store = seededStore()
        val pendingBefore = store.pendingCount
        val fromLaptop = Target(id = "remote-1", title = "Read 20 pages", startDate = today, updatedAt = T0 + 1.minutes)
        var seen: SyncRequest? = null
        var seenUrl = ""
        var seenToken = ""
        val client = SyncClient(store, { url, token, body ->
            seenUrl = url; seenToken = token
            seen = json.decodeFromString(SyncRequest.serializer(), body)
            TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = 42, targets = listOf(fromLaptop))))
        }, "https://sync.example/", idToken = { "id-token" })

        val outcome = client.sync()
        assertEquals(SyncOutcome.Synced(uploaded = pendingBefore, downloaded = 1), outcome)
        assertEquals("https://sync.example/sync", seenUrl)
        assertEquals("id-token", seenToken)
        assertEquals(store.deviceId, seen?.deviceId)
        assertEquals(0, store.pendingCount)
        assertNotNull(store.targets().singleOrNull { it.id == "remote-1" })
        // The cursor is remembered, so the next request asks only for newer rows.
        assertEquals(42, store.pendingSync(store.deviceId).cursor)
    }

    @Test
    fun aFailedSyncKeepsEverythingQueued() = runTest {
        val store = seededStore()
        val pendingBefore = store.pendingCount
        val unreachable = SyncClient(store, { _, _, _ -> throw IllegalStateException("offline") }, "https://sync.example", idToken = { "t" })
        assertTrue(unreachable.sync() is SyncOutcome.Failed)
        val rejected = SyncClient(store, { _, _, _ -> TransportReply(401, "") }, "https://sync.example", idToken = { "t" })
        assertEquals(SyncOutcome.Failed("The sync server did not accept this sign-in."), rejected.sync())
        val garbled = SyncClient(store, { _, _, _ -> TransportReply(200, "<html>") }, "https://sync.example", idToken = { "t" })
        assertTrue(garbled.sync() is SyncOutcome.Failed)
        assertEquals(pendingBefore, store.pendingCount)
    }

    @Test
    fun withoutASignedInUserNothingIsSent() = runTest {
        var called = false
        val client = SyncClient(seededStore(), { _, _, _ -> called = true; TransportReply(200, "{}") }, "https://sync.example", idToken = { null })
        assertEquals(SyncOutcome.NotSignedIn, client.sync())
        assertTrue(!called)
    }

    @Test
    fun theDeviceIdSurvivesRestartsAndResets() {
        val storage = InMemorySnapshotStorage()
        val store = seededStore(storage)
        val id = store.deviceId
        assertTrue(id.isNotBlank())
        store.clearForFreshPull()
        assertEquals(id, store.deviceId)
        assertEquals(0, store.pendingCount)
        assertEquals(id, LocalStore(storage).deviceId)
    }

    @Test
    fun signingInToAnotherAccountUploadsEverythingAgain() = runTest {
        val store = seededStore()
        val total = store.pendingCount
        var user = "guest-1"
        val cursors = ArrayList<Long>()
        val uploads = ArrayList<Int>()
        val client = SyncClient(store, { _, _, body ->
            val request = json.decodeFromString(SyncRequest.serializer(), body)
            cursors += request.cursor
            uploads += request.targets.size + request.logs.size
            TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = 7)))
        }, "https://sync.example", idToken = { "t" }, userId = { user })

        client.sync()
        client.sync()
        // Same user: nothing left to send, and the cursor is kept.
        assertEquals(listOf(total, 0), uploads)
        assertEquals(listOf(0L, 7L), cursors)

        user = "google-1"
        client.sync()
        assertEquals(total, uploads.last())
        assertEquals(0L, cursors.last())
        assertEquals(0, store.pendingCount)
    }

    @Test
    fun healthReadingsStayOnTheDeviceUntilTheUserOptsIn() = runTest {
        val store = seededStore()
        val target = store.targets().first()
        val uploadedLogIds = ArrayList<String>()
        val client = SyncClient(store, { _, _, body ->
            val request = json.decodeFromString(SyncRequest.serializer(), body)
            uploadedLogIds += request.logs.map { it.id }
            TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = 1)))
        }, "https://sync.example", idToken = { "t" })
        client.sync()
        uploadedLogIds.clear()
        // The demo data already contains a few connector readings; they are held back too.
        val heldBefore = store.heldBackHealthCount

        val reading = store.upsertExternalLog(target.id, "health:steps:2026-11-30", 6400.0, T0, today, T0)
        val manual = store.addLog(target.id, 1.0, today, T0)
        client.sync()
        assertEquals(listOf(manual.id), uploadedLogIds)
        assertEquals(heldBefore + 1, store.heldBackHealthCount)
        assertEquals(0, store.pendingCount)

        store.syncHealthData = true
        client.sync()
        assertTrue(reading.id in uploadedLogIds)
        assertEquals(0, store.heldBackHealthCount)
    }
}
