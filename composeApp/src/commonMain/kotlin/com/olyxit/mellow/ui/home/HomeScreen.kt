package com.olyxit.mellow.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.BubbleBesideMilo
import com.olyxit.mellow.ui.components.BubbleFromMilo
import com.olyxit.mellow.ui.components.portraitSceneFit
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.mutableIntStateOf
import com.olyxit.mellow.ui.components.rememberBubbleMotion
import androidx.compose.ui.graphics.TransformOrigin
import com.olyxit.mellow.ui.components.sceneForNow
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.GlassCard
import com.olyxit.mellow.ui.components.LocalWideLayout
import com.olyxit.mellow.ui.components.WideFrame
import com.olyxit.mellow.ui.components.WideMetrics
import com.olyxit.mellow.ui.milo.MiloThought
import com.olyxit.mellow.ui.theme.MellowColors
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.olyxit.mellow.ui.components.GlassPill
import com.olyxit.mellow.ui.components.MiloBar
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneBackground
import com.olyxit.mellow.ui.components.SceneTopBar
import com.olyxit.mellow.ui.components.SpeechBubble
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.dayPartLabel
import com.olyxit.mellow.ui.milo.miloThought
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.shared.model.MiloMood
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowTheme
import com.olyxit.mellow.voiceAvailable
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDateTime

/** Lives for the app session: "Later" on Milo's bubble hides it until the app restarts. */
private object HomeSession {
    var bubbleDismissed by mutableStateOf(false)
}

/** The local time, refreshed every half minute so day parts and "Now" move on their own. */
@Composable
internal fun rememberNow(app: AppState): LocalDateTime {
    val now by produceState(app.nowLocal()) {
        while (true) {
            delay(30_000)
            value = app.nowLocal()
        }
    }
    return now
}

@Composable
fun HomeScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val now = rememberNow(app)
    val model = buildToday(app.evaluator, now.date, hhmm(now))
    val thought = miloThought(app)?.takeIf { !HomeSession.bubbleDismissed || it.onAction != null }
    val next = model.next
    // Nothing at all yet (a new install): "A fresh start" and one card pointing at the templates.
    val empty = app.targets.isEmpty()
    val headline = if (empty) "A fresh start" else model.headline()

    if (LocalWideLayout.current) {
        WideHome(model, thought, now, headline, empty)
        return
    }

    // Pulling down anywhere on Home opens Milo already listening: a pill follows the finger
    // and says when to let go.
    var pull by remember { mutableFloatStateOf(0f) }
    val pullThreshold = with(LocalDensity.current) { 88.dp.toPx() }
    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(Unit) {
            detectVerticalDragGestures(
                onDragEnd = {
                    val open = pull >= pullThreshold
                    pull = 0f
                    // Straight into listening where there is a microphone; otherwise the text bar.
                    if (open) nav.push(Route.Milo(startVoice = voiceAvailable()))
                },
                onDragCancel = { pull = 0f }
            ) { _, dy -> pull = (pull + dy).coerceIn(0f, pullThreshold * 1.4f) }
        }
    ) {
        val density = LocalDensity.current
        val scene = sceneForNow(next?.target, now.hour, app.evaluator)
        // How tall the cards at the foot are, so the character and Milo stand just above them
        // and the bubble starts at Milo's head, whatever the screen.
        var cardsHeight by remember { mutableIntStateOf(0) }
        val feetAbove = if (cardsHeight == 0) Dp.Unspecified else maxHeight - with(density) { cardsHeight.toDp() } - 8.dp
        SceneBackground(scene, feetAbove = feetAbove)
        Column(Modifier.fillMaxSize()) {
            SceneTopBar(start = { GlassPill(dayPartLabel(now)) })
            Text(
                text = headline,
                style = MellowTheme.type.display,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 20.dp)
                    .padding(top = 8.dp)
                    .quietClickable(role = Role.Button) { nav.push(Route.Today) }
            )
            Spacer(Modifier.weight(1f))
            Column(
                modifier = Modifier
                    // On a wide window the cards stay a phone-width column on the left.
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .onSizeChanged { cardsHeight = it.height }
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (empty) StartHereCard() else if (next != null) NextCard(next)
                MiloBar(
                    onClick = { nav.push(Route.Milo()) },
                    onMic = if (voiceAvailable()) ({ nav.push(Route.Milo(startVoice = true)) }) else null
                )
            }
        }
        if (thought != null && cardsHeight > 0) {
            // Milo's thought grows out of its face: two glass beads from the head, then the bubble.
            val fit = portraitSceneFit(scene, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), with(density) { feetAbove.toPx() })
            BubbleFromMilo(key = thought.text, head = fit.miloHead, miloWidth = fit.miloWidth, minTop = 150.dp) {
                SpeechBubble(
                    cloud = true,
                    fill = MellowColors.Glass,
                    text = thought.text,
                    primary = thought.actionLabel?.takeIf { thought.action != null || thought.onAction != null },
                    onPrimary = { thought.onAction?.invoke() ?: thought.action?.let(nav::push) },
                    secondary = thought.dismissLabel,
                    onSecondary = { thought.onDismiss?.invoke() ?: run { HomeSession.bubbleDismissed = true } }
                )
            }
        }
        if (pull > 0f) {
            val progress = (pull / pullThreshold).coerceIn(0f, 1f)
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .graphicsLayer {
                        translationY = pull * 0.6f - 24.dp.toPx()
                        alpha = progress
                    }
            ) {
                val talk = voiceAvailable()
                GlassPill(
                    when {
                        pull >= pullThreshold -> if (talk) "Let go and talk to Milo" else "Let go to ask Milo"
                        else -> if (talk) "Pull to talk to Milo" else "Pull to ask Milo"
                    }
                )
            }
        }
    }
}

