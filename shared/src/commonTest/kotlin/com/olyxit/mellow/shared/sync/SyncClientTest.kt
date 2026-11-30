package com.olyxit.mellow.shared.sync

import com.olyxit.mellow.shared.model.TargetLog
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

    /** A store with one parent, [parts] tasks under it (queued before the parent) and [logCount] logs. */
    private fun bigStore(parts: Int, logCount: Int): LocalStore {
        val store = LocalStore()
        store.upsertTargets((1..parts).map { Target(id = "part-$it", parentId = "root", title = "Part $it", startDate = today, updatedAt = T0) })
        store.upsertTarget(Target(id = "root", title = "Root", startDate = today, updatedAt = T0))
        store.upsertLogs((1..logCount).map { TargetLog(id = "log-$it", targetId = "root", value = 1.0, loggedAt = T0, localDate = today, updatedAt = T0) })
        return store
    }

    @Test
    fun aLargeOutboxGoesUpInBatchesUntilItIsEmpty() = runTest {
        val store = bigStore(parts = 1_200, logCount = 4_300)
        store.setAccountSetting("accountCharacter", "GIRL", T0)
        val total = store.pendingCount
        val requests = ArrayList<SyncRequest>()
        val client = SyncClient(store, { _, _, body ->
            val request = json.decodeFromString(SyncRequest.serializer(), body)
            requests += request
            TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = requests.size.toLong())))
        }, "https://sync.example", idToken = { "t" })

        assertEquals(SyncOutcome.Synced(uploaded = total - 1, downloaded = 0), client.sync())
        assertEquals(0, store.pendingCount)
        assertTrue(requests.all { it.targets.size + it.logs.size + it.settings.size <= LocalStore.SYNC_BATCH_ROWS })
        assertEquals(6, requests.size)
        // Tasks go first, a parent before its parts; logs wait until every task has gone up.
        assertEquals("root", requests[0].targets.first().id)
        assertTrue(requests[0].logs.isEmpty())
        assertEquals(1_201, requests.sumOf { it.targets.size })
        assertEquals(1, requests.sumOf { it.settings.size })
        // Each round carries the cursor the round before it returned.
        assertEquals(listOf(0L, 1L, 2L, 3L, 4L, 5L), requests.map { it.cursor })
    }

    @Test
    fun aSyncThatStopsMakingProgressGivesUpInsteadOfLooping() = runTest {
        val store = bigStore(parts = 0, logCount = 10)
        var calls = 0
        val client = SyncClient(store, { _, _, _ ->
            calls++
            // Every row is edited again while the request is on its way, so nothing can be cleared.
            store.upsertLogs(store.logs().map { it.copy(value = it.value + 1, updatedAt = it.updatedAt + 1.minutes) })
            store.upsertTarget(store.targets().single().let { it.copy(updatedAt = it.updatedAt + 1.minutes) })
            TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = 1)))
        }, "https://sync.example", idToken = { "t" })

        assertTrue(client.sync() is SyncOutcome.Synced)
        assertEquals(1, calls)
        assertEquals(11, store.pendingCount)
    }

    @Test
    fun aRequestTheServerFindsTooLargeIsRetriedInSmallerParts() = runTest {
        val store = bigStore(parts = 0, logCount = 899)
        val sizes = ArrayList<Int>()
        val client = SyncClient(store, { _, _, body ->
            val request = json.decodeFromString(SyncRequest.serializer(), body)
            val rows = request.targets.size + request.logs.size
            sizes += rows
            if (rows > 300) TransportReply(413, "") else TransportReply(200, json.encodeToString(SyncResponse.serializer(), SyncResponse(cursor = 1)))
        }, "https://sync.example", idToken = { "t" })

        assertEquals(SyncOutcome.Synced(uploaded = 900, downloaded = 0), client.sync())
        assertEquals(listOf(900, 450, 225, 225, 225, 225), sizes)
        assertEquals(0, store.pendingCount)
    }

    @Test
    fun deletingTheAccountPostsToTheServerAndLeavesTheDeviceAlone() = runTest {
        val store = seededStore()
        val pendingBefore = store.pendingCount
        var seenUrl = ""
        val ok = SyncClient(store, { url, _, _ -> seenUrl = url; TransportReply(200, "{}") }, "https://sync.example/", idToken = { "id-token" })
        assertEquals(null, ok.deleteAccount())
        assertEquals("https://sync.example/account/delete", seenUrl)
        // Clearing the device is the app's job, after the server said yes.
        assertEquals(pendingBefore, store.pendingCount)

        val refused = SyncClient(store, { _, _, _ -> TransportReply(500, "") }, "https://sync.example/", idToken = { "id-token" })
        assertNotNull(refused.deleteAccount())
        val signedOut = SyncClient(store, { _, _, _ -> error("must not be called") }, "https://sync.example/", idToken = { null })
        assertEquals("Not signed in.", signedOut.deleteAccount())
    }
}
