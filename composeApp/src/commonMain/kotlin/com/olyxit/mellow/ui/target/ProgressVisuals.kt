package com.olyxit.mellow.ui.target

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.ChartBucket
import com.olyxit.mellow.shared.engine.DayDot
import com.olyxit.mellow.shared.engine.DayMark
import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.FAR_FUTURE
import com.olyxit.mellow.shared.engine.LimitGauge
import com.olyxit.mellow.shared.engine.ProgressGlyph
import com.olyxit.mellow.shared.engine.ProgressKind
import com.olyxit.mellow.shared.engine.ProgressShapes
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.countWord
import com.olyxit.mellow.ui.monthShort
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlin.math.abs
import kotlin.math.floor
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus

/** Everything a progress picture needs about the period on screen. */
internal class ProgressView(
    val target: Target,
    val kind: ProgressKind,
    val period: ProgressPeriod,
    val today: LocalDate,
    /** The day the period is judged at: today inside the period, otherwise its nearest end. */
    val refDate: LocalDate,
    val ev: EvaluationResult,
    val evaluator: TargetEvaluator,
    val buckets: List<ChartBucket>
) {
    val days: List<LocalDate> = period.days()
    val todayIndex: Int = days.indexOf(today)
    val isWeek: Boolean get() = period.kind == ProgressPeriodKind.WEEK
    val phrase: String get() = period.phrase(today)
    val unit: String get() = target.unit
}

/**
 * The picture for a target's progress, chosen by [ProgressView.kind]: dots for ticks, bars and
 * a ring for an amount, a line for readings and averages, a running line and gauges for a
 * limit, a segmented ring for parts, and a pace line for an overall total with an end date.
 */
@Composable
internal fun ProgressPicture(v: ProgressView) {
    when (v.kind) {
        ProgressKind.TICKS -> TicksPicture(v)
        ProgressKind.AMOUNT -> AmountPicture(v)
        ProgressKind.READING -> ReadingPicture(v)
        ProgressKind.AVERAGE -> AveragePicture(v)
        ProgressKind.LIMIT -> LimitPicture(v)
        ProgressKind.PARTS -> PartsPicture(v)
    }
    if (ProgressShapes.hasPace(v.target)) PacePicture(v)
}

private fun nothingLine(v: ProgressView): String =
    if (v.today in v.period) "Nothing logged yet ${v.phrase}." else "Nothing logged ${v.phrase}."

/** A count for prose: whole numbers once it is ten or more, one decimal below that. */
private fun roughly(x: Double): Double = if (abs(x) >= 10) kotlin.math.round(x) else kotlin.math.round(x * 10) / 10

@Composable
private fun Quiet(text: String) {
    Text(text, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
}

// ---------------------------------------------------------------- 1. ticks

@Composable
private fun TicksPicture(v: ProgressView) {
    val dots = ProgressShapes.dayDots(v.evaluator, v.target, v.days, v.today)
    val occ = v.evaluator.occurrenceOn(v.target.id, v.refDate, v.today)
    val goal = occ?.target
    val flexGoal = if (occ != null && occ.flexible && occ.windowEnd != FAR_FUTURE && goal != null && goal >= 2.0 && goal <= 14.0 && goal == floor(goal)) goal.toInt() else null
    val description = ticksDescription(dots, v)
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (flexGoal != null) {
                val done = minOf(flexGoal, (occ?.value ?: 0.0).toInt())
                FlexSlots(flexGoal, done, "$done of $flexGoal ${windowWord(occ!!.windowStart, occ.windowEnd, v.today)}")
            }
            if (v.isWeek) DotsWeek(dots, description) else DotsMonth(dots, description)
            DotLegend(dots)
            if (dots.none { it.mark != DayMark.NOT_DUE && it.mark != DayMark.FUTURE && it.mark != DayMark.PAUSED }) {
                Quiet(if (dots.any { it.mark == DayMark.PAUSED }) "Paused ${v.phrase}." else "Nothing due ${v.phrase}.")
            }
        }
    }
}

