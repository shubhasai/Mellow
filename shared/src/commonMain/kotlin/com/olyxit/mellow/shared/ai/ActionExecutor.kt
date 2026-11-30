package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.engine.TargetValidator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.DateRange
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.MarkdownEditMode
import com.olyxit.mellow.shared.model.RecurrenceRule
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.shared.store.LocalStore
import com.olyxit.mellow.shared.store.LogChange
import com.olyxit.mellow.shared.store.TargetChange
import com.olyxit.mellow.shared.store.UndoBatch
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant

/** How much say the user gets before an action takes effect. */
enum class RiskTier {
    /** Applied immediately, with Undo. */
    AUTO,

    /** Shown as a preview card; applied on one tap or a spoken "yes". */
    PREVIEW,

    /** Destructive; needs an explicit confirmation. */
    CONFIRM
}

data class ExecContext(
    val today: LocalDate,
    val now: Instant,
    /** Alias ("t3") to target id, from the prompt that produced the actions. */
    val targetAliases: Map<String, String> = emptyMap(),
    /** Alias ("l2") to log id, from a target-scoped prompt. */
    val logAliases: Map<String, String> = emptyMap(),
    /** The target a target-scoped chat is about; used when an action omits `ref`. */
    val scopeTargetId: String? = null,
    val timeZone: TimeZone = TimeZone.currentSystemDefault(),
    /**
     * Whether this device can read health data. When false a draft's dataSource is ignored, so a
     * task is never connected to something that cannot fill it in here.
     */
    val healthAvailable: Boolean = true,
    /** What the user wrote, so a log aimed at a group can be moved to the part they named. */
    val userMessage: String = ""
)

/** A validated action, resolved to the exact rows it will write. */
data class PlannedAction(
    val action: AiActionDto,
    val tier: RiskTier,
    val summary: String,
    val targetWrites: List<Target> = emptyList(),
    val logWrites: List<TargetLog> = emptyList()
)

data class RejectedAction(val action: AiActionDto, val reason: String)

/** One answer to a [Choice]: the button text and exactly what picking it does. */
data class ChoiceOption(val title: String, val action: PlannedAction)

/**
 * An action whose target was not clear ("took my meds" when Medications has several parts).
 * Instead of guessing or refusing, the user picks: each option is the same action, already
 * planned for one candidate, so picking it goes through the usual apply and undo.
 */
data class Choice(
    val question: String,
    val options: List<ChoiceOption>,
    /** Candidates past the ones offered; reachable by saying the name. */
    val more: Int = 0
)

data class ActionPlan(
    /** Safe to apply straight away. */
    val auto: List<PlannedAction>,
    /** Waiting for the user: previews and confirmations. */
    val pending: List<PlannedAction>,
    val rejected: List<RejectedAction>,
    /** Actions whose target the user has to pick. */
    val choices: List<Choice> = emptyList()
)

/**
 * Turns model output into store writes. Nothing a model returns touches the store without
 * passing through here: references are resolved, targets are validated with [TargetValidator],
 * each action gets a [RiskTier], and every applied batch is recorded in the undo journal.
 */
class ActionExecutor(private val store: LocalStore) {

    private class Reject(val reason: String) : Exception(reason)

    /** The target could be any of [candidates]; ask rather than guess. */
    private class Ambiguous(val question: String, val candidates: List<Target>) : Exception(question)

    /** Working copy that later actions in the same reply can build on (e.g. a child of a new draft). */
    private class Work(store: LocalStore) {
        val targets = LinkedHashMap<String, Target>().apply { store.targets().forEach { put(it.id, it) } }
        val logs = LinkedHashMap<String, TargetLog>().apply { store.logs().forEach { put(it.id, it) } }
        val draftIds = HashMap<String, String>()
        val draftCreatedBy = HashMap<String, Int>()
    }

    // ---------------------------------------------------------------- plan

