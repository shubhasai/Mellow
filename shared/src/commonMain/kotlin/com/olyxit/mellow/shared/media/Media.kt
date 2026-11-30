package com.olyxit.mellow.shared.media

import com.olyxit.mellow.shared.model.Attachment
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog

/** The sync server enforces the same numbers (server/.../Media.kt reads them from here). */
object MediaLimits {
    /** One photo, after the device has scaled it down and re-encoded it as JPEG. */
    const val MAX_PHOTO_BYTES: Long = 2L * 1024 * 1024

    /** Everything one account may keep. */
    const val QUOTA_BYTES: Long = 50L * 1024 * 1024

    /** Longest edge a picked photo is scaled down to before it is saved. */
    const val MAX_EDGE_PX: Int = 1600
}

/**
 * One uploaded photo on the Mellow sync server. The id is made on the device when the photo is
 * picked, so the address is known before a single byte is sent. The server keeps each account's
 * photos apart: the same address only ever answers to the account that uploaded it.
 */
data class MediaRef(val base: String, val id: String) {
    /**
     * The address kept on the attachment. It needs the owner's sign-in: it identifies the photo,
     * it is not a link that opens in a browser.
     */
    val url: String get() = "$base/media/$id"
}

object MediaLinks {
    private const val UUID = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    private val ID = Regex("^$UUID$")
    private val LINK = Regex("^(https?://[^/?#\\s]+)/media/($UUID)$")

    /** Photo ids are UUIDs; the server refuses anything else, so an id can never name another file. */
    fun isId(id: String): Boolean = ID.matches(id)

    /** The photo [url] points at, or null when it is an ordinary link. */
    fun parse(url: String): MediaRef? = LINK.matchEntire(url)?.let { MediaRef(it.groupValues[1], it.groupValues[2]) }

    fun isUploadedPhoto(attachment: Attachment): Boolean = parse(attachment.url) != null
}

object MediaUsage {
    /**
     * Bytes of the photos the given rows refer to, each photo counted once. Sizes travel on the
     * attachment, so this agrees across devices without asking the server (which keeps the real count).
     */
    fun usedBytes(targets: Collection<Target>, logs: Collection<TargetLog> = emptyList()): Long =
        sizesById(targets, logs).values.sum()

    /** Ids of the photos the given rows refer to. */
    fun ids(targets: Collection<Target>, logs: Collection<TargetLog> = emptyList()): Set<String> = sizesById(targets, logs).keys

    internal fun sizesById(targets: Collection<Target>, logs: Collection<TargetLog>): MutableMap<String, Long> {
        val sizes = LinkedHashMap<String, Long>()
        fun take(attachments: List<Attachment>) = attachments.forEach { a ->
            val ref = MediaLinks.parse(a.url) ?: return@forEach
            sizes[ref.id] = maxOf(sizes[ref.id] ?: 0, a.bytes)
        }
        targets.forEach { if (!it.isDeleted) take(it.attachments) }
        logs.forEach { if (!it.isDeleted) take(it.attachments) }
        return sizes
    }
}
