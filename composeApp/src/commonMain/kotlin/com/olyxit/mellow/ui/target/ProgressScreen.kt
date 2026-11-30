package com.olyxit.mellow.ui.target

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.engine.ChartBucket
import com.olyxit.mellow.shared.engine.ChartBuilder
import com.olyxit.mellow.shared.engine.ChartGranularity
import com.olyxit.mellow.shared.engine.DayTally
import com.olyxit.mellow.shared.engine.ProgressGlyph
import com.olyxit.mellow.shared.engine.ProgressKind
import com.olyxit.mellow.shared.engine.ProgressShapes
import com.olyxit.mellow.shared.engine.EvaluationResult
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.components.AdaptiveGrid
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.TwoPane
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.ProgressLine
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.countWord
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.pretty
import com.olyxit.mellow.ui.progressText
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.datetime.LocalDate

@Composable
fun TargetProgressScreen(targetId: String) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val target = evaluator.target(targetId) ?: return ProgressMissingTarget()
    val today = app.today()
    var period by remember(targetId) { mutableStateOf(ProgressPeriod(ProgressPeriodKind.WEEK, today)) }

    val days = period.days()
    val futureFrom = days.indexOfFirst { it > today }.let { if (it < 0) days.size else it }
    val granularity = if (period.kind == ProgressPeriodKind.WEEK) ChartGranularity.WEEK_BY_DAY else ChartGranularity.MONTH_BY_DAY
    val countsChildren = progressCountsChildren(target, evaluator)
    val raw = ChartBuilder.build(evaluator, targetId, granularity, period.anchor, today, app.timeZone)
    val buckets = if (countsChildren) childActivityBuckets(raw, days, target, evaluator) else raw
    val refDate = when {
        period.start > today -> period.start
        period.end < today -> period.end
        else -> today
    }
    val ev = evaluator.evaluate(targetId, refDate, today)
    val headline = progressHeadline(target, buckets, futureFrom, period, today, ev, countsChildren)
    val children = evaluator.childrenOf(targetId).filter { it.status != TargetStatus.ARCHIVED }.sortedBy { it.sortOrder }

    val kind = ProgressShapes.kindOf(target, evaluator)
    val view = ProgressView(target, kind, period, today, refDate, ev, evaluator, raw)
    val glyphWeek = ProgressPeriod(ProgressPeriodKind.WEEK, refDate).days()

    SceneSheetScaffold(sceneFor(target, evaluator), miloTargetId = targetId) {
        SheetHeader(title = headline, kicker = progressKicker(target, evaluator, "progress"))
        // On a wide panel the picture sits on the left and the facts and parts on the right.
        TwoPane(
            startWeight = 1.15f,
            endWeight = 0.85f,
            start = {
                ProgressPeriodBar(period, today, onChange = { period = it })
                ProgressPicture(view)
            },
            end = {
                ProgressFacts(
                    target, ev, evaluator, buckets, futureFrom, refDate == today,
                    showOverall = !ProgressShapes.hasPace(target),
                    pictureShowsPeriod = kind != ProgressKind.TICKS
                )

                if (children.isNotEmpty()) {
                    SectionLabel("Parts")
                    Column {
                        children.forEach { child ->
                            val childEv = evaluator.evaluate(child.id, refDate, today)
                            ProgressTargetRow(
                                title = child.title,
                                line = progressStateLine(child, childEv),
                                glyph = ProgressShapes.glyph(evaluator, child, today, glyphWeek, ref = refDate),
                                onClick = { nav.push(Route.TargetProgress(child.id)) }
                            )
                        }
                    }
                }

                LinkRow {
                    TextLink("See the log", onClick = { nav.push(Route.TargetLog(targetId)) })
                    TextLink("Notes", onClick = { nav.push(Route.TargetNotes(targetId)) })
                }
            }
        )
    }
}

