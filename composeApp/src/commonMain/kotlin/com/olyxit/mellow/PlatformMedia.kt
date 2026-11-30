package com.olyxit.mellow

import com.olyxit.mellow.shared.media.MediaFiles
import com.olyxit.mellow.shared.media.MediaQueue
import com.olyxit.mellow.shared.media.HttpMediaRemote
import com.olyxit.mellow.shared.media.MediaTransport
import com.olyxit.mellow.shared.media.MediaSync
import com.olyxit.mellow.shared.media.MediaUser
import com.olyxit.mellow.shared.store.SnapshotStorage

/** What came back from the system photo picker. */
sealed interface PickedPhoto {
    /** A JPEG no longer than [com.olyxit.mellow.shared.media.MediaLimits.MAX_EDGE_PX] on its long edge, with no location data. */
    class Picked(val jpeg: ByteArray) : PickedPhoto
    data object Cancelled : PickedPhoto
    data class Failed(val message: String) : PickedPhoto
}

/** Whether photos can be picked in this build (sign-in is configured and there is a picker). */
expect fun photosAvailable(): Boolean

/**
 * Opens the system photo picker (never the camera) and returns the chosen photo scaled down and
 * re-encoded as JPEG, which also drops its EXIF data. Asks for no permission on any platform.
 */
expect suspend fun pickPhoto(): PickedPhoto

/** Photos kept on this device by id. */
expect fun createMediaFiles(): MediaFiles

/** HTTP with a binary body, for sending photos to the sync server and fetching them back. */
expect fun createMediaTransport(): MediaTransport

/** Where the photo outbox is persisted, beside the store's snapshot. */
expect fun createMediaQueueStorage(): SnapshotStorage

fun createMediaSync(): MediaSync = MediaSync(
    queue = MediaQueue(createMediaQueueStorage()),
    files = createMediaFiles(),
    remote = HttpMediaRemote(syncBaseUrl(), createMediaTransport(), ::currentIdToken),
    baseUrl = syncBaseUrl(),
    user = { currentAccount()?.let { MediaUser(it.uid, it.isGuest) } }
)
