package com.olyxit.mellow

import android.os.Build

import android.app.NotificationManager

import android.Manifest

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.GoogleAuthProvider
import java.lang.ref.WeakReference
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
import com.olyxit.mellow.shared.connect.HealthProvider
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import com.olyxit.mellow.shared.sync.SyncTransport
import com.olyxit.mellow.shared.sync.TransportReply
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

    private var activityRef = WeakReference<Activity>(null)

    /** The screen Google's account picker is shown over. */
    val activity: Activity? get() = activityRef.get()

    fun attach(activity: Activity) {
        activityRef = WeakReference(activity)
    }

    /** The OAuth web client id that the google-services plugin generates once Google sign-in is enabled. */
    fun webClientId(): String? {
        val app = context ?: return null
        val id = app.resources.getIdentifier("default_web_client_id", "string", app.packageName)
        return if (id == 0) null else app.getString(id).takeIf { it.isNotBlank() }
    }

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

    /** The unreadable snapshot, kept beside the real one so it can be recovered by hand. */
    override fun backup(raw: String) {
        runCatching { File(file.parentFile, file.name + ".unreadable").writeText(raw) }
            .onFailure { Log.w(TAG, "Could not set the unreadable snapshot aside", it) }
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
        "auth=${Firebase.auth.currentUser?.let { if (it.isAnonymous) "guest" else "google" } ?: "none"}",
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
            "cloud_thinking" to defaults.cloudThinking,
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
        // Blank is an answer here (the model's own default); with the defaults set, it is never blank by accident.
        cloudThinking = remoteConfig.getString("cloud_thinking"),
        iosInputTokenBudget = int("ios_input_token_budget", defaults.iosInputTokenBudget),
        androidInputTokenBudget = int("android_input_token_budget", defaults.androidInputTokenBudget),
        webInputTokenBudget = int("web_input_token_budget", defaults.webInputTokenBudget)
    )
}

actual fun isDeveloperBuild(): Boolean =
    AndroidServices.appContext?.let { it.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 } ?: false

actual fun isOnline(): Boolean = AndroidServices.isOnline()

/** Android's speech recognizer, on-device where the phone has it (see [AndroidVoice]). */
actual fun voiceAvailable(): Boolean = AndroidVoice.available(AndroidServices.appContext)
actual fun startVoice(onPartial: (String) -> Unit, onDone: (text: String?, error: String?) -> Unit) =
    AndroidVoice.start(AndroidServices.appContext, onPartial, onDone)
actual fun stopVoice() = AndroidVoice.stop()

/** Health Connect; asks for permission the first time (see [AndroidHealthConnect]). */
actual suspend fun readHealth(days: Int): HealthRead = AndroidHealthConnect.read(AndroidServices.appContext, days)

actual fun healthAvailable(): Boolean = AndroidHealthConnect.available(AndroidServices.appContext)

actual fun healthProvider(): HealthProvider? = HealthProvider.HEALTH_CONNECT
actual fun remindersAvailable(): Boolean = true

actual suspend fun askForNotifications(): Boolean {
    val context = AndroidServices.appContext ?: return false
    if (Build.VERSION.SDK_INT >= 33 && !AndroidPermissions.await(context, Manifest.permission.POST_NOTIFICATIONS)) return false
    return context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() ?: false
}

// Android asks by itself after sign-in ([askForNotifications]); there is nothing to tap for.
actual fun notificationsNeedATap(): Boolean = false

actual fun askForNotificationsFromTap(onResult: (Boolean) -> Unit) = onResult(false)

/** Local notifications from AlarmManager (see [AndroidReminders]). */
actual suspend fun scheduleReminders(reminders: List<PlannedReminder>): String =
    AndroidReminders.schedule(AndroidServices.appContext, reminders)

actual fun syncBaseUrl(): String = PRODUCTION_SYNC_URL

actual fun createSyncTransport(): SyncTransport = SyncTransport { url, bearerToken, jsonBody ->
    withContext(Dispatchers.IO) {
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setRequestProperty("Authorization", "Bearer $bearerToken")
                connection.outputStream.use { it.write(jsonBody.toByteArray()) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                TransportReply(status, stream?.bufferedReader()?.use { it.readText() }.orEmpty())
            } finally {
                connection.disconnect()
            }
        } catch (e: Exception) {
            TransportReply(0, e.message ?: e.toString())
        }
    }
}

actual suspend fun currentIdToken(): String? {
    if (!AndroidServices.firebaseReady) return null
    val user = Firebase.auth.currentUser ?: return null
    return user.getIdToken(false).awaitResult().getOrNull()?.token
}

actual suspend fun currentAccount(): Account? {
    if (!AndroidServices.firebaseReady) return null
    val user = Firebase.auth.currentUser ?: return null
    val label = user.email ?: user.providerData.firstOrNull { it.providerId == "google.com" }?.email ?: user.displayName
    return Account(user.uid, user.isAnonymous, label)
}

actual suspend fun signInWithGoogle(): SignInResult {
    if (!AndroidServices.firebaseReady) return SignInResult(null, "Firebase is not configured: add composeApp/google-services.json.")
    val activity = AndroidServices.activity ?: return SignInResult(currentAccount(), "There is no screen to show the sign-in on.")
    val clientId = AndroidServices.webClientId()
        ?: return SignInResult(currentAccount(), "google-services.json has no web client id. Enable Google sign-in in Firebase and download it again.")

    val idToken = try {
        val request = GetCredentialRequest.Builder().addCredentialOption(GetSignInWithGoogleOption.Builder(clientId).build()).build()
        val credential = CredentialManager.create(activity).getCredential(activity, request).credential
        if (credential !is CustomCredential || credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            return SignInResult(currentAccount(), "Google returned an unexpected kind of credential.")
        }
        GoogleIdTokenCredential.createFrom(credential.data).idToken
    } catch (e: GetCredentialCancellationException) {
        return SignInResult(currentAccount(), "Sign-in was cancelled.")
    } catch (e: Exception) {
        Log.w(TAG, "Google sign-in failed", e)
        return SignInResult(currentAccount(), e.message ?: "Google sign-in failed.")
    }

    val credential = GoogleAuthProvider.getCredential(idToken, null)
    val auth = Firebase.auth
    val guest = auth.currentUser?.takeIf { it.isAnonymous }
    // Upgrade the guest in place so its user id is kept; if this Google account already has a
    // Mellow user, switch to that one instead.
    var outcome = if (guest != null) guest.linkWithCredential(credential).awaitResult() else auth.signInWithCredential(credential).awaitResult()
    if (guest != null && outcome.exceptionOrNull() is FirebaseAuthUserCollisionException) {
        outcome = auth.signInWithCredential(credential).awaitResult()
    }
    return SignInResult(currentAccount(), outcome.exceptionOrNull()?.let { it.message ?: "Sign-in failed." })
}

actual suspend fun signOutToGuest(): SignInResult {
    if (!AndroidServices.firebaseReady) return SignInResult(null, "Firebase is not configured: add composeApp/google-services.json.")
    Firebase.auth.signOut()
    val outcome = Firebase.auth.signInAnonymously().awaitResult()
    return SignInResult(currentAccount(), outcome.exceptionOrNull()?.message)
}
