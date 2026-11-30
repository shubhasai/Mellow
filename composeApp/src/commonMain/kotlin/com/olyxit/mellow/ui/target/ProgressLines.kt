package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.AverageDay
import com.olyxit.mellow.shared.engine.LimitDay
import com.olyxit.mellow.shared.engine.PaceSeries
import com.olyxit.mellow.shared.engine.ReadingSeries
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.monthShort
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

// Line pictures: readings, averages, a limit's running total, and pace toward an overall total.

/** Plot geometry shared by the line charts: [n] evenly spaced day slots. */
private class Plot(val width: Float, val top: Float, val bottom: Float, val n: Int, val range: ClosedFloatingPointRange<Double>) {
    val slot: Float = width / n.coerceAtLeast(1)
    fun x(i: Int): Float = i * slot + slot / 2f
    fun y(v: Double): Float {
        val span = (range.endInclusive - range.start).takeIf { it > 1e-9 } ?: 1.0
        return (bottom - ((v - range.start) / span) * (bottom - top)).toFloat()
    }
}

private fun DrawScope.goalLine(plot: Plot, value: Double, label: String, measurer: TextMeasurer, style: TextStyle, color: Color = ProgressInk.guide) {
    val y = plot.y(value)
    drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx(), pathEffect = dashed())
    val layout = measurer.measure(label, style)
    val above = y - layout.size.height - 2.dp.toPx()
    val ty = if (above < 0f) y + 2.dp.toPx() else above
    // On the left: the latest values, and their labels, sit on the right.
    drawText(layout, topLeft = Offset(0f, ty))
}

