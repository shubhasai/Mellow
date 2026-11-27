package com.olyxit.mellow

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.appCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.playintegrity.PlayIntegrityAppCheckProviderFactory
import com.google.firebase.auth.auth
import com.google.firebase.remoteconfig.remoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings
import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

private const val TAG = "Mellow"

/** Process-wide Android services. [init] is called once from [MainActivity]. */
object AndroidServices {
    private var context: Context? = null

    /** False when the app was built without google-services.json. */
    var firebaseReady: Boolean = false
        private set
    var appCheckProvider: String = "none"
        private set

    val appContext: Context? get() = context

    fun init(appContext: Context) {
        if (context != null) return
        context = appContext

        firebaseReady = FirebaseApp.getApps(appContext).isNotEmpty()
        if (!firebaseReady) {
            Log.w(TAG, "Firebase is not configured: add composeApp/google-services.json.")
            return
        }

        // App Check must be installed before any other Firebase service is used. Debug builds
        // (emulator, sideloaded) print a debug token to logcat to register in the Firebase console.
        val debuggable = appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        Firebase.appCheck.installAppCheckProviderFactory(
            if (debuggable) DebugAppCheckProviderFactory.getInstance() else PlayIntegrityAppCheckProviderFactory.getInstance()
        )
        appCheckProvider = if (debuggable) "debug" else "playIntegrity"

        // Guest sign-in is best effort: the app works without it.
        if (Firebase.auth.currentUser == null) {
            Firebase.auth.signInAnonymously().addOnFailureListener { Log.w(TAG, "Anonymous sign-in unavailable", it) }
        }
    }

    fun isOnline(): Boolean {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

/** Awaits a Play Services task without pulling in another coroutines artifact. */
internal suspend fun <T> Task<T>.awaitResult(): Result<T> = suspendCancellableCoroutine { continuation ->
    addOnCompleteListener { task ->
        val error = task.exception
        continuation.resume(if (error != null) Result.failure(error) else runCatching { task.result })
    }
}

/** The snapshot lives in the app's private files directory. */
class FileSnapshotStorage(private val file: File) : SnapshotStorage {
    override fun read(): String? = runCatching { if (file.exists()) file.readText() else null }.getOrNull()

    override fun write(json: String) {
        runCatching {
            // Write then rename so a crash mid-write cannot leave a truncated snapshot.
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json)
            if (!temp.renameTo(file)) file.writeText(json)
        }.onFailure { Log.w(TAG, "Could not save the snapshot", it) }
    }
}

actual fun currentPlatform(): Platform = Platform.ANDROID

actual fun createInferenceBridge(): InferenceBridge =
    if (AndroidServices.firebaseReady) AndroidFirebaseAiBridge() else NotWiredBridge("Android (google-services.json missing)")

actual fun createSnapshotStorage(): SnapshotStorage =
    AndroidServices.appContext?.let { FileSnapshotStorage(File(it.filesDir, "mellow.snapshot.v1.json")) } ?: InMemorySnapshotStorage()

actual suspend fun describeBridgeStatus(): String {
    if (!AndroidServices.firebaseReady) return "configured=false (google-services.json missing)"
    return listOf(
        "configured=true",
        "onDevice=${AndroidFirebaseAiBridge.onDeviceStatus()}",
        "appCheck=${AndroidServices.appCheckProvider}",
        "auth=${if (Firebase.auth.currentUser != null) "guest" else "none"}",
        "online=${AndroidServices.isOnline()}"
    ).joinToString(" · ")
}

actual suspend fun fetchRemoteAiConfig(): AiConfig? {
    if (!AndroidServices.firebaseReady) return null
    val defaults = AiConfig()
    val remoteConfig = Firebase.remoteConfig
    remoteConfig.setConfigSettingsAsync(remoteConfigSettings { minimumFetchIntervalInSeconds = 3600 }).awaitResult()
    remoteConfig.setDefaultsAsync(
        mapOf(
            "fast_model" to defaults.fastModel,
            "deep_model" to defaults.deepModel,
            "ios_input_token_budget" to defaults.iosInputTokenBudget,
            "android_input_token_budget" to defaults.androidInputTokenBudget,
            "web_input_token_budget" to defaults.webInputTokenBudget
        )
    ).awaitResult()
    // A failed fetch still leaves the defaults (or the last activated values) readable.
    val fetched = remoteConfig.fetchAndActivate().awaitResult()
    if (fetched.isFailure) Log.w(TAG, "Remote Config fetch failed; using cached or default values", fetched.exceptionOrNull())

    fun text(key: String, fallback: String) = remoteConfig.getString(key).takeIf { it.isNotBlank() } ?: fallback
    fun int(key: String, fallback: Int) = remoteConfig.getLong(key).toInt().takeIf { it > 0 } ?: fallback
    return defaults.copy(
        fastModel = text("fast_model", defaults.fastModel),
        deepModel = text("deep_model", defaults.deepModel),
        iosInputTokenBudget = int("ios_input_token_budget", defaults.iosInputTokenBudget),
        androidInputTokenBudget = int("android_input_token_budget", defaults.androidInputTokenBudget),
        webInputTokenBudget = int("web_input_token_budget", defaults.webInputTokenBudget)
    )
}

actual fun isOnline(): Boolean = AndroidServices.isOnline()

// Voice, health and local reminders are iOS-only for now (see the build timeline's cut-list).
actual fun voiceAvailable(): Boolean = false
actual fun startVoice(onPartial: (String) -> Unit, onDone: (text: String?, error: String?) -> Unit) =
    onDone(null, "Voice input is not available on Android yet.")
actual fun stopVoice() {}
actual suspend fun readHealth(days: Int): HealthRead = HealthRead(emptyList(), "Health sync is not available on Android yet.")
actual suspend fun scheduleReminders(reminders: List<PlannedReminder>): String = "Local reminders are not available on Android yet."
