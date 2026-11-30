package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.ChartBucket
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.max
import kotlin.math.min

/**
 * Bars for one value per bucket, drawn on a Canvas: for a number that adds up toward a goal.
 *
 * With a per-day goal, bars that reached it are sage and the rest a lighter sage, and the goal
 * is a dashed line labelled [goalLabel]. Amber when the bucket is EXCEEDED; buckets from
 * [futureFrom] on are a muted stub. [highlightIndex] (today) gets a strong label. Labels sit
 * under the bars; [labelEvery] shows only every n-th one, for a month.
 */
@Composable
fun ProgressBarChart(
    buckets: List<ChartBucket>,
    modifier: Modifier = Modifier,
    futureFrom: Int = buckets.size,
    labelEvery: Int = 1,
    height: Dp = 148.dp,
    description: String? = null,
    highlightIndex: Int = -1,
    goalLabel: String? = null
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val strongStyle = MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
    val goal = buckets.firstNotNullOfOrNull { it.targetLine }?.takeIf { it > 0.0 }
    val peak = max(buckets.maxOfOrNull { it.value } ?: 0.0, goal ?: 0.0).let { if (it <= 0.0) 1.0 else it * 1.08 }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { if (description != null) contentDescription = description }
    ) {
        if (buckets.isEmpty()) return@Canvas
        val labelArea = 22.dp.toPx()
        val topArea = if (goal != null && goalLabel != null) 16.dp.toPx() else 0f
        val chartHeight = size.height - labelArea
        val usable = chartHeight - topArea
        val n = buckets.size
        val slot = size.width / n
        val gap = if (n > 10) 2.dp.toPx() else 10.dp.toPx()
        val barWidth = max(1f, slot - gap)
        val radius = min(barWidth / 2f, 6.dp.toPx())
        val stub = 3.dp.toPx()

        buckets.forEachIndexed { i, b ->
            val x = i * slot + (slot - barWidth) / 2f
            val future = i >= futureFrom
            val value = if (future) 0.0 else b.value.coerceAtLeast(0.0)
            val h = if (value <= 0.0) stub else max(stub, (value / peak * usable).toFloat())
            val color = when {
                future || value <= 0.0 -> ProgressInk.track
                b.status == PeriodStatus.EXCEEDED -> MellowColors.Amber
                goal != null && value + 1e-9 < goal -> ProgressInk.partial
                else -> MellowColors.Sage
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, chartHeight - h),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(radius, radius)
            )

            val nearToday = highlightIndex >= 0 && i != highlightIndex && kotlin.math.abs(i - highlightIndex) <= 2
            val showLabel = labelEvery <= 1 || i == highlightIndex || (i % labelEvery == 0 && !nearToday)
            if (showLabel) {
                val layout = measurer.measure(b.label, if (i == highlightIndex) strongStyle else labelStyle)
                val lx = (i * slot + slot / 2f - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
                drawText(layout, topLeft = Offset(lx, chartHeight + 6.dp.toPx()))
            }
        }

        if (goal != null) {
            val y = chartHeight - (goal / peak * usable).toFloat()
            drawLine(
                color = ProgressInk.guide,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx(),
                pathEffect = dashed()
            )
            if (goalLabel != null) {
                val layout = measurer.measure(goalLabel, labelStyle)
                drawText(layout, topLeft = Offset(size.width - layout.size.width, (y - layout.size.height - 2.dp.toPx()).coerceAtLeast(0f)))
            }
        }
    }
}
