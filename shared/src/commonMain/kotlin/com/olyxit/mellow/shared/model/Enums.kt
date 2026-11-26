package com.olyxit.mellow.shared.model

import kotlinx.serialization.Serializable

@Serializable
enum class TrackingMode {
    /** Binary. Implicit targetValue = 1. Un-ticking soft-deletes the log. */
    CHECKLIST,

    /** Complete when value >= targetValue (steps, study, savings). */
    REACH_TARGET,

    /** Complete when value <= targetValue and at least one log exists (weight loss). */
    REACH_DOWN_TO,

    /** Limit: ON_TRACK while <= targetValue, EXCEEDED above, COMPLETED when the window closes under it. */
    STAY_UNDER
}

@Serializable
enum class Aggregation {
    SUM,

    /** Most recent value at or before window end (carried forward from earlier windows). */
    LATEST,

    /** Mean of per-day totals, over days that have at least one log. */
    AVERAGE
}

@Serializable
enum class RollupMode {
    /** Parent sums its own and all descendant logs. */
    SUM_LOGS,

    /** Parent counts completed child occurrences. */
    COMPLETED_CHILDREN
}

@Serializable
enum class RecurrenceType {
    /** One task. endDate is a deadline, not a cut-off. */
    ONCE,
    DAILY,

    /** ISO week, Monday–Sunday. */
    WEEKLY,

    /** Calendar month. */
    MONTHLY,

    /** Every `interval` days, anchored to startDate. */
    N_DAYS,

    /** Child only: due exactly when the parent is due, with the parent's windows. */
    INHERIT
}

@Serializable
enum class PeriodStatus {
    /** Skipped, paused, before startDate, or no occurrence on this date. */
    NOT_DUE,

    /** LATEST / AVERAGE with no value available. */
    NO_DATA,

    /** Target not met, window open. */
    IN_PROGRESS,

    /** Condition currently met but only final when the window closes. */
    ON_TRACK,
    COMPLETED,

    /** STAY_UNDER above the limit. */
    EXCEEDED,

    /** Window closed without meeting the target. */
    MISSED
}

@Serializable
enum class TargetStatus { ACTIVE, PAUSED, ARCHIVED }

@Serializable
enum class AttachmentType { IMAGE, GIF, VIDEO, LINK }

@Serializable
enum class DataSource {
    MANUAL,
    HEALTH_STEPS,
    HEALTH_CALORIES,
    HEALTH_DISTANCE,
    HEALTH_EXERCISE_MINS,
    HEALTH_SLEEP,
    HEALTH_WEIGHT,
    HEALTH_WATER,
    HEALTH_MINDFUL,
    CALENDAR_EVENT
}

@Serializable
enum class Engine { APPLE_FOUNDATION_MODELS, GEMINI_NANO, CLOUD_GEMINI }

@Serializable
enum class Route {
    ON_DEVICE,
    ON_DEVICE_TRIMMED,
    CLOUD_FALLBACK,
    CLOUD_DEEP
}

@Serializable
enum class CloudConsent { ASK, ALWAYS, NEVER }

@Serializable
enum class ChatScope { GLOBAL, TARGET_SCOPED }

@Serializable
enum class MarkdownEditMode { REPLACE, APPEND }
