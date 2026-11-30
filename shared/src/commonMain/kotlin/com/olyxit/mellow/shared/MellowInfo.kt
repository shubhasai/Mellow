package com.olyxit.mellow.shared

import kotlinx.serialization.Serializable

@Serializable
data class AppMetadata(
    val appName: String,
    val packageId: String,
    val mascotName: String,
    val version: String
)

object MellowInfo {
    const val APP_NAME = "Mellow by Olyxit"
    const val PACKAGE_ID = "com.olyxit.mellow"
    const val MASCOT_NAME = "Milo"
    const val VERSION = "0.1.0"

    /** The privacy policy, linked from Settings. */
    const val PRIVACY_URL = "https://www.olyxit.com/privacy"

    /** The terms of use, linked from Settings. */
    const val TERMS_URL = "https://www.olyxit.com/terms"

    fun metadata(): AppMetadata = AppMetadata(
        appName = APP_NAME,
        packageId = PACKAGE_ID,
        mascotName = MASCOT_NAME,
        version = VERSION
    )
}
