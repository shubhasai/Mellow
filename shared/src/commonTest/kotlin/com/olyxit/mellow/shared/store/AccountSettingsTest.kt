package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.model.AccountSetting
import com.olyxit.mellow.shared.model.SyncResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

class AccountSettingsTest {

    @Test
    fun aDeviceSettingMovesToTheAccountAndIsQueuedForSync() {
        val storage = InMemorySnapshotStorage()
        val store = LocalStore(storage)
        store.setSetting("miloVoice", "MORE")

        assertTrue(store.moveSettingToAccount("miloVoice"))
        assertEquals("MORE", store.accountSetting("miloVoice"))
        assertNull(store.setting("miloVoice"))
        assertEquals(listOf("miloVoice"), store.pendingSync("phone").settings.map { it.key })
        // Nothing left to move the second time, and it survives a restart.
        assertFalse(store.moveSettingToAccount("miloVoice"))
        assertEquals("MORE", LocalStore(storage).accountSetting("miloVoice"))
    }

    @Test
    fun aChoiceAlreadyOnTheAccountWinsOverTheDeviceCopy() {
        val store = LocalStore()
        store.setAccountSetting("cloudConsent", "ALWAYS", T0)
        store.setSetting("cloudConsent", "NEVER")

        assertTrue(store.moveSettingToAccount("cloudConsent"))
        assertEquals("ALWAYS", store.accountSetting("cloudConsent"))
        assertNull(store.setting("cloudConsent"))
    }

    @Test
    fun aMovedSettingLosesToAChoiceMadeOnAnotherDeviceButARealChangeHereWins() {
        val store = LocalStore()
        store.setSetting("autoSync", "off")
        store.moveSettingToAccount("autoSync")

        // The first sync finds the other device's choice on the server: it is newer than any moved value.
        val sent = store.pendingSync("phone")
        store.applySyncResponse(sent, SyncResponse(cursor = 5, settings = listOf(AccountSetting("autoSync", "on", T0))))
        assertEquals("on", store.accountSetting("autoSync"))

        // A choice made here afterwards is a real one and replaces it.
        store.setAccountSetting("autoSync", "off", T0 + 1.minutes)
        val next = store.pendingSync("phone")
        assertEquals(listOf("off"), next.settings.map { it.value })
        store.applySyncResponse(next, SyncResponse(cursor = 6))
        assertEquals("off", store.accountSetting("autoSync"))
        assertEquals(0, store.pendingCount)
    }

    @Test
    fun aBlankOrMissingDeviceSettingAddsNothingToTheAccount() {
        val store = LocalStore()
        assertFalse(store.moveSettingToAccount("modelChoice"))
        store.setSetting("modelChoice", "")
        assertTrue(store.moveSettingToAccount("modelChoice"))
        assertNull(store.accountSetting("modelChoice"))
        assertEquals(0, store.pendingCount)
    }

    @Test
    fun signingOutTakesTheAccountsPreferencesOffTheDevice() {
        val store = LocalStore()
        store.setAccountSetting("miloVoice", "MORE", T0)
        store.clearForFreshPull()
        assertNull(store.accountSetting("miloVoice"))
        assertEquals(0, store.pendingCount)
    }
}
