package com.olyxit.mellow.ui.health

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.connect.HealthSync
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.components.ChoiceChip
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.relativeDay
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import androidx.compose.ui.unit.dp
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** The sources a task tracked with [mode] can offer here, "By hand" first. Empty: nothing to choose. */
fun sourceChoices(app: AppState, mode: TrackingMode, current: DataSource): List<DataSource> = when {
    app.healthAvailable -> listOf(DataSource.MANUAL) + HealthMeasures.forMode(mode).map { it.source }
    // Health cannot be read here: no way to connect, but a connected task can still go back to by hand.
    current != DataSource.MANUAL -> listOf(DataSource.MANUAL, current)
    else -> emptyList()
}

fun sourceLabel(source: DataSource): String = HealthMeasures.of(source)?.label ?: if (source == DataSource.MANUAL) "By hand" else "Health"

/**
 * "Fill in from": By hand or one of the measures, with one honest line about what connecting
 * does. Renders nothing where there is nothing to choose.
 */
@Composable
fun FillInFrom(app: AppState, mode: TrackingMode, source: DataSource, onSource: (DataSource) -> Unit) {
    val choices = sourceChoices(app, mode, source)
    if (choices.isEmpty()) return
    SectionLabel("Fill in from")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        choices.forEach { s -> ChoiceChip(sourceLabel(s), s == source, { onSource(s) }) }
    }
    val measure = HealthMeasures.of(source) ?: return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val where = if (app.healthAvailable) app.healthLabel else "${app.healthLabel} on a device where it is available"
        Muted("${measure.label} from $where, in ${measure.unit}. It updates on its own.")
        if (HealthSync.replacesHandEntries(measure.aggregation)) {
            Muted("Entries added by hand for a day are replaced by the ${app.healthLabel} data for that day.")
        }
    }
}

/** "From Apple Health · updated 5 min ago", or why nothing has come in. Shown on a connected task. */
@Composable
fun HealthSourceNote(app: AppState, target: Target, hasReadings: Boolean) {
    val measure = HealthMeasures.of(target.dataSource)
    val what = measure?.label ?: "Health data"
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (!app.healthAvailable) {
            Text(
                "$what comes from ${app.healthLabel} on a device where it is available, and shows here after it syncs. Nothing to add by hand.",
                style = MellowTheme.type.body.copy(color = MellowColors.Label)
            )
            return@Column
        }
        val updated = when {
            app.healthSyncing -> "reading now"
            app.healthUpdatedAt != null -> "updated " + ago(app.healthUpdatedAt!!, app.now(), app.timeZone)
            else -> "not read yet"
        }
        Text("From ${app.healthLabel} · $updated", style = MellowTheme.type.body.copy(color = MellowColors.Label))
        Muted(if (hasReadings) "$what updates on its own. Nothing to add by hand." else "No readings yet. They show up here once ${app.healthLabel} has some.")
        app.healthStatus?.message?.takeIf { !app.healthSyncing }?.let { Muted(it) }
    }
}

/** "just now", "5 min ago", "2 hours ago", "yesterday", "on Friday", "on 12 Nov". */
fun ago(at: Instant, now: Instant, zone: TimeZone): String {
    val minutes = (now - at).inWholeMinutes
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 24 * 60 -> (minutes / 60).let { if (it == 1L) "1 hour ago" else "$it hours ago" }
        else -> relativeDay(at.toLocalDateTime(zone).date, now.toLocalDateTime(zone).date).let {
            if (it == "Today" || it == "Yesterday") it.lowercase() else "on $it"
        }
    }
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
}