    /**
     * [draft] holds targets from a plan that was proposed but not added yet. They are treated
     * as if they existed, so a follow-up can add to, change or remove parts of that plan; every
     * action planned this way waits for the user like the draft itself.
     */
    fun plan(actions: List<AiActionDto>, ctx: ExecContext, draft: List<Target> = emptyList()): ActionPlan {
        val work = Work(store)
        draft.forEach { work.targets[it.id] = it }
        val planned = ArrayList<PlannedAction>()
        val rejected = ArrayList<RejectedAction>()
        val choices = ArrayList<Choice>()
        val draftRefsUsed = ArrayList<List<String>>()

        for (action in actions) {
            try {
                val result = planOne(action, ctx, work, planned.size)
                result.targetWrites.forEach { if (it.isDeleted) work.targets.remove(it.id) else work.targets[it.id] = it }
                result.logWrites.forEach { if (it.isDeleted) work.logs.remove(it.id) else work.logs[it.id] = it }
                planned += result
                draftRefsUsed += draftRefsOf(action, result, work)
            } catch (e: Reject) {
                rejected += RejectedAction(action, e.reason)
            } catch (e: Ambiguous) {
                // Each option is the same action pinned to one candidate. Options are alternatives,
                // so none of them is written into the working copy.
                val options = e.candidates.mapNotNull { c ->
                    runCatching { planOne(action.copy(ref = c.id), ctx, work, planned.size) }.getOrNull()
                        ?.let { ChoiceOption(optionTitle(c, e.candidates, work), it) }
                }
                when {
                    options.isEmpty() -> rejected += RejectedAction(action, e.question)
                    // Only one candidate can take it after all: as clear as if it had been named.
                    options.size == 1 -> {
                        val only = options.single().action
                        only.targetWrites.forEach { if (it.isDeleted) work.targets.remove(it.id) else work.targets[it.id] = it }
                        only.logWrites.forEach { if (it.isDeleted) work.logs.remove(it.id) else work.logs[it.id] = it }
                        planned += only
                        draftRefsUsed += draftRefsOf(action, only, work)
                    }
                    else -> choices += Choice(e.question, options.take(MAX_OPTIONS), (options.size - MAX_OPTIONS).coerceAtLeast(0))
                }
            }
        }

        // Building several targets at once is a plan, not a quick capture: preview all of them.
        val creates = planned.indices.filter { planned[it].action.type == AiActionType.CREATE_TARGET }
        if (creates.size >= 2) creates.forEach { planned[it] = planned[it].copy(tier = RiskTier.PREVIEW) }

        // Anything that depends on a new target cannot land before that target does.
        for (i in planned.indices) {
            val needed = draftRefsUsed[i].mapNotNull { work.draftCreatedBy[it] }.filter { it != i }.maxOfOrNull { planned[it].tier }
            if (needed != null && needed > planned[i].tier) planned[i] = planned[i].copy(tier = needed)
        }

        // Changes to a plan that is not saved yet cannot land before the plan does.
        if (draft.isNotEmpty()) {
            for (i in planned.indices) if (planned[i].tier == RiskTier.AUTO) planned[i] = planned[i].copy(tier = RiskTier.PREVIEW)
        }

        return ActionPlan(
            auto = planned.filter { it.tier == RiskTier.AUTO },
            pending = planned.filter { it.tier != RiskTier.AUTO },
            rejected = rejected,
            choices = choices
        )
    }

    /**
     * The new targets of this reply that [result] leans on: the ones the action names by draft
     * ref, and the ones its rows point at however the model referred to them (by title or id).
     * A log on a task that is still waiting to be confirmed has to wait with it.
     */
    private fun draftRefsOf(action: AiActionDto, result: PlannedAction, work: Work): List<String> {
        val named = listOfNotNull(action.ref, action.draft?.parentRef).filter { it in work.draftIds }
        val touched = (result.logWrites.map { it.targetId } + result.targetWrites.flatMap { listOfNotNull(it.id, it.parentId) }).toSet()
        val resolved = work.draftIds.filterValues { it in touched }.keys
        return (named + resolved).distinct()
    }

    /** The button text: the title, with where it sits when another candidate has the same one. */
    private fun optionTitle(c: Target, all: List<Target>, work: Work): String {
        val clash = all.count { it.title.equals(c.title, ignoreCase = true) } > 1
        val parent = c.parentId?.let { work.targets[it] }?.title
        return if (clash && parent != null) "${c.title} (in $parent)" else c.title
    }

