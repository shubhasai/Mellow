package com.olyxit.mellow.ui.milo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.ChatRecord
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.toLocalDateTime

/** What happened to a proposal, in words. Null when there is nothing to say. */
private fun outcomeWords(record: ChatRecord): String? = if (record.asked != null) {
    when {
        record.picked != null -> "Asked, you picked ${record.picked}"
        record.outcome == ChatOutcome.DISMISSED -> "Asked, none of these"
        else -> "Asked, not answered"
    }
} else when (record.outcome) {
    ChatOutcome.ADDED -> "You added this"
    ChatOutcome.DISMISSED -> "Not added"
    ChatOutcome.UNDONE -> "Undone"
    ChatOutcome.PROPOSED -> "Proposed, not added"
    ChatOutcome.NONE -> null
}

/**
 * One past exchange: what you said, what Milo answered, and what it changed or proposed.
 * [compact] keeps it to a few lines for the "Earlier" list in Milo.
 */
@Composable
internal fun HistoryExchange(record: ChatRecord, taskTitle: String? = null, compact: Boolean = false, onOpen: (() -> Unit)? = null) {
    val today = LocalAppState.current.today()
    Well(if (onOpen != null) Modifier.quietClickable(onClick = onOpen) else Modifier) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (taskTitle != null) Text("About $taskTitle", style = MellowTheme.type.label)
            Text(record.message, style = MellowTheme.type.rowTitle, maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            Text(
                record.reply,
                style = MellowTheme.type.body.copy(color = MellowColors.Label),
                maxLines = if (compact) 2 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis
            )
            // What the logs showed at the time, for a look-back question.
            if (!compact && record.findings.isNotEmpty()) {
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    record.findings.forEach { f ->
                        Text("· ${f.fact}", style = MellowTheme.type.bodySmall.copy(color = MellowColors.Label))
                        f.suggestion?.let { Text("  $it", style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)) }
                    }
                }
            }
            if (!compact && record.logs.isNotEmpty()) {
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    record.logs.forEach { line ->
                        Text(
                            "· ${line.title}, ${line.amount}" + (line.time?.let { " at ${clockLabel(it)}" } ?: "") + ", ${relativeDay(line.date, today).lowercase()}",
                            style = MellowTheme.type.bodySmall.copy(color = MellowColors.Label)
                        )
                    }
                }
            }
            if (!compact && record.dayLines.isNotEmpty()) {
                Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    record.dayLines.forEach { line ->
                        Text(
                            "· ${line.title}" + (line.time?.let { " at ${clockLabel(it)}" } ?: "") + (line.detail.takeIf { it.isNotEmpty() }?.let { ", $it" } ?: ""),
                            style = MellowTheme.type.bodySmall.copy(color = MellowColors.Label)
                        )
                    }
                }
            }
            val lines = record.changes + record.proposed
            if (lines.isNotEmpty()) {
                val shown = if (compact) lines.take(2) else lines
                shown.forEach { Text("· $it", style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)) }
                if (shown.size < lines.size) Text("· and ${lines.size - shown.size} more", style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted))
            }
            val footer = listOfNotNull(outcomeWords(record), if (compact) null else record.model).joinToString(" · ")
            if (footer.isNotEmpty()) Text(footer, style = MellowTheme.type.label.copy(color = MellowColors.Muted))
        }
    }
}

/** Menu of past conversations kept on this device, newest day first, with a way to clear them. */
@Composable
fun MiloHistoryScreen(targetId: String?) {
    val app = LocalAppState.current
    val target = targetId?.let { app.target(it) }
    val nav = LocalNavigator.current
    val records = app.chatHistory(targetId, all = targetId == null)
    val today = app.today()
    var confirmClear by remember { mutableStateOf(false) }

    SceneSheetScaffold(
        scene = sceneFor(target, app.evaluator).takeIf { target != null } ?: Scene.HOME,
        showMilo = false,
        bottomBar = if (records.isEmpty()) null else ({
            LinkRow {
                if (confirmClear) {
                    TextLink("Tap again to clear everything", { app.clearChatHistory(); confirmClear = false }, color = MellowColors.Error)
                    TextLink("Keep it", { confirmClear = false })
                } else {
                    TextLink("Clear history", { confirmClear = true })
                }
            }
        })
    ) {
        SheetHeader(
            title = "Earlier with Milo",
            kicker = target?.let { "Milo · ${it.title}" } ?: "Milo",
            subtitle = "Kept on this device for 90 days. It is never uploaded. Tap one to open that conversation."
        )
        if (records.isEmpty()) {
            Text("Nothing here yet. Conversations with Milo will show up here.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
        records.asReversed()
            .groupBy { it.at.toLocalDateTime(app.timeZone).date }
            .forEach { (day, dayRecords) ->
                SectionLabel(relativeDay(day, today))
                dayRecords.forEach { record ->
                    val time = record.at.toLocalDateTime(app.timeZone).let { clockLabel(it.hour.toString().padStart(2, '0') + ":" + it.minute.toString().padStart(2, '0')) }
                    // In the full list, say which task a task chat was about.
                    val about = if (targetId == null && record.thread.startsWith("target:")) {
                        app.target(record.thread.removePrefix("target:"))?.title
                    } else null
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(time, style = MellowTheme.type.label.copy(color = MellowColors.Muted))
                        // Opens the conversation it belongs to, scrolled to this exchange.
                        HistoryExchange(record, taskTitle = about, onOpen = {
                            val threadTarget = record.thread.removePrefix("target:").takeIf { record.thread.startsWith("target:") && app.target(it) != null }
                            nav.push(Route.Milo(targetId = threadTarget, openRecordId = record.id))
                        })
                    }
                }
            }
    }
}
