package com.olyxit.mellow.server

import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaRef
import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.shared.model.AttachmentType
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.Target
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

class MediaTest {
    private val root: File = Files.createTempDirectory("mellow-media-test").toFile()

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    /** "token-alice" is the signed-in user alice; "guest-bob" is the guest bob; anything else is rejected. */
    private val verifier = object : TokenVerifier {
        override fun verify(token: String): String? = token.substringAfter('-').takeIf { token.startsWith("token-") || token.startsWith("guest-") }
        override fun isGuest(token: String): Boolean = token.startsWith("guest-")
    }

    private fun id(n: Int) = "3f2c9a1e-0000-4000-8000-" + n.toString().padStart(12, '0')

    private fun jpeg(size: Int): ByteArray = ByteArray(size).also {
        it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte(); it[size - 1] = 7
    }

    private fun server(
        media: MediaStore = MediaStore(root),
        store: SyncStore = SqliteSyncStore(":memory:"),
        accounts: AccountRemover? = null,
        block: suspend ApplicationTestBuilder.() -> Unit
    ) = testApplication {
        application { module(ServerDeps(store, verifier, media, accounts)) }
        block()
    }

    private suspend fun HttpClient.upload(token: String?, id: String, bytes: ByteArray): HttpResponse = put("/media/$id") {
        token?.let { bearerAuth(it) }
        contentType(ContentType.Image.JPEG)
        setBody(bytes)
    }

