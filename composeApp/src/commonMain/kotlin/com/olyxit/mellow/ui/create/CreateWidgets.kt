package com.olyxit.mellow.ui.create

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.MellowDatePickerDialog
import com.olyxit.mellow.ui.components.MellowField
import com.olyxit.mellow.ui.components.MellowTimePickerDialog
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.TwoPane
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.plusDays
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** A row with a title, a muted hint and a radio circle, as in Create 1. */
@Composable
fun RadioRow(title: String, hint: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .quietClickable(role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MellowTheme.type.rowTitle)
            if (hint != null) Text(hint, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
        Box(
            Modifier
                .size(22.dp)
                .clip(CircleShape)
                .border(if (selected) 7.dp else 1.5.dp, if (selected) MellowColors.Sage else MellowColors.Muted, CircleShape)
        )
    }
}

/** − value + with round well buttons, as in "Times a week". */
@Composable
fun Stepper(value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusEnabled: Boolean = true, plusEnabled: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        CircleAction(icon = MellowIcons.Minus, size = 44.dp, contentDescription = "Less", onClick = if (minusEnabled) onMinus else null)
        Text(value, style = MellowTheme.type.button, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 28.dp))
        CircleAction(icon = MellowIcons.Plus, size = 44.dp, contentDescription = "More", onClick = if (plusEnabled) onPlus else null)
    }
}

/** Title on the left, a control on the right. */
@Composable
fun LabeledRow(title: String, subtitle: String? = null, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MellowTheme.type.rowTitle)
            if (subtitle != null) Text(subtitle, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
        trailing()
    }
}

/** "Any days" plus M T W T F S S. An empty set means any day. */
@Composable
fun WeekdayChips(selected: Set<DayOfWeek>, onChange: (Set<DayOfWeek>) -> Unit, anyLabel: String = "Any days") {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(anyLabel, selected.isEmpty(), { onChange(emptySet()) })
        DayOfWeek.entries.forEach { d ->
            ChoiceChip(shortDay(d), d in selected, { onChange(if (d in selected) selected - d else selected + d) })
        }
    }
}

/** Number and unit side by side. With [unitLocked] the unit is set elsewhere (a connected measure) and only shown. */
@Composable
fun NumberUnitFields(
    number: String,
    onNumber: (String) -> Unit,
    unit: String,
    onUnit: (String) -> Unit,
    unitHint: String = "steps, pages, $",
    unitLocked: Boolean = false
) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MellowField(
            value = number,
            onValueChange = { v -> onNumber(v.filter { it.isDigit() || it == '.' || it == ',' }) },
            placeholder = "10,000",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f)
        )
        if (unitLocked) {
            Box(
                Modifier.weight(1f).heightIn(min = 52.dp).clip(com.olyxit.mellow.ui.components.FieldShape)
                    .background(MellowColors.Well).padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(unit, style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted))
            }
        } else {
            MellowField(value = unit, onValueChange = onUnit, placeholder = unitHint, modifier = Modifier.weight(1f))
        }
    }
}

/**
 * A date without a picker: quick chips, then − / + a day. [date] null shows only the chips
 * and "None" when [optional].
 */
@Composable
fun DateChooser(
    label: String,
    date: LocalDate?,
    today: LocalDate,
    onChange: (LocalDate?) -> Unit,
    optional: Boolean,
    min: LocalDate? = null
) {
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        MellowDatePickerDialog(
            initial = date ?: maxOf(today, min ?: today),
            onPick = onChange,
            onDismiss = { picking = false },
            min = min
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LabeledRow(label, date?.let { relativeDay(it, today) } ?: "None") {
            SmallPillButton("Pick a date", { picking = true }, icon = MellowIcons.Calendar, filled = false)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val base = maxOf(today, min ?: today)
            if (optional) ChoiceChip("None", date == null, { onChange(null) })
            if (!optional) ChoiceChip("Today", date == today, { onChange(today) })
            listOf(
                "In a week" to base.plusDays(7),
                "In a month" to base.plus(1, DateTimeUnit.MONTH),
                "In 3 months" to base.plus(3, DateTimeUnit.MONTH)
            ).forEach { (text, d) -> ChoiceChip(text, date == d, { onChange(d) }) }
        }
    }
}

