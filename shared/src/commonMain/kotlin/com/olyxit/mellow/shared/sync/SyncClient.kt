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

    /**
     * Uploads the outbox a batch at a time and merges what comes back. It carries on while each
     * round leaves fewer rows queued, and stops when the outbox is empty, stops shrinking, or
     * after [MAX_ROUNDS]; whatever is left goes with the next sync.
     */
    suspend fun sync(): SyncOutcome {
        val token = idToken() ?: return SyncOutcome.NotSignedIn
        // The cursor belongs to one user on one server; a change of either starts over.
        userId?.invoke()?.let { store.adoptAccount("$it@$base") }
        var uploaded = 0
        var downloaded = 0
        var batchRows = LocalStore.SYNC_BATCH_ROWS
        var rounds = 0
        while (rounds++ < MAX_ROUNDS) {
            val queuedBefore = store.pendingCount
            val request = store.pendingSync(store.deviceId, batchRows)
            val reply = try {
                transport.post("$base/sync", token, json.encodeToString(SyncRequest.serializer(), request))
            } catch (e: Exception) {
                return SyncOutcome.Failed(e.message ?: "The sync server could not be reached.")
            }
            val sentRows = request.targets.size + request.logs.size + request.settings.size
            if (reply.status == 413 && sentRows > 1) {
                // Too much for one request (very long notes, say): try again with half as many rows.
                batchRows = (sentRows / 2).coerceAtLeast(1)
                continue
            }
            if (reply.status !in 200..299) return SyncOutcome.Failed(describe(reply))

            val response = runCatching { json.decodeFromString(SyncResponse.serializer(), reply.body) }.getOrNull()
                ?: return SyncOutcome.Failed("The sync server sent a reply that could not be read.")
            store.applySyncResponse(request, response)
            uploaded += request.targets.size + request.logs.size
            downloaded += response.targets.size + response.logs.size
            val queued = store.pendingCount
            if (queued == 0 || queued >= queuedBefore) break
        }
        return SyncOutcome.Synced(uploaded = uploaded, downloaded = downloaded)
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

    /**
     * Asks the server to delete this account: every task, log, setting, device and photo, and
     * the sign-in when the server can remove it. Returns null on success or an error message.
     * Nothing on this device is touched; the caller clears it after a success.
     */
    suspend fun deleteAccount(): String? {
        val token = idToken() ?: return "Not signed in."
        val reply = try {
            transport.post("$base/account/delete", token, "{}")
        } catch (e: Exception) {
            return e.message ?: "The sync server could not be reached."
        }
        return if (reply.status in 200..299) null else describe(reply)
    }

    private companion object {
        /** Requests one sync may make: enough for a very large outbox, and an end to any loop. */
        const val MAX_ROUNDS = 100
    }

    private fun describe(reply: TransportReply): String = when (reply.status) {
        0 -> "The sync server could not be reached" + (reply.body.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ".")
        401 -> "The sync server did not accept this sign-in."
        else -> "The sync server answered with HTTP ${reply.status}."
    }
}
