package com.olyxit.mellow.shared.sync

import com.olyxit.mellow.shared.model.DeviceRegistration
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.store.LocalStore
import kotlinx.serialization.json.Json

/** What the HTTP layer returned. [status] 0 means the request never reached the server. */
data class TransportReply(val status: Int, val body: String)

/** A JSON POST with a bearer token. Each platform supplies its own small implementation. */
fun interface SyncTransport {
    suspend fun post(url: String, bearerToken: String, jsonBody: String): TransportReply
}

sealed interface SyncOutcome {
    data class Synced(val uploaded: Int, val downloaded: Int) : SyncOutcome
    /** There is no signed-in user, so there is nothing to sync against. */
    data object NotSignedIn : SyncOutcome
    /** Nothing was lost: the outbox is kept and the next sync retries. */
    data class Failed(val message: String) : SyncOutcome
}

/**
 * Pushes the local outbox to the Mellow sync server and merges what other devices changed.
 * The app works fully offline without it; a failed sync leaves the outbox untouched.
 */
class SyncClient(
    private val store: LocalStore,
    private val transport: SyncTransport,
    baseUrl: String,
    /** A fresh Firebase ID token for the signed-in user, or null. */
    private val idToken: suspend () -> String?,
    /** The signed-in user's id. When given, a change of user or server re-queues all local rows first. */
    private val userId: (suspend () -> String?)? = null
) {
    private val base = baseUrl.trimEnd('/')
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun sync(): SyncOutcome {
        val token = idToken() ?: return SyncOutcome.NotSignedIn
        // The cursor belongs to one user on one server; a change of either starts over.
        userId?.invoke()?.let { store.adoptAccount("$it@$base") }
        val request = store.pendingSync(store.deviceId)
        val reply = try {
            transport.post("$base/sync", token, json.encodeToString(SyncRequest.serializer(), request))
        } catch (e: Exception) {
            return SyncOutcome.Failed(e.message ?: "The sync server could not be reached.")
        }
        if (reply.status !in 200..299) return SyncOutcome.Failed(describe(reply))

        val response = runCatching { json.decodeFromString(SyncResponse.serializer(), reply.body) }.getOrNull()
            ?: return SyncOutcome.Failed("The sync server sent a reply that could not be read.")
        store.applySyncResponse(request, response)
        return SyncOutcome.Synced(uploaded = request.targets.size + request.logs.size, downloaded = response.targets.size + response.logs.size)
    }

    /** Tells the server which device this is, for push reminders. Returns null on success or an error message. */
    suspend fun registerDevice(platform: String, timezone: String, fcmToken: String?): String? {
        val token = idToken() ?: return "Not signed in."
        val body = json.encodeToString(DeviceRegistration.serializer(), DeviceRegistration(store.deviceId, platform, timezone, fcmToken))
        val reply = try {
            transport.post("$base/devices", token, body)
        } catch (e: Exception) {
            return e.message ?: "The sync server could not be reached."
        }
        return if (reply.status in 200..299) null else describe(reply)
    }

    private fun describe(reply: TransportReply): String = when (reply.status) {
        0 -> "The sync server could not be reached" + (reply.body.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ".")
        401 -> "The sync server did not accept this sign-in."
        else -> "The sync server answered with HTTP ${reply.status}."
    }
}