    private fun planOne(a: AiActionDto, ctx: ExecContext, work: Work, index: Int): PlannedAction = when (a.type) {
        AiActionType.ADD_LOG -> addLog(a, ctx, work)
        AiActionType.EDIT_LOG -> editLog(a, ctx, work)
        AiActionType.DELETE_LOG -> deleteLog(a, ctx, work)
        AiActionType.CREATE_TARGET -> createTarget(a, ctx, work, index)
        AiActionType.UPDATE_TARGET -> updateTarget(a, ctx, work)
        AiActionType.UPDATE_MARKDOWN -> updateMarkdown(a, ctx, work)
        AiActionType.RESCHEDULE -> reschedule(a, ctx, work)
        AiActionType.SET_STATUS -> setStatus(a, ctx, work)
        AiActionType.DELETE_TARGET -> deleteTarget(a, ctx, work)
    }

    // ---------------------------------------------------------------- logs

    private fun addLog(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val target = partMeant(resolveTarget(a.ref, ctx, work), ctx, work)
        val offset = a.dayOffset ?: 0
        if (offset > 0) throw Reject("Logs cannot be dated in the future.")
        val date = ctx.today.plus(offset, DateTimeUnit.DAY)
        val value = if (target.trackingMode == TrackingMode.CHECKLIST) 1.0 else a.value ?: 1.0
        // "Took my antibiotic" without a time: a plain tick fills the earliest dose not yet ticked
        // that day, counting logs already planned in this reply. All ticked: a loose log as before.
        val slot = a.slot?.takeIf { it in target.reminderTimes }
            ?: if (value == 1.0 && a.metrics.isEmpty() && target.reminderTimes.isNotEmpty()) {
                val done = work.logs.values.filter { it.targetId == target.id && it.localDate == date && !it.isDeleted }.mapNotNull { it.slot }.toSet()
                target.reminderTimes.sorted().firstOrNull { it !in done }
            } else null
        val id = if (slot != null) LogIds.slot(target.id, date, slot) else LogIds.random()
        if (work.logs.containsKey(id)) throw Reject("The $slot dose of ${target.title} is already logged.")

        val log = TargetLog(
            id = id,
            targetId = target.id,
            value = value,
            loggedAt = if (offset == 0) ctx.now else date.atTime(12, 0).toInstant(ctx.timeZone),
            localDate = date,
            slot = slot,
            metrics = a.metrics.associate { it.key to it.value },
            notes = a.notes.orEmpty(),
            updatedAt = ctx.now
        )
        val what = when {
            target.trackingMode == TrackingMode.CHECKLIST -> "Check off ${target.title}"
            slot != null -> "Log the $slot dose of ${target.title}"
            else -> "Log ${amount(value, target.unit)} on ${target.title}"
        }
        val extras = listOfNotNull(
            a.metrics.takeIf { it.isNotEmpty() }?.joinToString(", ") { "${it.key} ${number(it.value)}" },
            dayLabel(offset)
        )
        return PlannedAction(a, RiskTier.AUTO, what + if (extras.isEmpty()) "" else " (${extras.joinToString("; ")})", logWrites = listOf(log))
    }

    private fun editLog(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val log = resolveLog(a, ctx, work)
        val target = work.targets[log.targetId] ?: throw Reject("That log's target no longer exists.")
        if (a.value == null && a.metrics.isEmpty() && a.notes == null) throw Reject("Nothing to change on that log.")
        val edited = log.copy(
            value = a.value ?: log.value,
            metrics = if (a.metrics.isEmpty()) log.metrics else log.metrics + a.metrics.associate { it.key to it.value },
            notes = a.notes ?: log.notes,
            updatedAt = ctx.now
        )
        val change = if (a.value != null && a.value != log.value) ": ${number(log.value)} → ${number(a.value)}" else ""
        return PlannedAction(a, RiskTier.AUTO, "Edit a log on ${target.title}$change", logWrites = listOf(edited))
    }

    private fun deleteLog(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val log = resolveLog(a, ctx, work)
        val target = work.targets[log.targetId] ?: throw Reject("That log's target no longer exists.")
        return PlannedAction(
            a, RiskTier.AUTO, "Remove the ${amount(log.value, target.unit)} log from ${target.title}",
            logWrites = listOf(log.copy(isDeleted = true, updatedAt = ctx.now))
        )
    }

