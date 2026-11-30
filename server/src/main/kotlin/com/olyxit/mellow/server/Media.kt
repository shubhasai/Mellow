package com.olyxit.mellow.server

import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaLinks
import com.olyxit.mellow.shared.media.MediaUsage
import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.cacheControl
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("com.olyxit.mellow.server.media")

/** What became of an upload. */
enum class MediaSaved { STORED, NOT_A_PHOTO, TOO_LARGE, ACCOUNT_FULL }

/**
 * Photos attached to notes, as plain files: one folder per account under [root], one JPEG per
 * photo id. The limits are the ones the apps check before uploading ([MediaLimits]); this is
 * where they are actually enforced.
 */
class MediaStore(
    private val root: File,
    private val maxPhotoBytes: Long = MediaLimits.MAX_PHOTO_BYTES,
    private val quotaBytes: Long = MediaLimits.QUOTA_BYTES,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val lastSweep = ConcurrentHashMap<String, Long>()

    /** Firebase user ids are plain letters and digits today; hashing keeps any future id safe as a folder name. */
    private fun folder(userId: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(userId.toByteArray(Charsets.UTF_8))
        return File(root, digest.joinToString("") { "%02x".format(it) }.take(40))
    }

    private fun file(userId: String, id: String): File? = if (MediaLinks.isId(id)) File(folder(userId), "${id.lowercase()}.jpg") else null

    /** Removes every photo kept for [userId], and their folder. Returns how many photos went. */
    @Synchronized
    fun deleteUser(userId: String): Int {
        val dir = folder(userId)
        val photos = dir.listFiles()?.count { it.name.endsWith(".jpg") } ?: 0
        dir.deleteRecursively()
        lastSweep.remove(userId)
        return photos
    }

    fun usedBytes(userId: String): Long = folder(userId).listFiles()?.filter { it.name.endsWith(".jpg") }?.sumOf { it.length() } ?: 0

    @Synchronized
    fun save(userId: String, id: String, bytes: ByteArray): MediaSaved {
        val target = file(userId, id) ?: return MediaSaved.NOT_A_PHOTO
        if (bytes.size > maxPhotoBytes) return MediaSaved.TOO_LARGE
        val jpeg = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        if (!jpeg) return MediaSaved.NOT_A_PHOTO
        // Sending the same photo again (a retry after a lost reply) replaces it and is not counted twice.
        val already = if (target.exists()) target.length() else 0
        if (usedBytes(userId) - already + bytes.size > quotaBytes) return MediaSaved.ACCOUNT_FULL

        target.parentFile.mkdirs()
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return MediaSaved.STORED
    }

    fun read(userId: String, id: String): ByteArray? = file(userId, id)?.takeIf { it.isFile }?.readBytes()

    /** True when there was a photo to delete. */
    @Synchronized
    fun delete(userId: String, id: String): Boolean = file(userId, id)?.delete() ?: false

    /**
     * Removes photos that no live row of the account refers to any more (a task deleted by Milo,
     * or on a device that never came back online to say so). [referenced] is called only when a
     * sweep is due: at most once a day per account. Photos newer than [graceMs] are left alone,
     * because their row may not have synced yet and a deleted task can still be brought back.
     */
    @Synchronized
    fun sweep(userId: String, graceMs: Long = SWEEP_GRACE_MS, referenced: () -> Set<String>): Int {
        val now = nowMs()
        val last = lastSweep[userId]
        if (last != null && now - last < SWEEP_EVERY_MS) return 0
        lastSweep[userId] = now
        val keep = referenced().map { it.lowercase() }.toSet()
        var removed = 0
        folder(userId).listFiles()?.forEach { photo ->
            val stale = now - photo.lastModified() > graceMs
            val orphan = photo.name.endsWith(".tmp") || photo.name.removeSuffix(".jpg") !in keep
            if (stale && orphan && photo.delete()) removed++
        }
        return removed
    }

    companion object {
        const val SWEEP_EVERY_MS = 24L * 60 * 60 * 1000
        const val SWEEP_GRACE_MS = 7L * 24 * 60 * 60 * 1000
    }
}

/** Reads the request body, giving up as soon as it is longer than [limit]. Null means too long. */
internal suspend fun ApplicationCall.bodyUpTo(limit: Long): ByteArray? {
    request.headers[HttpHeaders.ContentLength]?.toLongOrNull()?.let { if (it > limit) return null }
    val channel = receiveChannel()
    val out = ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    while (true) {
        val read = channel.readAvailable(chunk)
        if (read < 0) break
        out.write(chunk, 0, read)
        if (out.size() > limit) return null
    }
    return out.toByteArray()
}

/**
 * `PUT`, `GET` and `DELETE /media/{id}`. Every call needs a valid token and only ever touches the
 * caller's own folder; uploading also needs a signed-in account, not a guest. [user] replies 401
 * itself and returns null when the token is not valid.
 */
fun Route.mediaRoutes(media: MediaStore, store: SyncStore, user: suspend ApplicationCall.() -> VerifiedUser?) {
    put("/media/{id}") {
        val who = call.user() ?: return@put
        if (who.isGuest) {
            call.respond(HttpStatusCode.Forbidden, ErrorResponse("Sign in to add photos."))
            return@put
        }
        val id = call.parameters["id"].orEmpty()
        val bytes = call.bodyUpTo(MediaLimits.MAX_PHOTO_BYTES)
        if (bytes == null) {
            call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("A photo can be at most ${MediaLimits.MAX_PHOTO_BYTES / (1024 * 1024)} MB."))
            return@put
        }
        when (withContext(Dispatchers.IO) { media.save(who.userId, id, bytes) }) {
            MediaSaved.STORED -> {
                call.respond(HttpStatusCode.NoContent)
                // Housekeeping for this account, at most once a day; it never fails the upload.
                runCatching {
                    withContext(Dispatchers.IO) {
                        val removed = media.sweep(who.userId) { store.userData(who.userId).let { (targets, logs) -> MediaUsage.ids(targets, logs) } }
                        if (removed > 0) log.info("Removed {} photo(s) that no task refers to any more.", removed)
                    }
                }.onFailure { log.warn("Photo sweep failed: {}", it.message) }
            }
            MediaSaved.NOT_A_PHOTO -> call.respond(HttpStatusCode.BadRequest, ErrorResponse("That is not a photo Mellow can keep."))
            MediaSaved.TOO_LARGE -> call.respond(HttpStatusCode.PayloadTooLarge, ErrorResponse("That photo is too large."))
            MediaSaved.ACCOUNT_FULL -> call.respond(
                HttpStatusCode.PayloadTooLarge,
                ErrorResponse("Photo storage is full (${MediaLimits.QUOTA_BYTES / (1024 * 1024)} MB). Remove a photo to add another.")
            )
        }
    }

    get("/media/{id}") {
        val who = call.user() ?: return@get
        val bytes = withContext(Dispatchers.IO) { media.read(who.userId, call.parameters["id"].orEmpty()) }
        if (bytes == null) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("There is no such photo."))
            return@get
        }
        // Private to the account: a shared cache must never keep it.
        call.response.cacheControl(CacheControl.NoStore(CacheControl.Visibility.Private))
        call.respondBytes(bytes, ContentType.Image.JPEG)
    }

    delete("/media/{id}") {
        val who = call.user() ?: return@delete
        withContext(Dispatchers.IO) { media.delete(who.userId, call.parameters["id"].orEmpty()) }
        // Deleting what is already gone is fine: the caller wanted it gone.
        call.respond(HttpStatusCode.NoContent)
    }
}
