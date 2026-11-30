package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.max
import kotlin.math.min

/** A ring filled to [fraction] of a goal, with a short figure inside it. */
@Composable
internal fun GoalRing(fraction: Float, center: String, modifier: Modifier = Modifier, size: Dp = 84.dp, reached: Boolean = fraction >= 1f) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) { drawGoalRing(fraction, reached, strokeRatio = 0.09f) }
        Text(center, style = MellowTheme.type.rowTitle, textAlign = TextAlign.Center)
    }
}

internal fun DrawScope.drawGoalRing(fraction: Float, reached: Boolean, strokeRatio: Float) {
    val d = min(size.width, size.height)
    val stroke = max(2f * density, d * strokeRatio)
    val r = d / 2f - stroke / 2f
    val c = Offset(size.width / 2f, size.height / 2f)
    val topLeft = Offset(c.x - r, c.y - r)
    drawCircle(ProgressInk.track, r, c, style = Stroke(stroke))
    val f = fraction.coerceIn(0f, 1f)
    if (f > 0f) {
        drawArc(
            color = if (reached) ProgressInk.doneDeep else ProgressInk.done,
            startAngle = -90f,
            sweepAngle = 360f * f,
            useCenter = false,
            topLeft = topLeft,
            size = Size(r * 2, r * 2),
            style = Stroke(stroke, cap = StrokeCap.Round)
        )
    }
}

/**
 * One segment per part: filled as far as that part is done in the period, a dashed faint
 * segment for a part that is not due in it.
 */
@Composable
internal fun SegmentedRing(parts: List<Double?>, center: String, modifier: Modifier = Modifier, size: Dp = 96.dp) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) { drawSegments(parts, strokeRatio = 0.1f) }
        Text(center, style = MellowTheme.type.rowTitle, textAlign = TextAlign.Center)
    }
}

internal fun DrawScope.drawSegments(parts: List<Double?>, strokeRatio: Float) {
    val d = min(size.width, size.height)
    val stroke = max(2f * density, d * strokeRatio)
    val r = d / 2f - stroke / 2f
    val c = Offset(size.width / 2f, size.height / 2f)
    val topLeft = Offset(c.x - r, c.y - r)
    val arc = Size(r * 2, r * 2)
    if (parts.isEmpty()) {
        drawCircle(ProgressInk.track, r, c, style = Stroke(stroke))
        return
    }
    val n = parts.size
    val gap = if (n == 1) 0f else min(16f, 120f / n)
    val each = 360f / n
    parts.forEachIndexed { i, p ->
        val start = -90f + gap / 2f + i * each
        val sweep = each - gap
        if (p == null) {
            drawArc(ProgressInk.trackSoft, start, sweep, false, topLeft, arc, style = Stroke(stroke * 0.45f, pathEffect = dashed()))
            return@forEachIndexed
        }
        drawArc(ProgressInk.track, start, sweep, false, topLeft, arc, style = Stroke(stroke))
        val f = p.toFloat().coerceIn(0f, 1f)
        if (f > 0f) drawArc(if (f >= 1f) ProgressInk.done else ProgressInk.partial, start, sweep * f, false, topLeft, arc, style = Stroke(stroke))
    }
}

/** One column of a [StackStrip]: finished cells, cells still open (due, not done), and other activity. */
internal data class StackColumn(val done: Int, val open: Int, val extra: Int = 0, val future: Boolean = false) {
    val total: Int get() = done + open + extra
}

/**
 * A small stack of cells per day: filled sage for what was done, a ring for what was due and
 * not done (faint for days to come), a lighter fill for other activity. Used for the parts of
 * a plan over a period and for the week across all tasks.
 */
@Composable
internal fun StackStrip(columns: List<StackColumn>, labels: List<String?>, todayIndex: Int, description: String, modifier: Modifier = Modifier, maxStack: Int = 6) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strong = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    val tallest = max(1, columns.maxOfOrNull { it.total } ?: 1)
    val stack = min(tallest, maxStack)
    val cellDp = if (columns.size > 10) 10 else 16
    Canvas(
        modifier.fillMaxWidth().height((stack * (cellDp + 4) + 26).dp).clearAndSetSemantics { contentDescription = description }
    ) {
        val labelArea = 22.dp.toPx()
        val area = size.height - labelArea
        val n = columns.size.coerceAtLeast(1)
        val slot = size.width / n
        val step = area / stack
        val cell = min(slot * 0.7f, min(cellDp.dp.toPx(), step - 3.dp.toPx()))
        columns.forEachIndexed { i, col ->
            val cx = i * slot + slot / 2f
            if (col.total == 0) {
                drawCircle(ProgressInk.track, cell * 0.2f, Offset(cx, area - step / 2f))
                return@forEachIndexed
            }
            // Bottom up: done, then other activity, then what is still open.
            val kinds = List(col.done) { 0 } + List(col.extra) { 1 } + List(col.open) { 2 }
            kinds.take(stack).forEachIndexed { k, kind ->
                val c = Offset(cx, area - step / 2f - k * step)
                when (kind) {
                    0 -> drawCircle(ProgressInk.done, cell / 2f, c)
                    1 -> drawCircle(ProgressInk.partial, cell / 2f, c)
                    else -> if (col.future) {
                        drawCircle(ProgressInk.guide, cell / 2f - 0.75f * density, c, style = Stroke(1.2f * density, pathEffect = dashed()))
                    } else {
                        drawCircle(ProgressInk.guide, cell / 2f - 0.75f * density, c, style = Stroke(1.5f * density))
                    }
                }
            }
        }
        drawSlotLabels(measurer, labels, 0f, slot, area + 6.dp.toPx(), labelStyle, todayIndex, strong)
    }
}

/** A figure with a muted line under it, the way rings and gauges are captioned. */
@Composable
internal fun FigureBlock(figure: String, line: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(figure, style = MellowTheme.type.headlineSmall)
        if (line != null) Text(line, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
    }
}

/** A ring or gauge on the left and its figure on the right. */
@Composable
internal fun PictureWithFigure(picture: @Composable () -> Unit, figure: String, line: String?, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        picture()
        FigureBlock(figure, line, Modifier.weight(1f))
    }
}