    // ---------------------------------------------------------------- targets

    private fun createTarget(a: AiActionDto, ctx: ExecContext, work: Work, index: Int): PlannedAction {
        val draft = a.draft ?: throw Reject("CREATE_TARGET needs a draft.")
        val title = draft.title?.trim().orEmpty()
        if (title.isEmpty()) throw Reject("A new target needs a title.")
        val parent = draft.parentRef?.let { resolveTarget(it, ctx, work) }
        val start = ctx.today.plus(draft.startDayOffset ?: 0, DateTimeUnit.DAY)
        val duration = draft.durationDays
        if (duration != null && duration < 1) throw Reject("A duration must be at least 1 day.")

        val source = dataSourceOf(draft, ctx)
        val measure = source?.let(HealthMeasures::of)
        val mode = draft.trackingMode ?: measure?.modes?.first() ?: TrackingMode.CHECKLIST

        val plain = Target(
            id = LogIds.random(),
            parentId = parent?.id,
            title = title,
            details = draft.details.orEmpty(),
            tags = draft.tags.ifEmpty { parent?.tags.orEmpty() },
            trackingMode = mode,
            aggregation = draft.aggregation
                ?: if (mode == TrackingMode.REACH_DOWN_TO) Aggregation.LATEST else Aggregation.SUM,
            rollupMode = draft.rollupMode,
            targetValue = draft.targetValue,
            overallTargetValue = draft.overallTargetValue,
            unit = draft.unit ?: "",
            recurrence = RecurrenceRule(
                type = draft.recurrenceType ?: RecurrenceType.ONCE,
                interval = draft.interval ?: 1,
                daysOfWeek = draft.daysOfWeek.toSet(),
                daysOfMonth = draft.daysOfMonth.toSet()
            ),
            startDate = start,
            endDate = duration?.let { start.plus(it - 1, DateTimeUnit.DAY) },
            reminderTimes = draft.reminderTimes,
            sortOrder = work.targets.values.count { it.parentId == parent?.id },
            updatedAt = ctx.now
        )
        // A connected task takes its unit and aggregation from the measure, whatever the draft said.
        val target = if (source != null && source != DataSource.MANUAL) HealthMeasures.bind(plain, source) else plain
        validate(target, work)
        draft.ref?.let {
            work.draftIds[it] = target.id
            work.draftCreatedBy[it] = index
        }
        val where = if (parent != null) " under ${parent.title}" else ""
        val from = measure?.let { ", filled in from ${it.label.lowercase()}" }.orEmpty()
        return PlannedAction(a, RiskTier.AUTO, "Create “$title”$where$from", targetWrites = listOf(target))
    }

    private fun updateTarget(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val target = resolveTarget(a.ref, ctx, work)
        val draft = a.draft ?: throw Reject("UPDATE_TARGET needs a draft with the fields to change.")
        val start = draft.startDayOffset?.let { ctx.today.plus(it, DateTimeUnit.DAY) } ?: target.startDate
        val scheduleChanged = draft.recurrenceType != null || draft.interval != null ||
            draft.daysOfWeek.isNotEmpty() || draft.daysOfMonth.isNotEmpty()
        val source = dataSourceOf(draft, ctx)
        val edited = target.copy(
            parentId = draft.parentRef?.let { resolveTarget(it, ctx, work).id } ?: target.parentId,
            title = draft.title?.trim()?.takeIf { it.isNotEmpty() } ?: target.title,
            details = draft.details ?: target.details,
            tags = draft.tags.ifEmpty { target.tags },
            trackingMode = draft.trackingMode ?: target.trackingMode,
            aggregation = draft.aggregation ?: target.aggregation,
            rollupMode = draft.rollupMode ?: target.rollupMode,
            targetValue = draft.targetValue ?: target.targetValue,
            overallTargetValue = draft.overallTargetValue ?: target.overallTargetValue,
            unit = draft.unit ?: target.unit,
            recurrence = if (!scheduleChanged) target.recurrence else RecurrenceRule(
                type = draft.recurrenceType ?: target.recurrence.type,
                interval = draft.interval ?: target.recurrence.interval,
                daysOfWeek = draft.daysOfWeek.toSet().ifEmpty { target.recurrence.daysOfWeek },
                daysOfMonth = draft.daysOfMonth.toSet().ifEmpty { target.recurrence.daysOfMonth }
            ),
            startDate = start,
            endDate = draft.durationDays?.let { start.plus(it - 1, DateTimeUnit.DAY) } ?: target.endDate,
            reminderTimes = draft.reminderTimes.ifEmpty { target.reminderTimes },
            updatedAt = ctx.now
        )
        // Connecting sets the measure's unit and aggregation; going back to by-hand keeps them and the logs.
        val updated = when (source) {
            null -> edited
            DataSource.MANUAL -> edited.copy(dataSource = DataSource.MANUAL)
            else -> HealthMeasures.bind(edited, source)
        }
        if (updated == target.copy(updatedAt = ctx.now)) throw Reject("Nothing to change on ${target.title}.")
        validate(updated, work)
        val summary = when {
            updated.dataSource == target.dataSource -> "Update ${target.title}"
            updated.dataSource == DataSource.MANUAL -> "Fill in ${target.title} by hand from now on"
            else -> "Fill in ${target.title} from ${HealthMeasures.of(updated.dataSource)?.label?.lowercase() ?: "health data"}"
        }
        return PlannedAction(a, RiskTier.PREVIEW, summary, targetWrites = listOf(updated))
    }