/** On an empty Home, in place of the Next card: the way to the template library. */
@Composable
private fun StartHereCard(fill: Color = MellowColors.Glass) {
    val nav = LocalNavigator.current
    GlassCard(onClick = { nav.push(Route.Templates) }, fill = fill) {
        Column(Modifier.weight(1f)) {
            Text("Start here · nothing to do yet", style = MellowTheme.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Pick a template", style = MellowTheme.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        CircleAction(
            icon = MellowIcons.Forward,
            style = CircleStyle.Done,
            size = 44.dp,
            contentDescription = "Open the template library",
            onClick = { nav.push(Route.Templates) }
        )
    }
}

@Composable
private fun NextCard(next: TodayItem, fill: Color = MellowColors.Glass) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    GlassCard(onClick = { nav.push(Route.Target(next.target.id)) }, fill = fill) {
        Column(Modifier.weight(1f)) {
            Text("Next · ${next.detail}", style = MellowTheme.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(next.title, style = MellowTheme.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TodayActionCircle(next, size = 44.dp) { runTodayAction(app, nav, next) }
    }
}

/**
 * Home on a wide window, where Home and Today are one screen. Column A is the scene with the
 * day pill, the headline and Milo's bubble beside Milo; column B is the panel with the Next
 * card, the whole day, and the "Tell Milo…" bar pinned at its foot.
 */
@Composable
private fun WideHome(model: TodayModel, thought: MiloThought?, now: LocalDateTime, headline: String, empty: Boolean) {
    val nav = LocalNavigator.current
    val next = model.next
    val scene = sceneForNow(next?.target, now.hour, LocalAppState.current.evaluator)
    WideFrame(
        scene = scene,
        // As tall as the day needs, with the Milo bar right under the list; and no wider
        // than a single list of rows reads well.
        fillHeight = false,
        panelMaxWidth = 600.dp,
        sceneContent = {
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val sceneWidth = WideMetrics.sceneColumnWidth(maxWidth)
                Column(
                    Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(start = 32.dp, top = WideMetrics.TopPad)
                        .widthIn(max = (sceneWidth - 48.dp).coerceAtLeast(240.dp))
                ) {
                    GlassPill(dayPartLabel(now))
                    Text(text = headline, style = MellowTheme.type.display, modifier = Modifier.padding(top = 18.dp))
                }
            }
            if (thought != null) {
                BubbleBesideMilo(scene, minTop = 150.dp) { tailEnd ->
                    val motion = rememberBubbleMotion(thought.text)
                    SpeechBubble(
                        modifier = motion.opening(TransformOrigin(if (tailEnd) 1f else 0f, 1.1f)),
                        fill = MellowColors.Glass,
                        tailEnd = tailEnd,
                        text = thought.text,
                        primary = thought.actionLabel?.takeIf { thought.action != null || thought.onAction != null },
                        onPrimary = { thought.onAction?.invoke() ?: thought.action?.let(nav::push) },
                        secondary = thought.dismissLabel,
                        onSecondary = { thought.onDismiss?.invoke() ?: run { HomeSession.bubbleDismissed = true } }
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = WideMetrics.PanelPadding, end = WideMetrics.PanelPadding, top = 28.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (empty) {
                // Nothing to list yet: only the way in.
                StartHereCard(fill = MellowColors.GlassStrong)
            } else {
                TodayHeader(model, title = "Today")
                if (next != null) NextCard(next, fill = MellowColors.GlassStrong)
                TodayList(model)
            }
        }
        Box(Modifier.fillMaxWidth().padding(start = WideMetrics.PanelPadding, end = WideMetrics.PanelPadding, top = 4.dp, bottom = 24.dp)) {
            MiloBar(
                onClick = { nav.push(Route.Milo()) },
                onMic = if (voiceAvailable()) ({ nav.push(Route.Milo(startVoice = true)) }) else null
            )
        }
    }
}


/**
 * The emotion Milo wears right now. One shown for a moment ([AppState.miloMood]: a model's pick,
 * or listening and thinking) comes first; otherwise the day's rules decide, from the hour and
 * the nearest task with a time ([MiloMood.fromDay]).
 */
@Composable
fun currentMiloEmotion(app: AppState): MiloEmotion {
    val now = rememberNow(app)
    val clock = hhmm(now)
    // Milo is awake while its thought is showing on Home.
    val speaking = miloThought(app)?.takeIf { !HomeSession.bubbleDismissed || it.onAction != null } != null
    val day = remember(app.revision, now.date, clock, speaking) {
        val model = buildToday(app.evaluator, now.date, clock)
        val nowMinutes = now.hour * 60 + now.minute
        // The nearest timed task still open, ahead or up to two hours behind.
        val nearest = model.items
            .filter { !it.done && it.counts }
            .mapNotNull { item -> item.time?.let(::minutesOfDay)?.let { it - nowMinutes } }
            .filter { it >= -120 }
            .minByOrNull { kotlin.math.abs(it) }
        DayMood(MiloMood.fromDay(now.hour, nearest, model.leftCount, model.doneCount, speaking), model.leftCount, model.doneCount)
    }
    // One more done, or the last one: a moment of joy over whatever the day says.
    val before = remember { mutableStateOf<DayMood?>(null) }
    LaunchedEffect(day.open, day.done) {
        val was = before.value
        before.value = day
        // Only for what the user just did by hand, never for numbers that synced in.
        if (was != null && app.userJustLogged()) MiloMood.onProgress(was.open, was.done, day.open, day.done)?.let { joy ->
            app.showMood(joy, forMs = if (joy == MiloEmotion.DANCING) 15_000 else 6_000)
        }
    }
    return app.miloMood ?: day.emotion
}

/** What the day's rules say, with the counts they were worked out from. */
private class DayMood(val emotion: MiloEmotion, val open: Int, val done: Int)

/** "HH:mm" as minutes since midnight, or null when it is not a time. */
private fun minutesOfDay(hhmm: String): Int? {
    val parts = hhmm.split(":")
    val h = parts.getOrNull(0)?.toIntOrNull() ?: return null
    val m = parts.getOrNull(1)?.toIntOrNull() ?: return null
    return h * 60 + m
}
