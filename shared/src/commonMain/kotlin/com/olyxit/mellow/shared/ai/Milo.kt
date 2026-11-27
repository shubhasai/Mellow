package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.store.LocalStore
import com.olyxit.mellow.shared.store.UndoBatch
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class InferenceRequest(
    val mode: InferenceMode,
    /** Cloud model for fallback (PREFER_ON_DEVICE) or the model to call (ONLY_IN_CLOUD). */
    val cloudModel: String,
    val prompt: String,
    /** JSON Schema for the reply, for engines that support constrained output. */
    val responseJsonSchema: String = AiSchema.RESPONSE_JSON_SCHEMA
)

data class InferenceResult(
    val text: String,
    /** Read from the SDK response (`inferenceSource` / `modelVersion`), never assumed. */
    val source: InferenceSource,
    val modelVersion: String? = null
)

class InferenceException(val kind: Kind, message: String) : Exception(message) {
    enum class Kind { ON_DEVICE_UNAVAILABLE, RATE_LIMITED, OFFLINE, OTHER }
}

/** Implemented per platform on top of the native Firebase AI Logic SDK. */
interface InferenceBridge {
    suspend fun generate(request: InferenceRequest): InferenceResult
}

/** Everything the UI needs to render one exchange with Milo. */
data class MiloTurn(
    val reply: String,
    val badge: ExecutionBadge? = null,
    /** Applied already; undo with [Milo.undo] and [undoBatchId]. */
    val applied: List<PlannedAction> = emptyList(),
    val undoBatchId: String? = null,
    /** Need a tap (or a spoken "yes"): pass to [Milo.confirm]. */
    val pending: List<PlannedAction> = emptyList(),
    val rejected: List<RejectedAction> = emptyList(),
    val blocked: RouteBlock? = null,
    val error: String? = null,
    val estimatedPromptTokens: Int = 0,
    /** Exactly what the model returned, for the debug screen. */
    val rawModelText: String? = null,
    /** Actions the parser had to skip because they were malformed. */
    val droppedActions: Int = 0
)

/**
 * One turn with Milo, end to end: route, build the prompt, run inference through the platform
 * bridge, parse, validate, apply the low-risk actions and hand back the rest for confirmation.
 */
class Milo(
    private val store: LocalStore,
    private val bridge: InferenceBridge,
    private val platform: Platform,
    private val now: () -> Instant = { Clock.System.now() },
    private val timeZone: TimeZone = TimeZone.currentSystemDefault()
) {
    var config: AiConfig = AiConfig()
    var consent: CloudConsent = CloudConsent.ASK
    var online: Boolean = true

    private val executor = ActionExecutor(store)
    private val histories = HashMap<String, ArrayDeque<ChatTurn>>()

    private fun today(at: Instant): LocalDate = at.toLocalDateTime(timeZone).date

    suspend fun send(
        message: String,
        scope: ChatScope = ChatScope.GLOBAL,
        targetId: String? = null,
        deep: Boolean = false
    ): MiloTurn {
        val decision = HybridRouter.decide(deep, consent, online, platform, config)
        val mode = decision.mode
        if (decision.blocked != null || mode == null) {
            val block = decision.blocked ?: RouteBlock.NEEDS_CONNECTION
            return MiloTurn(reply = HybridRouter.blockedMessage(block), blocked = block)
        }

        val at = now()
        val today = today(at)
        val historyKey = if (scope == ChatScope.TARGET_SCOPED) "target:$targetId" else "global"
        val history = histories.getOrPut(historyKey) { ArrayDeque() }
        val prompt = PromptBuilder.build(
            store.evaluator(),
            PromptRequest(scope, message, today, decision.inputTokenBudget, targetId, history.toList(), deep)
        )

        // Constrain references to the aliases this prompt actually lists.
        val schema = AiSchema.forAliases(prompt.targetAliases.keys)

        val result = try {
            try {
                bridge.generate(InferenceRequest(mode, decision.cloudModel, prompt.text, schema))
            } catch (e: InferenceException) {
                // The deep model has a small daily quota; fall back to the fast one once.
                if (deep && e.kind == InferenceException.Kind.RATE_LIMITED) {
                    bridge.generate(InferenceRequest(mode, config.fastModel, prompt.text, schema))
                } else {
                    throw e
                }
            }
        } catch (e: InferenceException) {
            val text = when (e.kind) {
                InferenceException.Kind.ON_DEVICE_UNAVAILABLE ->
                    "The on-device model isn't available right now, so nothing left your device. You can still log by hand."
                InferenceException.Kind.RATE_LIMITED -> "Milo has hit today's cloud limit. Try again later, or log by hand."
                InferenceException.Kind.OFFLINE -> "You're offline and this needs the cloud."
                InferenceException.Kind.OTHER -> "Milo couldn't answer just now."
            }
            return MiloTurn(reply = text, error = e.message, estimatedPromptTokens = prompt.estimatedTokens)
        }

        val parsed = AiResponseParser.parse(result.text)
        val ctx = ExecContext(today, at, prompt.targetAliases, prompt.logAliases, targetId.takeIf { scope == ChatScope.TARGET_SCOPED }, timeZone)
        val plan = executor.plan(parsed.response.actions, ctx)
        val batch = executor.apply(plan.auto, at)

        // Never let the model claim a change that the executor refused.
        val nothingAccepted = plan.auto.isEmpty() && plan.pending.isEmpty() && plan.rejected.isNotEmpty()
        val reply = when {
            nothingAccepted -> plan.rejected.map { it.reason }.distinct().joinToString(" ") + " Nothing was changed."
            else -> parsed.response.reply.ifBlank { if (plan.auto.isNotEmpty()) "Done." else "I didn't catch anything to change." }
        }
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()

        return MiloTurn(
            reply = reply,
            badge = HybridRouter.badge(result.source, platform, deep, prompt.trimmed),
            applied = plan.auto,
            undoBatchId = batch?.id,
            pending = plan.pending,
            rejected = plan.rejected,
            estimatedPromptTokens = prompt.estimatedTokens,
            rawModelText = result.text,
            droppedActions = parsed.droppedActions
        )
    }

    /** Applies previewed or confirmed actions from an earlier [MiloTurn.pending]. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = executor.apply(pending, now())

    /** Undoes the given batch, or the most recent one. Works after a restart. */
    fun undo(batchId: String? = null): UndoBatch? = executor.undo(now(), batchId)
}