    private fun updateMarkdown(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val target = resolveTarget(a.ref, ctx, work)
        val markdown = a.markdown?.trim().orEmpty()
        if (markdown.isEmpty()) throw Reject("No note text was given.")
        val replace = a.markdownMode == MarkdownEditMode.REPLACE
        val details = if (replace || target.details.isBlank()) markdown else target.details.trimEnd() + "\n\n" + markdown
        return PlannedAction(
            a,
            if (replace) RiskTier.PREVIEW else RiskTier.AUTO,
            if (replace) "Rewrite the notes on ${target.title}" else "Add a note to ${target.title}",
            targetWrites = listOf(target.copy(details = details, updatedAt = ctx.now))
        )
    }

    private fun reschedule(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        var target = resolveTarget(a.ref, ctx, work)
        // An exercise that follows its workout's schedule moves with the workout.
        var guard = 0
        while (target.recurrence.type == RecurrenceType.INHERIT && guard++ < 32) {
            target = target.parentId?.let { work.targets[it] } ?: break
        }
        if (a.skipDayOffset == null && a.moveToDayOffset == null) throw Reject("Say which day to skip or move to.")
        val skip = a.skipDayOffset?.let { ctx.today.plus(it, DateTimeUnit.DAY) }
        val moveTo = a.moveToDayOffset?.let { ctx.today.plus(it, DateTimeUnit.DAY) }

        val updated = if (target.recurrence.type == RecurrenceType.ONCE) {
            val deadline = moveTo ?: throw Reject("${target.title} is a one-time task; give it a new date instead of skipping it.")
            target.copy(startDate = minOf(target.startDate, deadline), endDate = deadline, updatedAt = ctx.now)
        } else {
            target.copy(
                excludedDates = (target.excludedDates + listOfNotNull(skip)).distinct() - listOfNotNull(moveTo).toSet(),
                extraDates = (target.extraDates + listOfNotNull(moveTo)).distinct() - listOfNotNull(skip).toSet(),
                updatedAt = ctx.now
            )
        }
        val summary = when {
            skip != null && moveTo != null -> "Move ${target.title} from $skip to $moveTo"
            moveTo != null -> "Move ${target.title} to $moveTo"
            else -> "Skip ${target.title} on $skip"
        }
        return PlannedAction(a, RiskTier.AUTO, summary, targetWrites = listOf(updated))
    }

