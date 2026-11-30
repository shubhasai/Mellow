package com.olyxit.mellow.shared.media

import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.shared.model.AttachmentType
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog

enum class RemoteResult {
    OK,

    /** The photo is not on the server (not uploaded yet, or already deleted). */
    NOT_FOUND,

    /** The server refused: signed out, a guest, or over a limit. Trying again as the same user will not help. */
    DENIED,

    /** Offline or a passing error. Worth trying again later. */
    FAILED
}

/** The photo store on the sync server, by photo id. */
interface MediaRemote {
    suspend fun upload(id: String, jpeg: ByteArray): RemoteResult

    /** The photo's bytes, or null when it is not there or could not be fetched. Never more than [maxBytes]. */
    suspend fun download(id: String, maxBytes: Long): ByteArray?

    suspend fun delete(id: String): RemoteResult
}

/** What the HTTP layer returned. [status] 0 means the request never reached the server. */
class MediaReply(val status: Int, val body: ByteArray? = null)

/** One HTTP request with a bearer token and an optional binary body. Each platform supplies its own. */
fun interface MediaTransport {
    suspend fun send(method: String, url: String, bearerToken: String, body: ByteArray?): MediaReply
}

/** [MediaRemote] over the sync server's `/media/{id}` routes. */
class HttpMediaRemote(
    baseUrl: String,
    private val transport: MediaTransport,
    /** A fresh Firebase ID token for the signed-in user, or null. */
    private val idToken: suspend () -> String?
) : MediaRemote {
    private val base = baseUrl.trimEnd('/')

    private suspend fun send(method: String, id: String, body: ByteArray? = null): MediaReply {
        val token = idToken() ?: return MediaReply(401)
        return try {
            transport.send(method, "$base/media/$id", token, body)
        } catch (e: Exception) {
            MediaReply(0)
        }
    }

    private fun result(status: Int): RemoteResult = when (status) {
        in 200..299 -> RemoteResult.OK
        404 -> RemoteResult.NOT_FOUND
        // 413 is the server's answer to a photo that is too large or an account that is full.
        400, 401, 403, 413 -> RemoteResult.DENIED
        else -> RemoteResult.FAILED
    }

    override suspend fun upload(id: String, jpeg: ByteArray): RemoteResult = result(send("PUT", id, jpeg).status)

    override suspend fun download(id: String, maxBytes: Long): ByteArray? {
        val reply = send("GET", id)
        return reply.body?.takeIf { reply.status in 200..299 && it.isNotEmpty() && it.size <= maxBytes }
    }

    override suspend fun delete(id: String): RemoteResult = result(send("DELETE", id).status)
}

/** Photos kept on this device by id: the ones waiting to upload, and a cache of the ones shown. */
interface MediaFiles {
    suspend fun read(id: String): ByteArray?
    suspend fun write(id: String, bytes: ByteArray)
    suspend fun delete(id: String)
    suspend fun clear()
}

/** Who is signed in, as far as photos care. Guests cannot upload. */
data class MediaUser(val uid: String, val isGuest: Boolean)

sealed interface AddPhoto {
    /** Saved on this device and queued. Put [attachment] on the task; the bytes follow with the next sync. */
    data class Added(val attachment: Attachment) : AddPhoto
    data object SignInNeeded : AddPhoto
    data object NotAPhoto : AddPhoto
    data object TooLarge : AddPhoto

    /** Adding it would take the account past [MediaLimits.QUOTA_BYTES]. */
    data class StorageFull(val usedBytes: Long) : AddPhoto
}

data class MediaDrain(
    val uploaded: Int = 0,
    val deleted: Int = 0,
    /** Still queued after this run. */
    val waiting: Int = 0,
    /** The server refused at least one photo; it stays queued. */
    val refused: Boolean = false
)

/**
 * Photos on notes: saves a picked photo on the device, queues it, and moves bytes to and from
 * the sync server when there is a connection. The attachment carries the photo's final address
 * from the start, so the task itself syncs like any other change.
 */
