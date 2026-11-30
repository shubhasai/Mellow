package com.olyxit.mellow.shared.connect

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode

/** The platform store health readings come from. Only the label is shown. */
enum class HealthProvider(val label: String) {
    APPLE_HEALTH("Apple Health"),
    HEALTH_CONNECT("Health Connect")
}

/**
 * One thing a task can be filled in from. The connector decides the unit and how readings add
 * up, so a bound task always takes [unit] and [aggregation] from here.
 *
 * @param hourly true when the platform delivers hourly buckets (summed through the day), false for
 *   one value per day.
 * @param modes the tracking modes this measure can fill in, in the order they are offered; the
 *   first is the default when nothing else is said.
 */
data class HealthMeasure(
    val source: DataSource,
    val label: String,
    val unit: String,
    val aggregation: Aggregation,
    val hourly: Boolean,
    val modes: List<TrackingMode>
)

/**
 * Everything that can be connected today: exactly what the platform bridges read. Screens and Milo
 * render from [all]; adding a measure here (and in the bridge) is the whole change.
 */
object HealthMeasures {

    val all: List<HealthMeasure> = listOf(
        HealthMeasure(DataSource.HEALTH_STEPS, "Steps", "steps", Aggregation.SUM, hourly = true,
            modes = listOf(TrackingMode.REACH_TARGET, TrackingMode.STAY_UNDER)),
        HealthMeasure(DataSource.HEALTH_CALORIES, "Active calories", "kcal", Aggregation.SUM, hourly = true,
            modes = listOf(TrackingMode.REACH_TARGET, TrackingMode.STAY_UNDER)),
        HealthMeasure(DataSource.HEALTH_SLEEP, "Sleep", "hrs", Aggregation.AVERAGE, hourly = false,
            modes = listOf(TrackingMode.REACH_TARGET, TrackingMode.STAY_UNDER)),
        HealthMeasure(DataSource.HEALTH_WEIGHT, "Weight", "kg", Aggregation.LATEST, hourly = false,
            modes = listOf(TrackingMode.REACH_DOWN_TO, TrackingMode.REACH_TARGET, TrackingMode.STAY_UNDER))
    )

    fun of(source: DataSource): HealthMeasure? = all.firstOrNull { it.source == source }

    /** The measures that can fill in a task tracked with [mode]. */
    fun forMode(mode: TrackingMode): List<HealthMeasure> = all.filter { mode in it.modes }

    /**
     * Reads a source name from model output. Blank means "not said" (null); "MANUAL" unbinds.
     * Anything that is not a measure in [all] is an error, so a model cannot bind a task to
     * something this app cannot read.
     */
    fun parse(name: String?): Result<DataSource?> {
        val key = name?.trim()?.uppercase()?.takeIf { it.isNotEmpty() } ?: return Result.success(null)
        if (key == DataSource.MANUAL.name) return Result.success(DataSource.MANUAL)
        val measure = all.firstOrNull { it.source.name == key }
            ?: return Result.failure(IllegalArgumentException("Mellow cannot fill a task in from “$name”."))
        return Result.success(measure.source)
    }

    /**
     * [target] filled in from [source]: unit and aggregation come from the measure. Going back to
     * [DataSource.MANUAL] changes only the source; unit, aggregation and the imported logs stay.
     */
    fun bind(target: Target, source: DataSource): Target {
        val measure = of(source) ?: return target.copy(dataSource = DataSource.MANUAL)
        return target.copy(dataSource = source, unit = measure.unit, aggregation = measure.aggregation)
    }

    /** Null when [target] can be filled from its source, else a calm reason it cannot. */
    fun problemWith(target: Target): String? {
        if (target.dataSource == DataSource.MANUAL) return null
        val measure = of(target.dataSource) ?: return null // a source from another build: leave it be
        return if (target.trackingMode !in measure.modes) {
            "${measure.label} cannot fill in a task like this. Choose another way to keep track, or fill it in by hand."
        } else null
    }
}
