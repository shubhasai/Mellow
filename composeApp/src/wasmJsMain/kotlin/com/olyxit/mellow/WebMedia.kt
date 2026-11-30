@file:OptIn(ExperimentalWasmJsInterop::class, ExperimentalEncodingApi::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.media.MediaFiles
import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaReply
import com.olyxit.mellow.shared.media.MediaTransport
import com.olyxit.mellow.shared.store.SnapshotStorage
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.Promise
import kotlinx.coroutines.await
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// ---- JS interop: the photo functions firebaseBridge.mjs publishes on window.mellowBridge ----

private fun jsMediaBridgeLoaded(): Boolean = js("typeof window.mellowBridge !== 'undefined'")
private fun jsPickPhoto(maxEdge: Int, maxBytes: Int): Promise<JsString> = js("window.mellowBridge.pickPhoto(maxEdge, maxBytes)")
private fun jsMediaRead(id: String): Promise<JsString?> = js("window.mellowBridge.mediaRead(id)")
private fun jsMediaWrite(id: String, base64: String): Promise<JsString> = js("window.mellowBridge.mediaWrite(id, base64)")
private fun jsMediaDelete(id: String): Promise<JsString> = js("window.mellowBridge.mediaDelete(id)")
private fun jsMediaClear(): Promise<JsString> = js("window.mellowBridge.mediaClear()")
private fun jsHttpBytes(method: String, url: String, bearer: String, bodyBase64: String?): Promise<JsString> =
    js("window.mellowBridge.httpBytes(method, url, bearer, bodyBase64)")

/** The bridge is an ES module, which the browser runs after the app's own script. False if it never loads. */
private suspend fun mediaBridgeReady(): Boolean {
    var waited = 0
    while (!jsMediaBridgeLoaded()) {
        if (waited >= 10_000) return false
        delay(50)
        waited += 50
    }
    return true
}

private fun decode(base64: String?): ByteArray? = base64?.let { runCatching { Base64.decode(it) }.getOrNull() }

/** Photos kept in this browser (IndexedDB). */
private class WebMediaFiles : MediaFiles {
    override suspend fun read(id: String): ByteArray? = try {
        if (mediaBridgeReady()) decode(jsMediaRead(id).await<JsString?>()?.toString()) else null
    } catch (e: Throwable) {
        null
    }

    override suspend fun write(id: String, bytes: ByteArray) {
        try {
            if (mediaBridgeReady()) jsMediaWrite(id, Base64.encode(bytes)).await<JsString>()
        } catch (e: Throwable) {
        }
    }

    override suspend fun delete(id: String) {
        try {
            if (mediaBridgeReady()) jsMediaDelete(id).await<JsString>()
        } catch (e: Throwable) {
        }
    }

    override suspend fun clear() {
        try {
            if (mediaBridgeReady()) jsMediaClear().await<JsString>()
        } catch (e: Throwable) {
        }
    }
}

actual fun photosAvailable(): Boolean = true

actual suspend fun pickPhoto(): PickedPhoto = try {
    if (!mediaBridgeReady()) {
        PickedPhoto.Failed("Photos are not available right now.")
    } else {
        val reply = Json.parseToJsonElement(
            jsPickPhoto(MediaLimits.MAX_EDGE_PX, MediaLimits.MAX_PHOTO_BYTES.toInt()).await<JsString>().toString()
        ).jsonObject
        val jpeg = decode(reply["jpeg"]?.jsonPrimitive?.contentOrNull)
        val error = reply["error"]?.jsonPrimitive?.contentOrNull
        when {
            jpeg != null -> PickedPhoto.Picked(jpeg)
            error != null -> PickedPhoto.Failed(error)
            else -> PickedPhoto.Cancelled
        }
    }
} catch (e: Throwable) {
    PickedPhoto.Failed("That photo could not be read.")
}

actual fun createMediaFiles(): MediaFiles = WebMediaFiles()

actual fun createMediaTransport(): MediaTransport = MediaTransport { method, url, bearerToken, body ->
    try {
        if (!mediaBridgeReady()) {
            MediaReply(0)
        } else {
            val reply = Json.parseToJsonElement(
                jsHttpBytes(method, url, bearerToken, body?.let { Base64.encode(it) }).await<JsString>().toString()
            ).jsonObject
            MediaReply(reply["status"]?.jsonPrimitive?.intOrNull ?: 0, decode(reply["body"]?.jsonPrimitive?.contentOrNull))
        }
    } catch (e: Throwable) {
        MediaReply(0)
    }
}

actual fun createMediaQueueStorage(): SnapshotStorage = LocalStorageSnapshot("mellow.media.v1")
