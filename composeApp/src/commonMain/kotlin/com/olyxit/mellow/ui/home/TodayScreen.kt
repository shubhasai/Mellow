package com.olyxit.mellow.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.LocalWideLayout
import com.olyxit.mellow.ui.components.SideBySide
import com.olyxit.mellow.ui.components.balancedHalves
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.MiloBar
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.sceneForNow
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import com.olyxit.mellow.voiceAvailable

@Composable
fun TodayScreen() {
    // On a wide window Home already shows the whole day beside the scene.
    if (LocalWideLayout.current) {
        HomeScreen()
        return
    }
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val now = rememberNow(app)
    val model = buildToday(app.evaluator, now.date, hhmm(now))

    BoxWithConstraints(Modifier.fillMaxSize()) {
        SceneSheetScaffold(
            // The same room as Home, so opening the day does not change it.
            scene = sceneForNow(model.next?.target, now.hour, app.evaluator),
            sheetTop = (maxHeight * 0.26f).coerceIn(150.dp, 260.dp),
            onBack = { nav.pop() },
            showMilo = false,
            bottomBar = {
                MiloBar(
                    onClick = { nav.push(Route.Milo()) },
                    onMic = if (voiceAvailable()) ({ nav.push(Route.Milo(startVoice = true)) }) else null
                )
            }
        ) {
            TodayHeader(model, title = model.headline())
            TodayList(model)
        }
    }
}

/** "3 done" over [title], with "New" at the end. */
@Composable
internal fun TodayHeader(model: TodayModel, title: String) {
    val nav = LocalNavigator.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(Modifier.weight(1f)) {
            if (model.doneCount > 0) Text("${model.doneCount} done", style = MellowTheme.type.label)
            Text(title, style = MellowTheme.type.headline)
        }
        SmallPillButton("New", onClick = { nav.push(Route.Create()) }, icon = MellowIcons.Plus, modifier = Modifier.padding(start = 12.dp, bottom = 4.dp))
    }
}

/**
 * The day's sections with a tick / add / open per row. On a wide panel the sections flow into
 * two columns (left first), each section kept whole.
 */
@Composable
internal fun TodayList(model: TodayModel) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    if (model.isEmpty) {
        Text(
            "Nothing is due today. Add something new, or tell Milo what you have in mind.",
            style = MellowTheme.type.body.copy(color = MellowColors.Muted)
        )
    }
    @Composable
    fun sections(list: List<TodaySection>) {
        Column {
            list.forEach { section ->
                SectionLabel(section.label)
                section.items.forEach { item ->
                    TodayRow(item, onOpen = { nav.push(Route.Target(item.target.id)) }, onAction = { runTodayAction(app, nav, item) })
                }
            }
        }
    }
    if (panelSplits(600.dp) && model.sections.size > 1) {
        val (left, right) = balancedHalves(model.sections) { it.items.size + 1 }
        SideBySide({ sections(left) }, { sections(right) })
    } else {
        sections(model.sections)
    }
}

@Composable
private fun TodayRow(item: TodayItem, onOpen: () -> Unit, onAction: () -> Unit) {
    ListRow(
        title = item.title,
        subtitle = item.subtitle,
        titleStyle = if (item.done) MellowTheme.type.rowTitle.copy(color = MellowColors.Muted) else MellowTheme.type.rowTitle,
        onClick = onOpen,
        trailing = { TodayActionCircle(item, onClick = onAction) }
    )
}

/** The round action for a Today row or the Next card: tick, +1, plus, or a chevron. */
@Composable
internal fun TodayActionCircle(item: TodayItem, size: Dp = 40.dp, onClick: () -> Unit) {
    val description = when (item.action) {
        TodayAction.TICK, TodayAction.SLOT_TICK -> "Mark ${item.title} done"
        TodayAction.UNTICK, TodayAction.SLOT_UNTICK -> "Mark ${item.title} not done"
        TodayAction.PLUS_ONE -> "Add one to ${item.title}"
        TodayAction.ADD_AMOUNT -> "Add an amount to ${item.title}"
        TodayAction.OPEN -> "Open ${item.title}"
    }
    when {
        item.done -> CircleAction(icon = MellowIcons.Check, style = CircleStyle.Done, size = size, contentDescription = description, onClick = onClick)
        item.action == TodayAction.PLUS_ONE -> CircleAction(text = "+1", size = size, contentDescription = description, onClick = onClick)
        item.action == TodayAction.ADD_AMOUNT -> CircleAction(icon = MellowIcons.Plus, size = size, contentDescription = description, onClick = onClick)
        item.action == TodayAction.OPEN -> CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, size = size, contentDescription = description, onClick = onClick)
        else -> CircleAction(icon = MellowIcons.Check, size = size, contentDescription = description, onClick = onClick)
    }
}
