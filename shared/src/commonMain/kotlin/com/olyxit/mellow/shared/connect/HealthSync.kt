package com.olyxit.mellow.shared.connect

import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.store.LocalStore
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

/**
 * One reading from HealthKit or Health Connect, already bucketed by the platform.
 * @param hour 0..23 for an hourly bucket (steps, calories); null for one value per day (sleep, weight).
 */
data class HealthSample(val source: DataSource, val date: LocalDate, val hour: Int?, val value: Double)

/** What a platform health read returned. [message] explains an empty or refused read. */
data class HealthRead(val samples: List<HealthSample>, val message: String? = null)

data class HealthSyncResult(val logsWritten: Int, val targetsTouched: Int, val manualLogsReplaced: Int)

/**
 * Writes health readings onto every target bound to that [DataSource]. Each bucket has a
 * deterministic external id, so re-running a sync updates the same logs instead of adding more.
 */
object HealthSync {

    fun apply(store: LocalStore, samples: List<HealthSample>, now: Instant, timeZone: TimeZone): HealthSyncResult {
        var written = 0
        var replaced = 0
        val touched = HashSet<String>()

        for ((source, forSource) in samples.filter { it.value > 0.0 }.groupBy { it.source }) {
            val targets = store.targets().filter { it.dataSource == source }
            for (target in targets) {
                // A summed target would double count if hand-entered logs stayed next to the
                // connector's buckets for the same day, so the connector's data replaces them.
                // AVERAGE averages per-day totals, so it would double count the same way.
                if (replacesHandEntries(target.aggregation)) {
                    val syncedDates = forSource.map { it.date }.toSet()
                    store.logsFor(target.id)
                        .filter { it.externalId == null && it.localDate in syncedDates }
                        .forEach { store.deleteLog(it.id, now); replaced++ }
                }
                for (sample in forSource) {
                    val time = LocalTime(sample.hour ?: DAILY_BUCKET_HOUR, 0)
                    store.upsertExternalLog(
                        targetId = target.id,
                        externalId = externalId(sample),
                        value = sample.value,
                        loggedAt = LocalDateTime(sample.date, time).toInstant(timeZone),
                        localDate = sample.date,
                        now = now
                    )
                    written++
                }
                touched += target.id
            }
        }
        return HealthSyncResult(written, touched.size, replaced)
    }

    /** Whether a reading replaces that day's hand-entered logs on a target with [aggregation]. */
    fun replacesHandEntries(aggregation: Aggregation): Boolean = aggregation != Aggregation.LATEST

    /** e.g. "health_steps_2026-11-26_14" for an hourly bucket, "health_weight_2026-11-26" for a daily one. */
    fun externalId(sample: HealthSample): String {
        val base = "${sample.source.name.lowercase()}_${sample.date}"
        return if (sample.hour == null) base else base + "_" + sample.hour.toString().padStart(2, '0')
    }

    /** Daily readings (sleep, weight) are stamped in the morning. */
    private const val DAILY_BUCKET_HOUR = 7
}
