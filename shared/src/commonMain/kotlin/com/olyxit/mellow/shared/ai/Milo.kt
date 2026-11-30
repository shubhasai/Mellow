package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.ChangeKind
import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.FindingKind
import com.olyxit.mellow.shared.engine.InsightEngine
import com.olyxit.mellow.shared.engine.SuggestedChange
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.model.Units
import kotlinx.datetime.daysUntil
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.ChatRecord
import com.olyxit.mellow.shared.store.LocalStore
import com.olyxit.mellow.shared.store.UndoBatch
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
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
    val responseJsonSchema: String = AiSchema.RESPONSE_JSON_SCHEMA,
    /** Thinking level for the cloud model (MINIMAL, LOW, MEDIUM, HIGH), or null for its default. */
    val thinking: String? = null,
    /**
     * Ask for plain text instead of Milo's JSON reply: no guided generation, no JSON mime type and
     * no response constraint. [responseJsonSchema] is ignored when set.
     */
    val plainText: Boolean = false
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
    /** The reply was put together from [findings] or [logs] on this device, not written by a model. */
    val answeredLocally: Boolean = false,
    /** For a "show my logs" question: the logs, newest first. */
    val logs: List<LogLine> = emptyList(),
    /** What kind of look-back this was, if any. */
    val lookBack: LookBackKind? = null,
    /** Says where a locally made reply came from, shown under it. */
    val localNote: String? = null,
    /** The prompt was shortened to fit the model, for the Debug screen. */
    val trimmed: Boolean = false,
    /** How Milo looks saying this, when the model picked one of the fixed emotions. */
    val mood: MiloEmotion? = null,
    /** Actions whose target was not clear: the user picks one option, or none. */
    val choices: List<Choice> = emptyList(),
    /** This turn answered the open question of the earlier exchange with this history id. */
    val answersChoiceOf: String? = null,
    /** For a "what is left today" question: what is still to do, timed ones first. */
    val dayLines: List<DayLine> = emptyList()
)