private fun ticksDescription(dots: List<DayDot>, v: ProgressView): String {
    val done = dots.count { it.mark == DayMark.DONE }
    val partial = dots.count { it.mark == DayMark.PARTIAL }
    val missed = dots.count { it.mark == DayMark.MISSED }
    val dueToday = dots.any { it.mark == DayMark.DUE }
    val next = dots.firstOrNull { it.mark == DayMark.FUTURE_DUE }
    val parts = ArrayList<String>()
    parts += when (done) {
        0 -> "Nothing done ${v.phrase}"
        1 -> "Done on one day ${v.phrase}"
        else -> "Done on ${countWord(done).lowercase()} days ${v.phrase}"
    }
    if (partial > 0) parts += "partly done on $partial"
    if (missed > 0) parts += "missed on $missed"
    if (dueToday) parts += "due today"
    if (next != null) parts += "next due ${relativeDay(next.date, v.today)}"
    return parts.joinToString(", ") + "."
}

/** A one-line key for the marks that actually appear. */
@Composable
private fun DotLegend(dots: List<DayDot>) {
    val present = dots.map { it.mark }.toSet()
    val keys = buildList {
        if (DayMark.DONE in present || DayMark.PARTIAL in present) add(DayMark.DONE to "Done")
        if (DayMark.DUE in present) add(DayMark.DUE to "Due")
        if (DayMark.MISSED in present) add(DayMark.MISSED to "Missed")
        if (DayMark.FUTURE_DUE in present) add(DayMark.FUTURE_DUE to "Coming up")
        if (DayMark.PAUSED in present) add(DayMark.PAUSED to "Paused")
    }
    if (keys.isEmpty()) return
    Row(Modifier.clearAndSetSemantics { }, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        keys.forEach { (mark, text) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Canvas(Modifier.size(10.dp)) { drawDayDot(DayDot(LocalDate(2000, 1, 1), mark, if (mark == DayMark.DONE) 1 else 0, 1, false)) }
                Text(text, style = MellowTheme.type.label.copy(color = MellowColors.Muted))
            }
        }
    }
}

// ---------------------------------------------------------------- 2. amount

@Composable
private fun AmountPicture(v: ProgressView) {
    val ev = v.ev
    val current = ev.currentValue ?: 0.0
    val goal = ev.targetValue?.takeIf { it > 0.0 }
    val fraction = if (goal == null) 0f else (current / goal).toFloat()
    val when_ = windowWord(ev.windowStart, ev.windowEnd, v.today)
    val past = v.buckets.take(v.days.count { it <= v.today })
    val figureLine = if (goal != null) "of ${amount(goal, v.unit)} $when_" else when_
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PictureWithFigure(
                picture = { GoalRing(fraction, if (goal == null) "–" else "${(fraction * 100).toInt().coerceAtMost(999)}%") },
                figure = amount(current, v.unit),
                line = figureLine
            )
            ProgressBarChart(
                buckets = v.buckets,
                futureFrom = v.days.count { it <= v.today },
                labelEvery = if (v.isWeek) 1 else 7,
                description = amountDescription(v, past),
                highlightIndex = v.todayIndex
            )
            val perDayGoal = v.buckets.firstNotNullOfOrNull { it.targetLine }
            if (past.all { it.value == 0.0 }) Quiet(nothingLine(v))
            else if (perDayGoal != null) Quiet("The dashed line is the goal of ${amount(perDayGoal, v.unit)} a day.")
        }
    }
}

private fun amountDescription(v: ProgressView, past: List<ChartBucket>): String {
    val logged = past.filter { it.value != 0.0 }
    if (logged.isEmpty()) return "Nothing logged ${v.phrase}."
    val goal = past.firstNotNullOfOrNull { it.targetLine }
    val total = logged.sumOf { it.value }
    val reached = if (goal != null) ", reached the goal on ${logged.count { it.value >= goal }} of ${past.size} days" else ""
    return "${amount(total, v.unit)} ${v.phrase}$reached. Highest ${amount(logged.maxOf { it.value }, v.unit)}."
}

