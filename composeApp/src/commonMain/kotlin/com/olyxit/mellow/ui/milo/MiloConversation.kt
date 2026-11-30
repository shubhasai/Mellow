package com.olyxit.mellow.ui.milo

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.ai.AiActionType
import com.olyxit.mellow.shared.ai.ExecutionBadge
import com.olyxit.mellow.shared.ai.MiloTurn
import com.olyxit.mellow.shared.ai.PlannedAction
import com.olyxit.mellow.shared.ai.RiskTier
import com.olyxit.mellow.shared.ai.ChoiceOption
import com.olyxit.mellow.shared.ai.DayLine
import com.olyxit.mellow.shared.ai.LogLine
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.ChatRecord
import com.olyxit.mellow.shared.ai.LookBackKind
import com.olyxit.mellow.shared.ai.RouteBlock
import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.SuggestedChange
import com.olyxit.mellow.shared.model.Engine
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.MiloFace
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.glass
import com.olyxit.mellow.ui.components.quietClickable
import androidx.compose.runtime.getValue
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

private val MiloBubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)
private val UserBubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
private val RowShape = RoundedCornerShape(16.dp)

/** Callbacks a rendered entry needs; the screen owns the state changes. */
internal class EntryActions(
    val onUndo: (MiloEntry) -> Unit,
    val onConfirm: (MiloEntry) -> Unit,
    val onDismissPending: (MiloEntry) -> Unit,
    val onChangePlan: () -> Unit,
    val onAllowOnce: (MiloEntry) -> Unit,
    val onAlwaysAllow: (MiloEntry) -> Unit,
    val onDeclineCloud: (MiloEntry) -> Unit,
    val onUndoConfirmed: (MiloEntry) -> Unit,
    val onOpenTarget: (String) -> Unit,
    val onOpenMiloSettings: () -> Unit,
    /** Null when Milo is not scoped to a task: no "Save to notes". */
    val onSaveToNotes: ((MiloEntry) -> Unit)?,
    val onOpenNotes: (() -> Unit)?,
    /** A finding's suggested change was tapped: show it as a normal card to confirm. */
    val onSuggestedChange: (MiloEntry, SuggestedChange) -> Unit,
    /** An option on a question Milo asked was tapped: apply exactly that one. */
    val onChoose: (MiloEntry, ChoiceOption) -> Unit,
    val onDismissChoice: (MiloEntry) -> Unit,
    val onUndoChoice: (MiloEntry) -> Unit,
    /** Undo a change from a reopened exchange, by its stored batch id. */
    val onUndoStored: (MiloEntry) -> Unit,
    /** Whether a stored undo batch can still be undone. */
    val canUndo: (String) -> Boolean
)

/** The badge label without its leading emoji: "On-device · Gemini Nano". */
internal fun badgeText(label: String): String = label.dropWhile { !it.isLetter() }.trim()

@Composable
internal fun UserLine(text: String) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Text(
            text,
            style = MellowTheme.type.bodyLarge,
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(UserBubbleShape)
                .background(MellowColors.SageWash)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        )
    }
}

/** Milo's words in a bubble, with an optional row of quiet actions under the text. */
@Composable
internal fun MiloBubble(text: String, modifier: Modifier = Modifier, footer: (@Composable () -> Unit)? = null) {
    Column(
        modifier
            .widthIn(max = 340.dp)
            .glass(MiloBubbleShape, MellowColors.GlassStrong)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Text("Milo", style = MellowTheme.type.label.copy(color = MellowColors.Sage))
        Text(text, style = MellowTheme.type.bodyLarge, modifier = Modifier.padding(top = 2.dp))
        footer?.invoke()
    }
}

@Composable
internal fun Thinking(deep: Boolean, changing: Boolean = false) {
    val pulse = rememberInfiniteTransition()
    val a by pulse.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MiloFace(Modifier.alpha(a), size = 28.dp)
        Text(
            when {
                changing -> "Milo is changing the plan…"
                // The deep planner is slow; say so, so a long wait does not look stuck.
                deep -> "Milo is building your plan. This can take a minute or two."
                else -> "Milo is thinking…"
            },
            style = MellowTheme.type.body.copy(color = MellowColors.Muted)
        )
    }
}