/** A look-back worked out before any model is involved. */
private class LookBack(
    val kind: LookBackKind,
    val findings: List<Finding> = emptyList(),
    val logs: List<LogLine> = emptyList(),
    val focusTargetId: String? = null,
    val logRange: LogRange? = null,
    /** The X of "logs for X", so "more" keeps to it. */
    val logSubject: String? = null,
    /** Set when the answer is always made here, whatever the route ("more", "every task", logs). */
    val localReply: String? = null,
    /** For "what is left today": the lines on the card, and how many came before them. */
    val dayLines: List<DayLine> = emptyList(),
    val dayOffset: Int = 0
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

    /** Set by the app: this device can read health data, so Milo may connect tasks to it. */
    var healthAvailable: Boolean = false

    /** The user's override of which model answers; AUTO leaves it to [HybridRouter]. */
    var modelChoice: ModelChoice = ModelChoice.AUTO

    private val executor = ActionExecutor(store)
    private val histories = HashMap<String, ArrayDeque<ChatTurn>>()

    /** The question still waiting in each thread, so a typed answer ("the antibiotic") settles it. */
    private class OpenChoice(val historyId: String, val choices: List<Choice>)
    private val openChoices = HashMap<String, OpenChoice>()

    /**
     * Per thread, a message still waiting for what and how much: a bare logging verb ("I spent"),
     * or a log that had no amount. The next message that supplies one is read together with it.
     */
    private val pendingVerbs = HashMap<String, String>()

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
        val threadKey = if (scope == ChatScope.TARGET_SCOPED) "target:$targetId" else "global"
        // A plan asked for in the chat is Plan Builder's job, exactly as if started from its row,
        // with the same cloud consent. A user who keeps Milo on this device gets the on-device
        // attempt, and is told that a fuller plan needs the cloud model.
        val asksForPlan = !deep && revising.isEmpty() && ReviewQuestion.planRequest(message)
        if (asksForPlan && !deviceOnly()) {
            pendingVerbs.remove(threadKey)
            return send(message, scope, targetId, deep = true, revising = revising, allowCloudOnce = allowCloudOnce)
        }
        val planNote = if (asksForPlan) planNeedsCloudNote() else null

        // "40 on lunch" right after "I spent": read it as one message, "I spent 40 on lunch".
        val waiting = if (deep || revising.isNotEmpty()) null else pendingVerbs.remove(threadKey)
        if (waiting != null && completesVerb(message)) {
            return send("$waiting ${message.trim()}", scope, targetId, deep, revising, allowCloudOnce)
        }

        val turnConsent = if (allowCloudOnce && consent == CloudConsent.ASK) CloudConsent.ALWAYS else consent
        val decision = HybridRouter.decide(deep, turnConsent, online, platform, config, modelChoice)
        val mode = decision.mode

        val at = now()
        val today = today(at)
        val evaluator = store.evaluator()
        val historyKey = if (scope == ChatScope.TARGET_SCOPED) "target:$targetId" else "global"
        // After a restart the last exchanges come back from the history kept on this device.
        val history = histories.getOrPut(historyKey) {
            ArrayDeque(store.chatHistory(historyKey).takeLast(2).map { ChatTurn(it.message, it.reply) })
        }

        // A typed answer to the question still open in this thread: pick that option, nothing else.
        if (!deep && revising.isEmpty()) {
            answerChoice(message, historyKey, history, at)?.let { return it }
        }

        // Only a logging verb and nothing to act on: ask for the rest instead of letting a model improvise.
        if (!deep && revising.isEmpty()) {
            val verb = ReviewQuestion.bareLogVerb(message)
            if (verb != null && namedTarget(evaluator, message) == null) return askForDetails(message, verb, evaluator, historyKey, history, at)
        }

        // Looking back (a review, its follow-ups, the logs) rests on numbers worked out here.
        val lookBack = if (deep || revising.isNotEmpty()) null else lookBackFor(message, scope, targetId, evaluator, today, historyKey, at)
        // A small on-device model rewrites findings into something vaguer or simply wrong, so only
        // the cloud model gets to word a review; everything else is answered from the findings.
        if (lookBack != null && (lookBack.localReply != null || decision.blocked != null || mode != InferenceMode.ONLY_IN_CLOUD)) {
            return answerLocally(message, lookBack, lookBack.localReply ?: composeReview(lookBack.findings), historyKey, history, at, LOCAL_NOTE)
        }
        if (decision.blocked != null || mode == null) {
            val block = decision.blocked ?: RouteBlock.NEEDS_CONNECTION
            return MiloTurn(reply = HybridRouter.blockedMessage(block, deep), blocked = block)
        }
        // A turn that may run on the small on-device model: route first, then one short prompt
        // for that job, and check what comes back before anything is applied. The cloud model,
        // Plan Builder and draft changes keep the one full prompt below.
        if (!deep && revising.isEmpty() && mode != InferenceMode.ONLY_IN_CLOUD) {
            return sendNarrow(message, scope, targetId, mode, decision, evaluator, today, at, historyKey, history, planNote)
        }
        val findings = lookBack?.findings.orEmpty()
        // The draft as it stands: later writes to the same target win, removed parts are gone.
        val draftTargets = LinkedHashMap<String, com.olyxit.mellow.shared.model.Target>()
            .apply { revising.forEach { action -> action.targetWrites.forEach { put(it.id, it) } } }
            .values.filter { !it.isDeleted }
        val prompt = PromptBuilder.build(
            evaluator,
            PromptRequest(scope, message, today, decision.inputTokenBudget, targetId, history.toList(), deep, draftTargets, findings, healthAvailable)
        )

        // Constrain references to the aliases this prompt actually lists.
        val schema = AiSchema.forAliases(prompt.targetAliases.keys)

        // Every cloud turn uses the same model at the configured thinking level.
        val cloudModel = decision.cloudModel
        val thinking = config.cloudThinking.trim().uppercase().takeIf { it in THINKING_LEVELS }

        val result = try {
            try {
                bridge.generate(InferenceRequest(mode, cloudModel, prompt.text, schema, thinking))
            } catch (e: InferenceException) {
                // The cloud model has a small daily quota; fall back to the stand-in once, at
                // its own default thinking (not every model takes a level).
                if (e.kind == InferenceException.Kind.RATE_LIMITED && config.fastModel != cloudModel) {
                    bridge.generate(InferenceRequest(mode, config.fastModel, prompt.text, schema))
                } else {
                    throw e
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A review can still be answered from the findings alone.
            if (lookBack != null) return answerLocally(message, lookBack, composeReview(lookBack.findings), historyKey, history, at, LOCAL_NOTE)
            if (e !is InferenceException) throw e
            return MiloTurn(reply = errorReply(e), error = e.message, estimatedPromptTokens = prompt.estimatedTokens)
        }

        val parsed = AiResponseParser.parse(result.text)
        val ctx = ExecContext(today, at, prompt.targetAliases, prompt.logAliases, targetId.takeIf { scope == ChatScope.TARGET_SCOPED }, timeZone, healthAvailable, message)
        val planned = executor.plan(parsed.response.actions, ctx, draftTargets)
        // A change to a draft comes back as the whole revised draft, ready to confirm in one go.
        val plan = if (revising.isNotEmpty() && planned.pending.isNotEmpty()) {
            planned.copy(pending = executor.mergeDraft(revising, planned.pending))
        } else {
            planned
        }
        val batch = executor.apply(plan.auto, at)

        // Never let the model claim a change that the executor refused.
        val nothingAccepted = plan.auto.isEmpty() && plan.pending.isEmpty() && plan.rejected.isNotEmpty() && plan.choices.isEmpty()
        // A cloud review that quotes nothing from the findings was not written from them: set it aside.
        val titles = findings.mapNotNull { f -> f.targetId?.let { evaluator.target(it)?.title } }
        val setAside = lookBack != null && plan.auto.isEmpty() && plan.pending.isEmpty() &&
            !ReviewGuard.grounded(parsed.response.reply, findings, titles)
        val reply = when {
            nothingAccepted -> plan.rejected.map { it.reason }.distinct().joinToString(" ") + " Nothing was changed."
            // Something was not clear: the reply is the question, never the model's claim it was done.
            plan.choices.isNotEmpty() -> questionText(plan.choices)
            setAside -> composeReview(findings)
            // Only logs, all landed: say what was done, from the executor, not the model's paraphrase.
            lookBack == null && plan.auto.isNotEmpty() && plan.pending.isEmpty() && plan.rejected.isEmpty() &&
                plan.auto.all { it.action.type in LOG_ACTIONS } -> LogReply.describe(plan.auto, store.evaluator(), today)
            // Never show a prompt alias or draft ref: the user knows their tasks by title.
            else -> scrubAliases(
                parsed.response.reply.ifBlank { if (plan.auto.isNotEmpty()) "Done." else "I didn't catch anything to change." },
                prompt.targetAliases, evaluator,
                (plan.auto + plan.pending).mapNotNull { p -> p.action.draft?.ref?.let { ref -> p.targetWrites.firstOrNull()?.title?.let { ref to it } } }.toMap()
            )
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
            outcome = if (plan.pending.isNotEmpty() || plan.choices.isNotEmpty()) ChatOutcome.PROPOSED else ChatOutcome.NONE,
            model = if (setAside) SET_ASIDE_LABEL else badge.label.dropWhile { !it.isLetter() },
            deep = deep,
            findings = findings,
            lookBack = lookBack?.kind,
            focusTargetId = lookBack?.focusTargetId,
            asked = plan.choices.takeIf { it.isNotEmpty() }?.let(::questionText),
            askedOptions = plan.choices.flatMap { c -> c.options.map { it.title } }
        )
        store.recordChat(record)
        if (plan.choices.isNotEmpty()) openChoices[historyKey] = OpenChoice(record.id, plan.choices) else openChoices.remove(historyKey)

        return MiloTurn(
            reply = reply,
            // The words shown were made here, so no model badge on them.
            badge = if (setAside) null else badge,
            applied = plan.auto,
            undoBatchId = batch?.id,
            pending = plan.pending,
            rejected = plan.rejected,
            estimatedPromptTokens = prompt.estimatedTokens,
            rawModelText = result.text,
            droppedActions = parsed.droppedActions,
            mood = MiloEmotion.fromModel(parsed.response.mood),
            historyId = record.id,
            findings = findings,
            answeredLocally = setAside,
            lookBack = lookBack?.kind,
            localNote = if (setAside) SET_ASIDE_NOTE else null,
            trimmed = prompt.trimmed,
            choices = plan.choices
        )
    }

    /**
     * True when this typed message will run as Plan Builder (deep, in the cloud, behind the usual
     * consent), as if the user had started it from the "Build a plan with Milo" row. The screen
     * asks this before sending, so the exchange is shown and kept as a plan turn.
     */
    fun startsPlan(message: String, deep: Boolean = false, revising: List<PlannedAction> = emptyList()): Boolean =
        !deep && revising.isEmpty() && !deviceOnly() && ReviewQuestion.planRequest(message)

    /** The user keeps Milo on this device: cloud switched off, or the "This device" model chosen. */
    private fun deviceOnly(): Boolean = consent == CloudConsent.NEVER || modelChoice == ModelChoice.ON_DEVICE

    private fun planNeedsCloudNote(): String =
        if (consent == CloudConsent.NEVER) "A fuller plan needs the cloud model, which is switched off in Milo's settings."
        else "A fuller plan needs the cloud model, and Milo is set to this device."

    private fun errorReply(e: InferenceException): String = when (e.kind) {
        InferenceException.Kind.ON_DEVICE_UNAVAILABLE ->
            "The on-device model isn't available right now, so nothing left your device. You can still log by hand."
        InferenceException.Kind.RATE_LIMITED -> "Milo has hit today's cloud limit. Try again later, or log by hand."
        InferenceException.Kind.OFFLINE -> "You're offline and this needs the cloud."
        InferenceException.Kind.OTHER -> failureReply(e.message)
    }

    /** One call, falling back once to the stand-in model when the cloud model's quota is used up. */
    private suspend fun generate(request: InferenceRequest): InferenceResult = try {
        bridge.generate(request)
    } catch (e: InferenceException) {
        if (e.kind == InferenceException.Kind.RATE_LIMITED && config.fastModel != request.cloudModel) {
            bridge.generate(request.copy(cloudModel = config.fastModel, thinking = null))
        } else {
            throw e
        }
    }

    /**
     * The on-device pipeline: the small model proposes, the app checks.
     * 1. A router call reads the message as CHAT, ASK, LOG, NEW or EDIT; anything else is CHAT.
     * 2. One short prompt for that job. CHAT and ASK get plain text and can never change anything;
     *    ASK answers only from facts worked out here. LOG, NEW and EDIT get Milo's JSON shape with
     *    only their own actions.
     * 3. [TurnVerifier] drops what the model was not shown or the user did not say before the
     *    executor plans anything, and the reply never claims more than what landed.
     */
    private suspend fun sendNarrow(
        message: String,
        scope: ChatScope,
        targetId: String?,
        mode: InferenceMode,
        decision: RouteDecision,
        evaluator: TargetEvaluator,
        today: LocalDate,
        at: Instant,
        historyKey: String,
        history: ArrayDeque<ChatTurn>,
        /** Said after the reply: a plan was asked for, and this turn could only try it on the device. */
        planNote: String? = null
    ): MiloTurn {
        fun noted(reply: String) = if (planNote == null) reply else "$reply $planNote"
        val scopeId = targetId?.takeIf { scope == ChatScope.TARGET_SCOPED && evaluator.target(it) != null }
        val cloudModel = decision.cloudModel
        val thinking = config.cloudThinking.trim().uppercase().takeIf { it in THINKING_LEVELS }
        val sources = ArrayList<InferenceSource>()
        val raw = StringBuilder()
        var tokens = 0
        suspend fun call(request: InferenceRequest): InferenceResult {
            tokens += PromptBuilder.estimateTokens(request.prompt)
            return generate(request).also { sources += it.source; raw.append(it.text).append('\n') }
        }

        try {
            // A one-word answer needs little thought, wherever it runs.
            val routed = call(InferenceRequest(mode, cloudModel, NarrowPrompts.router(message), thinking = thinking?.let { "LOW" }, plainText = true))
            val intent = TurnIntent.parse(routed.text)
            raw.insert(0, "[router] ")
            return when (intent) {
                TurnIntent.CHAT -> {
                    // A refusal or a slip here costs nothing: nothing can change on this path.
                    val answer = callOrNull { call(InferenceRequest(mode, cloudModel, NarrowPrompts.chat(message), thinking = thinking, plainText = true)) }
                    val reply = TurnVerifier.tidyChat(TurnVerifier.cleanReply(answer?.text.orEmpty()), message).ifBlank { CHAT_FALLBACK }
                    narrowTurn(message, noted(reply), intent, sources, historyKey, history, at, raw, tokens, setAside = false)
                }
                TurnIntent.ASK -> {
                    val facts = AskFactsBuilder.build(evaluator, at.toLocalDateTime(timeZone), message, scopeId)
                    // The facts can answer on their own when the model does not (a guardrail, a timeout).
                    val answer = callOrNull { call(InferenceRequest(mode, cloudModel, NarrowPrompts.ask(facts, message), thinking = thinking, plainText = true)) }
                    val words = TurnVerifier.cleanReply(answer?.text.orEmpty())
                    // A count or a time the facts do not give is a slip: say the facts instead.
                    val grounded = TurnVerifier.askGrounded(words, facts, message)
                    narrowTurn(message, noted(if (grounded) words else facts.fallback), intent, sources, historyKey, history, at, raw, tokens, setAside = !grounded)
                }
                TurnIntent.LOG, TurnIntent.NEW, TurnIntent.EDIT ->
                    narrowAction(message, intent, scope, targetId, scopeId, mode, cloudModel, thinking, decision, evaluator, today, at, historyKey, history, ::call, sources, raw, planNote)
                        .let { it.copy(estimatedPromptTokens = tokens) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e !is InferenceException) throw e
            return MiloTurn(reply = errorReply(e), error = e.message, estimatedPromptTokens = tokens)
        }
    }

    /** The second call of a CHAT or ASK turn: a model error there is answered without it. */
    private suspend fun callOrNull(block: suspend () -> InferenceResult): InferenceResult? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: InferenceException) {
        null
    }

    /** A CHAT or ASK turn: words only, recorded like any other exchange. */
    private fun narrowTurn(
        message: String,
        reply: String,
        intent: TurnIntent,
        sources: List<InferenceSource>,
        historyKey: String,
        history: ArrayDeque<ChatTurn>,
        at: Instant,
        raw: CharSequence,
        tokens: Int,
        setAside: Boolean = false
    ): MiloTurn {
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val badge = narrowBadge(sources, trimmed = false)
        val record = ChatRecord(
            id = LogIds.random(), thread = historyKey, at = at, message = message, reply = reply,
            model = if (setAside) FACTS_SET_ASIDE_LABEL else badge.label.dropWhile { !it.isLetter() }
        )
        store.recordChat(record)
        openChoices.remove(historyKey)
        return MiloTurn(
            reply = reply,
            // Words put together here from the facts carry no model badge.
            badge = if (setAside) null else badge,
            estimatedPromptTokens = tokens,
            rawModelText = "$raw[intent] ${intent.name}",
            historyId = record.id,
            answeredLocally = setAside,
            localNote = if (setAside) FACTS_SET_ASIDE_NOTE else null
        )
    }

    /** Truthful whichever call ran where: any part of the turn in the cloud makes it a cloud turn. */
    private fun narrowBadge(sources: List<InferenceSource>, trimmed: Boolean): ExecutionBadge {
        val source = if (InferenceSource.IN_CLOUD in sources) InferenceSource.IN_CLOUD else InferenceSource.ON_DEVICE
        return HybridRouter.badge(source, platform, deep = false, trimmed = trimmed, choseCloud = modelChoice == ModelChoice.CLOUD)
    }

    /** A LOG, NEW or EDIT turn: Milo's JSON with only that job's actions, checked, then planned. */
    private suspend fun narrowAction(
        message: String,
        intent: TurnIntent,
        scope: ChatScope,
        targetId: String?,
        scopeId: String?,
        mode: InferenceMode,
        cloudModel: String,
        thinking: String?,
        decision: RouteDecision,
        evaluator: TargetEvaluator,
        today: LocalDate,
        at: Instant,
        historyKey: String,
        history: ArrayDeque<ChatTurn>,
        call: suspend (InferenceRequest) -> InferenceResult,
        sources: List<InferenceSource>,
        raw: CharSequence,
        planNote: String? = null
    ): MiloTurn {
        val prompt = if (intent == TurnIntent.LOG) {
            NarrowPrompts.log(evaluator, today, message, scopeId)
        } else {
            PromptBuilder.build(
                evaluator,
                PromptRequest(scope, message, today, decision.inputTokenBudget, targetId, history.toList(), healthAvailable = healthAvailable, intent = intent)
            )
        }
        val result = call(InferenceRequest(mode, cloudModel, prompt.text, AiSchema.forAliases(prompt.targetAliases.keys), thinking))
        val parsed = AiResponseParser.parse(result.text, dropBlanks = true)
        val context = (history.flatMap { listOf(it.user, it.assistant) } + message).joinToString("\n")
        val checked = TurnVerifier.verify(intent, parsed.response.actions, prompt.targetAliases, evaluator, message, scopeId, context)
        val ctx = ExecContext(today, at, prompt.targetAliases, prompt.logAliases, scopeId, timeZone, healthAvailable, message)
        val planned = executor.plan(checked.actions, ctx).let { p ->
            // A log the message does not tie to its task is offered, not applied: one tap, or none.
            val asks = checked.unsure.mapNotNull { a ->
                executor.plan(listOf(a), ctx).auto.singleOrNull()?.let { one ->
                    val title = one.logWrites.firstOrNull()?.targetId?.let(evaluator::target)?.title ?: return@mapNotNull null
                    Choice("Log it on $title?", listOf(ChoiceOption(title, one)))
                }
            }
            if (asks.isEmpty()) p else p.copy(choices = p.choices + asks)
        }
        // A new task named in words the user never wrote waits for a tap instead of landing. So
        // does one the message never asked for in so many words: a misheard "left today" must
        // not quietly become a task called "Lab today".
        var plan = if (intent != TurnIntent.NEW) planned else {
            val asked = ASKS_FOR_NEW.containsMatchIn(message.lowercase())
            val (sure, unsure) = planned.auto.partition { p -> asked && p.targetWrites.all { TurnVerifier.grounded(it.title, message) } }
            planned.copy(auto = sure, pending = unsure.map { it.copy(tier = RiskTier.PREVIEW) } + planned.pending)
        }
        val batch = executor.apply(plan.auto, at)

        // What a LOG turn says, and the one thing it named that has no task, if that was all.
        val logged = if (intent == TurnIntent.LOG) logReply(message, parsed.response.mentions, prompt.targetAliases.values, checked, plan, evaluator, today) else null
        val offer = logged?.let { addOffer(message, it.missing, checked, plan, ctx) }
        if (offer != null) plan = plan.copy(pending = listOf(offer.second))

        val clean = checked.intact && parsed.droppedActions == 0 && plan.rejected.isEmpty() && plan.choices.isEmpty()
        val worded = when {
            offer != null -> offer.first
            logged != null -> logged.text
            plan.choices.isNotEmpty() -> questionText(plan.choices)
            plan.auto.isEmpty() && plan.pending.isEmpty() -> {
                val reasons = plan.rejected.map { it.reason }.distinct().joinToString(" ")
                if (reasons.isNotEmpty()) "$reasons Nothing was changed."
                else if (intent == TurnIntent.NEW) "I couldn't tell what to add, so nothing was changed."
                else "I couldn't match that to one of your tasks, so nothing was changed."
            }
            // Everything the model proposed survived the checks and landed: its own words may stand.
            // A change still waiting for a tap is never described as done.
            clean && plan.pending.isEmpty() && parsed.response.reply.isNotBlank() -> scrubAliases(
                TurnVerifier.cleanReply(parsed.response.reply), prompt.targetAliases, evaluator,
                (plan.auto + plan.pending).mapNotNull { p -> p.action.draft?.ref?.let { ref -> p.targetWrites.firstOrNull()?.title?.let { ref to it } } }.toMap()
            )
            else -> listOfNotNull(
                plan.auto.takeIf { it.isNotEmpty() }?.let { done ->
                    if (done.all { it.action.type == AiActionType.CREATE_TARGET }) "Added " + done.joinToString(" and ") { "“${it.targetWrites.first().title}”" } + "."
                    else "Done: " + done.joinToString("; ") { a -> a.summary } + "."
                },
                plan.pending.takeIf { it.isNotEmpty() }?.let(::pendingSentence),
                plan.rejected.map { it.reason }.distinct().takeIf { it.isNotEmpty() }?.joinToString(" ")
            ).joinToString(" ")
        }
        val reply = if (planNote == null) worded else "$worded $planNote"
        // "How much?" for a log that had no amount: the next message with one completes it.
        if (checked.needAmount.isNotEmpty() && plan.auto.isEmpty() && plan.choices.isEmpty()) pendingVerbs[historyKey] = message.trim()

        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val badge = narrowBadge(sources, prompt.trimmed)
        val record = ChatRecord(
            id = LogIds.random(),
            thread = historyKey,
            at = at,
            message = message,
            reply = reply,
            changes = plan.auto.map { it.summary },
            undoBatchId = batch?.id,
            proposed = plan.pending.map { it.summary },
            outcome = if (plan.pending.isNotEmpty() || plan.choices.isNotEmpty()) ChatOutcome.PROPOSED else ChatOutcome.NONE,
            model = badge.label.dropWhile { !it.isLetter() },
            asked = plan.choices.takeIf { it.isNotEmpty() }?.let(::questionText),
            askedOptions = plan.choices.flatMap { c -> c.options.map { it.title } }
        )
        store.recordChat(record)
        if (plan.choices.isNotEmpty()) openChoices[historyKey] = OpenChoice(record.id, plan.choices) else openChoices.remove(historyKey)

        return MiloTurn(
            reply = reply,
            badge = badge,
            applied = plan.auto,
            undoBatchId = batch?.id,
            pending = plan.pending,
            rejected = plan.rejected,
            rawModelText = "$raw[intent] ${intent.name}",
            droppedActions = parsed.droppedActions + checked.outcomes.count { it == TurnVerifier.Outcome.UNKNOWN_REF || it == TurnVerifier.Outcome.NOT_ALLOWED },
            mood = MiloEmotion.fromModel(parsed.response.mood),
            historyId = record.id,
            trimmed = prompt.trimmed,
            choices = plan.choices
        )
    }

    /**
     * The reply to a LOG turn, written from what landed rather than from the model's sentence:
     * the logs, any question, what needs an amount, and what had no task.
     */
    private fun logReply(
        message: String,
        mentions: List<String>,
        /** The ids of the tasks the prompt listed. */
        listed: Collection<String>,
        checked: TurnVerifier.Verified,
        plan: ActionPlan,
        evaluator: TargetEvaluator,
        today: LocalDate
    ): LogReplyText {
        val parts = ArrayList<String>()
        var unmatched = emptyList<String>()
        if (plan.choices.isNotEmpty()) parts += questionText(plan.choices)
        val logs = plan.auto.filter { it.action.type in LOG_ACTIONS }
        if (logs.isNotEmpty()) parts += LogReply.describe(logs, store.evaluator(), today)
        parts += plan.rejected.map { it.reason }.distinct()
        val asking = checked.needAmount.mapNotNull(evaluator::target)
        asking.forEach { t ->
            parts += if (Units.isCurrency(t.unit)) "How much for ${t.title}? Nothing is logged until you say."
            else "How many ${t.unit.trim()} for ${t.title}? Nothing is logged until you say."
        }
        // With one action per mention the two line up exactly; otherwise a question already covers it.
        if (mentions.size == checked.outcomes.size || plan.choices.isEmpty()) {
            val landed = logs.mapNotNull { p -> p.logWrites.firstOrNull()?.targetId?.let(evaluator::target)?.let { it to p.logWrites.first().value } }
            val covered = landed.map { it.first } + asking
            val values = landed.map { it.second } + asking.map { null }
            val missing = TurnVerifier.unmatched(mentions, checked.outcomes, covered, values, message, evaluator, listed)
            unmatched = missing
            if (missing.isNotEmpty()) {
                val list = missing.joinToString(" or ") { "“$it”" }
                parts += "No task matches $list, so ${if (missing.size == 1) "it was" else "they were"} not logged."
            }
        }
        if (parts.isEmpty()) {
            val said = message.trim().takeIf { it.length <= 60 }?.let { " “$it”" } ?: " that"
            parts += "I couldn't match$said to one of your tasks, so nothing was logged."
        }
        return LogReplyText(parts.joinToString(" "), unmatched)
    }

    private class LogReplyText(val text: String, val missing: List<String>)

    /**
     * A LOG turn that only named one thing with no task ("I have my chemistry lab today"): offer
     * to add it, once and as a simple tick, on the day the message names. One pending create, the
     * usual card, nothing kept until the user taps. Null when anything else happened in the turn,
     * or the mention gives no usable title. Returns the reply and the pending action.
     */
    private fun addOffer(message: String, missing: List<String>, checked: TurnVerifier.Verified, plan: ActionPlan, ctx: ExecContext): Pair<String, PlannedAction>? {
        val mention = missing.singleOrNull() ?: return null
        if (plan.auto.isNotEmpty() || plan.pending.isNotEmpty() || plan.choices.isNotEmpty() || plan.rejected.isNotEmpty()) return null
        if (checked.needAmount.isNotEmpty() || checked.unsure.isNotEmpty() || TurnVerifier.repeats(message)) return null
        val title = TurnVerifier.offerTitle(mention) ?: return null
        // A clock time only when the message gives exactly one ("at 3" could be either).
        val time = TurnVerifier.timesIn(message).singleOrNull()?.let { m ->
            (m / 60).toString().padStart(2, '0') + ":" + (m % 60).toString().padStart(2, '0')
        }
        val draft = TargetDraft(
            title = title,
            trackingMode = TrackingMode.CHECKLIST,
            recurrenceType = com.olyxit.mellow.shared.model.RecurrenceType.ONCE,
            startDayOffset = TurnVerifier.oneDay(message)?.takeIf { it > 0 },
            reminderTimes = listOfNotNull(time)
        )
        val planned = executor.plan(listOf(AiActionDto(AiActionType.CREATE_TARGET, draft = draft)), ctx).auto.singleOrNull() ?: return null
        return "No task matches “$mention”, so nothing was logged. Add it as a task?" to planned.copy(tier = RiskTier.PREVIEW)
    }

    /** What a turn says over changes still waiting for a tap: a new task, a plan, or a change. */
    private fun pendingSentence(pending: List<PlannedAction>): String {
        val creates = pending.count { it.action.type == AiActionType.CREATE_TARGET }
        val what = when {
            creates == 0 || creates < pending.size -> "the change"
            creates == 1 -> "the task"
            else -> "the plan"
        }
        return "Here is $what. Nothing is saved until you say yes."
    }

    private fun questionText(choices: List<Choice>): String = choices.joinToString(" ") { c ->
        c.question + if (c.more > 0) " Or say the name of another one." else ""
    }

    /**
     * Settles the question still open in [historyKey] when the message names exactly one of its
     * options. Anything else lets the question lapse and the message is handled as usual.
     */
    private fun answerChoice(message: String, historyKey: String, history: ArrayDeque<ChatTurn>, at: Instant): MiloTurn? {
        val open = openChoices.remove(historyKey) ?: return null
        val record = store.chatHistory(historyKey).lastOrNull()?.takeIf { it.id == open.historyId && it.outcome == ChatOutcome.PROPOSED } ?: return null
        val hits = open.choices.flatMap { it.options }.filter { PromptBuilder.namedIn(message, it.title.substringBefore(" (in ")) }
        val option = hits.singleOrNull() ?: return null
        val batch = executor.apply(listOf(option.action), at)
        recordChoice(record.id, option.title)
        val reply = "Done: ${option.action.summary}."
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val kept = ChatRecord(
            id = LogIds.random(), thread = historyKey, at = at, message = message, reply = reply,
            changes = listOf(option.action.summary), undoBatchId = batch?.id
        )
        store.recordChat(kept)
        return MiloTurn(
            reply = reply, applied = listOf(option.action), undoBatchId = batch?.id,
            historyId = kept.id, answersChoiceOf = record.id
        )
    }

    /**
     * Applies the option the user tapped on a choice card, as one undoable batch, and notes the
     * pick in the history of the exchange that asked ([historyId]).
     */
    fun choose(historyId: String?, option: ChoiceOption): UndoBatch? {
        val batch = executor.apply(listOf(option.action), now())
        if (historyId != null) recordChoice(historyId, option.title)
        return batch
    }

    /** "None of these": nothing changes, and the history says so. */
    fun dismissChoice(historyId: String?) {
        if (historyId == null) return
        openChoices.entries.removeAll { it.value.historyId == historyId }
        store.setChatChoice(historyId, picked = null)
    }

    private fun recordChoice(historyId: String, picked: String) {
        openChoices.entries.removeAll { it.value.historyId == historyId }
        store.setChatChoice(historyId, picked)
    }

    /**
     * Works out a look-back for this message, or null when it is not one:
     * - "show my logs" and the like: the logs, read back here;
 * - "what is left today": the same rows Today and Home show, outside a chat about one task;
     * - right after a look-back, a short follow-up: "more" gives what was not shown yet, "every
     *   task" a line on each item, and naming a task looks at that task;
     * - a review question: findings for the task in focus, a task the message names, or everything.
     */
    private fun lookBackFor(
        message: String,
        scope: ChatScope,
        targetId: String?,
        evaluator: TargetEvaluator,
        today: LocalDate,
        historyKey: String,
        at: Instant
    ): LookBack? {
        ReviewQuestion.amountRequest(message)?.let { range -> return amountAnswer(message, range, evaluator, today) }
        ReviewQuestion.logsRequest(message)?.let { range -> return logsAnswer(message, range, evaluator, today) }

        val scoped = targetId?.takeIf { scope == ChatScope.TARGET_SCOPED && evaluator.target(it) != null }
        val previous = store.chatHistory(historyKey).lastOrNull()
            ?.takeIf { it.lookBack != null && at - it.at <= FOLLOW_UP_WINDOW }
        val followUp = ReviewQuestion.followUp(message)
        val leftToday = scope != ChatScope.TARGET_SCOPED && ReviewQuestion.leftTodayRequest(message)
        if (previous != null) {
            when (followUp) {
                FollowUp.MORE -> return more(previous, evaluator, today)
                FollowUp.ALL -> if (scoped == null) return rundown(evaluator, today)
                null -> Unit
            }
            if (leftToday) return leftTodayAnswer(evaluator, today)
            val named = namedTarget(evaluator, message)
            if (named != null && !ReviewQuestion.isInstruction(ReviewQuestion.normalise(message))) {
                return LookBack(LookBackKind.REVIEW, InsightEngine.forTarget(evaluator, named, today, timeZone), focusTargetId = named)
            }
        }
        if (leftToday) return leftTodayAnswer(evaluator, today)
        if (!ReviewQuestion.matches(message)) return null
        if (followUp == FollowUp.ALL && scoped == null) return rundown(evaluator, today)
        val focus = scoped ?: namedTarget(evaluator, message)
        val findings = if (focus != null) InsightEngine.forTarget(evaluator, focus, today, timeZone) else InsightEngine.overall(evaluator, today, timeZone)
        return LookBack(LookBackKind.REVIEW, findings, focusTargetId = focus)
    }

    /**
     * "Show my logs", optionally for something: a title, a tag, a unit or money, matched from the
     * targets' own fields, with a close mishearing allowed and said out loud. When nothing matches
     * the reply says so and shows the recent logs, rather than claiming there are none.
     */
    private fun logsAnswer(message: String, range: LogRange, evaluator: TargetEvaluator, today: LocalDate): LookBack {
        val word = ReviewQuestion.logsSubject(message)
        val subject = LogSubjects.resolve(evaluator, message, word)
        val limit = if (ReviewQuestion.wantsAll(message) || range != LogRange.RECENT) 30 else 10
        if (subject == null && word != null) {
            val d = LogDigest.digest(evaluator, range, today, timeZone, limit)
            val reply = "No task matches “${asTyped(message, word)}”, so here are your recent logs instead. " + LogDigest.reply(range, d.lines, d.total)
            return LookBack(LookBackKind.LOGS, logs = d.lines, logRange = range, localReply = reply)
        }
        val d = LogDigest.digest(evaluator, range, today, timeZone, limit, only = subject?.targetIds)
        val heard = subject?.heard?.let { "I heard “${asTyped(message, it)}” and took it as ${subject.label}. " } ?: ""
        val reply = heard + LogDigest.reply(range, d.lines, d.total, subject = subject?.label, sum = d.sum, unit = d.unit)
        // "More" re-resolves from the matched label, so a mishearing is not heard again.
        return LookBack(LookBackKind.LOGS, logs = d.lines, logRange = range, logSubject = subject?.label, localReply = reply)
    }

    /**
     * "What is left today": the rows Today and Home count as left, timed ones by time first, the
     * first [LeftToday.CARD_LIMIT] on the card. Worked out here on every route.
     */
    private fun leftTodayAnswer(evaluator: TargetEvaluator, today: LocalDate): LookBack {
        val r = LeftToday.work(evaluator, today)
        val lines = r.left.take(LeftToday.CARD_LIMIT)
        return LookBack(LookBackKind.TODAY, dayLines = lines, localReply = LeftToday.reply(r, lines.size))
    }

    /**
     * "Where have I spent", "how much did I run this week": a breakdown worked out here, the total
     * first and then each item, largest first, with the logs underneath. For a limit that covers
     * every item, what is left of it in this period.
     */
    private fun amountAnswer(message: String, range: LogRange, evaluator: TargetEvaluator, today: LocalDate): LookBack {
        val word = ReviewQuestion.amountSubject(message)
        val subject = LogSubjects.resolve(evaluator, message, word)
        val only = subject?.targetIds
        val items = LogDigest.breakdown(evaluator, range, today, only)
        val lead = when {
            subject?.heard != null -> "I heard “${asTyped(message, subject.heard)}” and took it as ${subject.label}. "
            subject == null && word != null -> "No task matches “${asTyped(message, word.substringBefore(' '))}”, so here is everything that adds up. "
            else -> ""
        }
        val left = limitLeft(evaluator, items, only, range, today)?.let { " $it" } ?: ""
        val d = LogDigest.digest(evaluator, range, today, timeZone, 10, only = only)
        return LookBack(
            LookBackKind.LOGS, logs = d.lines, logRange = range, logSubject = subject?.label,
            localReply = lead + LogDigest.breakdownText(items, range, subject?.label) + left
        )
    }

    /**
     * What is left of the one limit that covers every item in an amount answer, in its current
     * period, when that period is the range asked about. Null when that is not one clear number.
     */
    private fun limitLeft(ev: TargetEvaluator, items: List<AmountItem>, only: Set<String>?, range: LogRange, today: LocalDate): String? {
        if (items.isEmpty() || (range != LogRange.MONTH && range != LogRange.TODAY)) return null
        fun covers(limit: Target, id: String): Boolean {
            var x: Target? = ev.target(id)
            var guard = 0
            while (x != null && guard++ < 16) {
                if (x.id == limit.id) return true
                x = x.parentId?.let(ev::target)
            }
            return false
        }
        val limits = ev.targets.filter { t ->
            t.trackingMode == TrackingMode.STAY_UNDER && t.targetValue != null && (only == null || t.id in only) &&
                items.all { covers(t, it.targetId) }
        }
        // The broadest one: the limit no other candidate sits above.
        val limit = limits.firstOrNull { l -> limits.none { it.id != l.id && covers(it, l.id) } } ?: return null
        val e = ev.evaluate(limit.id, today)
        val len = e.windowStart.daysUntil(e.windowEnd) + 1
        val (from, _) = LogDigest.span(range, today)
        val fits = if (range == LogRange.MONTH) e.windowStart == from && len in 28..31 else len == 1
        if (!fits) return null
        val cur = e.currentValue ?: return null
        val goal = e.targetValue ?: return null
        val period = if (range == LogRange.MONTH) "this month" else "today"
        return if (cur > goal) {
            "That is ${InsightEngine.amount(cur - goal, limit.unit)} over the ${InsightEngine.amount(goal, limit.unit)} limit on ${limit.title}."
        } else {
            "${InsightEngine.amount(goal - cur, limit.unit)} is left of the ${InsightEngine.amount(goal, limit.unit)} limit on ${limit.title} $period."
        }
    }

    /**
     * Puts titles back where a model wrote a prompt alias ("daily_steps") or a draft ref ("n1")
     * as a word of its own. An alias that reads the same as its title is left alone.
     */
    internal fun scrubAliases(text: String, aliases: Map<String, String>, ev: TargetEvaluator, drafts: Map<String, String>): String {
        var out = text
        val names = aliases.mapNotNull { (alias, id) -> ev.target(id)?.title?.let { alias to it } } + drafts.toList()
        for ((alias, title) in names.sortedByDescending { it.first.length }) {
            if (alias.length < 2 || alias == title.lowercase()) continue
            out = Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(alias) + "(?![\\p{L}\\p{N}_])").replace(out) { title }
        }
        return out
    }

    /** [word] as the user wrote it, for quoting back. */
    private fun asTyped(message: String, word: String): String =
        Regex("(?i)\\b" + Regex.escape(word) + "\\b").find(message)?.value ?: word

    /** True when a message supplies what a bare verb was missing: an amount or a task, and no verb of its own. */
    private fun completesVerb(message: String): Boolean {
        val text = ReviewQuestion.normalise(message)
        if (text.isEmpty() || ReviewQuestion.isInstruction(text) || ReviewQuestion.bareLogVerb(message) != null) return false
        if (ReviewQuestion.logsRequest(message) != null || ReviewQuestion.matches(message)) return false
        return text.any { it.isDigit() } || namedTarget(store.evaluator(), message) != null
    }

    /**
     * "I spent", "I took": nothing to act on yet. Ask one short question, naming a few likely
     * tasks when the verb points at them (money words at tasks counted in a currency), and read
     * the next message together with this verb.
     */
    private fun askForDetails(message: String, verb: String, evaluator: TargetEvaluator, historyKey: String, history: ArrayDeque<ChatTurn>, at: Instant): MiloTurn {
        val today = today(at)
        val money = ReviewQuestion.isMoneyVerb(verb)
        val candidates = if (money) {
            evaluator.targets.filter {
                Units.isCurrency(it.unit) && it.status == TargetStatus.ACTIVE && it.archivedAt == null && evaluator.childrenOf(it.id).isEmpty() &&
                    evaluator.isSchedulable(it, today)
            }.sortedBy { it.sortOrder }.map { it.title }.take(3)
        } else emptyList()
        val examples = when (candidates.size) {
            0 -> ""
            1 -> " For example ${candidates.single()}."
            else -> " For example " + candidates.dropLast(1).joinToString(", ") + " or " + candidates.last() + "."
        }
        val reply = (if (money) "How much, and on what?" else "What was it, and how much?") + examples
        pendingVerbs[historyKey] = "I $verb"
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val record = ChatRecord(id = LogIds.random(), thread = historyKey, at = at, message = message, reply = reply)
        store.recordChat(record)
        return MiloTurn(reply = reply, historyId = record.id)
    }

    /** The longest listed title the message names, if any. */
    private fun namedTarget(evaluator: TargetEvaluator, message: String): String? =
        evaluator.targets
            .filter { it.status != TargetStatus.ARCHIVED && PromptBuilder.namedIn(message, it.title) }
            .maxByOrNull { it.title.length }?.id

    /** "More": whatever the previous look-back did not show yet. */
    private fun more(previous: ChatRecord, evaluator: TargetEvaluator, today: LocalDate): LookBack {
        val shown = previous.findings.map { it.fact }.toSet()
        return when (previous.lookBack) {
            LookBackKind.LOGS -> {
                val range = previous.logRange ?: LogRange.RECENT
                // Everything shown so far in this run of "more", so each one moves further back.
                val already = previous.logs.size + (previous.logRange?.let { shownBefore(previous) } ?: 0)
                // Keep to what the first question was about, if it was about something.
                val only = previous.logSubject?.let { LogSubjects.resolve(evaluator, it, it)?.targetIds }
                val d = LogDigest.digest(evaluator, range, today, timeZone, 15, only = only, skip = already)
                LookBack(
                    LookBackKind.LOGS, logs = d.lines, logRange = range, logSubject = previous.logSubject,
                    localReply = LogDigest.reply(range, d.lines, d.total - already, earlier = true)
                )
            }
            LookBackKind.TODAY -> {
                // Read again, so anything done since drops out; carry on after what was shown.
                val all = LeftToday.work(evaluator, today).left
                val skip = previous.dayOffset + previous.dayLines.size
                val fresh = all.drop(skip).take(LeftToday.CARD_LIMIT)
                val hidden = (all.size - skip - fresh.size).coerceAtLeast(0)
                LookBack(LookBackKind.TODAY, dayLines = fresh, dayOffset = skip, localReply = LeftToday.moreReply(fresh.size, hidden))
            }
            LookBackKind.RUNDOWN -> {
                val all = InsightEngine.rundown(evaluator, today, timeZone, limit = 200)
                val fresh = all.lines.filter { it.fact !in shown }.take(RUNDOWN_LIMIT)
                val left = all.lines.count { it.fact !in shown } - fresh.size
                val reply = when {
                    fresh.isEmpty() -> "That covers every item."
                    left > 0 -> "A line on ${fresh.size} more items. $left more are not shown; ask for more to see them."
                    else -> "A line on the remaining ${fresh.size} items."
                }
                LookBack(LookBackKind.RUNDOWN, fresh, localReply = reply)
            }
            else -> {
                val focus = previous.focusTargetId?.takeIf { evaluator.target(it) != null }
                val all = if (focus != null) {
                    InsightEngine.forTarget(evaluator, focus, today, timeZone, limit = 12)
                } else {
                    InsightEngine.overall(evaluator, today, timeZone, limit = 12)
                }
                // Facts already quoted in the reply or shown on the card are not repeated.
                val fresh = all.filter { it.fact !in shown && !previous.reply.contains(it.fact) }.take(InsightEngine.MAX_FINDINGS)
                val reply = if (fresh.isEmpty()) {
                    if (focus == null) "That is everything that stands out right now. Ask about every task for a line on each."
                    else "That is everything that stands out about ${evaluator.target(focus)?.title ?: "it"} right now."
                } else {
                    composeReview(fresh)
                }
                LookBack(LookBackKind.REVIEW, fresh, focusTargetId = focus, localReply = reply)
            }
        }
    }

    /** Logs shown by the earlier answers in the same run of "more" before [record]. */
    private fun shownBefore(record: ChatRecord): Int {
        val thread = store.chatHistory(record.thread)
        var i = thread.indexOfFirst { it.id == record.id } - 1
        var count = 0
        // Only while each earlier step was itself a logs answer followed by "more".
        while (i >= 0 && thread[i].lookBack == LookBackKind.LOGS && thread[i + 1].reply.contains(" before those, ")) {
            count += thread[i].logs.size
            i--
        }
        return count
    }

    /** "Every task": a line on each tracked item, worked out here, never by a model. */
    private fun rundown(evaluator: TargetEvaluator, today: LocalDate): LookBack {
        val r = InsightEngine.rundown(evaluator, today, timeZone, limit = RUNDOWN_LIMIT)
        val reply = when {
            r.total == 0 -> "Nothing is being tracked right now."
            r.lines.size == r.total -> if (r.total == 1) "A line on your one tracked item." else "A line on each of your ${r.total} tracked items."
            else -> "A line on the ${r.lines.size} of your ${r.total} tracked items with the most to say, and ${r.total - r.lines.size} more; ask for more to see them."
        }
        return LookBack(LookBackKind.RUNDOWN, r.lines, localReply = reply)
    }

    /** A look-back answered here: no model badge, and nothing sent anywhere. */
    private fun answerLocally(
        message: String,
        lookBack: LookBack,
        reply: String,
        historyKey: String,
        history: ArrayDeque<ChatTurn>,
        at: Instant,
        note: String
    ): MiloTurn {
        history.addLast(ChatTurn(message, reply))
        while (history.size > 2) history.removeFirst()
        val record = ChatRecord(
            id = LogIds.random(),
            thread = historyKey,
            at = at,
            message = message,
            reply = reply,
            model = LOCAL_LABEL,
            findings = lookBack.findings,
            lookBack = lookBack.kind,
            focusTargetId = lookBack.focusTargetId,
            logRange = lookBack.logRange,
            logSubject = lookBack.logSubject,
            logs = lookBack.logs,
            dayLines = lookBack.dayLines,
            dayOffset = lookBack.dayOffset
        )
        store.recordChat(record)
        return MiloTurn(
            reply = reply,
            historyId = record.id,
            findings = lookBack.findings,
            answeredLocally = true,
            logs = lookBack.logs,
            lookBack = lookBack.kind,
            localNote = note,
            dayLines = lookBack.dayLines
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
    fun forgetConversations() {
        histories.clear()
        openChoices.clear()
        pendingVerbs.clear()
    }

    /** Applies previewed or confirmed actions from an earlier [MiloTurn.pending]. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = executor.apply(pending, now())

    /** Undoes the given batch, or the most recent one. Works after a restart. */
    fun undo(batchId: String? = null): UndoBatch? = executor.undo(now(), batchId)

    companion object {
        /** Signs in a bridge error that the cloud model was slow or the connection dropped before it answered. */
        private val NO_ANSWER_BACK = listOf(
            "deadline", "timed out", "timeout", "did not answer within",
            "load failed", "failed to fetch", "network connection was lost", "connection reset"
        )

        /**
         * What Milo says when a cloud turn fails for a reason that is not offline, a limit or the
         * on-device model. A slow or dropped reply is named as such, since trying again usually works.
         */
        internal fun failureReply(error: String?): String {
            val text = error.orEmpty().lowercase()
            return if (NO_ANSWER_BACK.any { it in text }) {
                "The cloud model is busy and didn't answer in time. Nothing was changed. Try again in a moment."
            } else {
                "Milo couldn't get an answer just now. Nothing was changed. Try again in a moment."
            }
        }

        val THINKING_LEVELS = setOf("MINIMAL", "LOW", "MEDIUM", "HIGH")
        /** Shown in the history for a review answered from findings without a model. */
        const val LOCAL_LABEL = "On this device · from your logs"
        const val SET_ASIDE_LABEL = "On this device · from your logs (cloud reply set aside)"

        /** Shown under a reply made here. */
        /** Words that ask for something new to be kept, in English or romanised Hindi. */
        private val ASKS_FOR_NEW = Regex(
            "\\b(add|create|new|track|tracking|start|begin|remind|reminder|set up|setup|make|schedule|plan to|want to|need to|" +
                "going to|habit|goal|every|each|daily|weekly|monthly|roz|har|banao|bana do|shuru|yaad)\\b"
        )

        const val LOCAL_NOTE = "Worked out on this device from your logs. Nothing was sent."
        const val SET_ASIDE_NOTE = "Worked out on this device from your logs. The cloud reply did not quote them, so it was set aside."

        /** An on-device answer to a question that did not hold up against the facts it was given. */
        const val FACTS_SET_ASIDE_LABEL = "On this device · from your tasks (model answer set aside)"
        const val FACTS_SET_ASIDE_NOTE = "Worked out on this device from your tasks. The model's answer did not match them, so it was set aside."

        /** What Milo says when the chat model gives back nothing usable. */
        const val CHAT_FALLBACK = "I'm Milo. I can log what you did, tell you what is left today, and add or change your tasks."

        private val FOLLOW_UP_WINDOW = 6.hours
        private val LOG_ACTIONS = setOf(AiActionType.ADD_LOG, AiActionType.EDIT_LOG, AiActionType.DELETE_LOG)
        private const val RUNDOWN_LIMIT = 8

        /**
         * A short, calm answer made from findings alone: two or three facts of different kinds,
         * most useful first, and at most one suggestion, right after the fact it belongs to. The
         * card under the reply carries the rest.
         */
        fun composeReview(findings: List<Finding>): String {
            if (findings.isEmpty()) return "There is not enough logged yet to look back on."
            val pool = findings.filter { it.kind != FindingKind.SNAPSHOT }.ifEmpty { findings }
            val picked = ArrayList<Finding>()
            // Different kinds of thing first; then whatever is next, if the answer is still short.
            for (f in pool) if (picked.size < 3 && picked.none { it.kind == f.kind }) picked += f
            for (f in pool) if (picked.size < 2 && f !in picked) picked += f
            val parts = ArrayList<String>()
            var suggested = false
            for ((i, f) in picked.withIndex()) {
                if (i == 2 && parts.sumOf { it.length } + f.fact.length > 360) break
                parts += f.fact
                if (!suggested && f.suggestion != null) {
                    parts += f.suggestion
                    suggested = true
                }
            }
            return parts.joinToString(" ")
        }
    }
}