// ---------------------------------------------------------------- 3. readings

@Composable
private fun ReadingPicture(v: ProgressView) {
    val s = ProgressShapes.readingSeries(v.evaluator, v.target, v.period.start, v.period.end)
    val latest = s.latest
    val first = s.first
    val goal = s.goal
    val lines = ArrayList<String>()
    if (latest != null && first != null && first.date < latest.date) {
        val diff = latest.value - first.value
        lines += when {
            abs(diff) < 1e-9 -> "No change since ${shortDate(first.date)}"
            diff < 0 -> "Down ${amount(-diff, v.unit)} since ${shortDate(first.date)}"
            else -> "Up ${amount(diff, v.unit)} since ${shortDate(first.date)}"
        }
    }
    if (latest != null && goal != null) {
        val toGo = if (v.target.trackingMode == TrackingMode.REACH_DOWN_TO) latest.value - goal else goal - latest.value
        lines += if (toGo <= 1e-9) "Goal reached" else "${amount(toGo, v.unit)} to go"
    }
    val description = buildString {
        if (latest == null) append("No readings yet.") else append("Latest reading ${amount(latest.value, v.unit)} on ${shortDate(latest.date)}. ")
        if (lines.isNotEmpty()) append(lines.joinToString(". ") + ". ")
        append("${countWord(s.points.size)} ${if (s.points.size == 1) "reading" else "readings"} ${v.phrase}.")
    }
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            FigureBlock(
                figure = latest?.let { amount(it.value, v.unit) } ?: "No readings yet",
                line = lines.joinToString(" · ").ifEmpty { null }
            )
            ReadingChart(s, v.days, v.todayIndex, v.unit, description)
            when {
                latest == null -> Quiet("The line starts with the first reading.")
                s.points.isEmpty() -> Quiet("No new reading ${v.phrase}. The last was on ${shortDate(latest.date)}.")
            }
        }
    }
}

// ---------------------------------------------------------------- 4. average

@Composable
private fun AveragePicture(v: ProgressView) {
    val days = ProgressShapes.averageSeries(v.evaluator, v.target, v.days, v.today)
    val goal = v.target.targetValue
    val avg = v.ev.currentValue
    val when_ = windowWord(v.ev.windowStart, v.ev.windowEnd, v.today)
    val logged = days.count { it.value != null }
    val description = buildString {
        append(if (avg != null) "Average ${amount(avg, v.unit)} $when_" else "No average yet $when_")
        if (goal != null) append(", goal ${amount(goal, v.unit)}")
        append(". ${countWord(logged)} ${if (logged == 1) "day" else "days"} with entries ${v.phrase}.")
    }
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            FigureBlock(
                figure = avg?.let { amount(it, v.unit) } ?: "No average yet",
                line = buildString {
                    append(if (avg != null) "average $when_" else when_)
                    if (goal != null) append(" · goal ${amount(goal, v.unit)}")
                }.replaceFirstChar { it.uppercase() }
            )
            AverageChart(days, goal, v.todayIndex, v.unit, description)
            if (logged == 0) Quiet("Nothing logged ${v.phrase}. Days without entries do not count as zero.")
            else Quiet("Dots are single days; the line is the running average.")
        }
    }
}

// ---------------------------------------------------------------- 5. limit

