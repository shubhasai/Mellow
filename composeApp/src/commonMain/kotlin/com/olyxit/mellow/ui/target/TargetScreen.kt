package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.FAR_FUTURE
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.ProgressLine
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SecondaryButton
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.SideBySide
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.target.TargetCopy.LeafKind
import com.olyxit.mellow.ui.target.TargetCopy.QuickTick
import com.olyxit.mellow.ui.target.TargetCopy.chainOf
import com.olyxit.mellow.ui.target.TargetCopy.childLine
import com.olyxit.mellow.ui.target.TargetCopy.dayPhrase
import com.olyxit.mellow.ui.target.TargetCopy.describe
import com.olyxit.mellow.ui.target.TargetCopy.isCurrency
import com.olyxit.mellow.ui.target.TargetCopy.isResting
import com.olyxit.mellow.ui.target.TargetCopy.lastSessionOf
import com.olyxit.mellow.ui.target.TargetCopy.leafKind
import com.olyxit.mellow.ui.target.TargetCopy.notePreview
import com.olyxit.mellow.ui.target.TargetCopy.periodWord
import com.olyxit.mellow.ui.target.TargetCopy.effectiveType
import com.olyxit.mellow.ui.target.TargetCopy.quickTickOf
import com.olyxit.mellow.ui.target.TargetCopy.setLabel
import com.olyxit.mellow.ui.target.TargetCopy.timeOf
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate

/**
 * A plan, a day or a single task. The header says where things stand today; below it either
 * the parts (for a plan) or the way to log (for a leaf), then a note preview and the links.
 */
@Composable
fun TargetScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val ev = app.evaluator
    val target = ev.target(targetId)
    if (target == null) {
        TargetGone()
        return
    }
    val today = app.today()
    val r = ev.evaluate(targetId, today)
    val children = ev.childrenOf(targetId)
    val copy = describe(target, r, ev, today)
    val resting = isResting(target, today)
    val kind = if (children.isEmpty()) leafKind(target, ev) else null
    val logs = ev.logsFor(targetId)

    // The one primary action, pinned above the links.
    val primary: Pair<String, () -> Unit>? = if (resting || kind == null) {
        null
    } else {
        when (kind) {
            LeafKind.SETS -> "Add" to { nav.push(Route.LogEntry(targetId)) }
            LeafKind.LATEST -> {
                val todays = logs.filter { it.localDate == today }.maxByOrNull { it.loggedAt }
                if (todays != null) "Change today's" to { nav.push(Route.LogEntry(targetId, todays.id)) }
                else "Log today's" to { nav.push(Route.LogEntry(targetId)) }
            }
            LeafKind.COUNTED -> addLabel(target) to { nav.push(Route.LogEntry(targetId)) }
            else -> null
        }
    }

    SceneSheetScaffold(
        scene = sceneFor(target, ev),
        miloTargetId = targetId,
        bottomBar = {
            primary?.let { (label, action) -> PrimaryButton(label, onClick = action, icon = MellowIcons.Plus) }
            LinkRow {
                TextLink("Progress", onClick = { nav.push(Route.TargetProgress(targetId)) })
                TextLink("Log", onClick = { nav.push(Route.TargetLog(targetId)) })
                TextLink("Notes", onClick = { nav.push(Route.TargetNotes(targetId)) })
                TextLink("Edit", onClick = { nav.push(Route.EditTarget(targetId)) })
            }
        }
    ) {
        val header: @Composable () -> Unit = {
            SheetHeader(title = copy.headline, kicker = chainOf(target, ev), subtitle = copy.summary)
        }
        val hasBody = children.isNotEmpty() || (!resting && kind != null)
        val body: @Composable () -> Unit = {
            if (children.isNotEmpty()) {
                if (target.trackingMode == TrackingMode.STAY_UNDER) {
                    children.forEach { BudgetRow(it, ev, today) { nav.push(Route.Target(it.id)) } }
                } else {
                    Column {
                        children.forEach { child -> ChildRow(app, ev, child, today, enabled = !resting) { nav.push(Route.Target(child.id)) } }
                    }
                }
                if (target.status != TargetStatus.ARCHIVED) {
                    TargetAddRow("Add a part…", onClick = { nav.push(Route.Create(parentId = targetId)) })
                }
            } else if (!resting && kind != null) {
                if (kind != LeafKind.HEALTH && target.dataSource != DataSource.MANUAL) {
                    Text(
                        "Nothing has come from Health yet. You can add it by hand for now.",
                        style = MellowTheme.type.body.copy(color = MellowColors.Muted)
                    )
                }
                when (kind) {
                    LeafKind.CHECK -> BigTick(app, ev, target, r, today)
                    LeafKind.SLOTS -> SlotRows(app, target, r, today)
                    LeafKind.SETS -> SetsBlock(app, target, today)
                    LeafKind.HEALTH -> HealthNote()
                    LeafKind.LATEST -> Entries(app, target, r, today, latestOnly = true)
                    LeafKind.COUNTED -> Entries(app, target, r, today, latestOnly = false)
                }
                // Any task can be broken down further, however deep it already sits.
                if (target.status != TargetStatus.ARCHIVED) {
                    TargetAddRow("Add a part…", onClick = { nav.push(Route.Create(parentId = targetId)) })
                }
            }
        }
        val notes: @Composable () -> Unit = {
            if (target.details.isNotBlank()) {
                Column(Modifier.fillMaxWidth().quietClickable { nav.push(Route.TargetNotes(targetId)) }) {
                    Well {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Notes", style = MellowTheme.type.label)
                            // More room beside the parts on a wide panel: show more of the note.
                            Text(notePreview(target.details), style = MellowTheme.type.body, maxLines = if (panelSplits()) 8 else 3)
                        }
                    }
                }
            }
        }

        if (hasBody && panelSplits()) {
            // Wide panel: what the task is and its note on the left, the parts or the way to
            // log on the right.
            SideBySide(start = { header(); notes() }, end = { body() }, startWeight = 0.9f, endWeight = 1.1f)
        } else {
            header()
            body()
            notes()
        }
    }
}

