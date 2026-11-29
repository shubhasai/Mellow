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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.GlassCard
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
    val thought = if (HomeSession.bubbleDismissed) null else miloThought(app)
    val next = model.next

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val screenHeight = maxHeight
        SceneBackground(Scene.HOME)
        Column(Modifier.fillMaxSize()) {
            SceneTopBar(start = { GlassPill(dayPartLabel(now)) })
            Text(
                text = model.headline(),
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
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (thought != null) {
                    // Milo stands low-left in the scene; the bubble sits beside it, well above the card.
                    Box(Modifier.padding(start = 4.dp)) {
                        SpeechBubble(
                            text = thought.text,
                            primary = thought.actionLabel?.takeIf { thought.action != null },
                            onPrimary = { thought.action?.let(nav::push) },
                            secondary = thought.dismissLabel,
                            onSecondary = { HomeSession.bubbleDismissed = true }
                        )
                    }
                    Spacer(Modifier.height(screenHeight * 0.09f))
                }
                if (next != null) {
                    GlassCard(onClick = { nav.push(Route.Target(next.target.id)) }) {
                        Column(Modifier.weight(1f)) {
                            Text("Next · ${next.detail}", style = MellowTheme.type.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(next.title, style = MellowTheme.type.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TodayActionCircle(next, size = 44.dp) { runTodayAction(app, nav, next) }
                    }
                }
                MiloBar(
                    onClick = { nav.push(Route.Milo()) },
                    onMic = if (voiceAvailable()) ({ nav.push(Route.Milo()) }) else null
                )
            }
        }
    }
}
