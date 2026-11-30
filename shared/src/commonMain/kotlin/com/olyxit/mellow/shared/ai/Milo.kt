package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.ChangeKind
import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.FindingKind
import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.SuggestedChange
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.ChatRecord
import com.olyxit.mellow.shared.store.LocalStore
import com.olyxit.mellow.shared.store.UndoBatch
import kotlin.coroutines.cancellation.CancellationException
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
    val droppedActions: Int = 0,
    /** The id of this exchange in the local history, when it was recorded. */
    val historyId: String? = null,
    /** For a review question: what the logs show, most useful first, worked out without a model. */
    val findings: List<Finding> = emptyList(),
    /** The reply was put together from [findings] on this device, without a language model. */
    val answeredLocally: Boolean = false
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

    /** The user's override of which model answers; AUTO leaves it to [HybridRouter]. */
    var modelChoice: ModelChoice = ModelChoice.AUTO

    private val executor = ActionExecutor(store)
    private val histories = HashMap<String, ArrayDeque<ChatTurn>>()

    private fun today(at: Instant): LocalDate = at.toLocalDateTime(timeZone).date

    suspend fun send(
        message: String,
        scope: ChatScope = ChatScope.GLOBAL,
        targetId: String? = null,
        deep: Boolean = false,
        /**
         * The still-open [MiloTurn.pending] of an earlier turn. When given, this message changes
         * that draft plan instead of starting over, and the returned pending list is the whole
         * revised plan (pass that to [confirm], not the old one).
         */
        revising: List<PlannedAction> = emptyList(),
        /**
         * The user tapped "Allow once" on a cloud prompt: this turn alone may use the cloud.
         * The saved consent is not touched, and Privacy Lock (NEVER) still wins.
         */
        allowCloudOnce: Boolean = false
    ): MiloTurn {
        val turnConsent = if (allowCloudOnce && consent == CloudConsent.ASK) CloudConsent.ALWAYS else consent
        val decision = HybridRouter.decide(deep, turnConsent, online, platform, config, modelChoice)
        val mode = decision.mode
        if (decision.blocked != null || mode == null) {
            val block = decision.blocked ?: RouteBlock.NEEDS_CONNECTION
            return MiloTurn(reply = HybridRouter.blockedMessage(block, deep), blocked = block)
        }

        val at = now()
        val today = today(at)
        val evaluator = store.evaluator()
        // A review question gets findings worked out from the logs, so the answer rests on real numbers.
        val review = !deep && revising.isEmpty() && ReviewQuestion.matches(message)
        val findings = if (review) findingsFor(evaluator, message, scope, targetId, today) else emptyList()
        // The draft as it stands: later writes to the same target win, removed parts are gone.
        val draftTargets = LinkedHashMap<String, com.olyxit.mellow.shared.model.Target>()
            .apply { revising.forEach { action -> action.targetWrites.forEach { put(it.id, it) } } }
            .values.filter { !it.isDeleted }
        val historyKey = if (scope == ChatScope.TARGET_SCOPED) "target:$targetId" else "global"
        // After a restart the last exchanges come back from the history kept on this device.
        val history = histories.getOrPut(historyKey) {
            ArrayDeque(store.chatHistory(historyKey).takeLast(2).map { ChatTurn(it.message, it.reply) })
        }
        val prompt = PromptBuilder.build(
            evaluator,
            PromptRequest(scope, message, today, decision.inputTokenBudget, targetId, history.toList(), deep, draftTargets, findings)
        )

        // Constrain references to the aliases this prompt actually lists.
        val schema = AiSchema.forAliases(prompt.targetAliases.keys)

        // Changing a draft is a small edit to a plan that already exists: the fast model does it
        // in seconds, where the deep planner can take over a minute.
        val cloudModel = if (revising.isNotEmpty()) config.fastModel else decision.cloudModel

        val result = try {
            try {
                bridge.generate(InferenceRequest(mode, cloudModel, prompt.text, schema))
            } catch (e: InferenceException) {
                // The deep model has a small daily quota; fall back to the fast one once.
                if (deep && e.kind == InferenceException.Kind.RATE_LIMITED) {
                    bridge.generate(InferenceRequest(mode, config.fastModel, prompt.text, schema))
                } else {
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A review can still be answered from the findings alone; nothing leaves the device.
            if (findings.isNotEmpty()) return answerLocally(message, findings, historyKey, history, at, prompt.estimatedTokens)
            if (e !is InferenceException) throw e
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
        val planned = executor.plan(parsed.response.actions, ctx, draftTargets)
        // A change to a draft comes back as the whole revised draft, ready to confirm in one go.
        val plan = if (revising.isNotEmpty() && planned.pending.isNotEmpty()) {
            planned.copy(pending = executor.mergeDraft(revising, planned.pending))
        } else {
            planned
        }
        val batch = executor.apply(plan.auto, at)

        // Never let the model claim a change that the executor refused.
        val nothingAccepted = plan.auto.isEmpty() && plan.pending.isEmpty() && plan.rejected.isNotEmpty()
        val reply = when {
            nothingAccepted -> plan.rejected.map { it.reason }.distinct().joinToString(" ") + " Nothing was changed."
            findings.isNotEmpty() && parsed.response.reply.isBlank() && plan.auto.isEmpty() -> composeReview(findings)
            else -> parsed.response.reply.ifBlank { if (plan.auto.isNotEmpty()) "Done." else "I didn't catch anything to change." }
        }
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()

        val badge = HybridRouter.badge(result.source, platform, deep, prompt.trimmed, choseCloud = modelChoice == ModelChoice.CLOUD)
        val record = ChatRecord(
            id = LogIds.random(),
            thread = historyKey,
            at = at,
            message = message,
            reply = reply,
            changes = plan.auto.map { it.summary },
            undoBatchId = batch?.id,
            proposed = plan.pending.map { it.summary },
            outcome = if (plan.pending.isNotEmpty()) ChatOutcome.PROPOSED else ChatOutcome.NONE,
            model = badge.label.dropWhile { !it.isLetter() },
            deep = deep,
            findings = findings
        )
        store.recordChat(record)

        return MiloTurn(
            reply = reply,
            badge = badge,
            applied = plan.auto,
            undoBatchId = batch?.id,
            pending = plan.pending,
            rejected = plan.rejected,
            estimatedPromptTokens = prompt.estimatedTokens,
            rawModelText = result.text,
            droppedActions = parsed.droppedActions,
            historyId = record.id,
            findings = findings
        )
    }

    /**
     * The findings for a review question: the task in focus, a listed task the message names,
     * or everything.
     */
    private fun findingsFor(evaluator: TargetEvaluator, message: String, scope: ChatScope, targetId: String?, today: LocalDate): List<Finding> {
        val focus = targetId?.takeIf { scope == ChatScope.TARGET_SCOPED && evaluator.target(it) != null }
            ?: evaluator.targets
                .filter { it.status != TargetStatus.ARCHIVED && PromptBuilder.namedIn(message, it.title) }
                .maxByOrNull { it.title.length }?.id
        return if (focus != null) {
            InsightEngine.forTarget(evaluator, focus, today, timeZone)
        } else {
            InsightEngine.overall(evaluator, today, timeZone)
        }
    }

    /** A review answered without a model: no badge, nothing sent anywhere. */
    private fun answerLocally(
        message: String,
        findings: List<Finding>,
        historyKey: String,
        history: ArrayDeque<ChatTurn>,
        at: Instant,
        estimatedTokens: Int
    ): MiloTurn {
        val reply = composeReview(findings)
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val record = ChatRecord(
            id = LogIds.random(),
            thread = historyKey,
            at = at,
            message = message,
            reply = reply,
            model = LOCAL_LABEL,
            findings = findings
        )
        store.recordChat(record)
        return MiloTurn(
            reply = reply,
            estimatedPromptTokens = estimatedTokens,
            historyId = record.id,
            findings = findings,
            answeredLocally = true
        )
    }

    /**
     * Applies nothing: turns a finding's suggested change into a normal pending card, so it goes
     * through the same confirm and undo as anything Milo proposes. [threadTargetId] is the task
     * the conversation is about, if any, so the exchange lands in the right history.
     */
    fun proposeChange(change: SuggestedChange, threadTargetId: String? = null): MiloTurn {
        val at = now()
        val today = today(at)
        val action = when (change.kind) {
            ChangeKind.PAUSE -> AiActionDto(AiActionType.SET_STATUS, ref = change.targetId, status = TargetStatus.PAUSED)
            ChangeKind.REMINDER_TIMES -> AiActionDto(AiActionType.UPDATE_TARGET, ref = change.targetId, draft = TargetDraft(reminderTimes = change.reminderTimes))
            ChangeKind.TARGET_VALUE -> AiActionDto(AiActionType.UPDATE_TARGET, ref = change.targetId, draft = TargetDraft(targetValue = change.targetValue))
            ChangeKind.DAYS_OF_WEEK -> AiActionDto(AiActionType.UPDATE_TARGET, ref = change.targetId, draft = TargetDraft(daysOfWeek = change.daysOfWeek))
        }
        val plan = executor.plan(listOf(action), ExecContext(today, at, scopeTargetId = change.targetId, timeZone = timeZone))
        // Every suggested change waits for a tap, whatever its usual tier.
        val pending = plan.auto.map { it.copy(tier = RiskTier.PREVIEW) } + plan.pending
        val reply = if (pending.isEmpty()) {
            plan.rejected.map { it.reason }.distinct().joinToString(" ").ifBlank { "That is already how it is set." } + " Nothing was changed."
        } else {
            "Here is that change. Nothing is saved until you say yes."
        }
        val record = ChatRecord(
            id = LogIds.random(),
            thread = if (threadTargetId != null) "target:$threadTargetId" else "global",
            at = at,
            message = change.label,
            reply = reply,
            proposed = pending.map { it.summary },
            outcome = if (pending.isNotEmpty()) ChatOutcome.PROPOSED else ChatOutcome.NONE
        )
        store.recordChat(record)
        return MiloTurn(reply = reply, pending = pending, rejected = plan.rejected, historyId = record.id)
    }

    /** Forgets the conversation context kept in memory; call after the stored history is cleared. */
    fun forgetConversations() = histories.clear()

    /** Applies previewed or confirmed actions from an earlier [MiloTurn.pending]. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = executor.apply(pending, now())

    /** Undoes the given batch, or the most recent one. Works after a restart. */
    fun undo(batchId: String? = null): UndoBatch? = executor.undo(now(), batchId)

    companion object {
        /** Shown in the history for a review answered from findings without a model. */
        const val LOCAL_LABEL = "On this device · from your logs"

        /**
         * A short, calm answer made from findings alone: the two most useful facts and, if there
         * is one, a single suggestion. Used when no model can answer.
         */
        fun composeReview(findings: List<Finding>): String {
            if (findings.isEmpty()) return "There is not enough logged yet to look back on."
            val pool = findings.filter { it.kind != FindingKind.SNAPSHOT }.ifEmpty { findings }
            // Two different kinds of thing read better than two of the same.
            val first = pool.first()
            val second = pool.drop(1).firstOrNull { it.kind != first.kind } ?: pool.getOrNull(1)
            val parts = ArrayList<String>()
            var suggested = false
            for (f in listOfNotNull(first, second)) {
                parts += f.fact
                // One suggestion at most, right after the fact it belongs to.
                if (!suggested && f.suggestion != null) {
                    parts += f.suggestion
                    suggested = true
                }
            }
            return parts.joinToString(" ")
        }
    }
}
