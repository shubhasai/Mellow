package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import kotlinx.datetime.LocalDate

data class ChatTurn(val user: String, val assistant: String)

data class PromptRequest(
    val scope: ChatScope,
    val userMessage: String,
    val today: LocalDate,
    val inputTokenBudget: Int,
    /** Required for [ChatScope.TARGET_SCOPED]. */
    val targetId: String? = null,
    val history: List<ChatTurn> = emptyList(),
    /** Plan Builder / Deep Coach: asks for a whole tree of new targets. */
    val deep: Boolean = false
)

data class BuiltPrompt(
    val text: String,
    val targetAliases: Map<String, String>,
    val logAliases: Map<String, String>,
    val estimatedTokens: Int,
    /** True when history or the snapshot had to be shortened to fit the budget. */
    val trimmed: Boolean
)

/**
 * Builds every turn from scratch: instructions, a compact snapshot of the relevant targets, the
 * last two turns and the new message. Nothing is carried in a model session, so the same prompt
 * works on Apple Foundation Models, Gemini Nano and cloud Gemini, and always fits the budget.
 */
object PromptBuilder {

    private const val MAX_HISTORY_TURNS = 2
    private const val DETAILS_LIMIT = 1200
    private const val LOG_LIMIT = 20

    private val INSTRUCTIONS = """
        You are Milo, the calm assistant inside the Mellow tracker. Reply with ONE JSON object and nothing else:
        {"reply":"<one or two short friendly sentences>","actions":[...]}
        Each action is an object with "type" and only the fields it needs:
        - ADD_LOG: ref, value (number, default 1), dayOffset (0 today, -1 yesterday), slot ("HH:mm" of a listed dose slot), metrics [{"key":"weight_kg","value":10},{"key":"reps","value":12}], notes
        - EDIT_LOG, DELETE_LOG: ref, logRef (a log alias or "latest"), value, notes
        - CREATE_TARGET: draft {ref, parentRef, title, trackingMode, targetValue, overallTargetValue, unit, recurrenceType, interval, daysOfWeek, daysOfMonth, startDayOffset, durationDays, reminderTimes, details}
        - UPDATE_TARGET: ref, draft {only the fields that change}
        - UPDATE_MARKDOWN: ref, markdown, markdownMode (APPEND or REPLACE)
        - RESCHEDULE: ref, skipDayOffset, moveToDayOffset
        - SET_STATUS: ref, status (ACTIVE, PAUSED or ARCHIVED)
        - DELETE_TARGET: ref
        Rules:
        - "ref" is an alias from the list below (t1, t2, ...) or a draft ref you created in this reply (n1, n2, ...). Never invent an alias.
        - Money spent is one ADD_LOG with the amount as value. One set of an exercise is one ADD_LOG with value 1 and its metrics. A dose taken is one ADD_LOG with its slot.
        - One message can need several actions. If nothing should change, use "actions":[] and just answer.
        - trackingMode: CHECKLIST, REACH_TARGET, REACH_DOWN_TO, STAY_UNDER. recurrenceType: ONCE, DAILY, WEEKLY, MONTHLY, N_DAYS, INHERIT. daysOfWeek: MONDAY..SUNDAY.
    """.trimIndent()

    private val DEEP_INSTRUCTIONS = """
        You are building a complete plan. Return it as CREATE_TARGET actions forming a tree: the root first, parents before children, every draft with its own ref (n1, n2, ...) and children pointing at their parent with parentRef.
        Use overallTargetValue for totals, targetValue for the per-day or per-week pace, startDayOffset and durationDays to place each phase, and the same unit throughout a counted subtree. Keep titles short. Put the summary of the plan in "reply".
    """.trimIndent()

    private data class Shape(val historyTurns: Int, val detailsLimit: Int, val logLimit: Int, val maxLines: Int)

    private val SHAPES = listOf(
        Shape(MAX_HISTORY_TURNS, DETAILS_LIMIT, LOG_LIMIT, Int.MAX_VALUE),
        Shape(0, DETAILS_LIMIT, LOG_LIMIT, Int.MAX_VALUE),
        Shape(0, 400, 8, 40),
        Shape(0, 150, 3, 15)
    )

    fun build(evaluator: TargetEvaluator, request: PromptRequest): BuiltPrompt {
        var last: BuiltPrompt? = null
        for ((index, shape) in SHAPES.withIndex()) {
            val built = compose(evaluator, request, shape, trimmed = index > 0)
            last = built
            if (built.estimatedTokens <= request.inputTokenBudget) return built
        }
        return last!!
    }