/**
 * Where the answer was made, as a small pill: sage when it stayed on this device, neutral when
 * the cloud answered. Calm, but readable at a glance.
 */
@Composable
private fun ModelBadge(badge: ExecutionBadge) {
    val onDevice = badge.engine != Engine.CLOUD_GEMINI
    val tone = if (onDevice) MellowColors.SageDeep else MellowColors.Label
    Row(
        Modifier
            .clip(CircleShape)
            .background(if (onDevice) MellowColors.SageWash else MellowColors.Well)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(if (onDevice) MellowColors.Sage else MellowColors.Muted))
        Text(badgeText(badge.label), style = MellowTheme.type.label.copy(color = tone))
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted), modifier = modifier)
}

/** A tappable suggestion row, as in the mock "Ask 1". */
@Composable
internal fun SuggestionRow(text: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RowShape)
            .background(MellowColors.Well)
            .quietClickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text,
            style = MellowTheme.type.bodyLarge.copy(fontWeight = FontWeight.Medium),
            modifier = Modifier.weight(1f)
        )
        Icon(MellowIcons.ChevronRight, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp))
    }
}

/** One exchange: the user's line, then Milo's reply and whatever it changed or proposes. */
@Composable
internal fun EntryView(entry: MiloEntry, actions: EntryActions) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        UserLine(entry.message)
        val turn = entry.turn
        val stored = entry.stored
        when {
            stored != null -> StoredView(entry, stored, actions)
            entry.failed != null -> MiloBubble(entry.failed!!)
            turn == null -> Thinking(entry.deep, changing = entry.revises != null)
            turn.blocked != null -> BlockedView(entry, turn.blocked!!, turn, actions)
            else -> TurnView(entry, turn, actions)
        }
    }
}

@Composable
private fun TurnView(entry: MiloEntry, turn: MiloTurn, actions: EntryActions) {
    val canSave = actions.onSaveToNotes != null && turn.error == null && turn.reply.isNotBlank()
    MiloBubble(
        turn.reply,
        footer = if (!canSave) null else {
            {
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (entry.savedToNotes) {
                        Muted("Saved to notes")
                        if (actions.onOpenNotes != null) TextLink("See notes", actions.onOpenNotes, color = MellowColors.Sage)
                    } else {
                        TextLink("Save to notes", { actions.onSaveToNotes?.invoke(entry) }, color = MellowColors.Sage)
                    }
                }
            }
        }
    )

    if (turn.logs.isNotEmpty()) LogsCard(turn.logs)
    if (turn.dayLines.isNotEmpty()) LeftTodayCard(turn.dayLines)

    if (showFindings(turn)) {
        FindingsCard(
            turn.findings,
            title = if (turn.lookBack == LookBackKind.RUNDOWN) "Each item" else "What your logs show",
            proposed = entry.proposedChanges,
            onChange = { actions.onSuggestedChange(entry, it) }
        )
    }

    if (turn.applied.isNotEmpty()) {
        Well {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                turn.applied.forEach { DoneLine(it.summary, struck = entry.undone) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        entry.undone -> Muted(entry.undoNote?.let { "Undone, except: $it" } ?: "Undone. Nothing from this is left.")
                        turn.undoBatchId != null -> TextLink("Undo", { actions.onUndo(entry) }, color = MellowColors.Sage)
                    }
                }
            }
        }
    }

    if (turn.pending.isNotEmpty()) PendingView(entry, turn, actions)
    if (turn.choices.isNotEmpty()) ChoiceView(entry, turn, actions)

    // When nothing was accepted the reply already carries the reasons.
    val replyHasReasons = turn.applied.isEmpty() && turn.pending.isEmpty()
    if (turn.rejected.isNotEmpty() && !replyHasReasons) {
        Column {
            turn.rejected.map { it.reason }.distinct().forEach { Muted("Left out: $it") }
        }
    }

    turn.badge?.let { ModelBadge(it) }
    // Answered from the findings alone: say where, as plainly as the badge would.
    // Made here rather than by a model: say where, as plainly as the badge would.
    turn.localNote?.let { Muted(it) }
}

/**
 * A question Milo asked because a target was not clear: one small button per option and
 * "None of these". A tap applies exactly that option, with Undo, and settles the card.
 */