    /**
     * The evaluator schedules from `pauses` and `archivedAt`, never from `status`, so every
     * status change here keeps those fields in step.
     */
    private fun setStatus(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val target = resolveTarget(a.ref, ctx, work)
        val status = a.status ?: throw Reject("SET_STATUS needs a status.")
        val yesterday = ctx.today.minus(1, DateTimeUnit.DAY)
        fun closePauses(): List<DateRange> = target.pauses.mapNotNull { range ->
            when {
                range.end != null -> range
                range.start > yesterday -> null // paused and resumed the same day: no gap to keep
                else -> range.copy(end = yesterday)
            }
        }

        val updated = when (status) {
            TargetStatus.PAUSED -> {
                if (target.pauses.any { it.end == null }) throw Reject("${target.title} is already paused.")
                target.copy(status = TargetStatus.PAUSED, pauses = target.pauses + DateRange(ctx.today), archivedAt = null)
            }
            TargetStatus.ACTIVE -> {
                if (target.status == TargetStatus.ACTIVE && target.pauses.none { it.end == null } && target.archivedAt == null) {
                    throw Reject("${target.title} is already active.")
                }
                target.copy(status = TargetStatus.ACTIVE, pauses = closePauses(), archivedAt = null)
            }
            TargetStatus.ARCHIVED -> {
                if (target.archivedAt != null) throw Reject("${target.title} is already archived.")
                target.copy(status = TargetStatus.ARCHIVED, pauses = closePauses(), archivedAt = ctx.today)
            }
        }
        val verb = when (status) {
            TargetStatus.PAUSED -> "Pause"
            TargetStatus.ACTIVE -> "Resume"
            TargetStatus.ARCHIVED -> "Archive"
        }
        return PlannedAction(a, RiskTier.PREVIEW, "$verb ${target.title}", targetWrites = listOf(updated.copy(updatedAt = ctx.now)))
    }

    private fun deleteTarget(a: AiActionDto, ctx: ExecContext, work: Work): PlannedAction {
        val target = resolveTarget(a.ref, ctx, work)
        val doomed = LinkedHashSet<String>()
        fun walk(id: String) {
            if (!doomed.add(id)) return
            work.targets.values.filter { it.parentId == id }.forEach { walk(it.id) }
        }
        walk(target.id)
        val targets = doomed.mapNotNull { work.targets[it] }.map { it.copy(isDeleted = true, updatedAt = ctx.now) }
        val logs = work.logs.values.filter { it.targetId in doomed }.map { it.copy(isDeleted = true, updatedAt = ctx.now) }
        val parts = listOfNotNull(
            (targets.size - 1).takeIf { it > 0 }?.let { "$it sub-target${if (it == 1) "" else "s"}" },
            logs.size.takeIf { it > 0 }?.let { "$it log${if (it == 1) "" else "s"}" }
        )
        val scope = if (parts.isEmpty()) "" else " and its ${parts.joinToString(" and ")}"
        return PlannedAction(a, RiskTier.CONFIRM, "Delete ${target.title}$scope", targetWrites = targets, logWrites = logs)
    }

    /**
     * Folds the changes from a follow-up into the draft they were made against, giving one
     * list to confirm: draft parts keep their place, changed parts carry their new values,
     * and parts removed from the draft simply disappear instead of being written as deleted.
     */
    fun mergeDraft(draft: List<PlannedAction>, changes: List<PlannedAction>): List<PlannedAction> {
        val all = draft + changes
        val finalTargets = LinkedHashMap<String, Target>()
        all.forEach { action -> action.targetWrites.forEach { finalTargets[it.id] = it } }
        // A draft part that ends up deleted never existed in the store: drop it entirely.
        val gone = finalTargets.values.filter { it.isDeleted && store.rawTarget(it.id) == null }.map { it.id }.toSet()
        val placed = HashSet<String>()
        return all.mapNotNull { action ->
            val writes = action.targetWrites.mapNotNull { write ->
                if (write.id in gone || !placed.add(write.id)) null else finalTargets.getValue(write.id)
            }
            val logs = action.logWrites.filter { it.targetId !in gone }
            if (writes.isEmpty() && logs.isEmpty()) null else action.copy(targetWrites = writes, logWrites = logs)
        }
    }

    // ---------------------------------------------------------------- apply & undo

