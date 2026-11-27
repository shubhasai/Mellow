@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.InferenceSource
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage
import kotlin.coroutines.resume
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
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
     * errorKind is an [InferenceException.Kind] name.
     */
    fun generate(mode: String, cloudModel: String, prompt: String, onDone: (String?, String?, String?, String?) -> Unit)

    /** One line for the debug screen. */
    fun statusLine(): String

    /** Remote Config values as a JSON object keyed like remote_config.json, or null. */
    fun fetchRemoteConfig(onDone: (String?) -> Unit)

    fun isOnline(): Boolean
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
            native.generate(request.mode.name, request.cloudModel, request.prompt) { text, modelVersion, errorKind, errorMessage ->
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
            iosInputTokenBudget = int("ios_input_token_budget") ?: defaults.iosInputTokenBudget,
            androidInputTokenBudget = int("android_input_token_budget") ?: defaults.androidInputTokenBudget,
            webInputTokenBudget = int("web_input_token_budget") ?: defaults.webInputTokenBudget
        )
    }.getOrNull()
}

actual fun isOnline(): Boolean = IosServices.native?.isOnline() ?: true
