package com.olyxit.mellow

import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.FirebaseAIOnDeviceNotAvailableException
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceMode
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.InferenceSource
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Firebase AI Logic hybrid inference on Android. The SDK itself chooses between Gemini Nano
 * (AICore) and cloud Gemini according to the mode [com.olyxit.mellow.shared.ai.HybridRouter]
 * picked; on an emulator the on-device model is absent, so PREFER_ON_DEVICE falls back to cloud.
 */
@OptIn(PublicPreviewAPI::class)
class AndroidFirebaseAiBridge : InferenceBridge {

    override suspend fun generate(request: InferenceRequest): InferenceResult {
        val model = modelFor(request.mode, request.cloudModel, request.thinking, request.plainText)
        val timeoutMs = if (request.mode == InferenceMode.ONLY_IN_CLOUD) CLOUD_TIMEOUT_MS else GENERATE_TIMEOUT_MS
        val started = System.currentTimeMillis()
        try {
            val response = withTimeout(timeoutMs) { model.generateContent(request.prompt) }
            Log.i(TAG, "generate done in ${System.currentTimeMillis() - started} ms, source=${response.inferenceSource}")
            // Read from the SDK response, never assumed from the mode.
            val source = if (response.inferenceSource == com.google.firebase.ai.InferenceSource.ON_DEVICE) {
                InferenceSource.ON_DEVICE
            } else {
                InferenceSource.IN_CLOUD
            }
            return InferenceResult(text = response.text.orEmpty(), source = source, modelVersion = response.modelVersion)
        } catch (e: TimeoutCancellationException) {
            throw InferenceException(kindFor(null, request.mode), "The model did not answer within ${timeoutMs / 1000} seconds.")
        } catch (e: InferenceException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "generate failed after ${System.currentTimeMillis() - started} ms", e)
            throw InferenceException(kindFor(e, request.mode), e.message ?: e.toString())
        }
    }

    private fun kindFor(error: Exception?, mode: InferenceMode): InferenceException.Kind {
        val text = "${error?.javaClass?.simpleName.orEmpty()} ${error?.message.orEmpty()}".lowercase()
        return when {
            // An overloaded model counts as rate limited, so Plan Builder retries once on the fast model.
            "429" in text || "quota" in text || "resource_exhausted" in text ||
                "503" in text || "high demand" in text || "overloaded" in text -> InferenceException.Kind.RATE_LIMITED
            error is FirebaseAIOnDeviceNotAvailableException || mode == InferenceMode.ONLY_ON_DEVICE ->
                InferenceException.Kind.ON_DEVICE_UNAVAILABLE
            !AndroidServices.isOnline() -> InferenceException.Kind.OFFLINE
            else -> InferenceException.Kind.OTHER
        }
    }

    companion object {
        private const val TAG = "MellowAi"
        private const val GENERATE_TIMEOUT_MS = 60_000L
        private const val CLOUD_TIMEOUT_MS = 180_000L
        private const val PLAIN_OUTPUT_TOKENS = 256
        private const val JSON_OUTPUT_TOKENS = 512

        private val models = HashMap<String, GenerativeModel>()

        /** [plainText]: Milo's router and chat answers, which are free text rather than its JSON reply. */
        private fun modelFor(mode: InferenceMode, cloudModel: String, thinking: String? = null, plainText: Boolean = false): GenerativeModel = synchronized(models) {
            models.getOrPut("$mode|$cloudModel|${thinking.orEmpty()}|${if (plainText) "plain" else "json"}") {
                val level = when (thinking) {
                    "MINIMAL" -> ThinkingLevel.MINIMAL
                    "LOW" -> ThinkingLevel.LOW
                    "MEDIUM" -> ThinkingLevel.MEDIUM
                    "HIGH" -> ThinkingLevel.HIGH
                    else -> null
                }
                val sdkMode = when (mode) {
                    InferenceMode.ONLY_ON_DEVICE -> com.google.firebase.ai.InferenceMode.ONLY_ON_DEVICE
                    InferenceMode.PREFER_ON_DEVICE -> com.google.firebase.ai.InferenceMode.PREFER_ON_DEVICE
                    InferenceMode.ONLY_IN_CLOUD -> com.google.firebase.ai.InferenceMode.ONLY_IN_CLOUD
                }
                Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                    modelName = cloudModel,
                    generationConfig = generationConfig {
                        if (!plainText) responseMimeType = "application/json"
                        if (level != null) thinkingConfig = thinkingConfig { thinkingLevel = level }
                    },
                    // Without a limit Gemini Nano falls back to a short default reply length and
                    // stops mid-sentence. JSON replies carry actions, so they get more room.
                    onDeviceConfig = OnDeviceConfig(
                        mode = sdkMode,
                        maxOutputTokens = if (plainText) PLAIN_OUTPUT_TOKENS else JSON_OUTPUT_TOKENS
                    )
                )
            }
        }

        /** AVAILABLE, DOWNLOADABLE, DOWNLOADING or UNAVAILABLE, for the debug screen. */
        suspend fun onDeviceStatus(): String = try {
            val probe = modelFor(InferenceMode.PREFER_ON_DEVICE, "gemini-3.5-flash-lite")
            probe.onDeviceExtension?.checkStatus()?.toString() ?: "unsupported"
        } catch (e: Exception) {
            "unknown (${e.javaClass.simpleName})"
        }
    }
}