/** Reminder chips, and a clock to add one. */
@Composable
fun ReminderEditor(times: List<String>, onChange: (List<String>) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        MellowTimePickerDialog(
            onPick = { picked -> if (picked !in times) onChange(times + picked) },
            onDismiss = { picking = false }
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Reminders")
        if (times.isEmpty()) {
            Text("None yet", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                times.sorted().forEach { t ->
                    SmallPillButton(clockLabel(t), { onChange(times - t) }, icon = MellowIcons.Close, filled = false)
                }
            }
        }
        SmallPillButton("Add a reminder", { picking = true }, icon = MellowIcons.Clock, filled = false)
    }
}

/**
 * The "How often" editor: frequency chips, then the one detail that frequency needs, an end
 * date and reminders.
 *
 * @param inheritLabel shows "Same days as …" as the first choice (parts only).
 * @param ticked whether "x times a week" applies (things ticked off and plans).
 */
@Composable
fun ScheduleEditor(
    draft: ScheduleDraft,
    onChange: (ScheduleDraft) -> Unit,
    today: LocalDate,
    ticked: Boolean,
    inheritLabel: String? = null,
    showStart: Boolean = true
) {
    val options = buildList {
        if (inheritLabel != null) add(Often.INHERIT)
        addAll(listOf(Often.ONCE, Often.DAILY, Often.WEEKLY, Often.MONTHLY, Often.EVERY_N))
    }
    // On a wide panel: how often on the left, the dates and reminders on the right.
    TwoPane(
        start = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                options.forEach { o ->
                    val text = if (o == Often.INHERIT) inheritLabel!! else o.label
                    ChoiceChip(text, draft.often == o, { onChange(draft.copy(often = o)) })
                }
            }

            when (draft.often) {
                Often.INHERIT -> Text(
                    "It is due whenever its plan is due.",
                    style = MellowTheme.type.body.copy(color = MellowColors.Muted)
                )
                Often.ONCE -> DateChooser("Deadline", draft.end, today, { onChange(draft.copy(end = it)) }, optional = true, min = draft.start)
                Often.DAILY -> {
                    SectionLabel("Only on some days?")
                    WeekdayChips(draft.weekDays, { onChange(draft.copy(weekDays = it)) }, anyLabel = "Every day")
                }
                Often.WEEKLY -> {
                    SectionLabel("On which days?")
                    WeekdayChips(draft.weekDays, { onChange(draft.copy(weekDays = it)) })
                    if (draft.weekDays.isEmpty() && ticked) {
                        LabeledRow("Times a week") {
                            Stepper(draft.times.toString(), { onChange(draft.copy(times = draft.times - 1)) }, { onChange(draft.copy(times = draft.times + 1)) },
                                minusEnabled = draft.times > 1, plusEnabled = draft.times < 7)
                        }
                    }
                }
                Often.MONTHLY -> {
                    SectionLabel("On which days of the month?")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ChoiceChip("Any days", draft.monthDays.isEmpty(), { onChange(draft.copy(monthDays = emptySet())) })
                        (1..31).forEach { d ->
                            val on = d in draft.monthDays
                            ChoiceChip(d.toString(), on, { onChange(draft.copy(monthDays = if (on) draft.monthDays - d else draft.monthDays + d)) })
                        }
                    }
                    if (draft.monthDays.isEmpty() && ticked) {
                        LabeledRow("Times a month") {
                            Stepper(draft.times.toString(), { onChange(draft.copy(times = draft.times - 1)) }, { onChange(draft.copy(times = draft.times + 1)) },
                                minusEnabled = draft.times > 1, plusEnabled = draft.times < 31)
                        }
                    }
                }
                Often.EVERY_N -> LabeledRow("Every", "${draft.interval} days") {
                    Stepper(draft.interval.toString(), { onChange(draft.copy(interval = draft.interval - 1)) }, { onChange(draft.copy(interval = draft.interval + 1)) },
                        minusEnabled = draft.interval > 1, plusEnabled = draft.interval < 365)
                }
            }
        },
        end = {
            if (draft.often != Often.INHERIT) {
                if (showStart) DateChooser("Starts", draft.start, today, { d -> d?.let { onChange(draft.copy(start = it)) } }, optional = false)
                if (draft.often != Often.ONCE) {
                    DateChooser("Ends", draft.end, today, { onChange(draft.copy(end = it)) }, optional = true, min = draft.start)
                }
            }
            ReminderEditor(draft.reminders) { onChange(draft.copy(reminders = it)) }
        }
    )
}

/** Validation messages, calm: amber wash, no red. */
@Composable
fun ProblemList(problems: List<String>) {
    if (problems.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().clip(com.olyxit.mellow.ui.components.FieldShape).background(MellowColors.AmberWash).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        problems.forEach { Text(it, style = MellowTheme.type.body.copy(color = MellowColors.AmberText)) }
    }
}
