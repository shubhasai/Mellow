package com.olyxit.mellow

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Asks for one runtime permission at a time from code that has no screen of its own (voice,
 * reminders). [MainActivity] calls [register]; requests made while one is showing wait their turn.
 */
object AndroidPermissions {
    private val main = Handler(Looper.getMainLooper())
    private var launcherRef = WeakReference<ActivityResultLauncher<String>>(null)
    private val waiting = ArrayDeque<Pair<String, (Boolean) -> Unit>>()
    private var current: ((Boolean) -> Unit)? = null

    /** Must run in the activity's onCreate (before it starts), as activity results require. */
    fun register(activity: ComponentActivity) {
        val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val done = current
            current = null
            done?.invoke(granted)
            next()
        }
        launcherRef = WeakReference(launcher)
        // A request left over from a screen that was closed would otherwise block the queue.
        current?.invoke(false)
        current = null
    }

    fun granted(context: Context, permission: String): Boolean =
        runCatching { context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    /** Calls [onResult] on the main thread; shows the system prompt only when not already granted. */
    fun request(context: Context, permission: String, onResult: (Boolean) -> Unit) {
        main.post {
            if (granted(context, permission)) {
                onResult(true)
            } else {
                waiting.addLast(permission to onResult)
                if (current == null) next()
            }
        }
    }

    suspend fun await(context: Context, permission: String): Boolean = suspendCancellableCoroutine { continuation ->
        request(context, permission) { granted -> if (continuation.isActive) continuation.resume(granted) }
    }

    private fun next() {
        val (permission, onResult) = waiting.removeFirstOrNull() ?: return
        val launcher = launcherRef.get()
        if (launcher == null) {
            onResult(false)
            next()
            return
        }
        current = onResult
        runCatching { launcher.launch(permission) }.onFailure {
            Log.w("Mellow", "Could not ask for $permission", it)
            current = null
            onResult(false)
            next()
        }
    }
}
