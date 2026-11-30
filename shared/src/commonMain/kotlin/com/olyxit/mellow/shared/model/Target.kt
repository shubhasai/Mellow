package com.olyxit.mellow.shared.model

import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** One recursive node: task, habit, budget, plan phase, workout, exercise or medication. */
@Serializable
data class Target(
    val id: String,
    val parentId: String? = null,
    val title: String,
    val details: String = "",
    val tags: List<String> = emptyList(),
    val attachments: List<Attachment> = emptyList(),

    // Tracking
    val trackingMode: TrackingMode = TrackingMode.CHECKLIST,
    val aggregation: Aggregation = Aggregation.SUM,
    /** null = derived: COMPLETED_CHILDREN for a CHECKLIST parent, SUM_LOGS for any other parent. */
    val rollupMode: RollupMode? = null,
    /** Per occurrence. null = 1 for CHECKLIST, or the child-occurrence count for COMPLETED_CHILDREN. */
    val targetValue: Double? = null,
    /** Total over [startDate, endDate]. */
    val overallTargetValue: Double? = null,
    val unit: String = "",

    // Schedule
    val recurrence: RecurrenceRule = RecurrenceRule(),
    val startDate: LocalDate,
    val endDate: LocalDate? = null,
    val excludedDates: List<LocalDate> = emptyList(),
    val extraDates: List<LocalDate> = emptyList(),
    val pauses: List<DateRange> = emptyList(),
    /** Local "HH:mm". */
    val reminderTimes: List<String> = emptyList(),

    // Series, connectors, sync
    /** Shared by targets split by a goal or schedule change, so streaks continue across them. */
    val seriesId: String? = null,
    val dataSource: DataSource = DataSource.MANUAL,
    val externalId: String? = null,
    val status: TargetStatus = TargetStatus.ACTIVE,
    /** Ends scheduling without touching a ONCE task's endDate deadline. */
    val archivedAt: LocalDate? = null,
    val sortOrder: Int = 0,
    val updatedAt: Instant,
    val isDeleted: Boolean = false
)

@Serializable
data class RecurrenceRule(
    val type: RecurrenceType = RecurrenceType.ONCE,
    /** N_DAYS only. */
    val interval: Int = 1,
    /** WEEKLY due days, or a weekday filter for DAILY. Empty = flexible / every day. */
    val daysOfWeek: Set<DayOfWeek> = emptySet(),
    /** MONTHLY due days, 1..31, clamped to the month length. Empty = flexible. */
    val daysOfMonth: Set<Int> = emptySet()
)

@Serializable
data class DateRange(val start: LocalDate, val end: LocalDate? = null) {
    operator fun contains(date: LocalDate): Boolean = date >= start && (end == null || date <= end)
}

@Serializable
data class Attachment(
    val id: String,
    val type: AttachmentType,
    val url: String,
    val caption: String = "",
    /** Size of an uploaded photo, so every device can add up the account's storage. 0 for a plain link. */
    val bytes: Long = 0
)
