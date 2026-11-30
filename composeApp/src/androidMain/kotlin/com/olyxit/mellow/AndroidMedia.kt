package com.olyxit.mellow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.olyxit.mellow.shared.media.MediaFiles
import com.olyxit.mellow.shared.media.MediaLimits
import com.olyxit.mellow.shared.media.MediaReply
import com.olyxit.mellow.shared.media.MediaTransport
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "MellowMedia"

/** The system photo picker. It needs no permission: the user hands over one photo. */
object AndroidPhotoPicker {
    private var launcherRef = WeakReference<ActivityResultLauncher<PickVisualMediaRequest>>(null)
    private var pending: CompletableDeferred<Uri?>? = null

    /** Must run in the activity's onCreate (before it starts), as activity results require. */
    fun register(activity: ComponentActivity) {
        val launcher = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            pending?.complete(uri)
            pending = null
        }
        launcherRef = WeakReference(launcher)
    }

    suspend fun pick(context: Context?): PickedPhoto {
        context ?: return PickedPhoto.Failed("Photos are not available on this device.")
        val launcher = launcherRef.get() ?: return PickedPhoto.Failed("There is no screen to show the photo picker on.")
        // A second tap while the picker is open waits for the same answer.
        val waiting = pending ?: CompletableDeferred<Uri?>().also {
            pending = it
            runCatching {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }.onFailure { error ->
                Log.w(TAG, "The photo picker could not open", error)
                pending = null
                return PickedPhoto.Failed("The photo picker could not open.")
            }
        }
        val uri = waiting.await() ?: return PickedPhoto.Cancelled
        return withContext(Dispatchers.IO) {
            try {
                toJpeg(context.applicationContext, uri)?.let { PickedPhoto.Picked(it) } ?: PickedPhoto.Failed("That photo could not be read.")
            } catch (e: Exception) {
                Log.w(TAG, "Could not read the picked photo", e)
                PickedPhoto.Failed("That photo could not be read.")
            } catch (e: OutOfMemoryError) {
                PickedPhoto.Failed("That photo is too large to open.")
            }
        }
    }

    /** Decodes at reduced size, turns it upright, scales to the edge limit and re-encodes (which drops EXIF). */
    private fun toJpeg(context: Context, uri: Uri): ByteArray? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MediaLimits.MAX_EDGE_PX) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val scale = (MediaLimits.MAX_EDGE_PX.toFloat() / max(decoded.width, decoded.height)).coerceAtMost(1f)
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            }
            postScale(scale, scale)
        }
        val upright = if (matrix.isIdentity) decoded else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)

        // Lower the quality until it fits; a 1600 px photo is far under the limit at the first try.
        for (quality in intArrayOf(82, 70, 55, 40)) {
            val out = ByteArrayOutputStream()
            upright.compress(Bitmap.CompressFormat.JPEG, quality, out)
            if (out.size() <= MediaLimits.MAX_PHOTO_BYTES) return out.toByteArray()
        }
        return null
    }
}

/** Photos live in the app's private files directory, one file per id. */
class AndroidMediaFiles(private val directory: File) : MediaFiles {
    private fun file(id: String) = File(directory, "$id.jpg")

    override suspend fun read(id: String): ByteArray? = withContext(Dispatchers.IO) {
        runCatching { file(id).takeIf { it.exists() }?.readBytes() }.getOrNull()
    }

    override suspend fun write(id: String, bytes: ByteArray) {
        withContext(Dispatchers.IO) {
            runCatching {
                directory.mkdirs()
                val temp = File(directory, "$id.tmp")
                temp.writeBytes(bytes)
                if (!temp.renameTo(file(id))) file(id).writeBytes(bytes)
            }.onFailure { Log.w(TAG, "Could not keep a photo on this device", it) }
        }
    }

    override suspend fun delete(id: String) {
        withContext(Dispatchers.IO) { runCatching { file(id).delete() } }
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) { runCatching { directory.listFiles()?.forEach { it.delete() } } }
    }
}

private object NoMediaFiles : MediaFiles {
    override suspend fun read(id: String): ByteArray? = null
    override suspend fun write(id: String, bytes: ByteArray) {}
    override suspend fun delete(id: String) {}
    override suspend fun clear() {}
}

actual fun photosAvailable(): Boolean = AndroidServices.firebaseReady

actual suspend fun pickPhoto(): PickedPhoto = AndroidPhotoPicker.pick(AndroidServices.appContext)

actual fun createMediaFiles(): MediaFiles =
    AndroidServices.appContext?.let { AndroidMediaFiles(File(it.filesDir, "media")) } ?: NoMediaFiles

actual fun createMediaTransport(): MediaTransport = MediaTransport { method, url, bearerToken, body ->
    withContext(Dispatchers.IO) {
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.setRequestProperty("Authorization", "Bearer $bearerToken")
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "image/jpeg")
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                // Only a photo is worth reading; error bodies are short JSON nobody shows.
                val bytes = if (status in 200..299 && method == "GET") {
                    connection.inputStream.use { stream ->
                        val out = ByteArrayOutputStream()
                        val chunk = ByteArray(16 * 1024)
                        while (out.size() <= MediaLimits.MAX_PHOTO_BYTES) {
                            val read = stream.read(chunk)
                            if (read < 0) break
                            out.write(chunk, 0, read)
                        }
                        out.toByteArray()
                    }
                } else {
                    null
                }
                MediaReply(status, bytes)
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            MediaReply(0)
        }
    }
}

actual fun createMediaQueueStorage(): SnapshotStorage =
    AndroidServices.appContext?.let { FileSnapshotStorage(File(it.filesDir, "mellow.media.v1.json")) } ?: InMemorySnapshotStorage()