    /** ~3 characters per token for Latin text, ~2 for scripts that tokenize more densely. */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        val nonLatin = text.count { it.code > 0x24F }
        val divisor = if (nonLatin * 2 > text.length) 2 else 3
        return (text.length + divisor - 1) / divisor
    }

    private fun compose(evaluator: TargetEvaluator, request: PromptRequest, shape: Shape, trimmed: Boolean): BuiltPrompt {
        val targetAliases = LinkedHashMap<String, String>()
        val logAliases = LinkedHashMap<String, String>()
        val aliasById = HashMap<String, String>()
        fun alias(target: Target): String = aliasById.getOrPut(target.id) {
            "t${targetAliases.size + 1}".also { targetAliases[it] = target.id }
        }

        val sb = StringBuilder()
        sb.append(INSTRUCTIONS).append('\n')
        if (request.deep) sb.append(DEEP_INSTRUCTIONS).append('\n')
        sb.append("\nToday: ").append(request.today).append(" (").append(request.today.dayOfWeek.name).append(")\n")

        val scoped = if (request.scope == ChatScope.TARGET_SCOPED) request.targetId?.let(evaluator::target) else null
        if (scoped != null) {
            sb.append("Target in focus (use this ref when none is named):\n")
            sb.append(line(evaluator, scoped, alias(scoped), request.today)).append('\n')
            if (scoped.details.isNotBlank()) {
                sb.append("Notes:\n").append(scoped.details.take(shape.detailsLimit))
                if (scoped.details.length > shape.detailsLimit) sb.append("…")
                sb.append('\n')
            }
            val children = evaluator.childrenOf(scoped.id).take(shape.maxLines)
            if (children.isNotEmpty()) {
                sb.append("Sub-targets:\n")
                children.forEach { sb.append(line(evaluator, it, alias(it), request.today)).append('\n') }
            }
            val logs = evaluator.logsFor(scoped.id).sortedByDescending { it.loggedAt }.take(shape.logLimit)
            if (logs.isNotEmpty()) {
                sb.append("Recent logs, newest first (alias | date | value | metrics | notes):\n")
                logs.forEachIndexed { i, log ->
                    val logAlias = "l${i + 1}"
                    logAliases[logAlias] = log.id
                    sb.append(logAlias).append(" | ").append(log.localDate).append(" | ").append(number(log.value)).append(" | ")
                        .append(log.metrics.entries.joinToString(", ") { "${it.key}=${number(it.value)}" }).append(" | ")
                        .append(log.notes.take(80)).append('\n')
                }
            }
        } else {
            val listed = if (request.deep) {
                evaluator.targets.filter { it.parentId == null && it.status != TargetStatus.ARCHIVED }
            } else {
                evaluator.targets.filter { target ->
                    val result = evaluator.evaluate(target.id, request.today)
                    result.isDueOnDate || result.isOverdue
                }
            }.take(shape.maxLines)
            sb.append(if (request.deep) "Existing top-level targets (avoid duplicating them):\n" else "Targets due today (alias | title | progress | status):\n")
            if (listed.isEmpty()) sb.append("(none)\n")
            listed.forEach { sb.append(line(evaluator, it, alias(it), request.today)).append('\n') }
        }

        val history = request.history.takeLast(shape.historyTurns)
        if (history.isNotEmpty()) {
            sb.append("\nEarlier in this conversation:\n")
            history.forEach { sb.append("User: ").append(it.user).append("\nMilo: ").append(it.assistant).append('\n') }
        }
        sb.append("\nUser: ").append(request.userMessage.trim()).append("\nJSON:")

        val text = sb.toString()
        return BuiltPrompt(text, targetAliases, logAliases, estimateTokens(text), trimmed)
    }

    private fun line(evaluator: TargetEvaluator, target: Target, alias: String, today: LocalDate): String {
        val result = evaluator.evaluate(target.id, today)
        val parent = target.parentId?.let(evaluator::target)?.title
        val parts = ArrayList<String>()
        parts += alias
        parts += target.title + if (parent != null) " (in $parent)" else ""
        parts += progress(target, result)
        if (target.reminderTimes.isNotEmpty()) {
            val taken = evaluator.logsFor(target.id).filter { it.localDate == today }.mapNotNull { it.slot }.toSet()
            parts += "slots " + target.reminderTimes.joinToString(",") { if (it in taken) "$it✓" else it }
        }
        parts += when {
            result.isOverdue -> "OVERDUE"
            result.status == PeriodStatus.NOT_DUE -> "not due today"
            else -> result.status.name
        }
        return parts.joinToString(" | ")
    }

    private fun progress(target: Target, result: EvaluationResult): String {
        val unit = if (target.unit.isBlank()) "" else " ${target.unit}"
        val goal = result.targetValue
        val current = result.currentValue
        return when {
            target.trackingMode == TrackingMode.CHECKLIST && (goal == null || goal == 1.0) -> "CHECKLIST"
            goal == null -> target.trackingMode.name
            else -> "${target.trackingMode.name} ${current?.let(::number) ?: "-"}/${number(goal)}$unit"
        }
    }

    private fun number(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
