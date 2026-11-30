package com.olyxit.mellow.shared.media

import com.olyxit.mellow.shared.engine.AttachmentRules
import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.shared.model.AttachmentType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate

class MediaSyncTest {
    private val base = "https://sync.example"
    private val today = LocalDate(2026, 11, 30)

    private class FakeFiles : MediaFiles {
        val kept = LinkedHashMap<String, ByteArray>()
        override suspend fun read(id: String): ByteArray? = kept[id]
        override suspend fun write(id: String, bytes: ByteArray) { kept[id] = bytes }
        override suspend fun delete(id: String) { kept.remove(id) }
        override suspend fun clear() = kept.clear()
    }

    private class FakeRemote : MediaRemote {
        val objects = LinkedHashMap<String, ByteArray>()
        var uploadResult = RemoteResult.OK
        var deleteResult: RemoteResult? = null
        var uploads = 0
        var downloads = 0
        override suspend fun upload(id: String, jpeg: ByteArray): RemoteResult {
            uploads++
            if (uploadResult == RemoteResult.OK) objects[id] = jpeg
            return uploadResult
        }
        override suspend fun download(id: String, maxBytes: Long): ByteArray? {
            downloads++
            return objects[id]
        }
        override suspend fun delete(id: String): RemoteResult =
            deleteResult ?: if (objects.remove(id) != null) RemoteResult.OK else RemoteResult.NOT_FOUND
    }

    private class Rig(base: String, storage: InMemorySnapshotStorage = InMemorySnapshotStorage()) {
        var who: MediaUser? = MediaUser("alice", isGuest = false)
        val files = FakeFiles()
        val remote = FakeRemote()
        val queue = MediaQueue(storage)
        val media = MediaSync(queue, files, remote, "$base/") { who }
    }

    private fun jpeg(size: Int): ByteArray = ByteArray(size).also {
        it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte()
    }

    private fun taskWith(vararg attachments: Attachment, id: String = "t1") =
        Target(id = id, title = "Leg press", startDate = today, updatedAt = T0, attachments = attachments.toList())

    private fun id(n: Int) = "3f2c9a1e-0000-4000-8000-" + n.toString().padStart(12, '0')

    @Test
    fun aPhotoAddressRoundTripsAndOrdinaryLinksAreLeftAlone() {
        val ref = MediaRef(base, id(1))
        assertEquals("https://sync.example/media/${id(1)}", ref.url)
        assertEquals(ref, MediaLinks.parse(ref.url))
        assertTrue(AttachmentRules.isWebLink(ref.url))
        assertTrue(MediaLinks.isId(id(1)))

        assertNull(MediaLinks.parse("https://example.com/photo.jpg"))
        assertNull(MediaLinks.parse("https://sync.example/media/../secret"))
        assertNull(MediaLinks.parse("https://sync.example/media/${id(1)}/more"))
        assertNull(MediaLinks.parse("https://sync.example/media/${id(1)}?x=1"))
        assertNull(MediaLinks.parse("https://sync.example/other/${id(1)}"))
        assertFalse(MediaLinks.isId("../../etc/passwd"))
        assertFalse(MediaLinks.isId(""))
    }

    @Test
    fun anAddedPhotoIsKeptOnTheDeviceAndSentOnTheNextDrain() = runTest {
        val rig = Rig(base)
        val added = assertIs<AddPhoto.Added>(rig.media.add(jpeg(1000), "  Seat at 4  ", emptyList()))
        val a = added.attachment
        assertEquals(AttachmentType.IMAGE, a.type)
        assertEquals("Seat at 4", a.caption)
        assertEquals(1000L, a.bytes)
        val ref = assertNotNull(MediaLinks.parse(a.url))
        assertEquals(base, ref.base)
        assertEquals(a.id, ref.id)

        assertTrue(rig.media.isWaitingToUpload(a))
        assertEquals(1, rig.media.pendingCount)
        // Shown straight away from the device, without touching storage.
        assertEquals(1000, rig.media.bytes(a.url)?.size)
        assertEquals(0, rig.remote.downloads)

        val drain = rig.media.drain()
        assertEquals(MediaDrain(uploaded = 1), drain)
        assertFalse(rig.media.isWaitingToUpload(a))
        assertEquals(1000, rig.remote.objects[ref.id]?.size)
    }

    @Test
    fun theQueueSurvivesARestart() = runTest {
        val storage = InMemorySnapshotStorage()
        val first = Rig(base, storage)
        val a = assertIs<AddPhoto.Added>(first.media.add(jpeg(10), "", emptyList())).attachment

        val reopened = MediaQueue(storage)
        assertEquals("alice", reopened.userId)
        assertEquals(listOf(PendingUpload(a.id, 10)), reopened.uploads())
    }

