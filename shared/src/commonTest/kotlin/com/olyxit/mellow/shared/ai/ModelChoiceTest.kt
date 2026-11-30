package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.model.CloudConsent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ModelChoiceTest {

    private fun decide(choice: ModelChoice, consent: CloudConsent = CloudConsent.ASK, online: Boolean = true, deep: Boolean = false) =
        HybridRouter.decide(deep, consent, online, Platform.IOS, AiConfig(), choice)

    @Test
    fun auto_keepsTheExistingRules() {
        assertEquals(InferenceMode.ONLY_ON_DEVICE, decide(ModelChoice.AUTO).mode)
        assertEquals(InferenceMode.PREFER_ON_DEVICE, decide(ModelChoice.AUTO, CloudConsent.ALWAYS).mode)
        assertEquals(RouteBlock.NEEDS_CLOUD_CONSENT, decide(ModelChoice.AUTO, deep = true).blocked)
    }

    @Test
    fun onDevice_neverUsesTheCloud_evenWhenAllowedOrDeep() {
        assertEquals(InferenceMode.ONLY_ON_DEVICE, decide(ModelChoice.ON_DEVICE, CloudConsent.ALWAYS).mode)
        val deep = decide(ModelChoice.ON_DEVICE, CloudConsent.ALWAYS, deep = true)
        assertEquals(InferenceMode.ONLY_ON_DEVICE, deep.mode)
        assertNull(deep.blocked)
        assertEquals(AiConfig().iosInputTokenBudget, deep.inputTokenBudget)
    }

    @Test
    fun cloud_isTheUsersGoAhead_butNeverAndOfflineStillBlock() {
        val quick = decide(ModelChoice.CLOUD, CloudConsent.ASK)
        assertEquals(InferenceMode.ONLY_IN_CLOUD, quick.mode)
        // Every cloud turn uses the one cloud model.
        assertEquals(AiConfig().deepModel, quick.cloudModel)
        assertEquals(AiConfig().deepModel, decide(ModelChoice.CLOUD, deep = true).cloudModel)

        val never = decide(ModelChoice.CLOUD, CloudConsent.NEVER)
        assertNull(never.mode)
        assertEquals(RouteBlock.CLOUD_DISABLED, never.blocked)
        assertEquals(RouteBlock.NEEDS_CONNECTION, decide(ModelChoice.CLOUD, online = false).blocked)
    }

    @Test
    fun badge_saysCloudWithoutFallback_whenTheUserChoseIt() {
        assertEquals("☁️ Cloud", HybridRouter.badge(InferenceSource.IN_CLOUD, Platform.IOS, deep = false, trimmed = false, choseCloud = true).label)
        assertEquals("☁️ Cloud · fallback", HybridRouter.badge(InferenceSource.IN_CLOUD, Platform.IOS, deep = false, trimmed = false).label)
    }
}
