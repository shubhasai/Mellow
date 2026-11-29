package com.olyxit.mellow.ui.create

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.FieldShape
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.relativeDay
import kotlinx.datetime.LocalDate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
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
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.PlatformBackHandler
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

private enum class Step { NAME, OFTEN, PARTS, REVIEW }

/**
 * The create flow: name and kind → how often → the parts (plans only) → review, all in one
 * route. With [parentId] it adds one part under that target.
 */
@Composable
fun CreateTargetScreen(parentId: String?) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val today = app.today()
    val parent = parentId?.let { app.target(it) }

    if (parentId != null && parent == null) {
        SceneSheetScaffold(Scene.HOME, showMilo = false) {
            SheetHeader(title = "This plan is gone", subtitle = "It may have been deleted, so there is nothing to add a part to.")
            PrimaryButton("Back home", { nav.home() })
        }
        return
    }

    var step by remember { mutableStateOf(Step.NAME) }
    var title by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(Kind.TICK) }
    var numberText by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("") }
    var schedule by remember {
        mutableStateOf(
            ScheduleDraft(
                // INHERIT works under any parent; a one-time parent simply gives one window.
                often = if (parent != null) Often.INHERIT else Often.DAILY,
                start = maxOf(today, parent?.startDate ?: today),
                times = 3
            )
        )
    }
    var parts by remember { mutableStateOf(listOf<PartDraft>()) }
    /** The part open in the inline sub-form, and its index (-1 = new). */
    var editing by remember { mutableStateOf<PartDraft?>(null) }
    var editingIndex by remember { mutableIntStateOf(-1) }

    val steps = buildList {
        add(Step.NAME)
        add(Step.OFTEN)
        if (kind == Kind.PLAN) add(Step.PARTS)
        add(Step.REVIEW)
    }
    val index = steps.indexOf(step).coerceAtLeast(0)
    val number = parseNumber(numberText)
    val shownTitle = title.trim().ifBlank { "New target" }
    val kicker = buildString {
        if (parent != null) append("${parent.title} · new part") else append(if (title.isBlank()) "New target" else title.trim())
        append(" · step ${index + 1} of ${steps.size}")
    }

    fun back() {
        when {
            editing != null -> editing = null
            index > 0 -> step = steps[index - 1]
            else -> nav.pop()
        }
    }
    fun next() {
        if (index < steps.lastIndex) step = steps[index + 1]
    }
    PlatformBackHandler(enabled = editing != null || index > 0) { back() }

    val draft = CreateDraft(title, kind, number, unit, schedule, if (kind == Kind.PLAN) parts else emptyList())
    val siblings = app.targets.filter { it.parentId == parentId }
    val built = remember(draft, app.revision) { buildTargets(draft, parent, siblings, app.now()) }
    val problems = remember(built) { problemsFor(built, app.targets) }

    val scene = if (parent != null) sceneFor(parent, evaluator) else Scene.HOME

    SceneSheetScaffold(
        scene = scene,
        onBack = { back() },
        showMilo = false,
        bottomBar = {
            when {
                editing != null -> PartEditorButtons(
                    part = editing!!,
                    isNew = editingIndex < 0,
                    onSave = { p ->
                        parts = if (editingIndex < 0) parts + p else parts.toMutableList().also { it[editingIndex] = p }
                        editing = null
                    },
                    onRemove = {
                        if (editingIndex >= 0) parts = parts.filterIndexed { i, _ -> i != editingIndex }
                        editing = null
                    }
                )
                step == Step.NAME -> {
                    PrimaryButton("Next", { next() }, enabled = title.isNotBlank() && (!kind.needsNumber || number != null))
                    if (parent == null) LinkRow { TextLink("Or ask Milo to build it", { nav.push(Route.Milo(deep = true)) }) }
                }
                step == Step.OFTEN -> PrimaryButton("Next", { next() })
                step == Step.PARTS -> {
                    PrimaryButton("Next", { next() })
                    if (parts.isEmpty()) LinkRow { TextLink("Skip, add later", { next() }) }
                }
                else -> PrimaryButton(
                    "Create $shownTitle",
                    {
                        if (problems.isEmpty()) {
                            app.saveTargets(built)
                            nav.replace(Route.Target(built.first().id))
                        }
                    },
                    enabled = problems.isEmpty()
                )
            }
        }
    ) {
        val open = editing
        if (open != null) {
            PartEditor(
                part = open,
                planTitle = shownTitle,
                kicker = "$shownTitle · ${if (editingIndex < 0) "add a part" else "edit a part"}",
                onChange = { editing = it }
            )
            return@SceneSheetScaffold
        }
        when (step) {
            Step.NAME -> NameStep(
                kicker = kicker,
                title = title, onTitle = { title = it },
                kind = kind, onKind = { kind = it },
                allowPlan = parent == null,
                numberText = numberText, onNumber = { numberText = it },
                unit = unit, onUnit = { unit = it }
            )
            Step.OFTEN -> {
                SheetHeader(title = "How often?", kicker = kicker)
                ScheduleEditor(
                    draft = schedule,
                    onChange = { schedule = it },
                    today = today,
                    ticked = !kind.needsNumber,
                    inheritLabel = parent?.let { inheritLabelFor(it) }
                )
            }
            Step.PARTS -> PartsStep(
                kicker = kicker,
                schedule = schedule,
                parts = parts,
                onOpen = { i ->
                    editingIndex = i
                    editing = if (i < 0) PartDraft() else parts[i]
                },
                onRemove = { i -> parts = parts.filterIndexed { j, _ -> j != i } }
            )
            Step.REVIEW -> {
                SheetHeader(title = "Does this look right?", kicker = kicker)
                Well {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        reviewSentences(draft, parent, today).forEach { line ->
                            Text(line, style = MellowTheme.type.bodyLarge)
                        }
                    }
                }
                ProblemList(problems)
                if (problems.isEmpty()) {
                    Text("You can change any of this later.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
                }
            }
        }
    }
}

