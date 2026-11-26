package com.olyxit.mellow.shared.model

import kotlinx.serialization.Serializable

/** Body of POST /sync: local changes since the last sync plus the last server cursor seen. */
@Serializable
data class SyncRequest(
    val deviceId: String,
    val cursor: Long = 0,
    val targets: List<Target> = emptyList(),
    val logs: List<TargetLog> = emptyList()
)

/** Rows changed on the server after the request's cursor, and the new cursor to store. */
@Serializable
data class SyncResponse(
    val cursor: Long,
    val targets: List<Target> = emptyList(),
    val logs: List<TargetLog> = emptyList()
)

/** Body of POST /devices. */
@Serializable
data class DeviceRegistration(
    val deviceId: String,
    val platform: String,
    val timezone: String,
    val fcmToken: String? = null
)
