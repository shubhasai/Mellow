@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.InferenceSource
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthProvider
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.connect.HealthSample
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import com.olyxit.mellow.shared.sync.SyncTransport
import com.olyxit.mellow.shared.sync.TransportReply
import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * What the Swift side of the app provides. The Firebase Apple SDKs are Swift-only, so
 * `SwiftFirebaseAiBridge.swift` implements this and registers itself at launch.
 * Callbacks may be invoked on any thread.
 */
interface IosNativeServices {
    /**
     * Runs one prompt. [mode] is an [com.olyxit.mellow.shared.ai.InferenceMode] name. Exactly one
     * of text or errorKind is non-null in [onDone] (text, modelVersion, errorKind, errorMessage);
     * errorKind is an [InferenceException.Kind] name. [plainText] asks for free text: no guided
     * generation of Milo's JSON reply.
     */
    fun generate(mode: String, cloudModel: String, prompt: String, thinking: String?, plainText: Boolean, onDone: (String?, String?, String?, String?) -> Unit)

    /** One line for the debug screen. */
    fun statusLine(): String

    /** Remote Config values as a JSON object keyed like remote_config.json, or null. */
    fun fetchRemoteConfig(onDone: (String?) -> Unit)

    fun isOnline(): Boolean

    /** On-device speech recognition. Callbacks arrive on the main thread; onDone fires once (text, error). */
    fun startVoice(onPartial: (String) -> Unit, onDone: (String?, String?) -> Unit)

    fun stopVoice()

    /**
     * HealthKit readings for the last [days] days as JSON:
     * `{"samples":[{"source":"HEALTH_STEPS","date":"2026-11-27","hour":9,"value":640}],"message":null}`.
     * `hour` is absent for daily values.
     */
    fun readHealth(days: Int, onDone: (String?) -> Unit)

    /** Whether HealthKit can be used on this device (`HKHealthStore.isHealthDataAvailable()`). Asks for nothing. */
    fun healthAvailable(): Boolean

    /**
     * Replaces the pending local notifications. [json] is a list of
     * `{"id","title","body","year","month","day","hour","minute"}`. onDone gets a one-line summary.
     */
    fun scheduleReminders(json: String, onDone: (String) -> Unit)

    /** A fresh Firebase ID token for the signed-in user, or null. */
    fun idToken(onDone: (String?) -> Unit)

    /** JSON POST with a bearer token. onDone gets (HTTP status as text, or "0" if unreachable; body). */
    fun httpPost(url: String, bearerToken: String, body: String, onDone: (String, String) -> Unit)

    /** The signed-in user as `{"uid","isGuest","label"}`, or null. */
    fun account(): String?

    /** Google sign-in. onDone gets (account JSON as in [account], error message); the error is null on success. */
    fun signInWithGoogle(onDone: (String?, String?) -> Unit)

    /** Signs out and continues as a new guest. Same callback shape as [signInWithGoogle]. */
    fun signOut(onDone: (String?, String?) -> Unit)

    // Photos. Bytes cross the bridge as base64 text, like everything else here crosses as text.

    /**
     * Opens the system photo picker (PHPicker, no permission needed). onDone gets (JPEG as base64,
     * error): the photo is scaled so its long edge is at most [maxEdge] and is at most [maxBytes];
     * both null means the user cancelled.
     */
    fun pickPhoto(maxEdge: Int, maxBytes: Long, onDone: (String?, String?) -> Unit)

    /**
     * One request to the sync server with a bearer token and an optional JPEG body ([bodyBase64]).
     * onDone gets (HTTP status as text, or "0" if unreachable; the reply body as base64 for a
     * successful GET, otherwise null).
     */
    fun httpBytes(method: String, url: String, bearerToken: String, bodyBase64: String?, onDone: (String, String?) -> Unit)

    /** Photos kept on this device by id, as base64. */
    fun mediaRead(id: String): String?
    fun mediaWrite(id: String, base64: String)
    fun mediaDelete(id: String)
    fun mediaClear()
}

/** Swift calls [register] from `iOSApp.init()` before the first screen is shown. */
object IosServices {
    var native: IosNativeServices? = null
        private set

    fun register(services: IosNativeServices) {
        native = services
    }

    /** `modelVersion` the Firebase SDK reports when Apple's on-device model answered. */
    const val SYSTEM_MODEL_NAME = "apple-foundation-models-system-language-model"
}

