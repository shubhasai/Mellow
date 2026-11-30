package com.olyxit.mellow.shared.media

import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A photo saved on this device whose bytes have not reached the sync server yet. */
@Serializable
data class PendingUpload(val id: String, val bytes: Long)

@Serializable
data class MediaQueueSnapshot(
    /** The account the queue belongs to. Blank until the first photo. */
    val userId: String = "",
    val uploads: List<PendingUpload> = emptyList(),
    /** Ids of photos that were removed from a task and still have to be deleted from the server. */
    val deletes: List<String> = emptyList()
)

/**
 * The photo outbox: what still has to be sent and what still has to be deleted. Kept in its own
 * small snapshot beside the store's, so photos wait through restarts and time offline the same
 * way rows do. Not thread-safe; use it from the same dispatcher as the store.
 */
class MediaQueue(private val storage: SnapshotStorage = InMemorySnapshotStorage()) {

    private val json = Json { ignoreUnknownKeys = true }
    private var owner = ""
    private val uploads = LinkedHashMap<String, PendingUpload>()
    private val deletes = LinkedHashSet<String>()

    init {
        val saved = storage.read()?.let { runCatching { json.decodeFromString(MediaQueueSnapshot.serializer(), it) }.getOrNull() }
        if (saved != null) {
            owner = saved.userId
            saved.uploads.forEach { uploads[it.id] = it }
            deletes += saved.deletes
        }
    }

    val userId: String get() = owner
    fun uploads(): List<PendingUpload> = uploads.values.toList()
    fun deletes(): List<String> = deletes.toList()
    fun isWaitingToUpload(id: String): Boolean = id in uploads

    /** How many photos are still waiting to be sent or deleted. */
    val pendingCount: Int get() = uploads.size + deletes.size

    /**
     * Call before queueing or sending as [userId]. A queue belongs to one account: when the user
     * changes, what the old account left is dropped. Returns true when that happened, so the
     * caller can clear the photos kept on the device too.
     */
    fun adopt(userId: String): Boolean {
        if (userId == owner) return false
        val switched = owner.isNotBlank()
        owner = userId
        if (switched) {
            uploads.clear()
            deletes.clear()
        }
        changed()
        return switched
    }

    fun addUpload(id: String, bytes: Long) {
        deletes -= id
        uploads[id] = PendingUpload(id, bytes)
        changed()
    }

    fun uploadDone(id: String) {
        if (uploads.remove(id) != null) changed()
    }

    fun addDelete(id: String) {
        uploads.remove(id)
        deletes += id
        changed()
    }

    fun deleteDone(id: String) {
        if (deletes.remove(id)) changed()
    }

    /** Forgets everything, owner included. For sign-out. */
    fun clear() {
        owner = ""
        uploads.clear()
        deletes.clear()
        changed()
    }

    private fun changed() {
        storage.write(json.encodeToString(MediaQueueSnapshot.serializer(), MediaQueueSnapshot(owner, uploads.values.toList(), deletes.toList())))
    }
}
