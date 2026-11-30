package com.olyxit.mellow.ui.create

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.DateRange
import com.olyxit.mellow.ui.health.FillInFrom
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowField
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.SideBySide
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.minus

/**
 * Edit a target (mock: After a week 7). Name, goal and schedule are saved with "Save changes";
 * pause, resume and archive apply straight away; delete asks for a second tap.
 */
@Composable
fun EditTargetScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val today = app.today()
    val target = app.target(targetId)

    if (target == null) {
        SceneSheetScaffold(Scene.HOME, showMilo = false) {
            SheetHeader(title = "This one is gone", subtitle = "It may have been deleted or undone.")
            PrimaryButton("Back home", { nav.home() })
        }
        return
    }

    val children = evaluator.childrenOf(target.id).sortedBy { it.sortOrder }
    val parent = target.parentId?.let { app.target(it) }
    val isChecklist = target.trackingMode == TrackingMode.CHECKLIST

    var title by remember(targetId) { mutableStateOf(target.title) }
    var numberText by remember(targetId) { mutableStateOf(target.targetValue?.pretty().orEmpty()) }
    var unit by remember(targetId) { mutableStateOf(target.unit) }
    var source by remember(targetId) { mutableStateOf(target.dataSource) }
    // A number goal with no parts can be filled in from health data.
    val connectable = !isChecklist && children.isEmpty()
    var schedule by remember(targetId) { mutableStateOf(ScheduleDraft.fromTarget(target, children.size)) }
    var problems by remember(targetId) { mutableStateOf(listOf<String>()) }
    var confirmDelete by remember(targetId) { mutableStateOf(false) }
    // "Tap again to delete" stays armed for a few seconds only, so a later stray tap is the first one again.
    LaunchedEffect(confirmDelete) {
        if (confirmDelete) {
            delay(6_000)
            confirmDelete = false
        }
    }

    val paused = target.pauses.any { it.end == null } || target.status == TargetStatus.PAUSED
    val archived = target.archivedAt != null || target.status == TargetStatus.ARCHIVED
    val noun = if (children.isNotEmpty()) "plan" else "task"

    fun withSource(t: Target): Target = when {
        !connectable -> t
        source == DataSource.MANUAL -> t.copy(dataSource = DataSource.MANUAL)
        else -> HealthMeasures.bind(t, source)
    }

    fun edited(): Target = withSource(target.copy(
        title = title.trim(),
        targetValue = if (isChecklist) {
            when {
                schedule.flexible -> schedule.tickGoal(isPlan = children.isNotEmpty())
                schedule.rule() == target.recurrence -> target.targetValue
                else -> null
            }
        } else parseNumber(numberText),
        unit = if (isChecklist) target.unit else unit.trim(),
        recurrence = schedule.rule(),
        endDate = schedule.end,
        reminderTimes = schedule.reminders.distinct().sorted(),
        updatedAt = app.now()
    ))

    SceneSheetScaffold(
        scene = sceneFor(target, evaluator),
        miloTargetId = target.id,
        // Pulling the sheet down would throw away unsaved changes.
        dismissible = false,
        bottomBar = {
            PrimaryButton("Save changes", {
                val updated = edited()
                val found = problemsFor(listOf(updated), app.targets)
                problems = found
                if (found.isEmpty()) {
                    app.saveTarget(updated)
                    // Newly connected (or connected to something else): the first read, with history.
                    if (updated.dataSource != DataSource.MANUAL && updated.dataSource != target.dataSource) app.importForNewConnection()
                    nav.pop()
                }
            })
            LinkRow {
                when {
                    archived -> TextLink("Bring it back", { app.saveTarget(withStatus(target, TargetStatus.ACTIVE, app)) })
                    paused -> TextLink("Resume $noun", { app.saveTarget(withStatus(target, TargetStatus.ACTIVE, app)) })
                    else -> TextLink("Pause $noun", { app.saveTarget(withStatus(target, TargetStatus.PAUSED, app)) })
                }
                if (!archived) TextLink("Archive", { app.saveTarget(withStatus(target, TargetStatus.ARCHIVED, app)) })
                TextLink(
                    if (confirmDelete) "Tap again to delete" else "Delete $noun",
                    {
                        if (confirmDelete) {
                            app.deleteTarget(target.id)
                            nav.home()
                        } else {
                            confirmDelete = true
                        }
                    },
                    color = MellowColors.Error
                )
            }
        }
    ) {
        SheetHeader(
            title = if (children.isNotEmpty()) "Change the plan" else "Change it",
            kicker = "${target.title} · edit",
            subtitle = "What you already logged stays as it is."
        )
        when {
            archived -> StatusNote("Archived. It no longer shows up on your days.")
            paused -> StatusNote("Paused since ${target.pauses.lastOrNull { it.end == null }?.let { dayInSentence(it.start, today) } ?: "a while"}. Nothing is due while it rests.")
        }
        if (confirmDelete) {
            val extra = if (children.isNotEmpty()) " and its ${children.size} part${if (children.size == 1) "" else "s"}" else ""
            Text(
                "This removes ${target.title}$extra with everything logged. Tap delete again to go ahead.",
                style = MellowTheme.type.body.copy(color = MellowColors.Error)
            )
        }

        val name: @Composable () -> Unit = {
            SectionLabel("Name")
            MellowField(title, { title = it }, placeholder = "Name")

            if (connectable) {
                FillInFrom(app, target.trackingMode, source) { s ->
                    source = s
                    // Back to by hand keeps the unit (and everything already imported).
                    HealthMeasures.of(s)?.let { unit = it.unit }
                }
            }
            if (!isChecklist) {
                SectionLabel(kindOf(target.trackingMode).numberQuestion)
                NumberUnitFields(numberText, { numberText = it }, unit, { unit = it }, unitLocked = connectable && source != DataSource.MANUAL)
            }
        }
        val often: @Composable () -> Unit = {
            SectionLabel("How often")
            ScheduleEditor(
                draft = schedule,
                onChange = { schedule = it },
                today = today,
                ticked = isChecklist,
                inheritLabel = parent?.let { "Same days as ${it.title}" },
                showStart = false
            )
            Text(
                "A new goal or schedule counts from now on.",
                style = MellowTheme.type.body.copy(color = MellowColors.Muted)
            )
        }
        val parts: @Composable () -> Unit = {
            // Any task can take parts, at any depth.
            run {
                SectionLabel("Parts")
                Column {
                    children.forEach { c ->
                        ListRow(
                            title = c.title,
                            subtitle = childSubtitle(c, evaluator.childrenOf(c.id).size, today),
                            onClick = { nav.push(Route.EditTarget(c.id)) },
                            trailing = { CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain) }
                        )
                    }
                }
                AddRow(if (children.isEmpty()) "Add a part…" else "Add another…") { nav.push(Route.Create(parentId = target.id)) }
            }
        }

        if (panelSplits()) {
            // Wide panel: name, goal and parts on the left, the schedule on the right.
            SideBySide(start = { name(); parts() }, end = { often() })
        } else {
            name()
            often()
            parts()
        }

        ProblemList(problems)
    }
}