@Composable
private fun LimitPicture(v: ProgressView) {
    val occ = v.evaluator.occurrenceOn(v.target.id, v.refDate, v.today)
    val used = occ?.value ?: 0.0
    val limit = occ?.target ?: v.target.targetValue ?: 0.0
    val left = limit - used
    val when_ = if (occ != null) windowWord(occ.windowStart, occ.windowEnd, v.today) else v.phrase
    val oneDayWindows = occ != null && occ.windowStart == occ.windowEnd
    val figure = if (left < -1e-9) "Over by ${amount(-left, v.unit)}" else "${amount(left, v.unit)} left"
    val line = "${amount(used, v.unit)} of ${amount(limit, v.unit)} $when_"
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PictureWithFigure(picture = { Gauge(used, limit) }, figure = figure, line = line)
            if (oneDayWindows && v.isWeek) {
                // A daily limit: each day is its own small gauge.
                val gauges = v.days.mapNotNull { d ->
                    val o = v.evaluator.occurrenceOn(v.target.id, d, v.today) ?: return@mapNotNull null
                    if (d > v.today) return@mapNotNull null
                    LimitGauge(d, d, o.value ?: 0.0, o.target ?: limit, d == v.today)
                }
                if (gauges.isEmpty()) Quiet(nothingLine(v))
                else GaugeRow(gauges, { weekdayShort(it.windowStart) }, gaugeDescription(gauges, v.unit) { weekdayShort(it.windowStart) })
            } else if (oneDayWindows) {
                ProgressBarChart(
                    buckets = v.buckets,
                    futureFrom = v.days.count { it <= v.today },
                    labelEvery = 7,
                    description = "$line.",
                    highlightIndex = v.todayIndex
                )
            } else {
                val series = ProgressShapes.limitSeries(v.evaluator, v.target, v.days, v.today)
                LimitChart(series, v.todayIndex, v.unit, "$figure. $line.")
                if (series.all { (it.running ?: 0.0) == 0.0 }) Quiet(nothingLine(v))
            }
        }
    }
    val history = ProgressShapes.limitHistory(v.evaluator, v.target, v.refDate, count = 6)
    if (history.size > 1 && !oneDayWindows) {
        Well {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Used of the limit, recent ${historyNoun(history.first())}", style = MellowTheme.type.label)
                GaugeRow(history, ::gaugeLabel, gaugeDescription(history, v.unit, ::gaugeLabel))
            }
        }
    }
}

private fun historyNoun(g: LimitGauge): String {
    val len = g.windowStart.daysUntil(g.windowEnd) + 1
    return when {
        len == 7 -> "weeks"
        g.windowStart.day == 1 && len >= 28 -> "months"
        else -> "periods"
    }
}

private fun gaugeLabel(g: LimitGauge): String {
    val len = g.windowStart.daysUntil(g.windowEnd) + 1
    return when {
        len == 1 -> weekdayShort(g.windowStart)
        g.windowStart.day == 1 && len >= 28 -> monthShort(g.windowStart)
        else -> "${g.windowStart.day} ${monthShort(g.windowStart)}"
    }
}

private fun gaugeDescription(gauges: List<LimitGauge>, unit: String, label: (LimitGauge) -> String): String =
    gauges.joinToString("; ") { g ->
        "${label(g)}: ${amount(g.used, unit)} of ${amount(g.limit, unit)}${if (g.over) ", over" else ""}"
    } + "."

// ---------------------------------------------------------------- 6. parts

@Composable
private fun PartsPicture(v: ProgressView) {
    val parts = ProgressShapes.parts(v.evaluator, v.target, v.refDate, v.today)
    val segments = parts.map { p -> if (p.due == 0) null else minOf(1.0, p.done.toDouble() / p.due) }
    val due = parts.count { it.due > 0 }
    val complete = parts.count { it.complete }
    val when_ = windowWord(v.ev.windowStart, v.ev.windowEnd, v.today)
    val perDay = ProgressShapes.partsPerDay(v.evaluator, v.target, v.days, v.today)
    val columns = perDay.map { StackColumn(done = it.done, open = (it.due - it.done).coerceAtLeast(0), future = it.date > v.today) }
    val finished = perDay.sumOf { it.done }
    val ringDescription = "$complete of $due ${if (due == 1) "part" else "parts"} done $when_. " +
        parts.joinToString("; ") { p ->
            "${p.target.title}: " + when {
                p.due == 0 -> "not due"
                p.complete -> "done"
                p.due > 1 -> "${p.done} of ${p.due}"
                else -> "not done yet"
            }
        } + "."
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(
                Modifier.clearAndSetSemantics { contentDescription = ringDescription },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                SegmentedRing(segments, if (due == 0) "–" else "$complete/$due")
                FigureBlock(
                    figure = if (due == 0) "Nothing due" else "$complete of $due",
                    line = if (due == 0) when_.replaceFirstChar { it.uppercase() } else "${if (due == 1) "part" else "parts"} done $when_",
                    modifier = Modifier.weight(1f)
                )
            }
            StackStrip(
                columns,
                axisLabels(v.days, v.todayIndex),
                v.todayIndex,
                "Parts finished ${v.phrase}: $finished. " + perDay.filter { it.done > 0 }.joinToString("; ") { "${weekdayShort(it.date)} ${it.date.day}: ${it.done}" }
            )
            Quiet(
                if (finished == 0 && columns.all { it.open == 0 }) "Nothing due or finished ${v.phrase}."
                else "Each column is a day: filled for a part finished, a ring for one due and not done."
            )
        }
    }
}

