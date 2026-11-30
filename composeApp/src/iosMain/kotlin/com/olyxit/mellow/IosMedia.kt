@file:OptIn(ExperimentalEncodingApi::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.media.MediaFiles
import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaReply
import com.olyxit.mellow.shared.media.MediaTransport
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import kotlin.coroutines.resume
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask

private fun decode(base64: String?): ByteArray? = base64?.let { runCatching { Base64.decode(it) }.getOrNull() }

/** The files themselves are read and written by Swift (SwiftMediaBridge.swift). */
private class IosMediaFiles(private val native: IosNativeServices) : MediaFiles {
    override suspend fun read(id: String): ByteArray? = decode(native.mediaRead(id))
    override suspend fun write(id: String, bytes: ByteArray) = native.mediaWrite(id, Base64.encode(bytes))
    override suspend fun delete(id: String) = native.mediaDelete(id)
    override suspend fun clear() = native.mediaClear()
}

private object NoMediaFiles : MediaFiles {
    override suspend fun read(id: String): ByteArray? = null
    override suspend fun write(id: String, bytes: ByteArray) {}
    override suspend fun delete(id: String) {}
    override suspend fun clear() {}
}

actual fun photosAvailable(): Boolean = IosServices.native != null

actual suspend fun pickPhoto(): PickedPhoto {
    val native = IosServices.native ?: return PickedPhoto.Failed("Photos are not available.")
    return suspendCancellableCoroutine { continuation ->
        native.pickPhoto(MediaLimits.MAX_EDGE_PX, MediaLimits.MAX_PHOTO_BYTES) { base64, error ->
            if (!continuation.isActive) return@pickPhoto
            val jpeg = decode(base64)
            continuation.resume(
                when {
                    jpeg != null -> PickedPhoto.Picked(jpeg)
                    error != null || base64 != null -> PickedPhoto.Failed(error ?: "That photo could not be read.")
                    else -> PickedPhoto.Cancelled
                }
            )
        }
    }
}

actual fun createMediaFiles(): MediaFiles = IosServices.native?.let { IosMediaFiles(it) } ?: NoMediaFiles

actual fun createMediaTransport(): MediaTransport = MediaTransport { method, url, bearerToken, body ->
    val native = IosServices.native ?: return@MediaTransport MediaReply(0)
    suspendCancellableCoroutine { continuation ->
        native.httpBytes(method, url, bearerToken, body?.let { Base64.encode(it) }) { status, reply ->
            if (continuation.isActive) continuation.resume(MediaReply(status.toIntOrNull() ?: 0, decode(reply)))
        }
    }
}

actual fun createMediaQueueStorage(): SnapshotStorage {
    val documents = NSFileManager.defaultManager.URLsForDirectory(NSDocumentDirectory, NSUserDomainMask).firstOrNull() as? NSURL
    val path = documents?.path ?: return InMemorySnapshotStorage()
    return FileSnapshotStorage("$path/mellow.media.v1.json")
}
