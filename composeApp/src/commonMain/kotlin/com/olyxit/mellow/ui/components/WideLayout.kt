package com.olyxit.mellow.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The two-column layout on wide windows (web, tablets in landscape).
 *
 * Column B is as tall as its content (scrolling inside past the window's height) and sits
 * under the menu button; it is never a full-height slab with an empty bottom.
 *
 * Column A, on the left, is the scene: the character, Milo and only what belongs to the scene
 * (the day pill, the headline, Milo's bubble). Column B, on the right, is a tall glass panel
 * holding the screen's content, with the back and menu buttons on a row just above it.
 * The scene fills the whole window behind the panel, placed so the character and Milo stand
 * in the middle of column A (see [wideSceneFit]).
 */
object WideMetrics {
    /** Below this window width the app is the phone layout. */
    val Breakpoint: Dp = 900.dp
    /** Space between the panel and the window's edges, and between the scene and the panel. */
    val Gutter: Dp = 24.dp
    /** Space above the button row over the panel. */
    val TopPad: Dp = 16.dp
    /** The back / menu row above the panel: button height plus the gap under it. */
    val BarHeight: Dp = 44.dp
    val BarGap: Dp = 12.dp
    /** Padding inside the panel. */
    val PanelPadding: Dp = 32.dp
    /** Primary and secondary buttons stop growing here on wide windows. */
    val ButtonMaxWidth: Dp = 360.dp

    /** The widest a panel gets; screens with little to show ask for less (see [WideFrame]). */
    val PanelMaxWidth: Dp = 680.dp

    /** About 45% of the window, at least 520 dp (or half a small window), at most [PanelMaxWidth]. */
    fun panelWidth(windowWidth: Dp): Dp =
        (windowWidth * 0.45f).coerceIn(minOf(520.dp, windowWidth * 0.5f), PanelMaxWidth)

    /** The width of column A, the part of the window left of the panel and its gutters. */
    fun sceneColumnWidth(windowWidth: Dp): Dp = windowWidth - panelWidth(windowWidth) - Gutter * 2
}

/**
 * The width available to content inside the wide panel (panel minus its padding). Zero outside
 * the wide panel, so phones never split.
 */
val LocalPanelContentWidth = compositionLocalOf { 0.dp }

/** True when the content area is wide enough to put two blocks side by side. */
@Composable
fun panelSplits(minWidth: Dp = 560.dp): Boolean =
    LocalWideLayout.current && LocalPanelContentWidth.current >= minWidth

/**
 * Two blocks of a screen: side by side when the wide panel has room ([panelSplits]),
 * otherwise one after the other, exactly as if they had been written straight into the sheet
 * (so phones are unaffected).
 */
@Composable
fun TwoPane(
    start: @Composable () -> Unit,
    end: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    minWidth: Dp = 560.dp,
    startWeight: Float = 1f,
    endWeight: Float = 1f
) {
    if (panelSplits(minWidth)) {
        SideBySide(start, end, modifier, startWeight, endWeight)
    } else {
        start()
        end()
    }
}

/** Two columns with the sheet's 14 dp rhythm inside each and a wide gap between them. */
@Composable
fun SideBySide(
    start: @Composable () -> Unit,
    end: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    startWeight: Float = 1f,
    endWeight: Float = 1f,
    gap: Dp = 32.dp
) {
    // Each column tells what is inside it how wide it is, so nothing splits again within it.
    val total = LocalPanelContentWidth.current - gap
    val sum = startWeight + endWeight
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Top) {
        CompositionLocalProvider(LocalPanelContentWidth provides total * (startWeight / sum)) {
            Column(Modifier.weight(startWeight), verticalArrangement = Arrangement.spacedBy(14.dp)) { start() }
        }
        CompositionLocalProvider(LocalPanelContentWidth provides total * (endWeight / sum)) {
            Column(Modifier.weight(endWeight), verticalArrangement = Arrangement.spacedBy(14.dp)) { end() }
        }
    }
}

/**
 * [items] in as many equal columns as fit at [minCell] each (at most [maxColumns]) on the wide
 * panel; on phones, one under the other as before.
 */
@Composable
fun <T> AdaptiveGrid(
    items: List<T>,
    modifier: Modifier = Modifier,
    minCell: Dp = 260.dp,
    maxColumns: Int = 3,
    gap: Dp = 24.dp,
    rowGap: Dp = 0.dp,
    cell: @Composable (T) -> Unit
) {
    val width = LocalPanelContentWidth.current
    val columns = if (!LocalWideLayout.current) 1
    else ((width + gap) / (minCell + gap)).toInt().coerceIn(1, maxColumns)
    if (columns <= 1) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(rowGap)) { items.forEach { cell(it) } }
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(rowGap)) {
        items.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap), verticalAlignment = Alignment.Top) {
                row.forEach { item -> Column(Modifier.weight(1f)) { cell(item) } }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/**
 * Splits [items] into two runs of about the same total [size], keeping order: the first run
 * goes in the left column and the rest in the right, so a list reads top to bottom, left first.
 */
fun <T> balancedHalves(items: List<T>, size: (T) -> Int): Pair<List<T>, List<T>> {
    if (items.size < 2) return items to emptyList()
    val total = items.sumOf(size)
    var acc = 0
    var cut = items.size
    var best = Int.MAX_VALUE
    for (i in 1 until items.size) {
        acc += size(items[i - 1])
        val diff = kotlin.math.abs(total - 2 * acc)
        if (diff < best) {
            best = diff
            cut = i
        }
    }
    return items.take(cut) to items.drop(cut)
}

/** Caps a block's width on wide windows only (text, buttons); phones keep the full width. */
@Composable
fun Modifier.wideMaxWidth(max: Dp): Modifier =
    if (LocalWideLayout.current) this.widthIn(max = max) else this