@Composable
private fun StatusNote(text: String) {
    Text(text, style = MellowTheme.type.body.copy(color = MellowColors.AmberText))
}

private fun childSubtitle(c: Target, grandChildren: Int, today: kotlinx.datetime.LocalDate): String {
    val s = ScheduleDraft.fromTarget(c, grandChildren)
    val days = scheduleWords(s, today, ticked = c.trackingMode == TrackingMode.CHECKLIST).replaceFirstChar { it.uppercase() }
    val subs = when (grandChildren) {
        0 -> null
        1 -> "1 part"
        else -> "$grandChildren parts"
    }
    val state = if (c.pauses.any { it.end == null } || c.status == TargetStatus.PAUSED) "paused" else null
    return listOfNotNull(days, subs, state).joinToString(" · ")
}

/**
 * Status changes keep `status`, `pauses` and `archivedAt` in step, the same way
 * ActionExecutor.setStatus does: the evaluator schedules from `pauses` and `archivedAt`.
 */
private fun withStatus(target: Target, status: TargetStatus, app: AppState): Target {
    val today = app.today()
    val yesterday = today.minus(1, DateTimeUnit.DAY)
    fun closePauses(): List<DateRange> = target.pauses.mapNotNull { range ->
        when {
            range.end != null -> range
            range.start > yesterday -> null // paused and resumed the same day: no gap to keep
            else -> range.copy(end = yesterday)
        }
    }
    val updated = when (status) {
        TargetStatus.PAUSED ->
            if (target.pauses.any { it.end == null }) target.copy(status = TargetStatus.PAUSED, archivedAt = null)
            else target.copy(status = TargetStatus.PAUSED, pauses = target.pauses + DateRange(today), archivedAt = null)
        TargetStatus.ACTIVE -> target.copy(status = TargetStatus.ACTIVE, pauses = closePauses(), archivedAt = null)
        TargetStatus.ARCHIVED -> target.copy(status = TargetStatus.ARCHIVED, pauses = closePauses(), archivedAt = target.archivedAt ?: today)
    }
    return updated.copy(updatedAt = app.now())
}