@Composable
private fun ChoiceView(entry: MiloEntry, turn: MiloTurn, actions: EntryActions) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        turn.choices.forEach { choice ->
            Text(choice.question, style = MellowTheme.type.rowTitle)
            when (entry.choice) {
                Resolution.OPEN -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        choice.options.forEach { option -> SmallPillButton(option.title, { actions.onChoose(entry, option) }, filled = false) }
                    }
                    if (choice.more > 0) Muted("Or say the name of another one.")
                }
                Resolution.ADDED -> {
                    val picked = choice.options.firstOrNull { it.title == entry.choicePicked }
                    if (picked != null) DoneLine(picked.action.summary, struck = entry.choiceUndone)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        when {
                            entry.choiceUndone -> Muted(entry.undoNote?.let { "Undone, except: $it" } ?: "Undone. Nothing from this is left.")
                            picked == null -> Muted("Answered below.")
                            entry.choiceBatchId != null -> TextLink("Undo", { actions.onUndoChoice(entry) }, color = MellowColors.Sage)
                        }
                    }
                }
                Resolution.DISMISSED -> Muted("Left as it was.")
            }
        }
        if (entry.choice == Resolution.OPEN) TextLink("None of these", { actions.onDismissChoice(entry) })
    }
}

/**
 * An exchange reopened from the history, shown as it happened: what was changed and whether it
 * was undone, what was proposed and what became of it, the findings and logs. Undo is offered
 * only while the stored batch can still be undone; an unanswered proposal is not offered again.
 */
@Composable
private fun StoredView(entry: MiloEntry, record: ChatRecord, actions: EntryActions) {
    MiloBubble(record.reply)
    if (record.logs.isNotEmpty()) LogsCard(record.logs)
    if (record.dayLines.isNotEmpty()) LeftTodayCard(record.dayLines)
    if (record.findings.isNotEmpty()) {
        FindingsCard(
            record.findings,
            proposed = entry.proposedChanges,
            title = if (record.lookBack == LookBackKind.RUNDOWN) "Each item" else "What your logs show",
            onChange = { actions.onSuggestedChange(entry, it) }
        )
    }
    if (record.changes.isNotEmpty()) {
        val undone = entry.undone || record.outcome == ChatOutcome.UNDONE
        Well {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                record.changes.forEach { DoneLine(it, struck = undone) }
                val batch = record.undoBatchId
                when {
                    undone -> Muted(entry.undoNote?.let { "Undone, except: $it" } ?: "Undone. Nothing from this is left.")
                    batch != null && actions.canUndo(batch) -> TextLink("Undo", { actions.onUndoStored(entry) }, color = MellowColors.Sage)
                }
            }
        }
    }
    if (record.proposed.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text("Milo suggested", style = MellowTheme.type.label)
            record.proposed.forEach { DoneLineQuiet(it) }
            Muted(
                when (record.outcome) {
                    ChatOutcome.ADDED -> "You added this."
                    ChatOutcome.UNDONE -> "Added, then undone."
                    ChatOutcome.DISMISSED -> "Not added."
                    else -> "Not applied. Ask again to see it fresh."
                }
            )
        }
    }
    val asked = record.asked
    if (asked != null) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(asked, style = MellowTheme.type.rowTitle)
            if (record.askedOptions.isNotEmpty()) Muted("Options: " + record.askedOptions.joinToString(", "))
            Muted(
                when {
                    record.picked != null -> "You picked ${record.picked}."
                    record.outcome == ChatOutcome.DISMISSED -> "None of these. Nothing was changed."
                    else -> "Not answered. Nothing was changed."
                }
            )
        }
    }
    record.model?.let { Muted(it) }
}

/** The logs a "show my logs" question asked for, in the same quiet card, grouped by day. */
@Composable
internal fun LogsCard(logs: List<LogLine>) {
    val today = LocalAppState.current.today()
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Your logs", style = MellowTheme.type.label)
        logs.groupBy { it.date }.forEach { (day, lines) ->
            Text(relativeDay(day, today), style = MellowTheme.type.label.copy(color = MellowColors.Muted), modifier = Modifier.padding(top = 6.dp))
            lines.forEach { line -> LogLineRow(line) }
        }
    }
}