    /** Writes the actions to the store as one undoable batch. Returns null when there is nothing to write. */
    fun apply(actions: List<PlannedAction>, now: Instant): UndoBatch? {
        val targetWrites = LinkedHashMap<String, Target>()
        val logWrites = LinkedHashMap<String, TargetLog>()
        actions.forEach { action ->
            action.targetWrites.forEach { targetWrites[it.id] = it }
            action.logWrites.forEach { logWrites[it.id] = it }
        }
        if (targetWrites.isEmpty() && logWrites.isEmpty()) return null

        val batch = UndoBatch(
            id = LogIds.random(),
            createdAt = now,
            summary = actions.joinToString("; ") { it.summary },
            targets = targetWrites.values.map { TargetChange(it.id, store.rawTarget(it.id), it.updatedAt) },
            logs = logWrites.values.map { LogChange(it.id, store.rawLog(it.id), it.updatedAt) }
        )
        if (targetWrites.isNotEmpty()) store.upsertTargets(targetWrites.values.toList())
        if (logWrites.isNotEmpty()) store.upsertLogs(logWrites.values.toList())
        store.recordUndo(batch)
        return batch
    }

    /**
     * Reverts a batch (the most recent one by default) by writing the earlier rows back with a
     * fresh `updatedAt`, so the undo itself syncs like any other edit. A row that was changed
     * after the batch (by hand, by a later change, or by a sync) is left as it is, and named in
     * the returned batch's [UndoBatch.leftAsIs].
     */
    fun undo(now: Instant, batchId: String? = null): UndoBatch? {
        val journal = store.undoJournal()
        val batch = (if (batchId != null) journal.firstOrNull { it.id == batchId } else journal.lastOrNull()) ?: return null

        val leftAsIs = ArrayList<String>()
        val targets = batch.targets.mapNotNull { change ->
            val current = store.rawTarget(change.id)
            if (change.writtenAt != null && current != null && current.updatedAt != change.writtenAt) {
                if (!current.isDeleted) leftAsIs += current.title
                return@mapNotNull null
            }
            change.before?.copy(updatedAt = now) ?: current?.copy(isDeleted = true, updatedAt = now)
        }
        val logs = batch.logs.mapNotNull { change ->
            val current = store.rawLog(change.id)
            if (change.writtenAt != null && current != null && current.updatedAt != change.writtenAt) {
                if (!current.isDeleted) leftAsIs += "a log on ${store.rawTarget(current.targetId)?.title ?: "a task"}"
                return@mapNotNull null
            }
            change.before?.copy(updatedAt = now) ?: current?.copy(isDeleted = true, updatedAt = now)
        }
        if (targets.isNotEmpty()) store.upsertTargets(targets)
        if (logs.isNotEmpty()) store.upsertLogs(logs)
        store.removeUndo(batch.id)

        // An older batch that wrote the state just put back expects the stamp it gave the row.
        // The row carries a new stamp now, so pass it on; otherwise that batch could not be undone.
        val restoredTargets = batch.targets.filter { c -> c.before != null && targets.any { it.id == c.id } }.associate { it.id to it.before!!.updatedAt }
        val restoredLogs = batch.logs.filter { c -> c.before != null && logs.any { it.id == c.id } }.associate { it.id to it.before!!.updatedAt }
        if (restoredTargets.isNotEmpty() || restoredLogs.isNotEmpty()) {
            store.reviseUndoJournal { older ->
                older.copy(
                    targets = older.targets.map { if (it.writtenAt != null && restoredTargets[it.id] == it.writtenAt) it.copy(writtenAt = now) else it },
                    logs = older.logs.map { if (it.writtenAt != null && restoredLogs[it.id] == it.writtenAt) it.copy(writtenAt = now) else it }
                )
            }
        }
        return batch.copy(leftAsIs = leftAsIs.distinct())
    }

    // ---------------------------------------------------------------- helpers

    private companion object {
        /** Buttons offered for a choice; the rest can be named. */
        const val MAX_OPTIONS = 5
    }