    @Test
    fun guestsAndSignedOutUsersCannotAddPhotos() = runTest {
        val rig = Rig(base)
        rig.who = MediaUser("guest-1", isGuest = true)
        assertEquals(AddPhoto.SignInNeeded, rig.media.add(jpeg(10), "", emptyList()))
        rig.who = null
        assertEquals(AddPhoto.SignInNeeded, rig.media.add(jpeg(10), "", emptyList()))
        assertEquals(0, rig.media.pendingCount)
        assertTrue(rig.files.kept.isEmpty())
    }

    @Test
    fun onlyJpegsUnderTheSizeLimitAreAccepted() = runTest {
        val rig = Rig(base)
        assertEquals(AddPhoto.NotAPhoto, rig.media.add(ByteArray(100), "", emptyList()))
        assertEquals(AddPhoto.TooLarge, rig.media.add(jpeg(MediaLimits.MAX_PHOTO_BYTES.toInt() + 1), "", emptyList()))
        assertIs<AddPhoto.Added>(rig.media.add(jpeg(MediaLimits.MAX_PHOTO_BYTES.toInt()), "", emptyList()))
    }

    @Test
    fun theQuotaCountsPhotosOnTasksAndPhotosStillQueued() = runTest {
        val rig = Rig(base)
        val mb = 1024 * 1024L
        val synced = Attachment("p1", AttachmentType.IMAGE, MediaRef(base, id(1)).url, bytes = 47 * mb)
        // Counted once even when two tasks show the same photo; links and deleted tasks do not count.
        val rows = listOf(
            taskWith(synced, Attachment("l1", AttachmentType.LINK, "https://example.com", bytes = 0)),
            taskWith(synced, id = "t2"),
            taskWith(Attachment("gone", AttachmentType.IMAGE, MediaRef(base, id(2)).url, bytes = 40 * mb), id = "t3").copy(isDeleted = true)
        )
        assertEquals(47 * mb, MediaUsage.usedBytes(rows))
        assertEquals(setOf(id(1)), MediaUsage.ids(rows))

        // 47 + 2 fits; the queued photo is not on a task yet but still counts, so the next 2 do not.
        val first = assertIs<AddPhoto.Added>(rig.media.add(jpeg((2 * mb).toInt()), "", rows))
        assertEquals(49 * mb, rig.media.usedBytes(rows))
        assertEquals(AddPhoto.StorageFull(49 * mb), rig.media.add(jpeg((2 * mb).toInt()), "", rows))
        assertIs<AddPhoto.Added>(rig.media.add(jpeg(mb.toInt()), "", rows))

        // Once the queued photo is saved on a task it is not counted twice.
        assertEquals(50 * mb, rig.media.usedBytes(rows + taskWith(first.attachment, id = "t4")))
    }

    @Test
    fun aPassingFailureKeepsThePhotoQueuedAndStopsTheRun() = runTest {
        val rig = Rig(base)
        rig.media.add(jpeg(10), "", emptyList())
        rig.media.add(jpeg(10), "", emptyList())
        rig.remote.uploadResult = RemoteResult.FAILED

        assertEquals(MediaDrain(waiting = 2), rig.media.drain())
        assertEquals(1, rig.remote.uploads)

        rig.remote.uploadResult = RemoteResult.OK
        assertEquals(MediaDrain(uploaded = 2), rig.media.drain())
    }

    @Test
    fun aRefusalIsReportedAndThePhotoStaysQueued() = runTest {
        val rig = Rig(base)
        rig.media.add(jpeg(10), "", emptyList())
        rig.remote.uploadResult = RemoteResult.DENIED
        assertEquals(MediaDrain(waiting = 1, refused = true), rig.media.drain())
    }

    @Test
    fun removingAPhotoThatWasNeverSentJustForgetsIt() = runTest {
        val rig = Rig(base)
        val a = assertIs<AddPhoto.Added>(rig.media.add(jpeg(10), "", emptyList())).attachment
        rig.media.remove(a)
        assertEquals(0, rig.media.pendingCount)
        assertTrue(rig.files.kept.isEmpty())
        assertEquals(MediaDrain(), rig.media.drain())
        assertEquals(0, rig.remote.uploads)
    }

    @Test
    fun removingASentPhotoDeletesItFromStorageEvenOnAFreshDevice() = runTest {
        val phone = Rig(base)
        val a = assertIs<AddPhoto.Added>(phone.media.add(jpeg(10), "", emptyList())).attachment
        phone.media.drain()

        // A second device that only ever saw the synced attachment.
        val laptop = Rig(base)
        laptop.remote.objects += phone.remote.objects
        assertEquals(10, laptop.media.bytes(a.url)?.size)
        assertEquals(1, laptop.remote.downloads)
        // Cached after the first fetch.
        laptop.media.bytes(a.url)
        assertEquals(1, laptop.remote.downloads)

        laptop.media.remove(a)
        assertTrue(laptop.files.kept.isEmpty())
        assertEquals(MediaDrain(deleted = 1), laptop.media.drain())
        assertNull(laptop.remote.objects[a.id])
    }

