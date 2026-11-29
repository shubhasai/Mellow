package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.SideBySide
import com.olyxit.mellow.ui.components.balancedHalves
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

@Composable
fun TargetLogScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val target = evaluator.target(targetId) ?: return ProgressMissingTarget()
    val today = app.today()
    var period by remember(targetId) { mutableStateOf(ProgressPeriod(ProgressPeriodKind.WEEK, today)) }

    val subtree = progressSubtree(target, evaluator).associateBy { it.id }
    val logs = subtree.keys
        .flatMap { evaluator.logsFor(it) }
        .filter { it.localDate in period }
        .sortedWith(compareByDescending<TargetLog> { it.localDate }.thenByDescending { it.loggedAt })
    val byDay = logs.groupBy { it.localDate }
    val canAdd = evaluator.childrenOf(targetId).isEmpty() && target.dataSource == DataSource.MANUAL
    val anyEditable = logs.any { it.externalId == null }

    SceneSheetScaffold(sceneFor(target, evaluator), miloTargetId = targetId) {
        SheetHeader(
            title = period.title(today),
            kicker = progressKicker(target, evaluator, "log"),
            subtitle = if (anyEditable) "Tap an entry to fix it." else null
        )
        ProgressPeriodBar(
            period, today, onChange = { period = it },
            trailing = if (canAdd) ({ SmallPillButton("Add", onClick = { nav.push(Route.LogEntry(targetId)) }, icon = MellowIcons.Plus) }) else null
        )

        if (byDay.isEmpty()) {
            Text(
                if (today in period) "Nothing logged ${period.phrase(today)} yet." else "Nothing logged ${period.phrase(today)}.",
                style = MellowTheme.type.body.copy(color = MellowColors.Muted)
            )
        }

        @Composable
        fun days(list: List<Map.Entry<kotlinx.datetime.LocalDate, List<TargetLog>>>) {
            list.forEach { (day, dayLogs) ->
                SectionLabel(relativeDay(day, today))
                Column {
                    val (imported, manual) = dayLogs.partition { it.externalId != null }
                    manual.forEach { log ->
                        val owner = subtree[log.targetId] ?: target
                        LogEntryRow(
                            log = log,
                            owner = owner,
                            showOwner = log.targetId != targetId,
                            timeZone = app.timeZone,
                            onClick = { nav.push(Route.LogEntry(log.targetId, log.id)) }
                        )
                    }
                    imported.groupBy { it.targetId }.forEach { (ownerId, items) ->
                        val owner = subtree[ownerId] ?: target
                        LogImportedRow(owner, items, showOwner = ownerId != targetId)
                    }
                }
            }
        }

        val entries = byDay.entries.toList()
        if (panelSplits() && entries.size > 1) {
            // Wide panel: the days flow into two columns, newest first on the left.
            val (left, right) = balancedHalves(entries) { it.value.size + 1 }
            SideBySide({ Column { days(left) } }, { Column { days(right) } })
        } else {
            days(entries)
        }
    }
}

@Composable
private fun LogEntryRow(log: TargetLog, owner: Target, showOwner: Boolean, timeZone: TimeZone, onClick: () -> Unit) {
    val value = logValueText(log, owner)
    val metrics = logMetricsText(log.metrics)
    val time = log.slot?.let(::clockLabel) ?: logClock(log, timeZone)
    val main = listOfNotNull(value, metrics).joinToString(" · ")
    val title = if (showOwner) owner.title else main
    val details = listOfNotNull(
        if (showOwner) main.ifBlank { null } else null,
        log.notes.trim().ifBlank { null },
        time
    ).joinToString(" · ")
    ListRow(
        title = title.ifBlank { "Entry" },
        subtitle = details.ifBlank { null },
        onClick = onClick,
        trailing = { CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = "Edit entry") }
    )
}

/** Health imports for one target and day, as one line. Not editable: the next sync would overwrite them. */
@Composable
private fun LogImportedRow(owner: Target, items: List<TargetLog>, showOwner: Boolean) {
    val value = if (owner.aggregation == Aggregation.SUM) {
        items.sumOf { it.value }
    } else {
        items.maxBy { it.loggedAt }.value
    }
    val total = amount(value, owner.unit)
    val from = "from Health" + if (items.size > 1) ", ${items.size} readings" else ""
    ListRow(
        title = if (showOwner) owner.title else total,
        subtitle = if (showOwner) "$total · $from" else from.replaceFirstChar { it.uppercase() }
    )
}

/** "3 sets", "$31", or "Done" for a plain tick. Null when the value says nothing beyond the metrics. */
private fun logValueText(log: TargetLog, owner: Target): String? = when {
    owner.trackingMode == TrackingMode.CHECKLIST && owner.unit.isBlank() && log.value == 1.0 -> "Done"
    else -> amount(log.value, owner.unit)
}

/** "42.5 kg × 8", "8 reps", "distance km 5". */
private fun logMetricsText(metrics: Map<String, Double>): String? {
    if (metrics.isEmpty()) return null
    val weightKey = metrics.keys.firstOrNull { it.startsWith("weight") }
    val reps = metrics["reps"]
    val parts = ArrayList<String>()
    if (weightKey != null) {
        val unit = weightKey.substringAfter("weight", "").trimStart('_')
        val weight = metrics.getValue(weightKey).pretty() + if (unit.isNotBlank()) " $unit" else ""
        parts += if (reps != null) "$weight × ${reps.pretty()}" else weight
    } else if (reps != null) {
        parts += "${reps.pretty()} reps"
    }
    metrics.filterKeys { it != weightKey && it != "reps" }.forEach { (key, v) ->
        parts += "${key.replace('_', ' ')} ${v.pretty()}"
    }
    return parts.joinToString(" · ").ifBlank { null }
}

private fun logClock(log: TargetLog, timeZone: TimeZone): String {
    val t = log.loggedAt.toLocalDateTime(timeZone)
    return clockLabel("${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}")
}
