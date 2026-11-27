package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.InferenceException
import com.olyxit.mellow.shared.ai.InferenceRequest
import com.olyxit.mellow.shared.ai.InferenceResult
import com.olyxit.mellow.shared.ai.Platform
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

/** Placeholder until a platform's native bridge is written. */
class NotWiredBridge(private val platformName: String) : InferenceBridge {
    override suspend fun generate(request: InferenceRequest): InferenceResult =
        throw InferenceException(InferenceException.Kind.OTHER, "The $platformName Firebase AI bridge is not wired yet (Phase 3).")
}