// ---------------------------------------------------------------- 7. pace

@Composable
private fun PacePicture(v: ProgressView) {
    val pace = ProgressShapes.paceSeries(v.evaluator, v.target, v.today) ?: return
    val diff = pace.current - pace.expected
    val paceLine = when {
        v.today < pace.start -> "Starts ${shortDate(pace.start)}"
        abs(diff) < 0.5 -> "Right on an even pace"
        diff > 0 -> "${amount(roughly(diff), v.unit)} ahead of an even pace"
        else -> "${amount(roughly(-diff), v.unit)} behind an even pace"
    }
    val figure = "${pace.current.pretty()} of ${amount(pace.total, v.unit)}"
    val endText = "by ${shortDate(pace.end)}"
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Overall", style = MellowTheme.type.label)
            FigureBlock(figure, "$endText · $paceLine")
            PaceChart(pace, v.unit, "$figure $endText. $paceLine. Even pace would be ${amount(roughly(pace.expected), v.unit)} by now.")
        }
    }
}

// ---------------------------------------------------------------- words

/** "today", "this week", "this month", "so far", "that week", "on 12 Nov". */
internal fun windowWord(start: LocalDate, end: LocalDate, today: LocalDate): String {
    val current = today in start..end
    if (end == FAR_FUTURE) return "so far"
    val len = start.daysUntil(end) + 1
    return when {
        len == 1 -> if (current) "today" else "on ${shortDate(start)}"
        len == 7 && start.dayOfWeek.ordinal == 0 -> if (current) "this week" else "that week"
        start.day == 1 && end.plus(1, DateTimeUnit.DAY).day == 1 -> if (current) "this month" else "in ${progressMonthName(start)}"
        else -> if (current) "so far, to ${shortDate(end)}" else "${shortDate(start)} to ${shortDate(end)}"
    }
}

internal fun shortDate(d: LocalDate): String = "${d.day} ${monthShort(d)}"

// ---------------------------------------------------------------- glyphs