class IosInferenceBridge(private val native: IosNativeServices) : InferenceBridge {
    override suspend fun generate(request: InferenceRequest): InferenceResult =
        suspendCancellableCoroutine { continuation ->
            native.generate(request.mode.name, request.cloudModel, request.prompt, request.thinking, request.plainText) { text, modelVersion, errorKind, errorMessage ->
                if (!continuation.isActive) return@generate
                if (text != null) {
                    // Read from the SDK response, never assumed from the mode.
                    val source = if (modelVersion == IosServices.SYSTEM_MODEL_NAME) InferenceSource.ON_DEVICE else InferenceSource.IN_CLOUD
                    continuation.resume(InferenceResult(text, source, modelVersion))
                } else {
                    val kind = runCatching { InferenceException.Kind.valueOf(errorKind ?: "OTHER") }.getOrDefault(InferenceException.Kind.OTHER)
                    continuation.resumeWith(Result.failure(InferenceException(kind, errorMessage ?: "Unknown error")))
                }
            }
        }
}

/** The snapshot lives in the app's Documents directory. */
class FileSnapshotStorage(private val path: String) : SnapshotStorage {
    override fun read(): String? =
        if (NSFileManager.defaultManager.fileExistsAtPath(path)) {
            NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        } else {
            null
        }

    override fun write(json: String) {
        // atomically = true writes to a temporary file first, so a crash cannot truncate the snapshot.
        NSString.create(string = json).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }

