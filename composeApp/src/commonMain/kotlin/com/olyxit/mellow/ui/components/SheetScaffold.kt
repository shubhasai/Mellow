package com.olyxit.mellow.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.compositionLocalOf
import com.olyxit.mellow.ui.nav.NavMove
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import kotlin.math.abs
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors

/** The route's enter/exit animation scope, so a sheet can slide while the scene behind it fades. */
val LocalRouteTransition = compositionLocalOf<AnimatedVisibilityScope?> { null }

/** Back on the left, menu on the right, over the scene. Pass null to hide either. */
@Composable
fun SceneTopBar(modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, showMenu: Boolean = true, start: (@Composable () -> Unit)? = null) {
    val nav = LocalNavigator.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        when {
            start != null -> start()
            onBack != null -> GlassIconButton(MellowIcons.Back, "Back", onBack)
            else -> Spacer(Modifier.height(44.dp))
        }
        if (showMenu) GlassIconButton(MellowIcons.Menu, "Menu", { nav.menuOpen = true })
    }
}

/**
 * The layout of every screen except Home: the scene, a back button and the menu button on
 * top, and a glass sheet rising from the bottom.
 *
 * Dragging the sheet down (by its handle, or by its content once that is scrolled to the
 * top) closes every open sheet and returns to Home. The back button goes back one screen.
 *
 * [content] scrolls. [bottomBar] stays pinned under it (a primary button, a row of links).
 * The floating Milo sits bottom right and opens Milo scoped to [miloTargetId]; hide it with
 * [showMilo] on screens that have their own Milo bar or a full-width button where it would sit.
 *
 * [background] replaces the scene photo (onboarding draws its own room); it fills the screen on
 * phones and the whole window on wide layouts. [dismissible] false turns off pulling the sheet
 * down to go Home.
 */
@Composable
fun SceneSheetScaffold(
    scene: Scene,
    modifier: Modifier = Modifier,
    sheetTop: Dp = 150.dp,
    onBack: (() -> Unit)? = LocalNavigator.current.let { nav -> { nav.pop() } },
    /** Back from here lands on Home, so the button shows a cross instead of an arrow. */
    closesOnBack: Boolean = LocalNavigator.current.depth <= 2,
    showMenu: Boolean = true,
    /** Replaces the back button, e.g. the day pill on Today. */
    topStart: (@Composable () -> Unit)? = null,
    showMilo: Boolean = true,
    miloTargetId: String? = null,
    scroll: Boolean = true,
    background: (@Composable () -> Unit)? = null,
    dismissible: Boolean = true,
    /** Phones: the sheet always reaches [sheetTop], with [bottomBar] at its foot. */
    sheetFills: Boolean = false,
    /** Wide windows: the panel is never wider than this. */
    panelMaxWidth: Dp = WideMetrics.PanelMaxWidth,
    bottomBar: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val nav = LocalNavigator.current
    val canDismiss by rememberUpdatedState(dismissible)
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val back by rememberUpdatedState(onBack)
    val dismissAfter = with(LocalDensity.current) { 110.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    // True while a finger is on the sheet, so a mouse wheel or trackpad scroll never pulls it down.
    var touching by remember { mutableStateOf(false) }

    // Let go: far enough down goes back, otherwise the sheet springs up again.
    fun release() {
        // Swiping a sheet away closes the whole stack and lands on Home. Going back one
        // screen is the back button's job.
        if (drag > dismissAfter && back != null && canDismiss) {
            // Leave the sheet where the finger let go: it slides the rest of the way down.
            nav.home()
            return
        }
        if (drag > 0f) scope.launch { animate(drag, 0f) { value, _ -> drag = value } }
    }
    val pullDown = remember {
        object : NestedScrollConnection {
            // Dragging back up first undoes the pull, before the content scrolls.
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (drag <= 0f || available.y >= 0f) return Offset.Zero
                val used = maxOf(available.y, -drag)
                drag += used
                return Offset(0f, used)
            }

            // The content is at its top and the finger keeps going down: move the sheet.
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (back == null || !canDismiss || !touching || source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                drag += available.y
                return Offset(0f, available.y)
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag <= 0f) return Velocity.Zero
                release()
                return available
            }
        }
    }
    if (LocalWideLayout.current) {
        // Wide windows: the scene is column A and the sheet is the panel of column B.
        WideFrame(
            scene = scene,
            modifier = modifier,
            barStart = topStart ?: onBack?.let { goBack ->
                { GlassIconButton(if (closesOnBack) MellowIcons.Close else MellowIcons.Back, if (closesOnBack) "Close" else "Back", goBack) }
            },
            showMenu = showMenu,
            onMilo = if (showMilo) ({ nav.push(Route.Milo(targetId = miloTargetId)) }) else null,
            // Like the phone sheet, the panel is as tall as its content needs, up to the full
            // height, and scrolls inside past that.
            fillHeight = false,
            panelMaxWidth = panelMaxWidth,
            background = background
        ) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(start = WideMetrics.PanelPadding, end = WideMetrics.PanelPadding, top = 28.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = content
            )
            if (bottomBar != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = WideMetrics.PanelPadding, end = WideMetrics.PanelPadding, bottom = 24.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    content = bottomBar
                )
            }
        }
        return
    }

    val handleDrag = rememberDraggableState { delta -> if (back != null && canDismiss) drag = (drag + delta).coerceAtLeast(0f) }

    Box(modifier.fillMaxSize()) {
        if (background != null) background() else SceneBackground(scene, zoom = 1.28f, shiftY = (-190).dp)
        // Back lives in the sheet's own corner, within reach; only the menu stays up here.
        SceneTopBar(onBack = null, showMenu = showMenu, start = topStart)
        // The sheet is as tall as its content needs: at least about half the screen, at most
        // up to [sheetTop]. A short screen leaves more of the scene showing, not an empty sheet.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = sheetTop),
            contentAlignment = Alignment.BottomCenter
        ) {
        // Opening from Home slides the sheet up, closing to Home slides it down; moving
        // between two sheets leaves it in place.
        val routeTransition = LocalRouteTransition.current
        val sheetMotion = if (routeTransition == null) Modifier else with(routeTransition) {
            Modifier.animateEnterExit(
                enter = if (nav.lastMove == NavMove.OPEN) slideInVertically(tween(360, easing = FastOutSlowInEasing)) { it } else EnterTransition.None,
                exit = if (nav.lastMove == NavMove.CLOSE) slideOutVertically(tween(280, easing = FastOutLinearInEasing)) { it } else ExitTransition.None
            )
        }
        val minSheet = if (sheetFills) maxHeight else minOf(maxHeight, maxOf(320.dp, maxHeight * 0.52f))
        // Milo rides on the top edge of the sheet, so it never covers a row or a button.
        Column(
            modifier = Modifier.fillMaxWidth().offset { IntOffset(0, drag.roundToInt()) }.then(sheetMotion),
            horizontalAlignment = Alignment.End
        ) {
        if (showMilo) {
            MiloFab(
                onClick = { nav.push(Route.Milo(targetId = miloTargetId)) },
                modifier = Modifier.padding(end = 16.dp, bottom = 10.dp)
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(min = minSheet)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        touching = true
                        var moved = false
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            // Scrolling or pulling the sheet closes the keyboard.
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (!moved && change != null && abs(change.position.y - down.position.y) > viewConfiguration.touchSlop * 2) {
                                moved = true
                                focusManager.clearFocus()
                            }
                        } while (event.changes.any { it.pressed })
                        touching = false
                    }
                }
                .nestedScroll(pullDown)
                .glass(SheetShape, MellowColors.GlassSheet)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .draggable(handleDrag, Orientation.Vertical, onDragStopped = { release() })
                    .padding(top = 10.dp, bottom = if (onBack != null) 2.dp else 10.dp)
            ) {
                SheetHandle(Modifier.align(Alignment.TopCenter))
                if (onBack != null) {
                    // One screen back. Swiping the sheet down goes all the way to Home.
                    CircleAction(
                        icon = if (closesOnBack) MellowIcons.Close else MellowIcons.Back,
                        size = 36.dp,
                        contentDescription = if (closesOnBack) "Close" else "Back",
                        onClick = onBack,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp, top = 6.dp)
                    )
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f, fill = !scroll || sheetFills)
                    .fillMaxWidth()
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(start = 24.dp, end = 24.dp, top = 2.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                content = content
            )
            if (bottomBar != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 20.dp, top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = bottomBar
                )
            }
        }
        }
        }
    }
}

