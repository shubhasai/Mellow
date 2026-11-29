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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.ChartBucket
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.max
import kotlin.math.min

/**
 * Bars for one value per bucket, drawn on a Canvas.
 *
 * Sage bars; amber when the bucket is EXCEEDED; buckets from [futureFrom] on are drawn as a
 * muted stub. A hairline marks the per-day goal when the buckets carry a target line. Labels
 * sit under the bars; [labelEvery] shows only every n-th one (plus the last), for a month.
 */
@Composable
fun ProgressBarChart(
    buckets: List<ChartBucket>,
    modifier: Modifier = Modifier,
    futureFrom: Int = buckets.size,
    labelEvery: Int = 1,
    height: Dp = 148.dp,
    description: String? = null
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = MellowTheme.type.label.copy(color = MellowColors.Muted)
    val goal = buckets.firstNotNullOfOrNull { it.targetLine }
    val peak = max(buckets.maxOfOrNull { it.value } ?: 0.0, goal ?: 0.0).let { if (it <= 0.0) 1.0 else it * 1.08 }

    Canvas(
        modifier
            .fillMaxWidth()
            .height(height)
            .semantics { if (description != null) contentDescription = description }
    ) {
        if (buckets.isEmpty()) return@Canvas
        val labelArea = 22.dp.toPx()
        val chartHeight = size.height - labelArea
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
            val h = if (value <= 0.0) stub else max(stub, (value / peak * chartHeight).toFloat())
            val color = when {
                future || value <= 0.0 -> MellowColors.Hairline
                b.status == PeriodStatus.EXCEEDED -> MellowColors.Amber
                else -> MellowColors.Sage
            }
            drawRoundRect(
                color = color,
                topLeft = Offset(x, chartHeight - h),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(radius, radius)
            )

            val showLabel = labelEvery <= 1 || i % labelEvery == 0 || (i == n - 1 && i % labelEvery >= 3)
            if (showLabel) {
                val layout = measurer.measure(b.label, labelStyle)
                val lx = (i * slot + slot / 2f - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
                drawText(layout, topLeft = Offset(lx, chartHeight + 6.dp.toPx()))
            }
        }

        if (goal != null && goal > 0.0) {
            val y = chartHeight - (goal / peak * chartHeight).toFloat()
            drawLine(
                color = MellowColors.Muted.copy(alpha = 0.55f),
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx()
            )
        }
    }
}
