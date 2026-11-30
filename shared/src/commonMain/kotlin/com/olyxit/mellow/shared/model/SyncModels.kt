package com.olyxit.mellow.shared.model

import kotlin.time.Instant
import kotlinx.serialization.Serializable

/**
 * A preference that belongs to the account, not to one device (which character stands in the
 * scenes, say). Synced like a row: the newest [updatedAt] wins.
 */
@Serializable
data class AccountSetting(val key: String, val value: String, val updatedAt: Instant)

/** Body of POST /sync: local changes since the last sync plus the last server cursor seen. */
@Serializable
data class SyncRequest(
    val deviceId: String,
    val cursor: Long = 0,
    val targets: List<Target> = emptyList(),
    val logs: List<TargetLog> = emptyList(),
    val settings: List<AccountSetting> = emptyList()
)

/** Rows changed on the server after the request's cursor, and the new cursor to store. */
@Serializable
data class SyncResponse(
    val cursor: Long,
    val targets: List<Target> = emptyList(),
    val logs: List<TargetLog> = emptyList(),
    val settings: List<AccountSetting> = emptyList()
)

/** Body of POST /devices. */
@Serializable
data class DeviceRegistration(
    val deviceId: String,
    val platform: String,
    val timezone: String,
    val fcmToken: String? = null
)
