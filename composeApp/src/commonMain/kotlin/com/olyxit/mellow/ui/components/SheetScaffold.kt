package com.olyxit.mellow.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors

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
 * [content] scrolls. [bottomBar] stays pinned under it (a primary button, a row of links).
 * The floating Milo sits bottom right and opens Milo scoped to [miloTargetId]; hide it with
 * [showMilo] on screens that have their own Milo bar or a full-width button where it would sit.
 */
@Composable
fun SceneSheetScaffold(
    scene: Scene,
    modifier: Modifier = Modifier,
    sheetTop: Dp = 150.dp,
    onBack: (() -> Unit)? = LocalNavigator.current.let { nav -> { nav.pop() } },
    showMenu: Boolean = true,
    /** Replaces the back button, e.g. the day pill on Today. */
    topStart: (@Composable () -> Unit)? = null,
    showMilo: Boolean = true,
    miloTargetId: String? = null,
    scroll: Boolean = true,
    bottomBar: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val nav = LocalNavigator.current
    Box(modifier.fillMaxSize()) {
        SceneBackground(scene, zoom = 1.28f, shiftY = (-190).dp)
        SceneTopBar(onBack = onBack, showMenu = showMenu, start = topStart)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = sheetTop)
                .glass(SheetShape, MellowColors.GlassSheet)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(top = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            SheetHandle()
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = if (showMilo && bottomBar == null) 96.dp else 16.dp),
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
        if (showMilo) {
            MiloFab(
                onClick = { nav.push(Route.Milo(targetId = miloTargetId)) },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                    .padding(end = 16.dp, bottom = if (bottomBar != null) 132.dp else 24.dp)
            )
        }
    }
}