    /** The unreadable snapshot, kept beside the real one so it can be recovered by hand. */
    override fun backup(raw: String) {
        NSString.create(string = raw).writeToFile("$path.unreadable", atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }
}

actual fun currentPlatform(): Platform = Platform.IOS

actual fun createInferenceBridge(): InferenceBridge =
    IosServices.native?.let(::IosInferenceBridge) ?: NotWiredBridge("iOS (Swift bridge not registered)")

actual fun createSnapshotStorage(): SnapshotStorage {
    val documents = NSFileManager.defaultManager.URLsForDirectory(NSDocumentDirectory, NSUserDomainMask).firstOrNull() as? NSURL
    val path = documents?.path ?: return InMemorySnapshotStorage()
    return FileSnapshotStorage("$path/mellow.snapshot.v1.json")
}

actual suspend fun describeBridgeStatus(): String =
    IosServices.native?.statusLine() ?: "Swift bridge not registered"

actual suspend fun fetchRemoteAiConfig(): AiConfig? {
    val native = IosServices.native ?: return null
    val json = suspendCancellableCoroutine<String?> { continuation ->
        native.fetchRemoteConfig { value -> if (continuation.isActive) continuation.resume(value) }
    } ?: return null
    return runCatching {
        val remote = Json.parseToJsonElement(json).jsonObject
        val defaults = AiConfig()
        fun text(key: String) = remote[key]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        fun int(key: String) = remote[key]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
        defaults.copy(
            fastModel = text("fast_model") ?: defaults.fastModel,
            deepModel = text("deep_model") ?: defaults.deepModel,
            // Blank is an answer here (the model's own default), so it is not replaced by the fallback.
            cloudThinking = remote["cloud_thinking"]?.jsonPrimitive?.contentOrNull ?: defaults.cloudThinking,
            iosInputTokenBudget = int("ios_input_token_budget") ?: defaults.iosInputTokenBudget,
            androidInputTokenBudget = int("android_input_token_budget") ?: defaults.androidInputTokenBudget,
            webInputTokenBudget = int("web_input_token_budget") ?: defaults.webInputTokenBudget
        )
    }.getOrNull()
}

@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
actual fun isDeveloperBuild(): Boolean = kotlin.native.Platform.isDebugBinary

actual fun isOnline(): Boolean = IosServices.native?.isOnline() ?: true

actual fun voiceAvailable(): Boolean = IosServices.native != null

actual fun startVoice(onPartial: (String) -> Unit, onDone: (text: String?, error: String?) -> Unit) {
    val native = IosServices.native ?: return onDone(null, "Swift bridge not registered")
    native.startVoice(onPartial, onDone)
}

actual fun stopVoice() {
    IosServices.native?.stopVoice()
}

actual suspend fun readHealth(days: Int): HealthRead {
    val native = IosServices.native ?: return HealthRead(emptyList(), "Swift bridge not registered")
    val json = suspendCancellableCoroutine<String?> { continuation ->
        native.readHealth(days) { value -> if (continuation.isActive) continuation.resume(value) }
    } ?: return HealthRead(emptyList(), "HealthKit returned nothing.")
    return runCatching {
        val root = Json.parseToJsonElement(json).jsonObject
        val samples = root["samples"]?.jsonArray.orEmpty().mapNotNull { element ->
            val item = element.jsonObject
            val source = runCatching { DataSource.valueOf(item.getValue("source").jsonPrimitive.content) }.getOrNull()
            val value = item["value"]?.jsonPrimitive?.doubleOrNull
            if (source == null || value == null) return@mapNotNull null
            HealthSample(
                source = source,
                date = LocalDate.parse(item.getValue("date").jsonPrimitive.content),
                hour = item["hour"]?.jsonPrimitive?.intOrNull,
                value = value
            )
        }
        HealthRead(samples, root["message"]?.jsonPrimitive?.contentOrNull)
    }.getOrElse { HealthRead(emptyList(), "Could not read the HealthKit reply: ${it.message}") }
}

actual fun healthAvailable(): Boolean = IosServices.native?.healthAvailable() == true

actual fun healthProvider(): HealthProvider? = HealthProvider.APPLE_HEALTH

actual fun remindersAvailable(): Boolean = IosServices.native != null

// The Swift scheduler asks for permission on every call (iOS shows the prompt only once) and
// says so when it is refused. An empty plan clears pending reminders; the caller plans them again.
// iOS asks by itself after sign-in ([askForNotifications]); there is nothing to tap for.
actual fun notificationsNeedATap(): Boolean = false

actual fun askForNotificationsFromTap(onResult: (Boolean) -> Unit) = onResult(false)

actual suspend fun askForNotifications(): Boolean =
    remindersAvailable() && !scheduleReminders(emptyList()).startsWith("Notifications are not allowed")

actual suspend fun scheduleReminders(reminders: List<PlannedReminder>): String {
    val native = IosServices.native ?: return "Swift bridge not registered"
    val json = buildJsonArray {
        for (reminder in reminders) {
            val (hour, minute) = reminder.time.split(":").map { it.toIntOrNull() ?: 0 }.let { it[0] to it.getOrElse(1) { 0 } }
            add(buildJsonObject {
                put("id", reminder.id)
                put("title", reminder.title)
                put("body", "Due at ${reminder.time}. Tap to log it in Mellow.")
                put("year", reminder.date.year)
                put("month", reminder.date.monthNumber)
                put("day", reminder.date.day)
                put("hour", hour)
                put("minute", minute)
            })
        }
    }.toString()
    return suspendCancellableCoroutine { continuation ->
        native.scheduleReminders(json) { summary -> if (continuation.isActive) continuation.resume(summary) }
    }
}

actual fun syncBaseUrl(): String = PRODUCTION_SYNC_URL

actual fun createSyncTransport(): SyncTransport = SyncTransport { url, bearerToken, jsonBody ->
    val native = IosServices.native ?: return@SyncTransport TransportReply(0, "Swift bridge not registered")
    suspendCancellableCoroutine { continuation ->
        native.httpPost(url, bearerToken, jsonBody) { status, body ->
            if (continuation.isActive) continuation.resume(TransportReply(status.toIntOrNull() ?: 0, body))
        }
    }
}

actual suspend fun currentIdToken(): String? {
    val native = IosServices.native ?: return null
    return suspendCancellableCoroutine { continuation ->
        native.idToken { token -> if (continuation.isActive) continuation.resume(token) }
    }
}

private fun parseAccount(json: String?): Account? = runCatching {
    val item = Json.parseToJsonElement(json ?: return null).jsonObject
    Account(
        uid = item.getValue("uid").jsonPrimitive.content,
        isGuest = item["isGuest"]?.jsonPrimitive?.contentOrNull != "false",
        label = item["label"]?.jsonPrimitive?.contentOrNull
    )
}.getOrNull()

actual suspend fun currentAccount(): Account? = parseAccount(IosServices.native?.account())

private suspend fun accountCall(call: IosNativeServices.(onDone: (String?, String?) -> Unit) -> Unit): SignInResult {
    val native = IosServices.native ?: return SignInResult(null, "Swift bridge not registered")
    return suspendCancellableCoroutine { continuation ->
        native.call { account, error -> if (continuation.isActive) continuation.resume(SignInResult(parseAccount(account), error)) }
    }
}

actual suspend fun signInWithGoogle(): SignInResult = accountCall { signInWithGoogle(it) }
actual suspend fun signOutToGuest(): SignInResult = accountCall { signOut(it) }
