package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.MellowField
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.plusDays
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.target.TargetCopy.dayPhrase
import com.olyxit.mellow.ui.target.TargetCopy.describe
import com.olyxit.mellow.ui.target.TargetCopy.isCurrency
import com.olyxit.mellow.ui.target.TargetCopy.latestLog
import com.olyxit.mellow.ui.target.TargetCopy.longDate
import com.olyxit.mellow.ui.target.TargetCopy.metricLabel
import com.olyxit.mellow.ui.target.TargetCopy.metricOrder
import com.olyxit.mellow.ui.target.TargetCopy.parseAmount
import com.olyxit.mellow.ui.target.TargetCopy.plain
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.daysUntil

/** Add an amount to a target, or fix / delete the entry [logId]. */
@Composable
fun LogEntryScreen(targetId: String, logId: String?) {
    val app = LocalAppState.current
    val ev = app.evaluator
    val target = ev.target(targetId)
    val existing = logId?.let { id -> ev.logsFor(targetId).firstOrNull { it.id == id } }
    when {
        target == null -> TargetGone()
        logId != null && existing == null -> TargetGone(title = "This entry is gone", subtitle = "It may have been deleted or undone.")
        else -> LogEntryForm(target, existing)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LogEntryForm(target: Target, existing: TargetLog?) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val ev = app.evaluator
    val today = app.today()
    val logs = ev.logsFor(target.id)
    val unit = target.unit
    val money = isCurrency(unit)
    val latest = latestLog(logs)

    val metricKeys = remember(target.id, existing?.id) {
        ((existing?.metrics?.keys ?: emptySet()) + logs.flatMap { it.metrics.keys }).distinct().sortedBy { metricOrder(it) }
    }
    val metricMode = metricKeys.isNotEmpty()
    val metricSeed = existing?.metrics ?: logs.filter { it.metrics.isNotEmpty() }.maxByOrNull { it.loggedAt }?.metrics.orEmpty()

    var valueText by remember(target.id, existing?.id) {
        mutableStateOf(
            when {
                existing != null -> plain(existing.value)
                target.aggregation == Aggregation.LATEST -> plain(latest?.value)
                target.trackingMode == TrackingMode.CHECKLIST -> "1"
                money || unit.contains("step") -> ""
                else -> "1"
            }
        )
    }
    var metricTexts by remember(target.id, existing?.id) { mutableStateOf(metricKeys.associateWith { plain(metricSeed[it]) }) }
    var dayOffset by remember(target.id, existing?.id) { mutableIntStateOf(existing?.let { today.daysUntil(it.localDate).coerceAtMost(0) } ?: 0) }
    var note by remember(target.id, existing?.id) { mutableStateOf(existing?.notes ?: "") }
    var confirmDelete by remember(target.id, existing?.id) { mutableStateOf(false) }

    val value: Double? = if (metricMode) existing?.value ?: 1.0 else parseAmount(valueText)
    val metrics: Map<String, Double> = metricKeys.mapNotNull { k -> metricTexts[k]?.let(::parseAmount)?.let { k to it } }.toMap()
    val valid = value != null && value != 0.0 && (money || value > 0) && (!metricMode || metrics.isNotEmpty())
    val date = today.plusDays(dayOffset)

    val saveLabel = when {
        existing != null -> "Save"
        metricMode -> "Add set"
        target.aggregation == Aggregation.LATEST -> "Save reading"
        value == null || !valid -> "Add"
        money && value < 0 -> "Add refund of ${amount(-value, unit)}"
        else -> "Add ${amount(value, unit)}"
    }

    SceneSheetScaffold(
        scene = sceneFor(target, ev),
        showMilo = false,
        bottomBar = {
            PrimaryButton(saveLabel, enabled = valid, onClick = {
                val v = value ?: return@PrimaryButton
                if (existing == null) {
                    app.addLog(target.id, v, date, metrics, note.trim())
                } else {
                    app.saveLog(existing.copy(value = v, localDate = date, metrics = metrics, notes = note.trim()))
                }
                nav.pop()
            })
            LinkRow {
                if (existing != null) {
                    TextLink(
                        if (confirmDelete) "Tap again to delete" else "Delete entry",
                        color = MellowColors.Error,
                        onClick = {
                            if (confirmDelete) {
                                app.deleteLog(existing.id)
                                nav.pop()
                            } else {
                                confirmDelete = true
                            }
                        }
                    )
                }
                TextLink("Cancel", onClick = { nav.pop() })
            }
        }
    ) {
        if (existing != null) {
            SheetHeader(
                title = "Fix this entry",
                kicker = "${target.title} · ${dayPhrase(existing.localDate, today).replaceFirstChar { it.uppercase() }}"
            )
        } else {
            val r = ev.evaluate(target.id, today)
            SheetHeader(
                title = describe(target, r, ev, today).headline,
                kicker = target.title,
                subtitle = if (money) "A minus amount counts as a refund." else null
            )
        }

        if (metricMode) {
            Column {
                metricKeys.forEach { key ->
                    MetricStepper(
                        label = metricLabel(key),
                        text = metricTexts[key].orEmpty(),
                        step = if (key == "weight_kg") 2.5 else 1.0,
                        onChange = { metricTexts = metricTexts + (key to it) }
                    )
                }
            }
        } else {
            LogEntryNumberField(valueText, { valueText = it }, unit = unit, allowNegative = money)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quickSteps(target).forEach { step ->
                    val sign = if (step < 0) "−" else "+"
                    val label = if (money) "$sign$unit${kotlin.math.abs(step).pretty()}" else "$sign${kotlin.math.abs(step).pretty()}"
                    ChoiceChip(label, selected = false, onClick = { valueText = plain((parseAmount(valueText) ?: 0.0) + step) })
                }
                if (money) {
                    val v = parseAmount(valueText)
                    ChoiceChip("Refund", selected = v != null && v < 0, onClick = { if (v != null && v != 0.0) valueText = plain(-v) })
                }
            }
        }

        SectionLabel("Day")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("Today", selected = dayOffset == 0, onClick = { dayOffset = 0 })
            ChoiceChip("Yesterday", selected = dayOffset == -1, onClick = { dayOffset = -1 })
            ChoiceChip("Earlier", selected = dayOffset <= -2, onClick = { if (dayOffset > -2) dayOffset = -2 })
        }
        if (dayOffset <= -2) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircleAction(icon = MellowIcons.Minus, size = 36.dp, contentDescription = "A day earlier", onClick = { dayOffset -= 1 })
                Text(longDate(date), style = MellowTheme.type.rowTitle, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                CircleAction(icon = MellowIcons.Plus, size = 36.dp, contentDescription = "A day later", onClick = { dayOffset = (dayOffset + 1).coerceAtMost(0) })
            }
        } else {
            Text(longDate(date), style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }

        SectionLabel("Note")
        MellowField(note, { note = it }, placeholder = "Optional", singleLine = false, minLines = 2)
    }
}

