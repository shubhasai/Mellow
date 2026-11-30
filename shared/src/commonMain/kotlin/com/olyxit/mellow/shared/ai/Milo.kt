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
    /** Actions whose target was not clear: the user picks one option, or none. */
    val choices: List<Choice> = emptyList(),
    /** This turn answered the open question of the earlier exchange with this history id. */
    val answersChoiceOf: String? = null
)

/** A look-back worked out before any model is involved. */
private class LookBack(
    val kind: LookBackKind,
    val findings: List<Finding> = emptyList(),
    val logs: List<LogLine> = emptyList(),
    val focusTargetId: String? = null,
    val logRange: LogRange? = null,
    /** Set when the answer is always made here, whatever the route ("more", "every task", logs). */
    val localReply: String? = null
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
            // A review can still be answered from the findings alone.
            if (lookBack != null) return answerLocally(message, lookBack, composeReview(lookBack.findings), historyKey, history, at, LOCAL_NOTE)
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
            historyId = record.id,
            findings = findings,
            answeredLocally = setAside,
            lookBack = lookBack?.kind,
            localNote = if (setAside) SET_ASIDE_NOTE else null,
            trimmed = prompt.trimmed,
            choices = plan.choices
        )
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
        ReviewQuestion.logsRequest(message)?.let { range ->
            val (lines, total) = LogDigest.lines(evaluator, range, today, timeZone, if (range == LogRange.RECENT) 10 else 30)
            return LookBack(LookBackKind.LOGS, logs = lines, logRange = range, localReply = LogDigest.reply(range, lines, total))
        }

        val scoped = targetId?.takeIf { scope == ChatScope.TARGET_SCOPED && evaluator.target(it) != null }
        val previous = store.chatHistory(historyKey).lastOrNull()
            ?.takeIf { it.lookBack != null && at - it.at <= FOLLOW_UP_WINDOW }
        val followUp = ReviewQuestion.followUp(message)
        if (previous != null) {
            when (followUp) {
                FollowUp.MORE -> return more(previous, evaluator, today)
                FollowUp.ALL -> if (scoped == null) return rundown(evaluator, today)
                null -> Unit
            }
            val named = namedTarget(evaluator, message)
            if (named != null && !ReviewQuestion.isInstruction(ReviewQuestion.normalise(message))) {
                return LookBack(LookBackKind.REVIEW, InsightEngine.forTarget(evaluator, named, today, timeZone), focusTargetId = named)
            }
        }
        if (!ReviewQuestion.matches(message)) return null
        if (followUp == FollowUp.ALL && scoped == null) return rundown(evaluator, today)
        val focus = scoped ?: namedTarget(evaluator, message)
        val findings = if (focus != null) InsightEngine.forTarget(evaluator, focus, today, timeZone) else InsightEngine.overall(evaluator, today, timeZone)
        return LookBack(LookBackKind.REVIEW, findings, focusTargetId = focus)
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
                val (lines, total) = LogDigest.lines(evaluator, range, today, timeZone, already + 15)
                val fresh = lines.drop(already)
                LookBack(
                    LookBackKind.LOGS, logs = fresh, logRange = range,
                    localReply = LogDigest.reply(range, fresh, total - already, earlier = true)
                )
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
            logs = lookBack.logs
        )
        store.recordChat(record)
        return MiloTurn(
            reply = reply,
            historyId = record.id,
            findings = lookBack.findings,
            answeredLocally = true,
            logs = lookBack.logs,
            lookBack = lookBack.kind,
            localNote = note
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
    }

    /** Applies previewed or confirmed actions from an earlier [MiloTurn.pending]. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = executor.apply(pending, now())

    /** Undoes the given batch, or the most recent one. Works after a restart. */
    fun undo(batchId: String? = null): UndoBatch? = executor.undo(now(), batchId)

    companion object {
        /** Shown in the history for a review answered from findings without a model. */
        const val LOCAL_LABEL = "On this device · from your logs"
        const val SET_ASIDE_LABEL = "On this device · from your logs (cloud reply set aside)"

        /** Shown under a reply made here. */
        const val LOCAL_NOTE = "Worked out on this device from your logs. Nothing was sent."
        const val SET_ASIDE_NOTE = "Worked out on this device from your logs. The cloud reply did not quote them, so it was set aside."

        private val FOLLOW_UP_WINDOW = 6.hours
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
