package com.olyxit.mellow

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.create.CreateTargetScreen
import com.olyxit.mellow.ui.create.EditTargetScreen
import com.olyxit.mellow.ui.home.HomeScreen
import com.olyxit.mellow.ui.home.MenuOverlay
import com.olyxit.mellow.ui.home.TasksScreen
import com.olyxit.mellow.ui.home.TodayScreen
import com.olyxit.mellow.ui.milo.MiloScreen
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Navigator
import com.olyxit.mellow.ui.nav.PlatformBackHandler
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.settings.DebugScreen
import com.olyxit.mellow.ui.settings.MiloSettingsScreen
import com.olyxit.mellow.ui.settings.SettingsScreen
import com.olyxit.mellow.ui.target.LogEntryScreen
import com.olyxit.mellow.ui.target.NoteEditorScreen
import com.olyxit.mellow.ui.target.ProgressOverviewScreen
import com.olyxit.mellow.ui.target.TargetLogScreen
import com.olyxit.mellow.ui.target.TargetNotesScreen
import com.olyxit.mellow.ui.target.TargetProgressScreen
import com.olyxit.mellow.ui.target.TargetScreen
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme

expect fun currentPlatformName(): String

@Composable
fun App() {
    MellowTheme {
        val scope = rememberCoroutineScope()
        val app = remember { AppState.create(scope) }
        val nav = remember { Navigator() }
        LaunchedEffect(Unit) { app.start() }

        CompositionLocalProvider(LocalAppState provides app, LocalNavigator provides nav) {
            PlatformBackHandler(enabled = nav.canPop || nav.menuOpen) {
                if (nav.menuOpen) nav.menuOpen = false else nav.pop()
            }
            // On a wide window (web, tablets) the app stays a phone-width column.
            Box(Modifier.fillMaxSize().background(MellowColors.Linen), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 480.dp).fillMaxSize().clipToBounds().background(MellowColors.Cream)) {
                    AnimatedContent(
                        targetState = nav.current,
                        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) },
                        modifier = Modifier.fillMaxSize()
                    ) { route ->
                        RouteContent(route)
                    }
                    MenuOverlay(open = nav.menuOpen, onDismiss = { nav.menuOpen = false })
                }
            }
        }
    }
}

@Composable
private fun RouteContent(route: Route) {
    when (route) {
        Route.Home -> HomeScreen()
        Route.Today -> TodayScreen()
        Route.Tasks -> TasksScreen()
        is Route.Target -> TargetScreen(route.id)
        is Route.TargetProgress -> TargetProgressScreen(route.id)
        is Route.TargetLog -> TargetLogScreen(route.id)
        is Route.TargetNotes -> TargetNotesScreen(route.id)
        is Route.NoteEditor -> NoteEditorScreen(route.targetId)
        is Route.LogEntry -> LogEntryScreen(route.targetId, route.logId)
        is Route.Create -> CreateTargetScreen(route.parentId)
        is Route.EditTarget -> EditTargetScreen(route.id)
        is Route.Milo -> MiloScreen(route.targetId, route.prefill, route.deep)
        Route.Progress -> ProgressOverviewScreen()
        Route.Settings -> SettingsScreen()
        Route.MiloSettings -> MiloSettingsScreen()
        Route.Debug -> DebugScreen()
    }
}