private fun inheritLabelFor(parent: Target): String =
    if (parent.recurrence.type == RecurrenceType.ONCE) "With ${parent.title}" else "Same days as ${parent.title}"

// ------------------------------------------------------------------ steps

@Composable
private fun ColumnScope.NameStep(
    kicker: String,
    title: String,
    onTitle: (String) -> Unit,
    kind: Kind,
    onKind: (Kind) -> Unit,
    allowPlan: Boolean,
    numberText: String,
    onNumber: (String) -> Unit,
    unit: String,
    onUnit: (String) -> Unit
) {
    SheetHeader(title = "What is it?", kicker = kicker)
    MellowField(title, onTitle, placeholder = "Gym plan, read 20 pages, budget")
    SectionLabel("How will you keep track?")
    Column {
        Kind.entries.filter { allowPlan || it != Kind.PLAN }.forEach { k ->
            RadioRow(k.label, k.hint, kind == k) { onKind(k) }
        }
    }
    if (kind.needsNumber) {
        SectionLabel(kind.numberQuestion)
        NumberUnitFields(numberText, onNumber, unit, onUnit, unitHint = if (kind == Kind.DOWN_TO) "kg, $" else "steps, pages, $")
    }
}

@Composable
private fun ColumnScope.PartsStep(
    kicker: String,
    schedule: ScheduleDraft,
    parts: List<PartDraft>,
    onOpen: (Int) -> Unit,
    onRemove: (Int) -> Unit
) {
    val subtitle = if (schedule.flexible) {
        "Add the days or parts. Each one counts once toward your ${schedule.times} ${if (schedule.often == Often.MONTHLY) "a month" else "a week"}."
    } else {
        "Add the days or parts. The plan is done when its parts are."
    }
    SheetHeader(title = "What's in it?", kicker = kicker, subtitle = subtitle)
    Column {
        parts.forEachIndexed { i, p ->
            ListRow(
                title = p.title,
                subtitle = partSubtitle(p),
                onClick = { onOpen(i) },
                trailing = {
                    CircleAction(icon = MellowIcons.Close, style = CircleStyle.Plain, contentDescription = "Remove ${p.title}", onClick = { onRemove(i) })
                }
            )
        }
    }
    AddRow(if (parts.isEmpty()) "Add a part…" else "Add another…") { onOpen(-1) }
}

/** A field-looking row that opens something: "Add another…" with a plus. */
@Composable
fun AddRow(text: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(FieldShape)
            .background(MellowColors.Well)
            .quietClickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted), modifier = Modifier.weight(1f))
        Icon(MellowIcons.Plus, null, tint = MellowColors.Sage, modifier = Modifier.size(20.dp))
    }
}

// ------------------------------------------------------------------ the part sub-form (Create 3b)

