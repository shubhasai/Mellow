package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.Engine
import com.olyxit.mellow.shared.model.Route
import kotlinx.serialization.Serializable

enum class Platform { IOS, ANDROID, WEB }

/** Maps onto Firebase AI Logic's hybrid modes (and `HybridModel` / standalone models on iOS). */
enum class InferenceMode { ONLY_ON_DEVICE, PREFER_ON_DEVICE, ONLY_IN_CLOUD }

/** Where a response actually came from, as reported by the SDK. */
enum class InferenceSource { ON_DEVICE, IN_CLOUD }

enum class RouteBlock {
    /** Consent is still ASK: prompt the user before any cloud call. */
    NEEDS_CLOUD_CONSENT,

    /** Privacy Lock (consent NEVER): the feature needs the cloud and is switched off. */
    CLOUD_DISABLED,
    NEEDS_CONNECTION
}

/** Model ids and budgets; defaults mirror `remote_config.json` and are overridden by Remote Config. */
@Serializable
data class AiConfig(
    val fastModel: String = "gemini-3.5-flash-lite",
    val deepModel: String = "gemini-4-hydrogen",
    val iosInputTokenBudget: Int = 2500,
    val androidInputTokenBudget: Int = 2500,
    val webInputTokenBudget: Int = 6000,
    val cloudInputTokenBudget: Int = 30000
)

data class RouteDecision(
    /** null when [blocked]. */
    val mode: InferenceMode?,
    val cloudModel: String,
    val inputTokenBudget: Int,
    val blocked: RouteBlock? = null
)

data class ExecutionBadge(val engine: Engine, val route: Route, val label: String)

/**
 * Decides, with no model call, how a turn may run. The user's cloud consent is the gate:
 * nothing leaves the device unless they chose ALWAYS, or explicitly opened a cloud feature.
 */
object HybridRouter {

    fun decide(
        deep: Boolean,
        consent: CloudConsent,
        online: Boolean,
        platform: Platform,
        config: AiConfig = AiConfig()
    ): RouteDecision {
        val deviceBudget = when (platform) {
            Platform.IOS -> config.iosInputTokenBudget
            Platform.ANDROID -> config.androidInputTokenBudget
            Platform.WEB -> config.webInputTokenBudget
        }

        if (deep) {
            val blocked = when {
                consent == CloudConsent.NEVER -> RouteBlock.CLOUD_DISABLED
                consent == CloudConsent.ASK -> RouteBlock.NEEDS_CLOUD_CONSENT
                !online -> RouteBlock.NEEDS_CONNECTION
                else -> null
            }
            return RouteDecision(
                mode = if (blocked == null) InferenceMode.ONLY_IN_CLOUD else null,
                cloudModel = config.deepModel,
                inputTokenBudget = config.cloudInputTokenBudget,
                blocked = blocked
            )
        }

        // Quick turns always fit the on-device budget, so a cloud fallback sees the same small prompt.
        val mode = if (consent == CloudConsent.ALWAYS && online) InferenceMode.PREFER_ON_DEVICE else InferenceMode.ONLY_ON_DEVICE
        return RouteDecision(mode, config.fastModel, deviceBudget)
    }

    /** The badge shown on a reply, built from what the SDK reported rather than what was planned. */
    fun badge(source: InferenceSource, platform: Platform, deep: Boolean, trimmed: Boolean): ExecutionBadge = when {
        source == InferenceSource.IN_CLOUD && deep ->
            ExecutionBadge(Engine.CLOUD_GEMINI, Route.CLOUD_DEEP, "☁️ Cloud · deep")
        source == InferenceSource.IN_CLOUD ->
            ExecutionBadge(Engine.CLOUD_GEMINI, Route.CLOUD_FALLBACK, "☁️ Cloud · fallback")
        else -> {
            val engine = if (platform == Platform.IOS) Engine.APPLE_FOUNDATION_MODELS else Engine.GEMINI_NANO
            when {
                trimmed -> ExecutionBadge(engine, Route.ON_DEVICE_TRIMMED, "⚡ On-device · trimmed")
                engine == Engine.APPLE_FOUNDATION_MODELS -> ExecutionBadge(engine, Route.ON_DEVICE, "⚡ On-device · Apple Intelligence")
                else -> ExecutionBadge(engine, Route.ON_DEVICE, "⚡ On-device · Gemini Nano")
            }
        }
    }

    fun blockedMessage(block: RouteBlock): String = when (block) {
        RouteBlock.NEEDS_CLOUD_CONSENT -> "Plan Builder runs in the cloud. Allow cloud features in Settings to use it."
        RouteBlock.CLOUD_DISABLED -> "Privacy Lock is on, so cloud features like Plan Builder are switched off."
        RouteBlock.NEEDS_CONNECTION -> "Plan Builder requires an internet connection."
    }
}
