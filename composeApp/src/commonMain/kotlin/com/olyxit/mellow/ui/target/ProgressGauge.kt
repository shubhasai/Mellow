package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.LimitGauge
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.max
import kotlin.math.min

/** A half-circle gauge: [used] of [limit], amber once over. */
internal fun DrawScope.drawGauge(used: Double, limit: Double, strokeRatio: Float) {
    val w = size.width
    val stroke = max(2f * density, w * strokeRatio)
    val r = min(w / 2f, size.height) - stroke / 2f
    val c = Offset(w / 2f, size.height - stroke / 2f)
    val topLeft = Offset(c.x - r, c.y - r)
    val arc = Size(r * 2, r * 2)
    drawArc(ProgressInk.track, 180f, 180f, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    if (limit <= 0.0) return
    val f = (used / limit).toFloat()
    val over = f > 1f + 1e-6f
    val sweep = 180f * f.coerceIn(0f, 1f)
    if (sweep > 0f) {
        drawArc(if (over) ProgressInk.attention else ProgressInk.done, 180f, sweep, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}

@Composable
internal fun Gauge(used: Double, limit: Double, modifier: Modifier = Modifier, width: Dp = 96.dp) {
    Canvas(modifier.size(width = width, height = width / 2 + 4.dp)) { drawGauge(used, limit, strokeRatio = 0.1f) }
}

/**
 * Past windows of a limit as a row of small gauges, oldest first, each labelled with its
 * name and what share of the limit it used.
 */
@Composable
internal fun GaugeRow(gauges: List<LimitGauge>, label: (LimitGauge) -> String, description: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        gauges.forEach { g ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.widthIn(max = 64.dp).fillMaxWidth().aspectRatio(2f), contentAlignment = Alignment.BottomCenter) {
                    Canvas(Modifier.matchParentSize()) { drawGauge(g.used, g.limit, strokeRatio = 0.13f) }
                    val pct = if (g.limit > 0) (g.used / g.limit * 100).toInt() else 0
                    Text(
                        "$pct%",
                        style = MellowTheme.type.label.copy(color = if (g.over) MellowColors.AmberText else MellowColors.Label)
                    )
                }
                Text(
                    label(g),
                    style = if (g.isCurrent) MellowTheme.type.label.copy(color = MellowColors.Ink, fontWeight = FontWeight.SemiBold)
                    else MellowTheme.type.label.copy(color = MellowColors.Muted),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Clip
                )
            }
        }
        // Keep each gauge a sensible size when there are only one or two.
        repeat(max(0, 4 - gauges.size)) { Box(Modifier.weight(1f)) }
    }
}
