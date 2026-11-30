package com.olyxit.mellow.ui.templates

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.store.Templates
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.create.ScheduleDraft
import com.olyxit.mellow.ui.create.goalWords
import com.olyxit.mellow.ui.create.kindOf
import com.olyxit.mellow.ui.create.perWords
import com.olyxit.mellow.ui.create.remindersWords
import com.olyxit.mellow.ui.create.scheduleWords
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import kotlinx.datetime.LocalDate

/**
 * Ready-made targets to start from. Everything here is rendered from [Templates]; no template
 * gets special treatment.
 */
@Composable
fun TemplatesScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    var category by remember { mutableStateOf<String?>(null) }
    val shown = Templates.all.filter { category == null || it.category == category }

    SceneSheetScaffold(
        Scene.HOME,
        bottomBar = {
            LinkRow {
                TextLink("Start from scratch", { nav.push(Route.Create()) })
                TextLink("Tell Milo instead", { nav.push(Route.Milo()) })
            }
        }
    ) {
        SheetHeader(
            kicker = "Start here",
            title = "Template library",
            subtitle = "Ready-made targets. You can change anything after adding one."
        )
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChoiceChip("All", selected = category == null, onClick = { category = null })
            Templates.categories.forEach { name ->
                ChoiceChip(name, selected = category == name, onClick = { category = name })
            }
        }
        Column(Modifier.fillMaxWidth()) {
            // Only for a guest on an empty device: the sample replaces everything here, so it can
            // never overwrite the user's own tasks, nor land in a Google account they use elsewhere.
            if (app.targets.isEmpty() && app.account?.isGuest != false && category == null) {
                ListRow(
                    title = "Try a sample week",
                    subtitle = "A full week of example tasks and history, to look around before adding your own.",
                    onClick = {
                        app.seedDemo()
                        nav.home()
                    },
                    trailing = { Icon(MellowIcons.ChevronRight, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp)) }
                )
            }
            shown.forEach { template ->
                ListRow(
                    title = template.title,
                    subtitle = template.summary,
                    onClick = { nav.push(Route.TemplatePreview(template.id)) },
                    trailing = { Icon(MellowIcons.ChevronRight, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp)) }
                )
            }
        }
    }
}

/** One template's parts, and "Use this template", which saves it and returns Home. */
@Composable
fun TemplatePreviewScreen(id: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val template = Templates.byId(id)
    if (template == null) {
        SceneSheetScaffold(Scene.HOME, showMilo = false) {
            SheetHeader(title = "This template is gone", subtitle = "It may have been removed in an update.")
            PrimaryButton("Back to the library", { nav.pop() })
        }
        return
    }
    val today = app.today()
    // A preview copy, only to show the parts; using the template builds it again with fresh ids.
    val built = remember(id) { template.build(today, app.now()) }
    val root = built.first()
    val parts = built.filter { it.parentId == root.id }.sortedBy { it.sortOrder }

    SceneSheetScaffold(
        sceneFor(root, TargetEvaluator(built, emptyList())),
        bottomBar = {
            PrimaryButton("Use this template", {
                app.useTemplate(template)
                nav.home()
            })
            LinkRow { TextLink("Back", { nav.pop() }) }
        }
    ) {
        SheetHeader(kicker = "Template · ${template.category}", title = template.title, subtitle = template.description)
        Column(Modifier.fillMaxWidth()) {
            // A single target shows itself; a plan shows its parts.
            (parts.ifEmpty { listOf(root) }).forEach { t ->
                ListRow(title = t.title, subtitle = partLine(t, built, today))
            }
            remindersWords(root.reminderTimes)?.let { ListRow(title = "Reminder", subtitle = it) }
        }
    }
}

/** The short line under a part: its own parts' names, or its goal and how often. */
private fun partLine(t: Target, all: List<Target>, today: LocalDate): String {
    val kids = all.filter { it.parentId == t.id }.sortedBy { it.sortOrder }.map { it.title }
    if (kids.isNotEmpty()) {
        return if (kids.size <= 4) kids.joinToString(", ") else kids.take(3).joinToString(", ") + " and ${kids.size - 3} more"
    }
    val schedule = ScheduleDraft.fromTarget(t)
    val kind = kindOf(t.trackingMode)
    val line = if (kind.needsNumber) {
        val goal = goalWords(kind, t.targetValue, t.unit)
        if (t.recurrence.type == RecurrenceType.INHERIT) goal else "$goal ${perWords(schedule)}"
    } else {
        scheduleWords(schedule, today, ticked = true)
    }
    return line.replaceFirstChar { it.uppercase() }
}
