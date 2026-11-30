package com.olyxit.mellow.ui.home

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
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
import com.olyxit.mellow.ui.components.MellowField
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SideBySide
import com.olyxit.mellow.ui.components.balancedHalves
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate

private data class TaskRow(val target: Target, val depth: Int, val parts: Int = 0)

/** The words of a search, lower-cased. Empty when there is nothing to search for. */
internal fun searchWords(query: String): List<String> = query.lowercase().split(' ', '\t', '\n', ',').filter { it.isNotBlank() }

/** True when every word appears in the task's title, tags, unit or notes. */
internal fun taskMatches(t: Target, words: List<String>): Boolean {
    val text = (listOf(t.title, t.unit, t.details) + t.tags).joinToString(" ").lowercase()
    return words.all { it in text }
}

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
    // Parts stay folded away until their parent is opened with its arrow.
    var expanded by remember { mutableStateOf(setOf<String>()) }
    var query by remember { mutableStateOf("") }
    val words = searchWords(query)
    val searching = words.isNotEmpty()
    val ordered = ArrayList<TaskRow>()
    fun walk(t: Target, depth: Int) {
        if (depth > 12) return
        val kids = all.filter { it.parentId == t.id }
        ordered += TaskRow(t, depth, kids.size)
        if (t.id in expanded) kids.forEach { walk(it, depth + 1) }
    }
    if (searching) {
        // A search looks at every task, parts included, and lists the matches flat: titles first.
        val byTitle = all.filter { t -> words.all { it in t.title.lowercase() } }
        val byRest = all.filter { it !in byTitle && taskMatches(it, words) }
        (byTitle + byRest).forEach { ordered += TaskRow(it, 0) }
    } else {
        all.filter { it.parentId == null || it.parentId !in ids }.forEach { walk(it, 0) }
    }
    val byId = all.associateBy { it.id }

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
                val top = all.count { it.parentId == null || it.parentId !in ids }
                val kicker = when {
                    !searching -> if (top == 1) "1 target" else "$top targets"
                    ordered.size == 1 -> "1 match"
                    else -> "${ordered.size} matches"
                }
                Text(kicker, style = MellowTheme.type.label)
                Text("Tasks", style = MellowTheme.type.headline)
            }
            SmallPillButton("New", onClick = { nav.push(Route.Create()) }, icon = MellowIcons.Plus, modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
        }

        if (all.isEmpty()) {
            Text("Nothing here yet. Add a target, or tell Milo what you want to keep up with.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        } else {
            MellowField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search tasks",
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                trailing = {
                    if (query.isEmpty()) {
                        CircleAction(icon = MellowIcons.Search, style = CircleStyle.Plain, size = 32.dp, contentDescription = null)
                    } else {
                        CircleAction(icon = MellowIcons.Close, style = CircleStyle.Plain, size = 40.dp, contentDescription = "Clear the search", onClick = { query = "" })
                    }
                }
            )
            if (searching && ordered.isEmpty()) {
                Text("No task matches \"${query.trim()}\".", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
            }
        }

        @Composable
        fun group(label: String?, rows: List<TaskRow>) {
            if (label != null) SectionLabel(label)
            // Indent relative to the shallowest row in the group, so a paused part is not pushed right.
            val base = rows.minOf { it.depth }
            rows.forEach { row ->
                val indent = (row.depth - base).coerceIn(0, 2)
                ListRow(
                    title = row.target.title,
                    // In a search a part says which plan it belongs to, since it is shown on its own.
                    subtitle = listOfNotNull(
                        if (searching) row.target.parentId?.let { byId[it]?.title }?.let { "In $it" } else null,
                        stateLine(row.target, evaluator, today)
                    ).joinToString(" · "),
                    titleStyle = if (indent > 0) MellowTheme.type.body.copy(color = MellowColors.Ink) else MellowTheme.type.rowTitle,
                    onClick = { nav.push(Route.Target(row.target.id)) },
                    leading = if (indent > 0) ({ Spacer(Modifier.width(16.dp * indent)) }) else null,
                    trailing = {
                        if (row.parts > 0) {
                            val open = row.target.id in expanded
                            CircleAction(
                                icon = if (open) MellowIcons.ChevronUp else MellowIcons.ChevronDown,
                                contentDescription = if (open) "Hide the parts of ${row.target.title}" else "Show the ${row.parts} parts of ${row.target.title}",
                                onClick = { expanded = if (open) expanded - row.target.id else expanded + row.target.id }
                            )
                        } else {
                            CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = "Open ${row.target.title}")
                        }
                    }
                )
            }
        }

        if (panelSplits(600.dp) && groups.isNotEmpty() && ordered.size > 4) {
            // Wide panel: two columns. Active on the left and the rest on the right, or, with
            // only one group, that group split between plans (a plan stays with its parts).
            if (groups.size > 1) {
                SideBySide(
                    { Column { group(groups.first().first, groups.first().second) } },
                    { Column { groups.drop(1).forEach { (label, rows) -> group(label, rows) } } }
                )
            } else {
                val (label, rows) = groups.first()
                val clusters = ArrayList<MutableList<TaskRow>>()
                rows.forEach { r -> if (clusters.isEmpty() || r.depth == rows.minOf { it.depth }) clusters += mutableListOf(r) else clusters.last() += r }
                val (left, right) = balancedHalves(clusters) { it.size }
                SideBySide(
                    { Column { group(label, left.flatten()) } },
                    { Column { if (right.isNotEmpty()) { SectionLabel(" "); group(null, right.flatten()) } } }
                )
            }
        } else {
            Column {
                groups.forEach { (label, rows) -> group(label, rows) }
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
