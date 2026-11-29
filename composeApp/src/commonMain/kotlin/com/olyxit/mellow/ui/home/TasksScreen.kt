package com.olyxit.mellow.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate

private data class TaskRow(val target: Target, val depth: Int)

/** Every target, grouped by Active / Paused / Archived; plans list their parts under them. */
@Composable
fun TasksScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val today = app.today()
    val all = app.targets
    val ids = all.map { it.id }.toSet()

    // Depth-first, top-level targets first in sort order, each followed by its parts.
    val ordered = ArrayList<TaskRow>()
    fun walk(t: Target, depth: Int) {
        if (depth > 12) return
        ordered += TaskRow(t, depth)
        all.filter { it.parentId == t.id }.forEach { walk(it, depth + 1) }
    }
    all.filter { it.parentId == null || it.parentId !in ids }.forEach { walk(it, 0) }

    val groups = listOf(
        "Active" to TargetStatus.ACTIVE,
        "Paused" to TargetStatus.PAUSED,
        "Archived" to TargetStatus.ARCHIVED
    ).map { (label, status) -> label to ordered.filter { it.target.status == status } }
        .filter { it.second.isNotEmpty() }

    SceneSheetScaffold(Scene.HOME) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(Modifier.weight(1f)) {
                Text(if (all.size == 1) "1 target" else "${all.size} targets", style = MellowTheme.type.label)
                Text("Tasks", style = MellowTheme.type.headline)
            }
            SmallPillButton("New", onClick = { nav.push(Route.Create()) }, icon = MellowIcons.Plus, modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        }

        if (all.isEmpty()) {
            Text("Nothing here yet. Add a target, or tell Milo what you want to keep up with.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }

        Column {
            groups.forEach { (label, rows) ->
                SectionLabel(label)
                // Indent relative to the shallowest row in the group, so a paused part is not pushed right.
                val base = rows.minOf { it.depth }
                rows.forEach { row ->
                    val indent = (row.depth - base).coerceIn(0, 2)
                    ListRow(
                        title = row.target.title,
                        subtitle = stateLine(row.target, evaluator, today),
                        titleStyle = if (indent > 0) MellowTheme.type.body.copy(color = MellowColors.Ink) else MellowTheme.type.rowTitle,
                        onClick = { nav.push(Route.Target(row.target.id)) },
                        leading = if (indent > 0) ({ Spacer(Modifier.width(16.dp * indent)) }) else null,
                        trailing = { CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = "Open ${row.target.title}") }
                    )
                }
            }
        }
    }
}

/** One line on where a target stands: "Daily · 3 of 8 glasses", "Paused", "Starts Monday". */
private fun stateLine(t: Target, evaluator: TargetEvaluator, today: LocalDate): String {
    fun day(d: LocalDate): String = relativeDay(d, today).let { if (it == "Today" || it == "Tomorrow" || it == "Yesterday") it.lowercase() else it }
    when (t.status) {
        TargetStatus.PAUSED -> return "Paused"
        TargetStatus.ARCHIVED -> return t.archivedAt?.let { "Archived ${day(it)}" } ?: "Archived"
        TargetStatus.ACTIVE -> Unit
    }
    val ev = evaluator.evaluate(t.id, today)
    val rec = recurrenceWord(t)
    val state: String? = when {
        ev.status == PeriodStatus.NOT_DUE -> when {
            t.startDate > today -> "Starts ${day(t.startDate)}"
            t.pauses.any { today in it } -> "On a break"
            t.endDate != null && today > t.endDate!! -> "Ended"
            else -> "Not due today"
        }
        ev.isOverdue -> t.endDate?.let { "Was due ${day(it)}" } ?: "Overdue"
        ev.status == PeriodStatus.COMPLETED -> "Done"
        children(evaluator, t) && ev.status == PeriodStatus.IN_PROGRESS && ev.targetValue != null && t.unit.isBlank() ->
            "${ev.currentValue?.toInt() ?: 0} of ${ev.targetValue!!.toInt()} done"
        t.trackingMode == TrackingMode.CHECKLIST && !children(evaluator, t) -> "To do"
        else -> valueText(t, ev) ?: "To do"
    }
    return listOfNotNull(rec, state).joinToString(" · ")
}

private fun children(evaluator: TargetEvaluator, t: Target) = evaluator.childrenOf(t.id).isNotEmpty()