@Composable
internal fun LogLineRow(line: LogLine) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        Text(line.title, style = MellowTheme.type.body, modifier = Modifier.weight(1f))
        Text(
            listOfNotNull(line.amount, line.time?.let(::clockLabel)).joinToString(" · "),
            style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
        )
    }
}

/** What is still to do today, in the same quiet card as the logs: title, then its detail and time. */
@Composable
internal fun LeftTodayCard(lines: List<DayLine>) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Left today", style = MellowTheme.type.label)
        lines.forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                Text(line.title, style = MellowTheme.type.body, modifier = Modifier.weight(1f))
                Text(
                    listOfNotNull(line.detail.takeIf { it.isNotEmpty() }, line.time?.let(::clockLabel)).joinToString(" · "),
                    style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
                )
            }
        }
    }
}

/** Worth a card unless it would only repeat the reply word for word with nothing to tap. */
private fun showFindings(turn: MiloTurn): Boolean =
    turn.findings.any { it.change != null || !turn.reply.contains(it.fact) || (it.suggestion != null && !turn.reply.contains(it.suggestion!!)) }

/**
 * What the logs show, as a quiet card under Milo's reply: each fact on its own, its suggestion
 * beneath it in muted text, and where a finding is a concrete edit, one small button that shows
 * that edit as a normal card to confirm. Nothing changes from here without that second tap.
 */
@Composable
internal fun FindingsCard(
    findings: List<Finding>,
    proposed: Set<String> = emptySet(),
    title: String = "What your logs show",
    onChange: ((SuggestedChange) -> Unit)? = null
) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(title, style = MellowTheme.type.label)
        findings.forEach { f ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(f.fact, style = MellowTheme.type.body)
                f.suggestion?.let { Muted(it) }
                val change = f.change
                if (change != null && onChange != null) {
                    Box(Modifier.padding(top = 4.dp)) {
                        if (change.label in proposed) {
                            Muted("Shown below to confirm")
                        } else {
                            SmallPillButton(change.label, { onChange(change) }, filled = false)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DoneLine(text: String, struck: Boolean = false) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(
            MellowIcons.Check,
            null,
            tint = if (struck) MellowColors.Muted else MellowColors.Sage,
            modifier = Modifier.padding(top = 1.dp).size(18.dp)
        )
        Text(
            text,
            style = MellowTheme.type.body.copy(
                color = if (struck) MellowColors.Muted else MellowColors.Ink,
                textDecoration = if (struck) TextDecoration.LineThrough else null
            )
        )
    }
}

private fun confirmLabel(pending: List<PlannedAction>, isPlan: Boolean): String = when {
    pending.any { it.action.type == AiActionType.DELETE_TARGET } -> "Yes, delete"
    pending.any { it.tier == RiskTier.CONFIRM } -> "Yes, do it"
    isPlan -> "Add this plan"
    pending.all { it.action.type == AiActionType.CREATE_TARGET || it.action.type == AiActionType.ADD_LOG } -> "Add this"
    else -> "Yes, change it"
}

@Composable
private fun PendingView(entry: MiloEntry, turn: MiloTurn, actions: EntryActions) {
    val pending = turn.pending
    val created = pending.filter { it.action.type == AiActionType.CREATE_TARGET }.flatMap { it.targetWrites }
    val isPlan = created.size >= 2
    val others = pending.filter { it.action.type != AiActionType.CREATE_TARGET || !isPlan }
    val destructive = pending.any { it.tier == RiskTier.CONFIRM }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isPlan) {
            val cloud = turn.badge?.engine == Engine.CLOUD_GEMINI
            Text(
                if (cloud) "Milo suggests · made in the cloud" else "Milo suggests · made on your device",
                style = MellowTheme.type.label
            )
            PlanOutline(created)
        } else {
            Text(if (destructive) "Please confirm" else "Milo suggests", style = MellowTheme.type.label)
        }
        others.forEach { DoneLineQuiet(it.summary) }

        when (entry.pending) {
            Resolution.OPEN -> {
                if (isPlan) {
                    PrimaryButton(confirmLabel(pending, true), { actions.onConfirm(entry) })
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                        TextLink("Change it", actions.onChangePlan)
                        TextLink("Not now", { actions.onDismissPending(entry) })
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallPillButton(confirmLabel(pending, false), { actions.onConfirm(entry) })
                        TextLink("Not now", { actions.onDismissPending(entry) })
                    }
                }
            }
            Resolution.ADDED -> Row(verticalAlignment = Alignment.CenterVertically) {
                if (entry.confirmedUndone) {
                    Muted(entry.undoNote?.let { "Undone, except: $it" } ?: "Undone. Nothing from this is left.")
                } else {
                    Muted(if (destructive) "Done." else if (isPlan) "Added." else "Done.")
                    if (entry.confirmedBatchId != null) TextLink("Undo", { actions.onUndoConfirmed(entry) }, color = MellowColors.Sage)
                    val roots = created.filter { c -> created.none { it.id == c.parentId } }
                    if (roots.size == 1 && !destructive) TextLink("Open it", { actions.onOpenTarget(roots.first().id) }, color = MellowColors.Sage)
                }
            }
            Resolution.DISMISSED -> Muted("Left as it was.")
        }
    }
}

