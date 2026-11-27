package com.olyxit.mellow

import com.olyxit.mellow.shared.ai.AiConfig
import com.olyxit.mellow.shared.ai.InferenceBridge
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.store.InMemorySnapshotStorage
import com.olyxit.mellow.shared.store.SnapshotStorage

actual fun currentPlatform(): Platform = Platform.ANDROID
actual fun createInferenceBridge(): InferenceBridge = NotWiredBridge("Android")
actual fun createSnapshotStorage(): SnapshotStorage = InMemorySnapshotStorage()
actual suspend fun describeBridgeStatus(): String = "Android bridge not wired yet (Phase 3)"
// Remote Config and connectivity arrive with the native bridge in Phase 3.
actual suspend fun fetchRemoteAiConfig(): AiConfig? = null
actual fun isOnline(): Boolean = true
