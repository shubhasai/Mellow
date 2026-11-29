package com.olyxit.mellow.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.components.GlassIconButton
import com.olyxit.mellow.ui.components.LocalWideLayout
import com.olyxit.mellow.ui.components.WideMetrics
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PillShape
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.coroutines.delay

private data class MenuEntry(val label: String, val icon: ImageVector, val go: () -> Unit)

/**
 * The menu, drawn above the current screen while [open]: a scrim and a straight column of
 * round icons with label pills, hanging under the menu button (which becomes a close button).
 */
@Composable
fun MenuOverlay(open: Boolean, onDismiss: () -> Unit) {
    val nav = LocalNavigator.current
    AnimatedVisibility(visible = open, enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
        val entries = listOf(
            MenuEntry("Tasks", MellowIcons.Tasks) { nav.jump(Route.Tasks) },
            MenuEntry("Search", MellowIcons.Search) { nav.push(Route.Milo()) },
            MenuEntry("Quick log", MellowIcons.Plus) { nav.push(Route.Milo()) },
            MenuEntry("New target", MellowIcons.Sparkle) { nav.push(Route.Create()) },
            MenuEntry("Progress", MellowIcons.Chart) { nav.push(Route.Progress) },
            MenuEntry("Settings", MellowIcons.Settings) { nav.push(Route.Settings) }
        )
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MellowColors.Scrim)
                    .quietClickable(onClick = onDismiss)
            )
            // Same insets and padding as SceneTopBar (phones) or the bar above the wide panel,
            // so the close button sits exactly on the menu button.
            val wide = LocalWideLayout.current
            Column(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .then(
                        if (wide) Modifier.padding(end = WideMetrics.Gutter, top = WideMetrics.TopPad)
                        else Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    ),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                GlassIconButton(MellowIcons.Close, "Close menu", onDismiss, fill = MellowColors.GlassStrong)
                entries.forEachIndexed { index, entry ->
                    MenuItem(entry, index, onClick = {
                        onDismiss()
                        entry.go()
                    })
                }
            }
        }
    }
}

@Composable
private fun MenuItem(entry: MenuEntry, index: Int, onClick: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(30L * index)
        progress.animateTo(1f, tween(200))
    }
    val shift = with(LocalDensity.current) { 10.dp.toPx() }
    Row(
        modifier = Modifier
            .graphicsLayer {
                alpha = progress.value
                translationY = (1f - progress.value) * -shift
            }
            .quietClickable(role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            entry.label,
            style = MellowTheme.type.link.copy(color = MellowColors.Ink),
            modifier = Modifier.clip(PillShape).background(MellowColors.GlassStrong).padding(horizontal = 12.dp, vertical = 6.dp)
        )
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(MellowColors.GlassStrong),
            contentAlignment = Alignment.Center
        ) {
            Icon(entry.icon, null, tint = MellowColors.Sage, modifier = Modifier.size(20.dp))
        }
    }
}