    @Test
    fun deletesWaitWhileOfflineAndAnAlreadyGonePhotoCountsAsDeleted() = runTest {
        val rig = Rig(base)
        val a = assertIs<AddPhoto.Added>(rig.media.add(jpeg(10), "", emptyList())).attachment
        rig.media.drain()
        rig.media.remove(a)

        rig.remote.deleteResult = RemoteResult.FAILED
        assertEquals(MediaDrain(waiting = 1), rig.media.drain())
        rig.remote.deleteResult = RemoteResult.NOT_FOUND
        assertEquals(MediaDrain(deleted = 1), rig.media.drain())
    }

    @Test
    fun linksAndPhotosOnAnotherServerAreNeverFetchedOrDeleted() = runTest {
        val rig = Rig(base)
        val elsewhere = Attachment("x", AttachmentType.IMAGE, MediaRef("https://other.example", id(3)).url)
        val link = Attachment("l", AttachmentType.LINK, "https://example.com/a.jpg")
        assertNull(rig.media.bytes(elsewhere.url))
        assertNull(rig.media.bytes(link.url))
        rig.media.remove(elsewhere)
        rig.media.remove(link)
        assertEquals(0, rig.media.pendingCount)
        assertEquals(0, rig.remote.downloads)
    }

    @Test
    fun theHttpRemoteSendsTheTokenAndReadsTheServersAnswers() = runTest {
        val seen = ArrayList<String>()
        var status = 204
        var reply: ByteArray? = null
        var token: String? = "id-token"
        val remote = HttpMediaRemote("https://sync.example/", { method, url, bearer, body ->
            seen += "$method $url $bearer ${body?.size}"
            MediaReply(status, reply)
        }) { token }

        assertEquals(RemoteResult.OK, remote.upload(id(1), jpeg(10)))
        assertEquals("PUT https://sync.example/media/${id(1)} id-token 10", seen.last())
        status = 413
        assertEquals(RemoteResult.DENIED, remote.upload(id(1), jpeg(10)))
        status = 403
        assertEquals(RemoteResult.DENIED, remote.upload(id(1), jpeg(10)))
        status = 0
        assertEquals(RemoteResult.FAILED, remote.upload(id(1), jpeg(10)))
        status = 503
        assertEquals(RemoteResult.FAILED, remote.delete(id(1)))
        status = 404
        assertEquals(RemoteResult.NOT_FOUND, remote.delete(id(1)))
        assertNull(remote.download(id(1), 100))

        status = 200
        reply = jpeg(10)
        assertEquals(10, remote.download(id(1), 100)?.size)
        assertEquals("GET https://sync.example/media/${id(1)} id-token null", seen.last())
        // Never hands back more than was asked for.
        assertNull(remote.download(id(1), 5))

        // Signed out: nothing is sent at all.
        token = null
        val before = seen.size
        assertEquals(RemoteResult.DENIED, remote.upload(id(1), jpeg(10)))
        assertEquals(before, seen.size)
    }

    @Test
    fun anotherAccountOnTheSameDeviceStartsWithAnEmptyQueueAndCache() = runTest {
        val rig = Rig(base)
        rig.media.add(jpeg(10), "", emptyList())
        rig.who = MediaUser("carol", isGuest = false)

        assertEquals(MediaDrain(), rig.media.drain())
        assertEquals("carol", rig.queue.userId)
        assertTrue(rig.files.kept.isEmpty())
        assertEquals(0, rig.remote.uploads)
    }

    @Test
    fun signingOutClearsTheQueueAndThePhotosOnTheDevice() = runTest {
        val rig = Rig(base)
        rig.media.add(jpeg(10), "", emptyList())
        rig.media.clearDevice()
        assertEquals(0, rig.media.pendingCount)
        assertEquals("", rig.queue.userId)
        assertTrue(rig.files.kept.isEmpty())
    }

    @Test
    fun attachmentRulesRejectNonWebLinksAndOversizedLists() {
        fun link(url: String) = Attachment("a", AttachmentType.LINK, url)
        assertNull(AttachmentRules.problemWith(listOf(link("https://example.com/x"), link("http://example.com"))))
        assertEquals("Attachments must be web links.", AttachmentRules.problemWith(listOf(link("file:///etc/passwd"))))
        assertEquals("Attachments must be web links.", AttachmentRules.problemWith(listOf(link("javascript://x"))))
        assertEquals("Attachments must be web links.", AttachmentRules.problemWith(listOf(link("https://example.com/" + "a".repeat(2100)))))
        assertNotNull(AttachmentRules.problemWith(List(AttachmentRules.MAX_PER_ROW + 1) { link("https://example.com/$it") }))
        assertContentEquals(listOf(true, false), listOf(AttachmentRules.isWebLink("https://a.b"), AttachmentRules.isWebLink("https://a.b/ c")))
    }
}