    /**
     * A group that is done when its parts are done is never logged on directly: a tick there
     * would count as one more finished part. Small models sometimes pick the group ("Medications")
     * when the user named a part ("antibiotic"), so the log moves to the one part the message
     * names, and is refused when that is not clear.
     */
    private fun partMeant(target: Target, ctx: ExecContext, work: Work): Target {
        fun partsOf(t: Target) = work.targets.values.filter { it.parentId == t.id && !it.isDeleted }
        val parts = partsOf(target)
        val countsParts = parts.isNotEmpty() &&
            (target.rollupMode ?: if (target.trackingMode == TrackingMode.CHECKLIST) RollupMode.COMPLETED_CHILDREN else RollupMode.SUM_LOGS) ==
            RollupMode.COMPLETED_CHILDREN
        if (!countsParts) return target

        val below = ArrayList<Target>()
        fun walk(t: Target, depth: Int) {
            if (depth > 6) return
            partsOf(t).forEach { below += it; walk(it, depth + 1) }
        }
        walk(target, 0)
        val named = below.filter { PromptBuilder.namedIn(ctx.userMessage, it.title) }
        // "Pull day" also matches inside "Pull day: lat pulldown"; the deepest name wins.
        val meant = named.filter { n -> named.none { it.parentId == n.id } }
        meant.singleOrNull()?.let { return partMeant(it, ctx, work) }
        // Not clear: ask. The parts the message named when it named several, otherwise the
        // group's own parts; a part that is itself made of parts offers its parts instead.
        fun countsParts(t: Target): Boolean {
            val kids = partsOf(t)
            return kids.isNotEmpty() &&
                (t.rollupMode ?: if (t.trackingMode == TrackingMode.CHECKLIST) RollupMode.COMPLETED_CHILDREN else RollupMode.SUM_LOGS) ==
                RollupMode.COMPLETED_CHILDREN
        }
        fun loggable(t: Target, depth: Int): List<Target> =
            if (depth < 6 && countsParts(t)) partsOf(t).sortedBy { it.sortOrder }.flatMap { loggable(it, depth + 1) } else listOf(t)
        val start = if (meant.size >= 2) meant else parts.sortedBy { it.sortOrder }
        val candidates = start.flatMap { loggable(it, 0) }.filter { it.archivedAt == null }.distinctBy { it.id }
        throw Ambiguous("Which part of ${target.title}?", candidates)
    }

    private fun resolveTarget(ref: String?, ctx: ExecContext, work: Work): Target {
        val key = ref?.trim()?.takeIf { it.isNotEmpty() }
        val id = when {
            key == null -> ctx.scopeTargetId ?: throw Reject("The action does not say which target it is for.")
            key in ctx.targetAliases -> ctx.targetAliases.getValue(key)
            key in work.draftIds -> work.draftIds.getValue(key)
            work.targets.containsKey(key) -> key
            else -> {
                val same = work.targets.values.filter { it.title.equals(key, ignoreCase = true) && !it.isDeleted }
                // Two targets share the title: ask which one rather than pick either.
                if (same.size > 1) throw Ambiguous("Which “${same.first().title}” do you mean?", same.sortedBy { it.sortOrder })
                same.singleOrNull()?.id ?: throw Reject("Unknown target “$key”.")
            }
        }
        return work.targets[id] ?: throw Reject("That target no longer exists.")
    }

    private fun resolveLog(a: AiActionDto, ctx: ExecContext, work: Work): TargetLog {
        val key = a.logRef?.trim()?.takeIf { it.isNotEmpty() }
        if (key != null && !key.equals("latest", ignoreCase = true)) {
            val id = ctx.logAliases[key] ?: key
            return work.logs[id] ?: throw Reject("Unknown log “$key”.")
        }
        val target = resolveTarget(a.ref, ctx, work)
        return work.logs.values.filter { it.targetId == target.id }.maxByOrNull { it.loggedAt }
            ?: throw Reject("${target.title} has no logs yet.")
    }

    /** The draft's dataSource, or null when it says none (or health cannot be read here). */
    private fun dataSourceOf(draft: TargetDraft, ctx: ExecContext): DataSource? {
        val source = HealthMeasures.parse(draft.dataSource).getOrElse { throw Reject(it.message ?: "Unknown data source.") }
        return source?.takeIf { ctx.healthAvailable || it == DataSource.MANUAL }
    }

    private fun validate(target: Target, work: Work) {
        val problems = TargetValidator.validate(target, work.targets + (target.id to target))
        if (problems.isNotEmpty()) throw Reject(problems.joinToString(" "))
    }

    private fun dayLabel(offset: Int): String? = when (offset) {
        0 -> null
        -1 -> "yesterday"
        else -> "${-offset} days ago"
    }

    private fun amount(value: Double, unit: String): String = when {
        unit.isBlank() -> number(value)
        unit.length == 1 && !unit[0].isLetterOrDigit() -> unit + number(value) // "$15"
        else -> "${number(value)} $unit"
    }

    private fun number(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
