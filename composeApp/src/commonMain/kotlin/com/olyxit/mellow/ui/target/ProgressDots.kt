package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.DayDot
import com.olyxit.mellow.shared.engine.DayMark
import com.olyxit.mellow.shared.engine.ProgressShapes
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.min

/**
 * Something ticked off, as a calendar of dots: filled = done, sage ring = due today, grey
 * ring = was due and not done, a faint disc = nothing due, a struck disc = paused. A day with several
 * slots is a ring of that many segments. Today has a mark under it.
 */
@Composable
internal fun DotsWeek(dots: List<DayDot>, description: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        dots.forEach { dot ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    weekdayShort(dot.date),
                    style = if (dot.isToday) MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
                    else MellowTheme.type.label.copy(color = MellowColors.Muted)
                )
                DayDotCell(dot, Modifier.widthIn(max = 44.dp).fillMaxWidth().aspectRatio(1f))
                TodayMark(dot.isToday)
            }
        }
    }
}

@Composable
internal fun DotsMonth(dots: List<DayDot>, description: String, modifier: Modifier = Modifier) {
    val grid = ProgressShapes.monthGrid(dots)
    Column(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(Modifier.fillMaxWidth()) {
            listOf("M", "T", "W", "T", "F", "S", "S").forEach {
                Text(it, style = MellowTheme.type.label.copy(color = MellowColors.Muted), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
            }
        }
        grid.forEach { week ->
            Row(Modifier.fillMaxWidth()) {
                week.forEach { dot ->
                    Box(Modifier.weight(1f).padding(vertical = 2.dp), contentAlignment = Alignment.Center) {
                        if (dot != null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                DayDotCell(dot, Modifier.widthIn(max = 34.dp).fillMaxWidth().aspectRatio(1f), showNumber = true)
                                TodayMark(dot.isToday, small = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TodayMark(isToday: Boolean, small: Boolean = false) {
    Canvas(Modifier.size(width = 14.dp, height = if (small) 4.dp else 5.dp)) {
        if (isToday) {
            drawRoundRect(
                color = MellowColors.Ink,
                size = Size(size.width, size.height * 0.7f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height, size.height)
            )
        }
    }
}

/** One day's dot, with the day of the month inside it when [showNumber]. */
@Composable
private fun DayDotCell(dot: DayDot, modifier: Modifier, showNumber: Boolean = true) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) { drawDayDot(dot) }
        if (showNumber) {
            val color = when (dot.mark) {
                DayMark.DONE -> MellowColors.Cream
                DayMark.DUE, DayMark.PARTIAL, DayMark.MISSED -> MellowColors.Ink
                DayMark.OPEN -> MellowColors.Label
                else -> MellowColors.Muted
            }
            Text(
                dot.date.day.toString(),
                style = MellowTheme.type.label.copy(color = color, fontWeight = if (dot.isToday) FontWeight.SemiBold else FontWeight.Medium)
            )
        }
    }
}

internal fun DrawScope.drawDayDot(dot: DayDot) {
    val r = min(size.width, size.height) / 2f * 0.92f
    val c = Offset(size.width / 2f, size.height / 2f)
    val stroke = maxOf(1.5f * density, r * 0.11f)
    val ringR = r - stroke / 2f
    when (dot.mark) {
        DayMark.DONE -> {
            drawCircle(ProgressInk.done, r, c)
        }
        DayMark.PARTIAL -> {
            drawCircle(ProgressInk.wash, ringR, c)
            drawSlotRing(c, ringR, stroke, dot.slots, dot.done, ProgressInk.done, ProgressInk.track)
        }
        DayMark.DUE -> {
            if (dot.slots > 1) drawSlotRing(c, ringR, stroke, dot.slots, dot.done, ProgressInk.done, ProgressInk.done.copy(alpha = 0.55f))
            else drawCircle(ProgressInk.done, ringR, c, style = Stroke(stroke))
        }
        DayMark.MISSED -> {
            // A day that went by without it: a quiet ring, no alarm.
            if (dot.slots > 1) drawSlotRing(c, ringR, stroke, dot.slots, dot.done, ProgressInk.done, ProgressInk.guide)
            else drawCircle(ProgressInk.guide, ringR, c, style = Stroke(stroke))
        }
        DayMark.FUTURE_DUE -> {
            if (dot.slots > 1) drawSlotRing(c, ringR, stroke * 0.8f, dot.slots, 0, ProgressInk.done, ProgressInk.track)
            else drawCircle(ProgressInk.guide, ringR, c, style = Stroke(stroke * 0.7f, pathEffect = dashed()))
        }
        DayMark.OPEN -> drawCircle(ProgressInk.wash, r, c)
        DayMark.NOT_DUE, DayMark.FUTURE -> drawCircle(if (dot.mark == DayMark.FUTURE) ProgressInk.trackSoft else ProgressInk.track, r * 0.78f, c)
        DayMark.PAUSED -> {
            drawCircle(ProgressInk.trackSoft, r, c)
            drawLine(ProgressInk.guide, Offset(c.x - r * 0.75f, c.y + r * 0.75f), Offset(c.x + r * 0.75f, c.y - r * 0.75f), strokeWidth = 1.2f * density)
        }
    }
}

/** A ring cut into [slots] segments, the first [done] in [doneColor]. */
internal fun DrawScope.drawSlotRing(
    center: Offset,
    radius: Float,
    stroke: Float,
    slots: Int,
    done: Int,
    doneColor: androidx.compose.ui.graphics.Color,
    restColor: androidx.compose.ui.graphics.Color
) {
    val n = slots.coerceAtLeast(1)
    val gap = if (n == 1) 0f else 14f
    val sweep = 360f / n - gap
    val topLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2, radius * 2)
    for (i in 0 until n) {
        drawArc(
            color = if (i < done) doneColor else restColor,
            startAngle = -90f + gap / 2f + i * 360f / n,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        )
    }
}

/**
 * A flexible "N times" goal: N slots, the done ones filled, with the count beside them.
 */
@Composable
internal fun FlexSlots(goal: Int, done: Int, caption: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = caption },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Canvas(Modifier.weight(1f).height(10.dp)) {
            val n = goal.coerceAtLeast(1)
            val gap = 6.dp.toPx()
            val w = (size.width - gap * (n - 1)) / n
            for (i in 0 until n) {
                drawRoundRect(
                    color = if (i < done) ProgressInk.done else ProgressInk.track,
                    topLeft = Offset(i * (w + gap), 0f),
                    size = Size(w, size.height),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(size.height / 2f, size.height / 2f)
                )
            }
        }
        Text(caption, style = MellowTheme.type.body.copy(color = MellowColors.Label))
    }
}
