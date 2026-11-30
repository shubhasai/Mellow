package com.olyxit.mellow.ui.target

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import com.olyxit.mellow.ui.theme.MellowColors
import kotlinx.datetime.LocalDate

// Small drawing helpers shared by the progress pictures (dots, lines, rings, gauges).

/** The colours every progress picture uses, so they read as one family. */
internal object ProgressInk {
    /** Done, on track. */
    val done: Color get() = MellowColors.Sage
    val doneDeep: Color get() = MellowColors.SageDeep
    /** Progress that has not reached its goal yet. */
    val partial: Color get() = MellowColors.Sage.copy(alpha = 0.42f)
    val wash: Color get() = MellowColors.Sage.copy(alpha = 0.14f)
    /** Needs attention: over a limit, missed. */
    val attention: Color get() = MellowColors.Amber
    /** Tracks, not due, days to come. Hairline alone disappears on the glass, so a sage tint. */
    val track: Color get() = MellowColors.SageDeep.copy(alpha = 0.16f)
    /** Lighter still: days to come, paused, parts not due. */
    val trackSoft: Color get() = MellowColors.SageDeep.copy(alpha = 0.09f)
        val guide: Color get() = MellowColors.Muted.copy(alpha = 0.6f)
}

internal fun DrawScope.dashed(): PathEffect = PathEffect.dashPathEffect(floatArrayOf(4.5f * density, 4f * density), 0f)

/**
 * Labels under evenly spaced slots: every day for a week; for a month every seventh day plus
 * today, dropping a regular label that would crowd today's.
 */
internal fun axisLabels(days: List<LocalDate>, todayIndex: Int = -1): List<String?> =
    if (days.size <= 7) days.map { weekdayShort(it) }
    else days.mapIndexed { i, d ->
        val regular = i % 7 == 0 && (todayIndex < 0 || i == todayIndex || kotlin.math.abs(i - todayIndex) > 2)
        if (regular || i == todayIndex) d.day.toString() else null
    }

internal fun weekdayShort(d: LocalDate): String = d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

internal fun weekdayLetter(d: LocalDate): String = d.dayOfWeek.name.take(1)

/** Draws [labels] centred under slots of width [slot], starting at [left], with their top at [top]. */
internal fun DrawScope.drawSlotLabels(
    measurer: TextMeasurer,
    labels: List<String?>,
    left: Float,
    slot: Float,
    top: Float,
    style: TextStyle,
    strongIndex: Int = -1,
    strongStyle: TextStyle = style
) {
    labels.forEachIndexed { i, label ->
        if (label == null) return@forEachIndexed
        val layout = measurer.measure(label, if (i == strongIndex) strongStyle else style)
        val x = (left + i * slot + slot / 2f - layout.size.width / 2f).coerceIn(0f, size.width - layout.size.width)
        drawText(layout, topLeft = Offset(x, top))
    }
}

/** A value range for a chart with a little air above and below, never zero-height. */
internal fun chartRange(values: List<Double>, includeZero: Boolean): ClosedFloatingPointRange<Double> {
    if (values.isEmpty()) return 0.0..1.0
    var lo = values.min()
    var hi = values.max()
    if (includeZero) lo = minOf(lo, 0.0)
    if (hi - lo < 1e-9) {
        val pad = if (hi == 0.0) 1.0 else kotlin.math.abs(hi) * 0.05
        return (lo - pad).let { if (includeZero) maxOf(0.0, it) else it }..(hi + pad)
    }
    val pad = (hi - lo) * 0.14
    val bottom = if (includeZero && lo >= 0.0) 0.0 else lo - pad
    return bottom..(hi + pad)
}
