package com.olyxit.mellow

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.ui.components.LocalAccountCharacter
import com.olyxit.mellow.ui.components.LocalMiloEmotion
import com.olyxit.mellow.ui.home.currentMiloEmotion
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.LocalRouteTransition
import com.olyxit.mellow.ui.components.LocalWideLayout
import com.olyxit.mellow.ui.components.WideMetrics
import com.olyxit.mellow.ui.create.CreateTargetScreen
import com.olyxit.mellow.ui.create.EditTargetScreen
import com.olyxit.mellow.ui.home.HomeScreen
import com.olyxit.mellow.ui.home.MenuOverlay
import com.olyxit.mellow.ui.home.TasksScreen
import com.olyxit.mellow.ui.home.TodayScreen
import com.olyxit.mellow.ui.milo.MiloHistoryScreen
import com.olyxit.mellow.ui.milo.MiloScreen
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Navigator
import com.olyxit.mellow.ui.nav.PlatformBackHandler
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.onboarding.OnboardingFlow
import com.olyxit.mellow.ui.templates.TemplatePreviewScreen
import com.olyxit.mellow.ui.templates.TemplatesScreen
import com.olyxit.mellow.ui.settings.DebugScreen
import com.olyxit.mellow.ui.settings.refreshRemindersOnDevice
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
        // Back in the foreground: refresh connected tasks from health data (throttled in AppState).
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> scope.launch { app.syncHealth(); app.autoSyncNow(); refreshRemindersOnDevice(app) }
                    // Leaving the app: plan the reminders for the tasks as they are now, and send
                    // what is waiting, in case it is not reopened soon.
                    Lifecycle.Event.ON_PAUSE -> scope.launch {
                        refreshRemindersOnDevice(app)
                        if (app.waitingToSync > 0) app.autoSyncNow(force = true)
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val focusManager = LocalFocusManager.current

        // Before sign-in Milo is simply itself; afterwards it wears the emotion of the moment.
        val emotion = if (app.onboarding == false) currentMiloEmotion(app) else app.miloMood ?: MiloEmotion.CALM
        CompositionLocalProvider(
            LocalAppState provides app,
            LocalNavigator provides nav,
            LocalAccountCharacter provides app.character,
            LocalMiloEmotion provides emotion
        ) {
            // null until start() has decided, so neither Home nor onboarding flashes first.
            val onboarding = app.onboarding
            PlatformBackHandler(enabled = onboarding == false && (nav.canPop || nav.menuOpen)) {
                if (nav.menuOpen) nav.menuOpen = false else nav.pop()
            }
            // Phones get one column; wide windows (web, tablets) the two-column layout.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MellowColors.Linen)
                    // A tap on anything that is not a control closes the keyboard (iOS has no key for it).
                    .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) },
                contentAlignment = Alignment.TopCenter
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    if (maxWidth < WideMetrics.Breakpoint) {
                        // Phones, and narrow windows: one phone-width column.
                        Box(Modifier.widthIn(max = 480.dp).fillMaxSize().align(Alignment.TopCenter).clipToBounds().background(MellowColors.Cream)) {
                            Screens(onboarding, nav)
                        }
                    } else {
                        // Wide windows (web, tablets in landscape): the scene in column A on the
                        // left, every screen's content in the glass panel of column B (WideMetrics).
                        CompositionLocalProvider(LocalWideLayout provides true) {
                            Box(Modifier.fillMaxSize().background(MellowColors.Cream)) {
                                Screens(onboarding, nav)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The first-run flow while it is needed, otherwise the app's screens and the menu. */
@Composable
private fun Screens(onboarding: Boolean?, nav: Navigator) {
    when (onboarding) {
        null -> Unit
        true -> OnboardingFlow()
        false -> {
            RouteHost(nav.current)
            MenuOverlay(open = nav.menuOpen, onDismiss = { nav.menuOpen = false })
        }
    }
}

@Composable
private fun RouteHost(route: Route) {
    AnimatedContent(
        targetState = route,
        // The scenes cross-fade; on phones the sheet itself slides (see SceneSheetScaffold).
        transitionSpec = { fadeIn(tween(300)) togetherWith fadeOut(tween(300)) },
        modifier = Modifier.fillMaxSize()
    ) { shown ->
        CompositionLocalProvider(LocalRouteTransition provides this) {
            RouteContent(shown)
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
        is Route.Create -> CreateTargetScreen(route.parentId, route.title)
        is Route.EditTarget -> EditTargetScreen(route.id)
        is Route.Milo -> MiloScreen(route.targetId, route.prefill, route.deep, route.startVoice, route.openRecordId)
        is Route.MiloHistory -> MiloHistoryScreen(route.targetId)
        Route.Templates -> TemplatesScreen()
        is Route.TemplatePreview -> TemplatePreviewScreen(route.id)
        Route.Progress -> ProgressOverviewScreen()
        Route.Settings -> SettingsScreen()
        Route.MiloSettings -> MiloSettingsScreen()
        Route.Debug -> DebugScreen()
    }
}