private fun DrawScope.valueLabel(text: String, at: Offset, measurer: TextMeasurer, style: TextStyle) {
    val layout = measurer.measure(text, style)
    val x = (at.x - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
    val y = (at.y - layout.size.height - 6.dp.toPx()).coerceAtLeast(0f)
    drawText(layout, topLeft = Offset(x, y))
}

/** A soft vertical line marking today inside the period. */
private fun DrawScope.todayLine(plot: Plot, index: Int) {
    if (index < 0 || index >= plot.n) return
    val x = plot.x(index)
    drawLine(MellowColors.Ink.copy(alpha = 0.12f), Offset(x, plot.top), Offset(x, plot.bottom), strokeWidth = 1.dp.toPx())
}

/**
 * Readings as a line: a point for each day with a reading, joined (lightly across gaps), the
 * last reading before the period leading in from the left, and the goal as a dashed line.
 * Days without a reading are left empty, never drawn as zero.
 */
@Composable
internal fun ReadingChart(
    series: ReadingSeries,
    days: List<LocalDate>,
    todayIndex: Int,
    unit: String,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 168.dp
) {
    val measurer = rememberTextMeasurer()
    val label = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strong = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    val start = days.firstOrNull() ?: return
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = description }) {
        val values = series.points.map { it.value } + listOfNotNull(series.carriedIn?.value, series.goal)
        val plot = Plot(size.width, 22.dp.toPx(), size.height - 24.dp.toPx(), days.size, chartRange(values, includeZero = false))
        todayLine(plot, todayIndex)
        series.goal?.let { goalLine(plot, it, "Goal ${amount(it, unit)}", measurer, label) }

        val pts = series.points.map { p -> start.daysUntil(p.date) to p.value }
        // The reading carried in from before the period, joined lightly to the first point here.
        series.carriedIn?.let { carried ->
            val y = plot.y(carried.value)
            val endX = pts.firstOrNull()?.let { plot.x(it.first) }
                ?: plot.x((if (todayIndex >= 0) todayIndex else days.lastIndex).coerceIn(0, days.lastIndex))
            val endY = pts.firstOrNull()?.let { plot.y(it.second) } ?: y
            drawLine(ProgressInk.partial, Offset(0f, y), Offset(endX, endY), strokeWidth = 1.5.dp.toPx(), pathEffect = dashed())
            if (pts.isEmpty()) {
                drawCircle(Color.White, 4.dp.toPx(), Offset(endX, endY))
                drawCircle(ProgressInk.done, 4.dp.toPx(), Offset(endX, endY), style = Stroke(1.5.dp.toPx()))
                valueLabel(amount(carried.value, unit), Offset(endX, endY), measurer, strong)
            }
        }
        for (k in 1 until pts.size) {
            val (i0, v0) = pts[k - 1]
            val (i1, v1) = pts[k]
            val gap = i1 - i0 > 1
            drawLine(
                if (gap) ProgressInk.partial else ProgressInk.done,
                Offset(plot.x(i0), plot.y(v0)),
                Offset(plot.x(i1), plot.y(v1)),
                strokeWidth = (if (gap) 1.5 else 2.0).dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        pts.forEachIndexed { k, (i, v) ->
            val c = Offset(plot.x(i), plot.y(v))
            drawCircle(ProgressInk.done, if (k == pts.lastIndex) 5.dp.toPx() else 3.5.dp.toPx(), c)
            if (k == pts.lastIndex) {
                drawCircle(Color.White, 2.dp.toPx(), c)
                valueLabel(amount(v, unit), c, measurer, strong)
            }
        }
        drawSlotLabels(measurer, axisLabels(days, todayIndex), 0f, plot.slot, size.height - 18.dp.toPx(), label, todayIndex, strong)
    }
}

/**
 * An average: a soft point for each day with entries, the running average of its window as a
 * line (starting again with each window), and the goal dashed.
 */
@Composable
internal fun AverageChart(
    days: List<AverageDay>,
    goal: Double?,
    todayIndex: Int,
    unit: String,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 168.dp
) {
    val measurer = rememberTextMeasurer()
    val label = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strong = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    val dates = days.map { it.date }
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = description }) {
        val values = days.mapNotNull { it.value } + days.mapNotNull { it.running } + listOfNotNull(goal)
        val plot = Plot(size.width, 22.dp.toPx(), size.height - 24.dp.toPx(), days.size, chartRange(values, includeZero = false))
        todayLine(plot, todayIndex)
        goal?.let { goalLine(plot, it, "Goal ${amount(it, unit)}", measurer, label) }

        days.forEachIndexed { i, d ->
            val v = d.value ?: return@forEachIndexed
            val reached = goal == null || v >= goal
            drawCircle(if (reached) ProgressInk.done.copy(alpha = 0.55f) else ProgressInk.guide, 3.5.dp.toPx(), Offset(plot.x(i), plot.y(v)))
        }
        // Running average, broken where a new window starts.
        var prev: Pair<Int, AverageDay>? = null
        var last: Pair<Int, Double>? = null
        days.forEachIndexed { i, d ->
            val r = d.running
            if (r == null) {
                prev = null
                return@forEachIndexed
            }
            val p = prev
            if (p != null && p.second.windowStart == d.windowStart) {
                drawLine(ProgressInk.doneDeep, Offset(plot.x(p.first), plot.y(p.second.running!!)), Offset(plot.x(i), plot.y(r)), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            prev = i to d
            last = i to r
        }
        // The figure above the chart gives the number; the end of the line just gets a ring.
        last?.let { (i, r) ->
            val c = Offset(plot.x(i), plot.y(r))
            drawCircle(ProgressInk.doneDeep, 4.dp.toPx(), c)
            drawCircle(Color.White, 1.5.dp.toPx(), c)
        }
        drawSlotLabels(measurer, axisLabels(dates, todayIndex), 0f, plot.slot, size.height - 18.dp.toPx(), label, todayIndex, strong)
    }
}

/**
 * A limit: the total used so far in each window as a rising line and soft area, against the
 * limit as a dashed line. The line turns amber where it goes over.
 */
@Composable
internal fun LimitChart(
    days: List<LimitDay>,
    todayIndex: Int,
    unit: String,
    description: String,
    modifier: Modifier = Modifier,
    height: Dp = 168.dp
) {
    val measurer = rememberTextMeasurer()
    val label = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strong = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    val dates = days.map { it.date }
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = description }) {
        val top = (days.mapNotNull { it.limit } + days.mapNotNull { it.running }).maxOrNull()?.takeIf { it > 0.0 } ?: 1.0
        val plot = Plot(size.width, 22.dp.toPx(), size.height - 24.dp.toPx(), days.size, 0.0..top * 1.08)
        // Today is the end of the line, so no separate marker.


        // Group consecutive days by window.
        val segments = ArrayList<List<IndexedValue<LimitDay>>>()
        days.withIndex().forEach { iv ->
            val cur = segments.lastOrNull()
            if (iv.value.windowStart == null) return@forEach
            if (cur != null && cur.last().value.windowStart == iv.value.windowStart && cur.last().index == iv.index - 1) {
                segments[segments.lastIndex] = cur + iv
            } else {
                segments += listOf(iv)
            }
        }
        var labelled = false
        segments.forEach { seg ->
            val limit = seg.first().value.limit
            val x0 = seg.first().index * plot.slot
            val x1 = (seg.last().index + 1) * plot.slot
            if (limit != null) {
                val y = plot.y(limit)
                drawLine(ProgressInk.guide, Offset(x0, y), Offset(x1, y), strokeWidth = 1.dp.toPx(), pathEffect = dashed())
                if (!labelled) {
                    val layout = measurer.measure("Limit ${amount(limit, unit)}", label)
                    val ty = (y - layout.size.height - 2.dp.toPx()).coerceAtLeast(0f)
                    drawText(layout, topLeft = Offset(x0, ty))
                    labelled = true
                }
            }
            val known = seg.filter { it.value.running != null }
            if (known.isEmpty()) return@forEach
            val area = Path().apply {
                moveTo(plot.x(known.first().index), plot.bottom)
                known.forEach { lineTo(plot.x(it.index), plot.y(it.value.running!!)) }
                lineTo(plot.x(known.last().index), plot.bottom)
                close()
            }
            drawPath(area, ProgressInk.wash)
            for (k in 1 until known.size) {
                val a = known[k - 1]
                val b = known[k]
                val over = limit != null && b.value.running!! > limit + 1e-9
                drawLine(
                    if (over) ProgressInk.attention else ProgressInk.done,
                    Offset(plot.x(a.index), plot.y(a.value.running!!)),
                    Offset(plot.x(b.index), plot.y(b.value.running!!)),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
            val end = known.last()
            val over = limit != null && end.value.running!! > limit + 1e-9
            val c = Offset(plot.x(end.index), plot.y(end.value.running!!))
            drawCircle(if (over) ProgressInk.attention else ProgressInk.done, 4.5.dp.toPx(), c)
            drawCircle(Color.White, 1.8.dp.toPx(), c)
            if (seg == segments.last() || end.index == todayIndex) valueLabel(amount(end.value.running!!, unit), c, measurer, strong)
        }
        drawSlotLabels(measurer, axisLabels(dates, todayIndex), 0f, plot.slot, size.height - 18.dp.toPx(), label, todayIndex, strong)
    }
}

/**
 * Pace toward an overall total by an end date: the even pace as a dashed diagonal and the
 * actual running total as a line with a soft area under it.
 */
@Composable
internal fun PaceChart(series: PaceSeries, unit: String, description: String, modifier: Modifier = Modifier, height: Dp = 140.dp) {
    val measurer = rememberTextMeasurer()
    val label = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strong = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    Canvas(modifier.fillMaxWidth().height(height).clearAndSetSemantics { contentDescription = description }) {
        val n = series.days.coerceAtLeast(1)
        val top = maxOf(series.total, series.current)
        val plotTop = 20.dp.toPx()
        val plotBottom = size.height - 22.dp.toPx()
        val w = size.width
        fun x(i: Int): Float = if (n <= 1) w else w * (i + 1).toFloat() / n
        fun y(v: Double): Float = (plotBottom - (v / top) * (plotBottom - plotTop)).toFloat()

        // Base line and the even pace from nothing at the start to the total at the end.
        drawLine(ProgressInk.track, Offset(0f, plotBottom), Offset(w, plotBottom), strokeWidth = 1.dp.toPx())
        drawLine(ProgressInk.guide, Offset(0f, plotBottom), Offset(w, y(series.total)), strokeWidth = 1.dp.toPx(), pathEffect = dashed())
        val totalLayout = measurer.measure(amount(series.total, unit), label)
        drawText(totalLayout, topLeft = Offset(w - totalLayout.size.width, (y(series.total) - totalLayout.size.height - 2.dp.toPx()).coerceAtLeast(0f)))

        val cum = series.cumulative
        if (cum.isNotEmpty()) {
            val area = Path().apply {
                moveTo(0f, plotBottom)
                cum.forEachIndexed { i, v -> lineTo(x(i), y(v)) }
                lineTo(x(cum.lastIndex), plotBottom)
                close()
            }
            drawPath(area, ProgressInk.wash)
            val line = Path().apply {
                moveTo(0f, plotBottom)
                cum.forEachIndexed { i, v -> lineTo(x(i), y(v)) }
            }
            drawPath(line, ProgressInk.done, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
            val c = Offset(x(cum.lastIndex), y(cum.last()))
            drawCircle(ProgressInk.done, 4.5.dp.toPx(), c)
            drawCircle(Color.White, 1.8.dp.toPx(), c)
            valueLabel(amount(cum.last(), unit), c, measurer, strong)
        }

        val startLayout = measurer.measure("${series.start.day} ${monthShort(series.start)}", label)
        drawText(startLayout, topLeft = Offset(0f, size.height - startLayout.size.height))
        val endLayout = measurer.measure("${series.end.day} ${monthShort(series.end)}", label)
        drawText(endLayout, topLeft = Offset(w - endLayout.size.width, size.height - endLayout.size.height))
        if (cum.isNotEmpty() && cum.size < n) {
            val tl = measurer.measure("Today", strong)
            val tx = (x(cum.lastIndex) - tl.size.width / 2f)
            if (tx > startLayout.size.width + 8.dp.toPx() && tx + tl.size.width < w - endLayout.size.width - 8.dp.toPx()) {
                drawText(tl, topLeft = Offset(tx, size.height - tl.size.height))
            }
        }
    }
}