/**
 * The wide-window frame shared by Home and every sheet screen: the scene across the window,
 * [sceneContent] over it (things that belong to the scene, in column A), and column B on the
 * right: a row with [barStart] (usually back) and the menu button, and under it the glass panel
 * holding [panel]. The floating Milo, when [onMilo] is set, stands just outside the panel's
 * bottom-left corner, on the scene, so it never covers the panel's content.
 */
@Composable
fun WideFrame(
    scene: Scene,
    modifier: Modifier = Modifier,
    barStart: (@Composable () -> Unit)? = null,
    showMenu: Boolean = true,
    onMilo: (() -> Unit)? = null,
    /** True: the panel always reaches the bottom. False: it ends with its content (at most that tall). */
    fillHeight: Boolean = true,
    /** The panel is [WideMetrics.panelWidth] wide, but never wider than this. */
    panelMaxWidth: Dp = WideMetrics.PanelMaxWidth,
    /** Drawn instead of the scene photo, across the whole window. */
    background: (@Composable () -> Unit)? = null,
    sceneContent: @Composable BoxScope.() -> Unit = {},
    panel: @Composable ColumnScope.() -> Unit
) {
    val nav = LocalNavigator.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val panelWidth = minOf(WideMetrics.panelWidth(maxWidth), panelMaxWidth)
        if (background != null) background() else SceneBackground(scene)
        sceneContent()
        Column(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = WideMetrics.TopPad, end = WideMetrics.Gutter, bottom = WideMetrics.Gutter)
                .width(panelWidth)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().height(WideMetrics.BarHeight),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (barStart != null) barStart() else Spacer(Modifier.width(1.dp))
                if (showMenu) GlassIconButton(MellowIcons.Menu, "Menu", { nav.menuOpen = true })
            }
            Spacer(Modifier.height(WideMetrics.BarGap))
            Box(Modifier.weight(1f, fill = fillHeight).fillMaxWidth()) {
                CompositionLocalProvider(LocalPanelContentWidth provides panelWidth - WideMetrics.PanelPadding * 2) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier)
                            .glass(PanelShape, MellowColors.GlassSheet),
                        content = panel
                    )
                }
                if (onMilo != null) {
                    MiloFab(
                        onClick = onMilo,
                        modifier = Modifier.align(Alignment.BottomStart).offset(x = -(60.dp + 16.dp))
                    )
                }
            }
        }
    }
}