@Composable
private fun MetricStepper(label: String, text: String, step: Double, onChange: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(label, style = MellowTheme.type.rowTitle, modifier = Modifier.weight(1f))
        CircleAction(
            icon = MellowIcons.Minus,
            size = 36.dp,
            contentDescription = "Less",
            onClick = { onChange(plain(((parseAmount(text) ?: 0.0) - step).coerceAtLeast(0.0))) }
        )
        MellowField(
            value = text,
            onValueChange = { raw -> onChange(raw.filter { it.isDigit() || it == '.' }) },
            modifier = Modifier.width(88.dp),
            placeholder = "0",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            textStyle = MellowTheme.type.button.copy(textAlign = TextAlign.Center)
        )
        CircleAction(
            icon = MellowIcons.Plus,
            size = 36.dp,
            contentDescription = "More",
            onClick = { onChange(plain((parseAmount(text) ?: 0.0) + step)) }
        )
    }
}

/** Quick-step chips suited to the unit. */
private fun quickSteps(t: Target): List<Double> {
    val u = t.unit.lowercase()
    return when {
        t.aggregation == Aggregation.LATEST -> listOf(-1.0, -0.1, 0.1, 1.0)
        isCurrency(t.unit) -> listOf(5.0, 10.0, 20.0, 50.0)
        "step" in u -> listOf(500.0, 1000.0, 2000.0, 5000.0)
        u == "hrs" || u == "hours" || u == "h" || u == "hr" -> listOf(0.5, 1.0)
        u.startsWith("min") -> listOf(5.0, 10.0, 15.0, 30.0)
        u == "km" || u == "mi" || u == "miles" -> listOf(0.5, 1.0, 5.0)
        u == "ml" -> listOf(100.0, 250.0, 500.0)
        else -> listOf(1.0, 2.0, 3.0)
    }
}
