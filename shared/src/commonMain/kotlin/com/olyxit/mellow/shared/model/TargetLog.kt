package com.olyxit.mellow.shared.model

import com.olyxit.mellow.shared.util.uuid5
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** One logged event against a target. Edits and soft deletes sync through [updatedAt]. */
@Serializable
data class TargetLog(
    val id: String,
    val targetId: String,
    /** May be negative (refund). */
    val value: Double = 1.0,
    val loggedAt: Instant,
    /** Authoritative calendar day, stored at write time. */
    val localDate: LocalDate,
    /** Reminder slot, e.g. "08:00". */
    val slot: String? = null,
    val metrics: Map<String, Double> = emptyMap(),
    val notes: String = "",
    val attachments: List<Attachment> = emptyList(),
    /** e.g. "health_steps_2026-11-26_14". */
    val externalId: String? = null,
    val updatedAt: Instant,
    val isDeleted: Boolean = false
)

object LogIds {
    /** Random id for a manual log. */
    fun random(): String = Uuid.random().toString()

    /** Stable id for a reminder-slot tap, so tapping twice (or on two devices) yields one log. */
    fun slot(targetId: String, localDate: LocalDate, slot: String): String =
        uuid5("slot|$targetId|$localDate|$slot")

    /** Stable id for a connector bucket (e.g. an hourly HealthKit sample), so re-syncs update in place. */
    fun external(targetId: String, externalId: String): String =
        uuid5("ext|$targetId|$externalId")
}
