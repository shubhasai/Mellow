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
import com.olyxit.mellow.ui.components.AdaptiveGrid
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.TwoPane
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
import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.ui.health.FillInFrom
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
fun CreateTargetScreen(parentId: String?, initialTitle: String? = null) {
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
    // Coming from search ("New: read 20 pages") the name is already typed.
    var title by remember { mutableStateOf(initialTitle?.trim().orEmpty()) }
    var kind by remember { mutableStateOf(Kind.TICK) }
    var numberText by remember { mutableStateOf("") }
    var unit by remember { mutableStateOf("") }
    var source by remember { mutableStateOf(DataSource.MANUAL) }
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
    /** Where the open part sits in the tree of parts: empty = the list; [1, 0] = first part of the second part. */
    var path by remember { mutableStateOf(listOf<Int>()) }
    /** The path of a part that was just added and not yet kept. */
    var newAt by remember { mutableStateOf<List<Int>?>(null) }

    fun openNew(under: List<Int>) {
        val at = under + parts.childrenAt(under).size
        parts = parts.appendAt(under, PartDraft())
        path = at
        newAt = at
    }
    fun removeOpen() {
        parts = parts.change(path) { null }
        path = path.dropLast(1)
        newAt = null
    }
    /** Leaves the open part, dropping it when it never got a name. */
    fun closeOpen() {
        if (parts.at(path)?.title.isNullOrBlank()) removeOpen() else {
            path = path.dropLast(1)
            newAt = null
        }
    }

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
            path.isNotEmpty() -> closeOpen()
            index > 0 -> step = steps[index - 1]
            else -> nav.pop()
        }
    }
    fun next() {
        if (index < steps.lastIndex) step = steps[index + 1]
    }
    PlatformBackHandler(enabled = path.isNotEmpty() || index > 0) { back() }

    val draft = CreateDraft(title, kind, number, unit, schedule, if (kind == Kind.PLAN) parts else emptyList(), source)
    val siblings = app.targets.filter { it.parentId == parentId }
    val built = remember(draft, app.revision) { buildTargets(draft, parent, siblings, app.now()) }
    val problems = remember(built) { problemsFor(built, app.targets) }

    val scene = if (parent != null) sceneFor(parent, evaluator) else Scene.HOME

    SceneSheetScaffold(
        scene = scene,
        onBack = { back() },
        // Pulling the sheet down would throw away the target being made.
        dismissible = false,
        // Only the first step leaves the flow; later steps and the part form step back.
        closesOnBack = nav.depth <= 2 && index == 0 && path.isEmpty(),
        showMilo = false,
        bottomBar = {
            when {
                path.isNotEmpty() -> PartEditorButtons(
                    part = parts.at(path) ?: PartDraft(),
                    isNew = newAt == path,
                    onSave = { closeOpen() },
                    onRemove = { removeOpen() }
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
                            // The first read for a connected task: this is when the platform asks for access.
                            if (built.any { it.dataSource != DataSource.MANUAL }) app.importForNewConnection()
                            nav.replace(Route.Target(built.first().id))
                        }
                    },
                    enabled = problems.isEmpty()
                )
            }
        }
    ) {
        val open = parts.at(path)
        if (open != null) {
            // The names above this part: "Gym plan · Pull day".
            val above = listOf(shownTitle) + (1 until path.size).mapNotNull { n -> parts.at(path.take(n))?.title?.ifBlank { null } }
            PartEditor(
                part = open,
                parentTitle = above.last(),
                kicker = above.joinToString(" · ") + " · " + (if (newAt == path) "add a part" else "edit a part"),
                topLevel = path.size == 1,
                canNest = path.size < MAX_PART_DEPTH,
                onChange = { changed -> parts = parts.change(path) { changed } },
                onOpenChild = { i -> path = path + i },
                onAddChild = { openNew(path) },
                onRemoveChild = { i -> parts = parts.change(path + i) { null } }
            )
            return@SceneSheetScaffold
        }
        when (step) {
            Step.NAME -> NameStep(
                kicker = kicker,
                title = title, onTitle = { title = it },
                kind = kind, onKind = { kind = it; source = sourceFor(it, source) },
                allowPlan = parent == null,
                numberText = numberText, onNumber = { numberText = it },
                unit = unit, onUnit = { unit = it },
                source = source,
                onSource = { s ->
                    source = s
                    HealthMeasures.of(s)?.let { unit = it.unit }
                }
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
                onOpen = { i -> if (i < 0) openNew(emptyList()) else path = listOf(i) },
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
    onUnit: (String) -> Unit,
    source: DataSource,
    onSource: (DataSource) -> Unit
) {
    val app = LocalAppState.current
    SheetHeader(title = "What is it?", kicker = kicker)
    MellowField(title, onTitle, placeholder = "Gym plan, read 20 pages, budget")
    SectionLabel("How will you keep track?")
    // The choices in a grid on a wide panel.
    AdaptiveGrid(Kind.entries.filter { allowPlan || it != Kind.PLAN }, minCell = 260.dp, maxColumns = 2, gap = 32.dp) { k ->
        RadioRow(k.label, k.hint, kind == k) { onKind(k) }
    }
    if (kind.needsNumber) {
        FillInFrom(app, kind.mode, source, onSource)
        SectionLabel(kind.numberQuestion)
        NumberUnitFields(
            numberText, onNumber, unit, onUnit,
            unitHint = if (kind == Kind.DOWN_TO) "kg, $" else "steps, pages, $",
            unitLocked = source != DataSource.MANUAL
        )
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
    // Two columns of parts on a wide panel.
    AdaptiveGrid(parts.withIndex().toList(), minCell = 260.dp, maxColumns = 2, gap = 32.dp) { (i, p) ->
        ListRow(
            title = p.title,
            subtitle = partSubtitle(p),
            onClick = { onOpen(i) },
            trailing = {
                CircleAction(icon = MellowIcons.Close, style = CircleStyle.Plain, contentDescription = "Remove ${p.title}", onClick = { onRemove(i) })
            }
        )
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
private fun ColumnScope.PartEditor(
    part: PartDraft,
    parentTitle: String,
    kicker: String,
    topLevel: Boolean,
    canNest: Boolean,
    onChange: (PartDraft) -> Unit,
    onOpenChild: (Int) -> Unit,
    onAddChild: () -> Unit,
    onRemoveChild: (Int) -> Unit
) {
    SheetHeader(title = if (part.title.isBlank()) "A new part" else part.title, kicker = kicker)
    // On a wide panel: name and kind on the left, when and its own parts on the right.
    TwoPane(
        start = {
            MellowField(part.title, { onChange(part.copy(title = it)) }, placeholder = "Pull day, chapter one")

            SectionLabel("How will you keep track?")
            Column {
                listOf(Kind.TICK, Kind.REACH, Kind.UNDER, Kind.DOWN_TO).forEach { k ->
                    RadioRow(k.label, null, part.kind == k) { onChange(part.copy(kind = k, source = sourceFor(k, part.source))) }
                }
            }
            if (part.kind.needsNumber) {
                var numberText by remember(part.id) { mutableStateOf(part.number?.pretty().orEmpty()) }
                FillInFrom(LocalAppState.current, part.kind.mode, part.source) { s ->
                    onChange(part.copy(source = s, unit = HealthMeasures.of(s)?.unit ?: part.unit))
                }
                SectionLabel(part.kind.numberQuestion)
                NumberUnitFields(
                    numberText, { numberText = it; onChange(part.copy(number = parseNumber(it))) }, part.unit, { onChange(part.copy(unit = it)) },
                    unitLocked = part.source != DataSource.MANUAL
                )
            }
        },
        end = {
            if (topLevel) {
                SectionLabel("When?")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChoiceChip("Same days as $parentTitle", part.sameDays, { onChange(part.copy(sameDays = true)) })
                    ChoiceChip("Its own days", !part.sameDays, { onChange(part.copy(sameDays = false)) })
                }
                if (!part.sameDays) {
                    WeekdayChips(part.weekDays, { onChange(part.copy(weekDays = it)) }, anyLabel = "Any day")
                }
            } else {
                Text("It is due whenever $parentTitle is.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
            }

            // Parts can have their own parts, as deep as the plan needs.
            if (canNest) {
                SectionLabel("Its own parts (optional)")
                Column {
                    part.parts.forEachIndexed { i, sub ->
                        ListRow(
                            title = sub.title.ifBlank { "Untitled" },
                            subtitle = partSubtitle(sub),
                            onClick = { onOpenChild(i) },
                            trailing = {
                                CircleAction(
                                    icon = MellowIcons.Close, style = CircleStyle.Plain, contentDescription = "Remove ${sub.title}",
                                    onClick = { onRemoveChild(i) }
                                )
                            }
                        )
                    }
                }
                if (part.title.isNotBlank()) {
                    AddRow("Add a part to ${part.title.trim()}…", onAddChild)
                } else {
                    Text("Name this part first, then add its own parts.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
                }
            }
        }
    )
}

/** How many levels of parts the create flow lets you nest under a plan. */
private const val MAX_PART_DEPTH = 5

private fun List<PartDraft>.at(path: List<Int>): PartDraft? {
    var level = this
    var found: PartDraft? = null
    for (i in path) {
        found = level.getOrNull(i) ?: return null
        level = found.parts
    }
    return found
}

private fun List<PartDraft>.childrenAt(path: List<Int>): List<PartDraft> = if (path.isEmpty()) this else at(path)?.parts.orEmpty()

/** Replaces the part at [path] with what [f] returns, or removes it when that is null. */
private fun List<PartDraft>.change(path: List<Int>, f: (PartDraft) -> PartDraft?): List<PartDraft> {
    if (path.isEmpty()) return this
    val i = path.first()
    return if (path.size == 1) {
        mapIndexedNotNull { j, p -> if (j == i) f(p) else p }
    } else {
        mapIndexed { j, p -> if (j == i) p.copy(parts = p.parts.change(path.drop(1), f)) else p }
    }
}

private fun List<PartDraft>.appendAt(path: List<Int>, part: PartDraft): List<PartDraft> =
    if (path.isEmpty()) this + part else change(path) { it.copy(parts = it.parts + part) }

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
    if (d.kind.needsNumber) HealthMeasures.of(d.source)?.let { lines += "Fills in on its own from your ${it.label.lowercase()}." }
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
                val deeper = p.parts.any { it.parts.isNotEmpty() }
                val subs = if (p.parts.isEmpty() || deeper) "" else ": " + joinAnd(p.parts.map { it.title })
                lines += "${p.title} $days$goal$subs."
                // Deeper trees read better as an outline than as one long sentence.
                if (deeper) {
                    fun outline(part: PartDraft, depth: Int) {
                        lines += "   ".repeat(depth) + "– " + part.title
                        part.parts.forEach { outline(it, depth + 1) }
                    }
                    p.parts.forEach { outline(it, 1) }
                }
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