/** One label for every kind of target: what gets added is clear from the screen it is on. */
@Suppress("UNUSED_PARAMETER")
private fun addLabel(t: Target): String = "Add"

// ------------------------------------------------------------------ plans

@Composable
private fun ChildRow(app: AppState, ev: TargetEvaluator, child: Target, today: LocalDate, enabled: Boolean, onOpen: () -> Unit) {
    val r = ev.evaluate(child.id, today)
    val done = r.status == PeriodStatus.COMPLETED
    val quick = if (enabled && r.status != PeriodStatus.NOT_DUE && !isResting(child, today)) quickTickOf(child, ev) else QuickTick.NONE
    val muted = done || isResting(child, today) || r.status == PeriodStatus.NOT_DUE
    ListRow(
        title = child.title,
        subtitle = childLine(child, ev, today),
        titleStyle = MellowTheme.type.rowTitle.copy(color = if (muted) MellowColors.Muted else MellowColors.Ink),
        onClick = onOpen,
        trailing = {
            when {
                quick != QuickTick.NONE -> CircleAction(
                    icon = MellowIcons.Check,
                    style = if (done) CircleStyle.Done else CircleStyle.Open,
                    contentDescription = if (done) "Undo ${child.title}" else "Tick ${child.title}",
                    onClick = { toggle(app, ev, child, r, today, quick) }
                )
                done -> CircleAction(icon = MellowIcons.Check, style = CircleStyle.Done, contentDescription = "Done")
                else -> CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = "Open")
            }
        }
    )
}

