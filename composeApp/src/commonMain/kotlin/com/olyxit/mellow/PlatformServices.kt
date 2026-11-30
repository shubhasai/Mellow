package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthProvider
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.store.SnapshotStorage
import com.olyxit.mellow.shared.sync.SyncTransport

/** Which on-device engine and token budget apply. */
expect fun currentPlatform(): Platform

/**
 * True in a build made for development (a debuggable Android app, a debug iOS binary, the web app
 * on localhost). Developer tools and the demo reset show only there, never in a released app.
 */
expect fun isDeveloperBuild(): Boolean

/** The native Firebase AI Logic bridge for this platform. */
expect fun createInferenceBridge(): InferenceBridge

/** Where the local snapshot is persisted on this platform. */
expect fun createSnapshotStorage(): SnapshotStorage

/** A one-line, human-readable description of the bridge's state, for the debug screen. */
expect suspend fun describeBridgeStatus(): String

/** Model ids and token budgets from Firebase Remote Config, or null when they could not be fetched. */
expect suspend fun fetchRemoteAiConfig(): AiConfig?

/** Whether the device currently has a network connection. */
expect fun isOnline(): Boolean

/** Whether [startVoice] can do anything on this platform. */
expect fun voiceAvailable(): Boolean

/**
 * Starts listening. [onPartial] receives the transcript so far; [onDone] is called exactly once
 * with the final text or an error. Both arrive on the main thread.
 */
expect fun startVoice(onPartial: (String) -> Unit, onDone: (text: String?, error: String?) -> Unit)

/** Stops listening; [startVoice]'s onDone then fires with what was heard. */
expect fun stopVoice()

/** Reads the last [days] days from the platform health store (asks for permission the first time). */
expect suspend fun readHealth(days: Int): HealthRead

/** Whether [readHealth] can return anything here. Where false, tasks cannot be connected to health data. */
expect fun healthAvailable(): Boolean

/** The health store this platform uses, for labels; null where there is none. */
expect fun healthProvider(): HealthProvider?

/** Whether [scheduleReminders] can schedule anything on this platform. */
expect fun remindersAvailable(): Boolean

/**
 * Shows the system's notification prompt if this app may not post notifications yet and the
 * system still allows asking. Returns whether notifications are allowed afterwards. The web never
 * prompts here: browsers expect that to follow a tap, so it only reports what is already allowed.
 */
expect suspend fun askForNotifications(): Boolean

/**
 * True where notifications could be turned on but the system only shows its prompt in answer to
 * a tap (browsers), and nobody has answered it yet. Always false on the phones, which ask by
 * themselves after sign-in ([askForNotifications]).
 */
expect fun notificationsNeedATap(): Boolean

/**
 * Shows the notification prompt. Call it straight from a tap handler, not from a coroutine, so
 * the browser counts it as the user's own action. [onResult] says whether they are now allowed.
 */
expect fun askForNotificationsFromTap(onResult: (Boolean) -> Unit)

/** Replaces this device's pending local notifications with [reminders]; returns a one-line summary. */
expect suspend fun scheduleReminders(reminders: List<PlannedReminder>): String

/** The production sync server. Web on localhost can use a local one instead with ?localSync=1. */
const val PRODUCTION_SYNC_URL = "https://api-mellow.olyxit.com"

/** Where this build syncs to. */
expect fun syncBaseUrl(): String

/** HTTP POST for the shared SyncClient. */
expect fun createSyncTransport(): SyncTransport

/** A fresh Firebase ID token for the signed-in (guest) user, or null when nobody is signed in. */
expect suspend fun currentIdToken(): String?

/** Who is signed in. Guests are anonymous Firebase users; [label] is an email or name for Google accounts. */
data class Account(val uid: String, val isGuest: Boolean, val label: String? = null)

/** Exactly one of [account] and [error] is set, except that a cancelled sign-in has an error and the old account. */
data class SignInResult(val account: Account?, val error: String? = null)

/** The signed-in user, or null when Firebase is not configured or sign-in has not finished. */
expect suspend fun currentAccount(): Account?

/**
 * Signs in with Google. A guest is upgraded in place (same user id) when the Google account is
 * new to Mellow; otherwise the device switches to the existing account.
 */
expect suspend fun signInWithGoogle(): SignInResult

/** Signs out and continues as a fresh guest. The caller clears the local store, which belonged to the old account. */
expect suspend fun signOutToGuest(): SignInResult

/** Placeholder until a platform's native bridge is written. */
class NotWiredBridge(private val platformName: String) : InferenceBridge {
    override suspend fun generate(request: InferenceRequest): InferenceResult =
        throw InferenceException(InferenceException.Kind.OTHER, "The $platformName Firebase AI bridge is not wired yet (Phase 3).")
}
