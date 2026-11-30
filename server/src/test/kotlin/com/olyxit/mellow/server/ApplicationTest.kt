package com.olyxit.mellow.server

import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.model.AccountSetting
import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.shared.model.AttachmentType
import com.olyxit.mellow.shared.model.DeviceRegistration
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.store.DemoSeedData
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json

class ApplicationTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val t0 = Instant.parse("2026-11-30T09:00:00Z")
    private val today = LocalDate(2026, 11, 30)

    /** "token-alice" authenticates as "alice"; anything else is rejected. */
    private val verifier = TokenVerifier { token -> token.removePrefix("token-").takeIf { token.startsWith("token-") } }

    private fun server(store: SyncStore = SqliteSyncStore(":memory:"), block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { module(ServerDeps(store, verifier)) }
        block()
    }

    private suspend fun HttpClient.sync(user: String, request: SyncRequest): SyncResponse {
        val response = post("/sync") {
            bearerAuth("token-$user")
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(SyncRequest.serializer(), request))
        }
        assertEquals(HttpStatusCode.OK, response.status, response.bodyAsText())
        return json.decodeFromString(SyncResponse.serializer(), response.bodyAsText())
    }

    private fun target(id: String, title: String, at: Instant) = Target(id = id, title = title, startDate = today, updatedAt = at)

    @Test
    fun healthEndpointReturnsOk() = server {
        val response = client.get("/health")
        assertEquals(HttpStatusCode.OK, response.status)
        assertTrue(response.bodyAsText().contains("mellow-sync"))
    }

    @Test
    fun syncAndDevicesRequireAValidToken() = server {
        val body = json.encodeToString(SyncRequest.serializer(), SyncRequest("phone"))
        assertEquals(HttpStatusCode.Unauthorized, client.post("/sync") { contentType(ContentType.Application.Json); setBody(body) }.status)
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.post("/sync") { bearerAuth("forged"); contentType(ContentType.Application.Json); setBody(body) }.status
        )
        assertEquals(HttpStatusCode.Unauthorized, client.post("/devices") { contentType(ContentType.Application.Json); setBody("{}") }.status)
    }

    @Test
    fun accountSettingsSyncBetweenDevicesAndTheNewestWins() = server {
        val choice = AccountSetting("accountCharacter", "OLDER_MAN", t0)
        val phone = client.sync("alice", SyncRequest("phone", cursor = 0, settings = listOf(choice)))
        assertTrue(phone.settings.isEmpty())

        val laptop = client.sync("alice", SyncRequest("laptop", cursor = 0))
        assertEquals(listOf("OLDER_MAN"), laptop.settings.map { it.value })

        // A newer choice replaces it; an older one is refused and the newer one is sent back.
        client.sync("alice", SyncRequest("laptop", cursor = laptop.cursor, settings = listOf(choice.copy(value = "GIRL", updatedAt = t0 + 5.minutes))))
        val stale = client.sync("alice", SyncRequest("phone", cursor = phone.cursor, settings = listOf(choice.copy(value = "BOY", updatedAt = t0 + 1.minutes))))
        assertEquals(listOf("GIRL"), stale.settings.map { it.value })

        assertTrue(client.sync("bob", SyncRequest("bob-phone", cursor = 0)).settings.isEmpty())
    }

    @Test
    fun twoDevicesOfOneUserConvergeAndOtherUsersSeeNothing() = server {
        // The phone uploads two targets and a log.
        val phone = client.sync(
            "alice",
            SyncRequest(
                "phone", cursor = 0,
                targets = listOf(target("t1", "Steps", t0), target("t2", "Budget", t0)),
                logs = listOf(TargetLog(id = "l1", targetId = "t1", value = 500.0, loggedAt = t0, localDate = today, updatedAt = t0))
            )
        )
        // Its own rows are not echoed back.
        assertTrue(phone.targets.isEmpty() && phone.logs.isEmpty())
        assertEquals(3, phone.cursor)

        // The laptop starts empty and receives everything.
        val laptop = client.sync("alice", SyncRequest("laptop", cursor = 0))
        assertEquals(setOf("t1", "t2"), laptop.targets.map { it.id }.toSet())
        assertEquals(listOf("l1"), laptop.logs.map { it.id })

        // The laptop renames a target; the phone picks up just that change.
        val renamed = target("t2", "Monthly Budget", t0 + 5.minutes)
        client.sync("alice", SyncRequest("laptop", cursor = laptop.cursor, targets = listOf(renamed)))
        val phoneAgain = client.sync("alice", SyncRequest("phone", cursor = phone.cursor))
        assertEquals(listOf("Monthly Budget"), phoneAgain.targets.map { it.title })
        assertTrue(phoneAgain.logs.isEmpty())

        // Nothing new on a repeat sync, and another user sees none of it.
        assertTrue(client.sync("alice", SyncRequest("phone", cursor = phoneAgain.cursor)).targets.isEmpty())
        val bob = client.sync("bob", SyncRequest("bob-phone", cursor = 0))
        assertTrue(bob.targets.isEmpty() && bob.logs.isEmpty())
    }

    @Test
    fun anOlderWriteLosesAndTheClientIsSentTheNewerRow() = server {
        val first = client.sync("alice", SyncRequest("laptop", targets = listOf(target("t1", "Newer title", t0 + 10.minutes))))
        // The phone was offline and sends an edit made earlier, with an up-to-date cursor.
        val reply = client.sync("alice", SyncRequest("phone", cursor = first.cursor, targets = listOf(target("t1", "Older title", t0))))
        assertEquals(listOf("Newer title"), reply.targets.map { it.title })
        assertEquals(first.cursor, reply.cursor)
    }

    @Test
    fun deletionsTravelAsTombstones() = server {
        val created = client.sync("alice", SyncRequest("phone", targets = listOf(target("t1", "Temp", t0))))
        client.sync("alice", SyncRequest("phone", cursor = created.cursor, targets = listOf(target("t1", "Temp", t0 + 1.minutes).copy(isDeleted = true))))
        val laptop = client.sync("alice", SyncRequest("laptop", cursor = 0))
        assertEquals(listOf(true), laptop.targets.map { it.isDeleted })
    }

    @Test
    fun malformedBodyIsABadRequestNotAServerError() = server {
        val response = client.post("/sync") { bearerAuth("token-alice"); contentType(ContentType.Application.Json); setBody("{not json") }
        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun attachmentsThatAreNotWebLinksAreRejectedAndNothingIsStored() = server {
        fun withLink(id: String, url: String) = target(id, "Leg press", t0).copy(attachments = listOf(Attachment("a-$id", AttachmentType.LINK, url)))
        val bad = SyncRequest("phone", targets = listOf(withLink("t-ok", "https://example.com/form"), withLink("t-bad", "file:///etc/passwd")))
        val response = client.post("/sync") {
            bearerAuth("token-alice"); contentType(ContentType.Application.Json); setBody(json.encodeToString(SyncRequest.serializer(), bad))
        }
        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertTrue(client.sync("alice", SyncRequest("laptop")).targets.isEmpty())

        val good = client.sync("alice", SyncRequest("phone", targets = listOf(withLink("t-ok", "https://example.com/form"))))
        assertEquals(1, client.sync("alice", SyncRequest("laptop")).targets.size, good.toString())
    }

    @Test
    fun dueRemindersArePushedOncePerUserAndSkippedWhenAlreadyLogged() {
        val store = SqliteSyncStore(":memory:")
        val seed = DemoSeedData.build(today, t0, TimeZone.UTC)
        store.sync("alice", SyncRequest("phone", targets = seed.targets, logs = seed.logs))
        store.registerDevice("alice", DeviceRegistration("phone", "ios", "UTC", fcmToken = "fcm-phone"), 0)
        store.registerDevice("alice", DeviceRegistration("tablet", "android", "UTC", fcmToken = "fcm-tablet"), 0)
        store.registerDevice("alice", DeviceRegistration("web", "web", "UTC", fcmToken = null), 0)

        val pushed = ArrayList<Pair<String, PlannedReminder>>()
        var now = Instant.parse("2026-11-30T14:00:00Z")
        val pusher = ReminderPusher(store, { device, reminder -> pushed += device.deviceId to reminder }, clock = { now })

        // 14:00 is an Antibiotic slot: both devices with a token get it, the token-less one does not.
        assertEquals(2, pusher.tick())
        assertEquals(setOf("phone", "tablet"), pushed.map { it.first }.toSet())
        assertTrue(pushed.all { it.second.title == "Antibiotic" && it.second.time == "14:00" })

        // A second pass in the same minute sends nothing more.
        assertEquals(0, pusher.tick())

        // The 20:00 dose is logged before it is due, so it is never pushed.
        val evening = pushed.first().second.let { it.copy(time = "20:00") }
        val slotLog = TargetLog(
            id = com.olyxit.mellow.shared.model.LogIds.slot(evening.targetId, today, "20:00"), targetId = evening.targetId,
            value = 1.0, loggedAt = now, localDate = today, slot = "20:00", updatedAt = now
        )
        store.sync("alice", SyncRequest("phone", cursor = 0, logs = listOf(slotLog)))
        now = Instant.parse("2026-11-30T20:00:00Z")
        pushed.clear()
        pusher.tick()
        assertTrue(pushed.none { it.second.title == "Antibiotic" })
    }

    // ---------------------------------------------------------------- token verification

    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
    private val nowSeconds = 1_800_000_000L
    private val tokenVerifier = FirebaseIdTokenVerifier("mellow-test", nowSeconds = { nowSeconds }, fetchKeys = { mapOf("key-1" to keyPair.public) })

    private fun b64(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())

    private fun token(
        sub: String = "user-123", aud: String = "mellow-test", iss: String = "https://securetoken.google.com/mellow-test",
        exp: Long = nowSeconds + 600, kid: String = "key-1", alg: String = "RS256", signWith: PrivateKey = keyPair.private
    ): String {
        val body = b64("""{"alg":"$alg","kid":"$kid"}""") + "." + b64("""{"sub":"$sub","aud":"$aud","iss":"$iss","iat":${nowSeconds - 10},"exp":$exp}""")
        val signature = Signature.getInstance("SHA256withRSA").apply { initSign(signWith); update(body.toByteArray()) }.sign()
        return body + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature)
    }

    @Test
    fun aCorrectlySignedTokenYieldsItsSubject() {
        assertEquals("user-123", tokenVerifier.verify(token()))
    }

    @Test
    fun tokensThatAreExpiredForgedOrForAnotherProjectAreRejected() {
        val stranger = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private
        assertNull(tokenVerifier.verify(token(exp = nowSeconds - 1)))
        assertNull(tokenVerifier.verify(token(signWith = stranger)))
        assertNull(tokenVerifier.verify(token(aud = "another-project")))
        assertNull(tokenVerifier.verify(token(iss = "https://securetoken.google.com/another-project")))
        assertNull(tokenVerifier.verify(token(kid = "unknown-key")))
        assertNull(tokenVerifier.verify(token(alg = "none")))
        assertNull(tokenVerifier.verify(token(sub = "")))
        assertNull(tokenVerifier.verify("not-a-token"))
        // A payload swapped after signing no longer matches the signature.
        val parts = token().split(".")
        assertNull(tokenVerifier.verify(parts[0] + "." + b64("""{"sub":"admin","aud":"mellow-test","iss":"https://securetoken.google.com/mellow-test","iat":1,"exp":${nowSeconds + 600}}""") + "." + parts[2]))
    }
}
