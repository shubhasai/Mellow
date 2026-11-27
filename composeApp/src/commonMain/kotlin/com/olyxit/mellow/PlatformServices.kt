package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthRead
import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.store.SnapshotStorage

/** Which on-device engine and token budget apply. */
expect fun currentPlatform(): Platform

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

/** Replaces this device's pending local notifications with [reminders]; returns a one-line summary. */
expect suspend fun scheduleReminders(reminders: List<PlannedReminder>): String

/** Placeholder until a platform's native bridge is written. */
class NotWiredBridge(private val platformName: String) : InferenceBridge {
    override suspend fun generate(request: InferenceRequest): InferenceResult =
        throw InferenceException(InferenceException.Kind.OTHER, "The $platformName Firebase AI bridge is not wired yet (Phase 3).")
}