@Composable
private fun BudgetRow(child: Target, ev: TargetEvaluator, today: LocalDate, onOpen: () -> Unit) {
    val r = ev.evaluate(child.id, today)
    val spent = r.currentValue ?: 0.0
    val limit = r.targetValue
    val over = r.status == PeriodStatus.EXCEEDED
    Column(
        Modifier.fillMaxWidth().quietClickable(onClick = onOpen).padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(child.title, style = MellowTheme.type.rowTitle, modifier = Modifier.weight(1f))
            Text(
                if (limit != null) "${amount(spent, child.unit)} of ${amount(limit, child.unit)}" else amount(spent, child.unit),
                style = MellowTheme.type.body.copy(color = if (over) MellowColors.AmberText else MellowColors.Label)
            )
        }
        ProgressLine(fraction = if (limit != null && limit > 0) (spent / limit).toFloat() else 0f, over = over)
        val rem = r.remaining
        if (rem != null) {
            Text(
                if (rem >= 0) "${amount(rem, child.unit)} left" else "${amount(-rem, child.unit)} over",
                style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
            )
        }
    }
}

// ------------------------------------------------------------------ leaves

@Composable
private fun BigTick(app: AppState, ev: TargetEvaluator, target: Target, r: EvaluationResult, today: LocalDate) {
    val done = r.status == PeriodStatus.COMPLETED
    val canTick = r.status != PeriodStatus.NOT_DUE
    Column(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        CircleAction(
            icon = MellowIcons.Check,
            style = if (done) CircleStyle.Done else CircleStyle.Open,
            size = 88.dp,
            contentDescription = if (done) "Undo" else "Mark done",
            onClick = if (canTick || done) ({ toggle(app, ev, target, r, today, QuickTick.CHECK) }) else null
        )
        Text(
            when {
                done -> "Done. Tap again to undo."
                canTick -> "Tap when it's done"
                else -> "Nothing to tick today"
            },
            style = MellowTheme.type.body.copy(color = MellowColors.Muted)
        )
    }
}