@Composable
fun ProgressOverviewScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val evaluator = app.evaluator
    val today = app.today()
    val tops = app.targets.filter { it.parentId == null && it.status == TargetStatus.ACTIVE && it.archivedAt == null }
    val rows = tops.map { progressWeekRow(it, evaluator, today) }
    // Quiet rows (nothing due this week) go last; otherwise keep the user's order.
    val ordered = rows.sortedBy { if (it.state == ProgressWeekState.QUIET) 1 else 0 }
    val week = ProgressPeriod(ProgressPeriodKind.WEEK, today)
    val weekDays = week.days()

    SceneSheetScaffold(sceneFor(null, evaluator)) {
        SheetHeader(
            title = progressWeekHeadline(rows),
            kicker = "Progress",
            subtitle = week.label(today)
        )
        if (rows.isEmpty()) {
            Text("Once you add a task, how it is going shows up here.", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        } else {
            WeekAcrossTasks(ProgressShapes.dayTally(evaluator, tops, weekDays, today), weekDays, today)
        }
        // Two columns of tasks on a wide panel.
        AdaptiveGrid(ordered, minCell = 280.dp, maxColumns = 2, gap = 32.dp) { row ->
            ProgressTargetRow(
                title = row.target.title,
                line = row.line,
                glyph = ProgressShapes.glyph(evaluator, row.target, today, weekDays),
                onClick = { nav.push(Route.TargetProgress(row.target.id)) }
            )
        }
    }
}

/** The week across every task: per day, what was due and how much of it got done. */
@Composable
private fun WeekAcrossTasks(tally: List<DayTally>, days: List<LocalDate>, today: LocalDate) {
    val past = tally.filter { it.date <= today }
    val due = past.sumOf { it.due }
    val done = past.sumOf { it.done }
    val extra = past.sumOf { it.extra }
    val line = when {
        due == 0 && extra == 0 -> "Nothing was due yet this week."
        due == 0 -> "Nothing with a set day was due yet. ${countWord(extra)} other ${if (extra == 1) "entry" else "entries"}."
        else -> "Done so far: $done of $due due" + if (extra > 0) ", and $extra other ${if (extra == 1) "entry" else "entries"}." else "."
    }
    val description = "This week across tasks. $line " + tally.joinToString("; ") { t ->
        "${weekdayShort(t.date)}: ${t.done} of ${t.due} done" + if (t.extra > 0) ", ${t.extra} other" else ""
    }
    Well {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(line, style = MellowTheme.type.body.copy(color = MellowColors.Label))
            StackStrip(
                columns = tally.map { StackColumn(done = it.done, open = (it.due - it.done).coerceAtLeast(0), extra = it.extra, future = it.date > today) },
                labels = axisLabels(days, days.indexOf(today)),
                todayIndex = days.indexOf(today),
                description = description,
                maxStack = 8
            )
            Text(
                "Filled: done. Ring: due, not done. Light: other entries.",
                style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
            )
        }
    }
}

/** Name, one plain line, and a small picture of the target's kind in front. */
@Composable
private fun ProgressTargetRow(title: String, line: String, glyph: ProgressGlyph, onClick: () -> Unit) {
    ListRow(
        title = title,
        subtitle = line,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "$title. $line. ${glyphDescription(glyph)}"
        },
        onClick = onClick,
        leading = { ProgressGlyphView(glyph) },
        trailing = { CircleAction(icon = MellowIcons.ChevronRight, style = CircleStyle.Plain, contentDescription = null) }
    )
}

