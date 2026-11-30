package com.olyxit.mellow.shared.engine

import com.olyxit.mellow.shared.connect.HealthMeasures
import com.olyxit.mellow.shared.model.Aggregation
import com.olyxit.mellow.shared.model.RecurrenceType
import com.olyxit.mellow.shared.model.RollupMode
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TrackingMode

/**
 * The one place target rules live, shared by Milo's [com.olyxit.mellow.shared.ai.ActionExecutor]
 * and the editing UI. Returns human-readable problems; an empty list means the target is valid.
 */
object TargetValidator {

    private val TIME = Regex("^([01][0-9]|2[0-3]):[0-5][0-9]$")
    private const val MAX_DEPTH = 32

    /**
     * @param all every live target keyed by id, as it would be after the change, including [target].
     */
    fun validate(target: Target, all: Map<String, Target>): List<String> {
        val problems = ArrayList<String>()
        val children = all.values.filter { it.parentId == target.id && !it.isDeleted }

        if (target.title.isBlank()) problems += "A target needs a title."

        // Parent must exist and the tree must stay a tree.
        val ancestors = ArrayList<Target>()
        if (target.parentId != null) {
            var current: Target? = all[target.parentId]?.takeIf { !it.isDeleted }
            if (current == null) problems += "The parent target does not exist."
            var depth = 0
            while (current != null) {
                if (current.id == target.id || depth++ > MAX_DEPTH) {
                    problems += "A target cannot be placed under itself or one of its own sub-targets."
                    break
                }
                ancestors += current
                current = current.parentId?.let { all[it] }?.takeIf { !it.isDeleted }
            }
        }

        if (target.recurrence.type == RecurrenceType.INHERIT && target.parentId == null) {
            problems += "INHERIT needs a parent to inherit its schedule from."
        }

        val rollup = effectiveRollup(target, children.isNotEmpty())
        if (rollup == RollupMode.SUM_LOGS) {
            if (target.aggregation != Aggregation.SUM || descendants(target, all).any { it.aggregation != Aggregation.SUM }) {
                problems += "A parent that sums its sub-targets needs SUM aggregation on itself and all of them."
            }
        }
        if (target.aggregation != Aggregation.SUM) {
            val summingAncestor = ancestors.firstOrNull { effectiveRollup(it, hasChildren = true) == RollupMode.SUM_LOGS }
            if (summingAncestor != null) {
                problems += "“${summingAncestor.title}” sums its sub-targets, so they must all use SUM aggregation."
            }
        }

        if (rollup == RollupMode.COMPLETED_CHILDREN &&
            (target.trackingMode == TrackingMode.STAY_UNDER || target.trackingMode == TrackingMode.REACH_DOWN_TO)
        ) {
            problems += "Counting completed sub-targets cannot be combined with STAY_UNDER or REACH_DOWN_TO."
        }

        if (target.trackingMode == TrackingMode.REACH_DOWN_TO && target.aggregation == Aggregation.SUM) {
            problems += "REACH_DOWN_TO needs LATEST or AVERAGE aggregation."
        }

        HealthMeasures.problemWith(target)?.let { problems += it }

        if (target.trackingMode != TrackingMode.CHECKLIST && target.targetValue == null && rollup != RollupMode.COMPLETED_CHILDREN) {
            problems += "This tracking mode needs a target value."
        }

        if (target.attachments.any { !it.url.startsWith("https://") && !it.url.startsWith("http://") }) {
            problems += "Attachments must be web links."
        }

        // Schedule sanity.
        val end = target.endDate
        if (end != null && end < target.startDate) problems += "The end date is before the start date."
        if (target.recurrence.type == RecurrenceType.N_DAYS && target.recurrence.interval < 1) {
            problems += "The repeat interval must be at least 1 day."
        }
        if (target.recurrence.daysOfMonth.any { it !in 1..31 }) problems += "Days of the month must be between 1 and 31."
        if (target.reminderTimes.any { !TIME.matches(it) }) problems += "Reminder times must look like 08:00."
        if (target.recurrence.type == RecurrenceType.ONCE && target.trackingMode == TrackingMode.STAY_UNDER && end == null) {
            problems += "A one-time budget needs an end date."
        }

        return problems
    }

    private fun effectiveRollup(target: Target, hasChildren: Boolean): RollupMode? = when {
        target.rollupMode != null -> target.rollupMode
        !hasChildren -> null
        target.trackingMode == TrackingMode.CHECKLIST -> RollupMode.COMPLETED_CHILDREN
        else -> RollupMode.SUM_LOGS
    }

    private fun descendants(target: Target, all: Map<String, Target>): List<Target> {
        val out = ArrayList<Target>()
        val seen = HashSet<String>()
        fun walk(id: String) {
            if (!seen.add(id)) return
            all.values.filter { it.parentId == id && !it.isDeleted }.forEach {
                out += it
                walk(it.id)
            }
        }
        walk(target.id)
        return out
    }
}