class MediaSync(
    private val queue: MediaQueue,
    private val files: MediaFiles,
    private val remote: MediaRemote,
    /** The sync server, e.g. "https://api-mellow.olyxit.com". */
    baseUrl: String,
    private val user: suspend () -> MediaUser?
) {
    private val base = baseUrl.trimEnd('/')

    /** How many photos are still waiting to be sent or deleted. */
    val pendingCount: Int get() = queue.pendingCount

    /** Whether [attachment] is a photo of ours that has not been sent yet. */
    fun isWaitingToUpload(attachment: Attachment): Boolean = ours(attachment.url)?.let { queue.isWaitingToUpload(it.id) } ?: false

    private fun ours(url: String): MediaRef? = MediaLinks.parse(url)?.takeIf { it.base == base }

    /**
     * Keeps [jpeg] (already scaled down and re-encoded by the platform picker) and queues it.
     * [targets] and [logs] are the account's current rows, used to add up what is already stored.
     */
    suspend fun add(jpeg: ByteArray, caption: String, targets: Collection<Target>, logs: Collection<TargetLog> = emptyList()): AddPhoto {
        val who = user()?.takeIf { !it.isGuest } ?: return AddPhoto.SignInNeeded
        if (!looksLikeJpeg(jpeg)) return AddPhoto.NotAPhoto
        if (jpeg.size > MediaLimits.MAX_PHOTO_BYTES) return AddPhoto.TooLarge
        adopt(who)

        val used = usedNow(targets, logs)
        if (used + jpeg.size > MediaLimits.QUOTA_BYTES) return AddPhoto.StorageFull(used)

        val ref = MediaRef(base, LogIds.random())
        files.write(ref.id, jpeg)
        queue.addUpload(ref.id, jpeg.size.toLong())
        return AddPhoto.Added(Attachment(id = ref.id, type = AttachmentType.IMAGE, url = ref.url, caption = caption.trim(), bytes = jpeg.size.toLong()))
    }

    /**
     * Bytes of this account's photos: the ones on its rows plus the ones queued but not saved on
     * a row yet. The server keeps the real count and has the last word.
     */
    fun usedBytes(targets: Collection<Target>, logs: Collection<TargetLog> = emptyList()): Long = usedNow(targets, logs)

    private fun usedNow(targets: Collection<Target>, logs: Collection<TargetLog>): Long {
        val sizes = MediaUsage.sizesById(targets, logs)
        queue.uploads().forEach { if (it.id !in sizes) sizes[it.id] = it.bytes }
        return sizes.values.sum()
    }

    /**
     * Call when [attachment] leaves a task for good (removed in the editor, the task deleted, or a
     * photo that was added and then not saved). Does nothing for an ordinary link.
     */
    suspend fun remove(attachment: Attachment) {
        val ref = ours(attachment.url) ?: return
        val who = user() ?: return
        adopt(who)
        // Never sent: there is nothing on the server to delete.
        if (queue.isWaitingToUpload(ref.id)) queue.uploadDone(ref.id) else queue.addDelete(ref.id)
        files.delete(ref.id)
    }

    /**
     * The photo behind [url]: from this device when it is here, otherwise fetched once and kept.
     * Null for an ordinary link, or a photo that has not arrived on the server yet.
     */
    suspend fun bytes(url: String): ByteArray? {
        val ref = ours(url) ?: return null
        val who = user() ?: return null
        adopt(who)
        files.read(ref.id)?.let { return it }
        if (queue.isWaitingToUpload(ref.id)) return null
        val fetched = remote.download(ref.id, MediaLimits.MAX_PHOTO_BYTES) ?: return null
        files.write(ref.id, fetched)
        return fetched
    }

    /** Sends what is waiting and deletes what was removed. Safe to call often; stops at the first passing failure. */
    suspend fun drain(): MediaDrain {
        val who = user() ?: return MediaDrain(waiting = queue.pendingCount)
        adopt(who)
        var uploaded = 0
        var deleted = 0
        var refused = false
        var offline = false

        if (!who.isGuest) {
            for (item in queue.uploads()) {
                if (!queue.isWaitingToUpload(item.id)) continue
                val bytes = files.read(item.id)
                if (bytes == null) {
                    // The file is gone (storage cleared by the system); there is nothing left to send.
                    queue.uploadDone(item.id)
                    continue
                }
                when (remote.upload(item.id, bytes)) {
                    RemoteResult.OK -> {
                        queue.uploadDone(item.id)
                        uploaded++
                    }
                    RemoteResult.DENIED, RemoteResult.NOT_FOUND -> refused = true
                    RemoteResult.FAILED -> offline = true
                }
                if (offline) break
            }
        }

        if (!offline) {
            for (id in queue.deletes()) {
                when (remote.delete(id)) {
                    RemoteResult.OK, RemoteResult.NOT_FOUND -> {
                        queue.deleteDone(id)
                        deleted++
                    }
                    // Only the owner may delete, so a refusal here will not change: let it go.
                    RemoteResult.DENIED -> queue.deleteDone(id)
                    RemoteResult.FAILED -> offline = true
                }
                if (offline) break
            }
        }
        return MediaDrain(uploaded, deleted, queue.pendingCount, refused)
    }

    /** Forgets the queue and the photos kept on this device. For sign-out, after the last [drain]. */
    suspend fun clearDevice() {
        queue.clear()
        files.clear()
    }

    /** The queue and the photos on the device belong to one account; another one starts clean. */
    private suspend fun adopt(who: MediaUser) {
        if (queue.adopt(who.uid)) files.clear()
    }

    private fun looksLikeJpeg(bytes: ByteArray): Boolean =
        bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
}
