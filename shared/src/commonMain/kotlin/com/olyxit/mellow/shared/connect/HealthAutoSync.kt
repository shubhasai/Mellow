package com.olyxit.mellow.shared.connect

import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * When the app reads health data on its own. The platform read itself lives in the app; this is
 * the decision, kept here so it can be tested.
 */
object HealthAutoSync {

    /** At most one automatic read in this window; a forced read ignores it. */
    val THROTTLE: Duration = 15.minutes

    /** How far back an automatic read goes. Re-reading recent days catches late-arriving data. */
    const val DAYS = 7

    /** How far back the first read for a newly connected task goes, so it starts with some history. */
    const val FIRST_IMPORT_DAYS = 30

    /** Targets that a read would write to: bound to a known measure, not deleted or archived. */
    fun boundTargets(targets: List<Target>): List<Target> = targets.filter {
        !it.isDeleted && it.dataSource != DataSource.MANUAL && HealthMeasures.of(it.dataSource) != null &&
            it.archivedAt == null && it.status != TargetStatus.ARCHIVED
    }

    /**
     * Whether to read now. Nothing is read (and no permission is asked for) unless health is
     * available here and at least one task is connected, even when forced.
     *
     * @param lastAttempt when the previous read started, successful or not, so a refused read is
     *   not retried on every return to the app.
     */
    fun shouldSync(available: Boolean, boundCount: Int, lastAttempt: Instant?, now: Instant, force: Boolean): Boolean = when {
        !available || boundCount == 0 -> false
        force -> true
        lastAttempt == null -> true
        else -> now - lastAttempt >= THROTTLE
    }
}