    @Test
    fun aPhotoCanBeUploadedFetchedAndDeletedByItsOwnerOnly() = server {
        val photo = jpeg(5000)
        assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(1), photo).status)

        val fetched = client.get("/media/${id(1)}") { bearerAuth("token-alice") }
        assertEquals(HttpStatusCode.OK, fetched.status)
        assertEquals(ContentType.Image.JPEG, fetched.contentType())
        assertTrue(fetched.headers[HttpHeaders.CacheControl].orEmpty().contains("no-store"))
        assertTrue(photo.contentEquals(fetched.readRawBytes()))

        // The same address answers nobody else, signed in or not.
        assertEquals(HttpStatusCode.NotFound, client.get("/media/${id(1)}") { bearerAuth("token-carol") }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/media/${id(1)}").status)
        // Another account deleting that id does nothing to alice's photo.
        assertEquals(HttpStatusCode.NoContent, client.delete("/media/${id(1)}") { bearerAuth("token-carol") }.status)
        assertEquals(HttpStatusCode.OK, client.get("/media/${id(1)}") { bearerAuth("token-alice") }.status)

        assertEquals(HttpStatusCode.NoContent, client.delete("/media/${id(1)}") { bearerAuth("token-alice") }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/media/${id(1)}") { bearerAuth("token-alice") }.status)
        // Deleting it again is still fine.
        assertEquals(HttpStatusCode.NoContent, client.delete("/media/${id(1)}") { bearerAuth("token-alice") }.status)
    }

    @Test
    fun guestsAndUnknownCallersCannotUpload() = server {
        assertEquals(HttpStatusCode.Forbidden, client.upload("guest-bob", id(1), jpeg(100)).status)
        assertEquals(HttpStatusCode.Unauthorized, client.upload(null, id(1), jpeg(100)).status)
        assertEquals(HttpStatusCode.Unauthorized, client.upload("forged", id(1), jpeg(100)).status)
        assertEquals(HttpStatusCode.Unauthorized, client.delete("/media/${id(1)}").status)
        assertNull(root.listFiles()?.firstOrNull())
    }

    @Test
    fun onlySmallJpegsWithAProperIdAreKept() = server {
        assertEquals(HttpStatusCode.BadRequest, client.upload("token-alice", id(1), ByteArray(100)).status)
        assertEquals(HttpStatusCode.BadRequest, client.upload("token-alice", "not-an-id", jpeg(100)).status)
        assertEquals(HttpStatusCode.BadRequest, client.upload("token-alice", "..%2F..%2Fmellow.db", jpeg(100)).status)
        assertEquals(HttpStatusCode.PayloadTooLarge, client.upload("token-alice", id(1), jpeg(MediaLimits.MAX_PHOTO_BYTES.toInt() + 1)).status)
        assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(1), jpeg(MediaLimits.MAX_PHOTO_BYTES.toInt())).status)
        assertEquals(HttpStatusCode.NotFound, client.get("/media/not-an-id") { bearerAuth("token-alice") }.status)
    }

    @Test
    fun theQuotaIsPerAccountAndASecondSendOfTheSamePhotoIsNotCountedTwice() {
        val media = MediaStore(root, quotaBytes = 10_000)
        server(media) {
            assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(1), jpeg(6000)).status)
            // A retry of the same photo replaces it.
            assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(1), jpeg(6000)).status)
            assertEquals(6000, media.usedBytes("alice"))

            assertEquals(HttpStatusCode.PayloadTooLarge, client.upload("token-alice", id(2), jpeg(4001)).status)
            assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(2), jpeg(4000)).status)
            assertEquals(10_000, media.usedBytes("alice"))

            // Another account has its own allowance.
            assertEquals(HttpStatusCode.NoContent, client.upload("token-carol", id(1), jpeg(9000)).status)

            // Deleting makes room again.
            client.delete("/media/${id(1)}") { bearerAuth("token-alice") }
            assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(3), jpeg(6000)).status)
        }
    }

    @Test
    fun theSweepRemovesOldPhotosNoTaskRefersToAndRunsOncePerDay() {
        var now = 1_000_000_000_000L
        val media = MediaStore(root, nowMs = { now })
        val store = SqliteSyncStore(":memory:")
        val base = "https://sync.example"
        val kept = Attachment("a", AttachmentType.IMAGE, MediaRef(base, id(1)).url, bytes = 100)
        store.sync(
            "alice",
            SyncRequest("phone", targets = listOf(Target(id = "t1", title = "Leg press", startDate = LocalDate(2026, 11, 30), updatedAt = Instant.parse("2026-11-30T09:00:00Z"), attachments = listOf(kept))))
        )
        fun referenced() = store.userData("alice").let { (targets, logs) -> com.olyxit.mellow.shared.media.MediaUsage.ids(targets, logs) }

        assertEquals(MediaSaved.STORED, media.save("alice", id(1), jpeg(100)))
        assertEquals(MediaSaved.STORED, media.save("alice", id(2), jpeg(100)))
        assertEquals(MediaSaved.STORED, media.save("carol", id(2), jpeg(100)))
        // Files are stamped with the real clock; pretend eight days have passed since.
        now = System.currentTimeMillis() + 8L * 24 * 60 * 60 * 1000

        assertEquals(1, media.sweep("alice", referenced = ::referenced))
        assertTrue(media.read("alice", id(1)) != null)
        assertNull(media.read("alice", id(2)))
        // Carol's photo with the same id is untouched.
        assertTrue(media.read("carol", id(2)) != null)

        // A fresh photo whose task has not synced yet is left alone, and the next sweep waits a day.
        assertEquals(MediaSaved.STORED, media.save("alice", id(3), jpeg(100)))
        var asked = false
        assertEquals(0, media.sweep("alice") { asked = true; emptySet() })
        assertFalse(asked)
        now += MediaStore.SWEEP_EVERY_MS + 1
        assertEquals(0, media.sweep("alice", graceMs = Long.MAX_VALUE, referenced = ::referenced))
        assertTrue(media.read("alice", id(3)) != null)
    }

    @Test
    fun aFirebaseTokenSaysWhetherItsUserIsAGuest() {
        val verifier = FirebaseIdTokenVerifier("mellow-test")
        fun token(provider: String) = "x." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"u1","firebase":{"sign_in_provider":"$provider"}}""".toByteArray()) + ".y"
        assertTrue(verifier.isGuest(token("anonymous")))
        assertFalse(verifier.isGuest(token("google.com")))
        assertFalse(verifier.isGuest("garbage"))
    }

    @Test
    fun deletingAnAccountRemovesItsRowsPhotosAndSignInButNoOneElses() {
        val removed = mutableListOf<String>()
        val store = SqliteSyncStore(":memory:")
        server(store = store, accounts = AccountRemover { removed += it }) {
            val today = LocalDate(2026, 11, 30)
            val at = Instant.parse("2026-11-30T09:00:00Z")
            store.sync("alice", SyncRequest("phone", targets = listOf(Target(id = "a1", title = "Run", startDate = today, updatedAt = at))))
            store.sync("carol", SyncRequest("laptop", targets = listOf(Target(id = "c1", title = "Read", startDate = today, updatedAt = at))))
            assertEquals(HttpStatusCode.NoContent, client.upload("token-alice", id(1), jpeg(5000)).status)
            assertEquals(HttpStatusCode.NoContent, client.upload("token-carol", id(2), jpeg(5000)).status)

            assertEquals(HttpStatusCode.Unauthorized, client.post("/account/delete").status)
            val reply = client.post("/account/delete") { bearerAuth("token-alice") }
            assertEquals(HttpStatusCode.OK, reply.status)
            assertEquals("""{"rows":1,"photos":1,"signInRemoved":true}""", reply.bodyAsText())
            assertEquals(listOf("alice"), removed)

            assertTrue(store.sync("alice", SyncRequest("phone", cursor = 0)).targets.isEmpty())
            assertEquals(HttpStatusCode.NotFound, client.get("/media/${id(1)}") { bearerAuth("token-alice") }.status)
            assertEquals(listOf("c1"), store.sync("carol", SyncRequest("laptop", cursor = 0)).targets.map { it.id })
            assertEquals(HttpStatusCode.OK, client.get("/media/${id(2)}") { bearerAuth("token-carol") }.status)
        }
    }

    @Test
    fun deletingAnAccountWithoutAServiceKeyStillRemovesTheData() {
        val store = SqliteSyncStore(":memory:")
        server(store = store) {
            val at = Instant.parse("2026-11-30T09:00:00Z")
            store.sync("alice", SyncRequest("phone", targets = listOf(Target(id = "a1", title = "Run", startDate = LocalDate(2026, 11, 30), updatedAt = at))))
            val reply = client.post("/account/delete") { bearerAuth("token-alice") }
            assertEquals("""{"rows":1,"photos":0,"signInRemoved":false}""", reply.bodyAsText())
            assertTrue(store.sync("alice", SyncRequest("phone", cursor = 0)).targets.isEmpty())
        }
    }
}