@Composable
private fun ProgressFacts(
    target: Target,
    ev: EvaluationResult,
    evaluator: TargetEvaluator,
    buckets: List<ChartBucket>,
    futureFrom: Int,
    isCurrent: Boolean,
    showOverall: Boolean = true,
    pictureShowsPeriod: Boolean = false
) {
    val facts = ArrayList<String>()
    val past = buckets.take(futureFrom)

    // For a daily target the headline counts days; add the amount underneath.
    if (target.recurrence.type == RecurrenceType.DAILY && target.trackingMode != TrackingMode.CHECKLIST &&
        target.aggregation == Aggregation.SUM && !progressCountsChildren(target, evaluator)
    ) {
        val logged = past.filter { it.value != 0.0 }
        if (logged.isNotEmpty()) {
            val total = logged.sumOf { it.value }
            val mean = total / logged.size
            facts += "${amount(total, target.unit)} in all, about ${(if (mean >= 100) kotlin.math.round(mean) else mean).pretty()} on days with entries"
        }
    }

    // Where the current occurrence stands, for anything that is not judged day by day (unless
    // the picture already says it).
    if (!pictureShowsPeriod && target.recurrence.type != RecurrenceType.DAILY && ev.status != PeriodStatus.NOT_DUE && ev.targetValue != null) {
        val noun = when (target.recurrence.type) {
            RecurrenceType.WEEKLY -> if (isCurrent) "This week" else "That week"
            RecurrenceType.MONTHLY -> if (isCurrent) "This month" else "That month"
            else -> null
        }
        val line = progressStateLine(target, ev)
        facts += if (noun != null) "$noun: ${line.replaceFirstChar { it.lowercase() }}" else line
    }

    if (ev.cycleScheduled > 1) {
        val noun = when (target.recurrence.type) {
            RecurrenceType.WEEKLY -> "week"
            RecurrenceType.MONTHLY -> "month"
            else -> "stretch"
        }
        facts += "${ev.cycleCompleted} of ${ev.cycleScheduled} done in ${if (isCurrent) "this" else "that"} $noun"
    }

    if (ev.currentStreak > 1) {
        facts += "${countWord(ev.currentStreak)} ${progressStreakNoun(target, evaluator)}s in a row"
    }

    val overallTarget = ev.overallTargetValue?.takeIf { showOverall }
    if (facts.isEmpty() && overallTarget == null) return

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        facts.forEach { Text(it, style = MellowTheme.type.bodyLarge) }
        if (overallTarget != null && overallTarget > 0.0) {
            val current = ev.overallCurrentValue ?: 0.0
            Text("${progressText(current, overallTarget, target.unit)} overall", style = MellowTheme.type.bodyLarge)
            ProgressLine((current / overallTarget).toFloat())
        }
    }
}

/** For a parent that counts completed parts: per day, how many direct parts had anything logged. */
private fun childActivityBuckets(raw: List<ChartBucket>, days: List<LocalDate>, target: Target, evaluator: TargetEvaluator): List<ChartBucket> {
    val activeDays = evaluator.childrenOf(target.id).map { child ->
        progressSubtree(child, evaluator).flatMap { evaluator.logsFor(it.id) }.map { it.localDate }.toSet()
    }
    return raw.mapIndexed { i, b ->
        val day = days.getOrNull(i)
        b.copy(value = if (day == null) 0.0 else activeDays.count { day in it }.toDouble(), targetLine = null)
    }
}

private fun progressHeadline(
    target: Target,
    buckets: List<ChartBucket>,
    futureFrom: Int,
    period: ProgressPeriod,
    today: LocalDate,
    ev: EvaluationResult,
    countsChildren: Boolean
): String {
    val phrase = period.phrase(today)
    val current = today in period
    val nothing = if (current) "Nothing logged yet $phrase" else "Nothing logged $phrase"
    val past = buckets.take(futureFrom)
    val unit = target.unit

    if (target.aggregation == Aggregation.LATEST) {
        val v = ev.currentValue ?: return nothing
        return if (current) "${amount(v, unit)} now" else "${amount(v, unit)} $phrase"
    }

    if (countsChildren) {
        val active = past.count { it.value > 0.0 }
        if (active == 0) return nothing
        return "${countWord(active)} active ${if (active == 1) "day" else "days"} $phrase"
    }

    val judged = past.filter { it.status != null && it.status != PeriodStatus.NOT_DUE }
    if (target.recurrence.type == RecurrenceType.DAILY && judged.isNotEmpty()) {
        val done = judged.count { it.status == PeriodStatus.COMPLETED || it.status == PeriodStatus.ON_TRACK }
        return if (target.trackingMode == TrackingMode.STAY_UNDER) {
            "Under the limit on $done of ${judged.size} ${if (judged.size == 1) "day" else "days"} $phrase"
        } else {
            "Done $done of ${judged.size} ${if (judged.size == 1) "day" else "days"} $phrase"
        }
    }

    if (target.aggregation == Aggregation.AVERAGE) {
        val logged = past.filter { it.value != 0.0 }
        if (logged.isEmpty()) return nothing
        return "${amount(logged.sumOf { it.value } / logged.size, unit)} on average $phrase"
    }

    val total = past.sumOf { it.value }
    if (total == 0.0) return nothing
    if (target.trackingMode == TrackingMode.CHECKLIST && unit.isBlank()) {
        val times = total.toInt()
        return if (times == 1) "Done once $phrase" else "Done ${countWord(times).lowercase()} times $phrase"
    }
    return "${amount(total, unit)} $phrase".replaceFirstChar { it.uppercase() }
}