/** The small picture at the start of a progress row, matching the target's kind. */
@Composable
internal fun ProgressGlyphView(glyph: ProgressGlyph, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 60.dp, height = 36.dp)) {
        val w = size.width
        val h = size.height
        when (glyph) {
            is ProgressGlyph.Ring -> {
                val d = h
                translate(left = (w - d) / 2f) {
                    drawContextSquare(d) { drawGoalRing(glyph.fraction.toFloat(), glyph.reached, strokeRatio = 0.14f) }
                }
            }
            is ProgressGlyph.Segments -> {
                val d = h
                translate(left = (w - d) / 2f) {
                    drawContextSquare(d) { drawSegments(glyph.parts, strokeRatio = 0.15f) }
                }
            }
            is ProgressGlyph.Gauge -> {
                translate(top = h * 0.2f) {
                    drawContextRect(w, h * 0.62f) { drawGauge(glyph.used, glyph.limit, strokeRatio = 0.11f) }
                }
            }
            is ProgressGlyph.Dots -> {
                val n = glyph.dots.size.coerceAtLeast(1)
                val slot = w / n
                val r = minOf(slot * 0.4f, 3.8f * density)
                glyph.dots.forEachIndexed { i, dot ->
                    val c = Offset(i * slot + slot / 2f, h / 2f)
                    when (dot.mark) {
                        DayMark.DONE -> drawCircle(ProgressInk.done, r, c)
                        DayMark.PARTIAL -> drawCircle(ProgressInk.partial, r, c)
                        DayMark.DUE -> drawCircle(ProgressInk.done, r - 0.6f * density, c, style = Stroke(1.2f * density))
                        DayMark.MISSED -> drawCircle(ProgressInk.guide, r - 0.6f * density, c, style = Stroke(1.2f * density))
                        DayMark.FUTURE_DUE -> drawCircle(ProgressInk.guide, r - 0.6f * density, c, style = Stroke(1f * density))
                        DayMark.OPEN -> drawCircle(ProgressInk.wash, r, c)
                        else -> drawCircle(ProgressInk.track, r * 0.6f, c)
                    }
                    if (dot.isToday) drawCircle(MellowColors.Ink, 1.2f * density, Offset(c.x, h / 2f + r + 4f * density))
                }
            }
            is ProgressGlyph.Spark -> {
                val values = glyph.values
                val all = values + listOfNotNull(glyph.goal)
                if (all.isEmpty()) {
                    drawLine(ProgressInk.track, Offset(0f, h / 2f), Offset(w, h / 2f), strokeWidth = 1.5f * density)
                    return@Canvas
                }
                val range = chartRange(all, includeZero = false)
                val span = (range.endInclusive - range.start).takeIf { it > 1e-9 } ?: 1.0
                val pad = 4f * density
                fun y(v: Double) = (h - pad - ((v - range.start) / span) * (h - 2 * pad)).toFloat()
                glyph.goal?.let { g ->
                    drawLine(ProgressInk.guide, Offset(0f, y(g)), Offset(w, y(g)), strokeWidth = 1f * density, pathEffect = dashed())
                }
                if (values.size == 1) {
                    drawCircle(ProgressInk.done, 3f * density, Offset(w - pad, y(values[0])))
                } else if (values.size > 1) {
                    val step = (w - 2 * pad) / (values.size - 1)
                    val path = Path()
                    values.forEachIndexed { i, v -> if (i == 0) path.moveTo(pad, y(v)) else path.lineTo(pad + i * step, y(v)) }
                    drawPath(path, ProgressInk.done, style = Stroke(1.6f * density, cap = StrokeCap.Round))
                    drawCircle(ProgressInk.done, 2.6f * density, Offset(pad + values.lastIndex * step, y(values.last())))
                }
            }
        }
    }
}

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.drawContextSquare(
    d: Float,
    crossinline block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit
) = drawContextRect(d, d, block)

private inline fun androidx.compose.ui.graphics.drawscope.DrawScope.drawContextRect(
    w: Float,
    h: Float,
    crossinline block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit
) {
    val dx = size.width - w
    val dy = size.height - h
    inset(left = 0f, top = 0f, right = dx.coerceAtLeast(0f), bottom = dy.coerceAtLeast(0f)) { block() }
}

/** A text equivalent of a glyph, for the row's description. */
internal fun glyphDescription(glyph: ProgressGlyph): String = when (glyph) {
    is ProgressGlyph.Ring -> "${(glyph.fraction * 100).toInt()} percent of the goal"
    is ProgressGlyph.Segments -> "${glyph.parts.count { it != null && it >= 1.0 }} of ${glyph.parts.count { it != null }} parts done"
    is ProgressGlyph.Gauge -> if (glyph.limit > 0) "${(glyph.used / glyph.limit * 100).toInt()} percent of the limit used" else ""
    is ProgressGlyph.Dots -> "done on ${glyph.dots.count { it.mark == DayMark.DONE }} days this week"
    is ProgressGlyph.Spark -> if (glyph.values.isEmpty()) "no entries yet" else "latest ${glyph.values.last().pretty()}"
}