@Composable
private fun DoneLineQuiet(text: String) {
    Text("· $text", style = MellowTheme.type.body)
}

/** The new targets as an indented outline: the plan, its parts, their parts. */
@Composable
private fun PlanOutline(created: List<Target>) {
    val ids = created.map { it.id }.toSet()
    val roots = created.filter { it.parentId == null || it.parentId !in ids }
    val single = roots.singleOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (single != null) {
            Text(single.title, style = MellowTheme.type.headlineSmall)
            val parts = created.count { it.parentId == single.id }
            val line = listOfNotNull(scheduleLabel(single).ifBlank { null }, if (parts > 0) "$parts parts" else null).joinToString(" · ")
            if (line.isNotEmpty()) Text(line, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
            Column(Modifier.padding(top = 6.dp)) { OutlineChildren(single.id, created, depth = 0) }
        } else {
            roots.forEach { OutlineRow(it, created, depth = 0) }
        }
    }
}

@Composable
private fun OutlineChildren(parentId: String, created: List<Target>, depth: Int) {
    created.filter { it.parentId == parentId }.sortedBy { it.sortOrder }.forEach { OutlineRow(it, created, depth) }
}

@Composable
private fun OutlineRow(t: Target, created: List<Target>, depth: Int) {
    Row(
        Modifier.fillMaxWidth().padding(start = (depth * 18).dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            t.title,
            style = if (depth == 0) MellowTheme.type.rowTitle else MellowTheme.type.body,
            modifier = Modifier.weight(1f)
        )
        val label = scheduleLabel(t)
        if (label.isNotEmpty()) Text(label, style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted))
    }
    if (depth < 4) OutlineChildren(t.id, created, depth + 1)
}

@Composable
private fun BlockedView(entry: MiloEntry, block: RouteBlock, turn: MiloTurn, actions: EntryActions) {
    when (block) {
        RouteBlock.NEEDS_CLOUD_CONSENT -> Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MellowColors.Well).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(MellowIcons.Cloud, null, tint = MellowColors.Sage, modifier = Modifier.size(20.dp))
                Text("This needs the cloud", style = MellowTheme.type.rowTitle)
            }
            Text(
                "Building a plan runs in the cloud, so your message and a short summary of your tasks would leave this device. " +
                    "Everything else stays here.",
                style = MellowTheme.type.body.copy(color = MellowColors.Label)
            )
            if (entry.consentDeclined) {
                Muted("Kept on this device. Nothing was sent.")
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallPillButton("Allow once", { actions.onAllowOnce(entry) })
                    SmallPillButton("Always allow", { actions.onAlwaysAllow(entry) }, filled = false)
                    TextLink("Not now", { actions.onDeclineCloud(entry) })
                }
            }
        }
        RouteBlock.CLOUD_DISABLED -> MiloBubble(turn.reply) {
            TextLink("Milo settings", actions.onOpenMiloSettings, color = MellowColors.Sage, modifier = Modifier.padding(top = 2.dp))
        }
        RouteBlock.NEEDS_CONNECTION -> MiloBubble(turn.reply)
    }
}