@Composable
private fun SlotRows(app: AppState, target: Target, r: EvaluationResult, today: LocalDate) {
    val ev = app.evaluator
    val due = r.status != PeriodStatus.NOT_DUE && r.isDueOnDate
    val todays = ev.logsFor(target.id).filter { it.localDate == today }
    if (!due) {
        Text("Nothing due today.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        return
    }
    Column {
        target.reminderTimes.sorted().forEach { slot ->
            val done = todays.any { it.slot == slot }
            ListRow(
                title = clockLabel(slot),
                subtitle = if (done) "Done" else "Not yet",
                titleStyle = MellowTheme.type.rowTitle.copy(color = if (done) MellowColors.Muted else MellowColors.Ink),
                trailing = {
                    CircleAction(
                        icon = MellowIcons.Check,
                        style = if (done) CircleStyle.Done else CircleStyle.Open,
                        contentDescription = if (done) "Undo ${clockLabel(slot)}" else "Tick ${clockLabel(slot)}",
                        onClick = { if (done) app.unlogSlot(target.id, slot) else app.logSlot(target.id, slot) }
                    )
                }
            )
        }
    }
    // Logs made without a slot (from Milo, say) still count; show them so the total adds up.
    val loose = todays.filter { it.slot == null }
    if (loose.isNotEmpty()) {
        Text(
            "Also logged today: ${loose.joinToString(", ") { amount(it.value, target.unit) }}",
            style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
        )
    }
}

@Composable
private fun SetsBlock(app: AppState, target: Target, today: LocalDate) {
    val nav = LocalNavigator.current
    val logs = app.evaluator.logsFor(target.id)
    val todays = logs.filter { it.localDate == today }.sortedBy { it.loggedAt }
    val last = lastSessionOf(logs, today)

    SectionLabel(if (todays.isEmpty()) "No sets yet today" else "Today")
    val pills = todays.map { log ->
        (if (log.metrics.isEmpty()) amount(log.value, target.unit) else setLabel(log.metrics)) to { nav.push(Route.LogEntry(target.id, log.id)) }
    } + ("+ Set" to { nav.push(Route.LogEntry(target.id)) })
    TargetPillGrid(pills)

    if (last.isNotEmpty()) {
        Text(
            "Last time, ${dayPhrase(last.first().localDate, today)}: " +
                last.joinToString(", ") { if (it.metrics.isEmpty()) amount(it.value, target.unit) else setLabel(it.metrics) },
            style = MellowTheme.type.body.copy(color = MellowColors.Muted)
        )
        if (todays.isEmpty()) {
            SecondaryButton("Repeat last session", onClick = { app.mutate { repeatLastSession(target.id, today, app.now()) } })
        }
    }
}

@Composable
private fun HealthNote() {
    Well {
        Text(
            "This comes from Health and updates on its own. Nothing to add by hand.",
            style = MellowTheme.type.body.copy(color = MellowColors.Label)
        )
    }
}

@Composable
private fun Entries(app: AppState, target: Target, r: EvaluationResult, today: LocalDate, latestOnly: Boolean) {
    val nav = LocalNavigator.current
    val logs = app.evaluator.logsFor(target.id)
    val shown = if (latestOnly) {
        logs.sortedWith(compareByDescending<TargetLog> { it.localDate }.thenByDescending { it.loggedAt }).take(5)
    } else {
        val inWindow = r.status != PeriodStatus.NOT_DUE
        logs.filter { if (inWindow) it.localDate >= r.windowStart && it.localDate <= r.windowEnd else it.localDate == today }
            .sortedWith(compareByDescending<TargetLog> { it.localDate }.thenByDescending { it.loggedAt })
            .take(8)
    }
    val label = when {
        latestOnly -> "Recent readings"
        r.status == PeriodStatus.NOT_DUE || r.windowStart == r.windowEnd -> "Today"
        r.windowEnd == FAR_FUTURE -> "Entries"
        else -> periodWord(effectiveType(target, app.evaluator)).replaceFirstChar { it.uppercase() }.ifBlank { "This round" }
    }
    if (shown.isEmpty()) {
        Text(
            if (latestOnly) "No readings yet." else "Nothing logged ${label.lowercase()} yet.",
            style = MellowTheme.type.body.copy(color = MellowColors.Muted)
        )
        return
    }
    SectionLabel(label)
    Column {
        shown.forEach { log ->
            val day = relativeDay(log.localDate, today)
            val sub = listOf(day, timeOf(log.loggedAt, app.timeZone), log.notes.trim()).filter { it.isNotBlank() }.joinToString(" · ")
            ListRow(
                title = if (log.value < 0 && isCurrency(target.unit)) "Refund ${amount(-log.value, target.unit)}" else amount(log.value, target.unit),
                subtitle = sub,
                onClick = { nav.push(Route.LogEntry(target.id, log.id)) },
                trailing = { CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = "Edit entry") }
            )
        }
    }
}

// ------------------------------------------------------------------ writes

/** Ticks or unticks [t] for the window containing today. */
private fun toggle(app: AppState, ev: TargetEvaluator, t: Target, r: EvaluationResult, today: LocalDate, kind: QuickTick) {
    when (kind) {
        QuickTick.SLOT -> {
            val slot = t.reminderTimes.firstOrNull() ?: return
            val ticked = ev.logsFor(t.id).any { it.localDate == today && it.slot == slot }
            if (ticked) app.unlogSlot(t.id, slot) else app.logSlot(t.id, slot)
        }
        QuickTick.CHECK -> {
            if (r.status == PeriodStatus.COMPLETED) {
                val ids = ev.logsFor(t.id).filter { it.localDate >= r.windowStart && it.localDate <= r.windowEnd }.map { it.id }
                if (ids.isNotEmpty()) {
                    val now = app.now()
                    app.mutate { ids.forEach { deleteLog(it, now) } }
                }
            } else {
                app.addLog(t.id)
            }
        }
        QuickTick.NONE -> Unit
    }
}