@Composable
private fun ColumnScope.PartEditor(part: PartDraft, planTitle: String, kicker: String, onChange: (PartDraft) -> Unit) {
    SheetHeader(title = if (part.title.isBlank()) "A new part" else part.title, kicker = kicker)
    MellowField(part.title, { onChange(part.copy(title = it)) }, placeholder = "Pull day, chapter one")

    SectionLabel("How will you keep track?")
    Column {
        listOf(Kind.TICK, Kind.REACH, Kind.UNDER, Kind.DOWN_TO).forEach { k ->
            RadioRow(k.label, null, part.kind == k) { onChange(part.copy(kind = k)) }
        }
    }
    if (part.kind.needsNumber) {
        var numberText by remember(part.id) { mutableStateOf(part.number?.pretty().orEmpty()) }
        SectionLabel(part.kind.numberQuestion)
        NumberUnitFields(numberText, { numberText = it; onChange(part.copy(number = parseNumber(it))) }, part.unit, { onChange(part.copy(unit = it)) })
    }

    SectionLabel("When?")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip("Same days as $planTitle", part.sameDays, { onChange(part.copy(sameDays = true)) })
        ChoiceChip("Its own days", !part.sameDays, { onChange(part.copy(sameDays = false)) })
    }
    if (!part.sameDays) {
        WeekdayChips(part.weekDays, { onChange(part.copy(weekDays = it)) }, anyLabel = "Any day")
    }

    SubPartsEditor(part, onChange)
}

/** One level down: exercises in a day. Each is ticked off, or counted when it has a number. */
@Composable
private fun SubPartsEditor(part: PartDraft, onChange: (PartDraft) -> Unit) {
    var title by remember(part.id) { mutableStateOf("") }
    var numberText by remember(part.id) { mutableStateOf("") }
    var unit by remember(part.id) { mutableStateOf("") }
    SectionLabel("Its own parts (optional)")
    Column {
        part.parts.forEachIndexed { i, sub ->
            ListRow(
                title = sub.title,
                subtitle = if (sub.kind.needsNumber) goalWords(sub.kind, sub.number, sub.unit).replaceFirstChar { it.uppercase() } else "Tick it off",
                trailing = {
                    CircleAction(
                        icon = MellowIcons.Close, style = CircleStyle.Plain, contentDescription = "Remove ${sub.title}",
                        onClick = { onChange(part.copy(parts = part.parts.filterIndexed { j, _ -> j != i })) }
                    )
                }
            )
        }
    }
    MellowField(title, { title = it }, placeholder = "Lat pulldown")
    NumberUnitFields(numberText, { numberText = it }, unit, { unit = it }, unitHint = "sets, mins")
    Text(
        "Leave the number empty to just tick it off.",
        style = MellowTheme.type.body.copy(color = MellowColors.Muted)
    )
    SmallPillButton(
        "Add to ${part.title.ifBlank { "this part" }}",
        {
            if (title.isNotBlank()) {
                val n = parseNumber(numberText)
                val sub = PartDraft(title = title.trim(), kind = if (n != null) Kind.REACH else Kind.TICK, number = n, unit = if (n != null) unit.trim() else "")
                onChange(part.copy(parts = part.parts + sub))
                title = ""
                numberText = ""
                unit = ""
            }
        },
        icon = MellowIcons.Plus,
        filled = false
    )
}

@Composable
private fun PartEditorButtons(part: PartDraft, isNew: Boolean, onSave: (PartDraft) -> Unit, onRemove: () -> Unit) {
    val ok = part.title.isNotBlank() && (!part.kind.needsNumber || part.number != null)
    PrimaryButton(if (isNew) "Add part" else "Save part", { onSave(part) }, enabled = ok)
    LinkRow { TextLink(if (isNew) "Cancel" else "Remove part", onRemove) }
}

// ------------------------------------------------------------------ review

private fun reviewSentences(d: CreateDraft, parent: Target?, today: LocalDate): List<String> {
    val title = d.title.trim().ifBlank { "This" }
    val s = d.schedule
    val lines = ArrayList<String>()
    val often = scheduleWords(s, today, parent?.title, ticked = !d.kind.needsNumber)
    lines += if (d.kind.needsNumber) {
        "$title · ${goalWords(d.kind, d.number, d.unit)} ${perWords(s)}, $often."
    } else {
        "$title · $often."
    }
    if (parent != null) lines += "A part of ${parent.title}."
    if (d.kind == Kind.PLAN) {
        if (d.parts.isEmpty()) {
            lines += "No parts yet. You can add them later."
        } else {
            d.parts.forEach { p ->
                val days = when {
                    p.sameDays -> "on the plan's days"
                    p.weekDays.isEmpty() -> "on any day of the week"
                    else -> "on ${daysPlural(p.weekDays)}"
                }
                val goal = if (p.kind.needsNumber) ", ${goalWords(p.kind, p.number, p.unit)}" else ""
                val subs = if (p.parts.isEmpty()) "" else ": " + joinAnd(p.parts.map { it.title })
                lines += "${p.title} $days$goal$subs."
            }
        }
    }
    if (s.often != Often.INHERIT && s.start != today) {
        lines += "Starts ${dayInSentence(s.start, today)}."
    }
    if (s.often != Often.ONCE && s.often != Often.INHERIT && s.end != null) {
        lines += "Ends ${dayInSentence(s.end, today)}."
    }
    remindersWords(s.reminders)?.let { lines += "$it." }
    return lines
}
