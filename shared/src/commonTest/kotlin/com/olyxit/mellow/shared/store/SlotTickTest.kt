package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.engine.T0
import com.olyxit.mellow.shared.engine.date
import com.olyxit.mellow.shared.engine.target
import com.olyxit.mellow.shared.model.RecurrenceType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SlotTickTest {
    private val day = date("2026-11-30")

    private fun store(): LocalStore = LocalStore().apply {
        upsertTarget(target("doses", "2026-11-01", type = RecurrenceType.DAILY, value = 3.0, reminders = listOf("14:00", "08:00", "20:00")))
        upsertTarget(target("plain", "2026-11-01", type = RecurrenceType.DAILY))
    }

    @Test
    fun aPlainTick_fillsTheEarliestOpenTime() {
        val store = store()
        assertEquals("08:00", store.addLog("doses", 1.0, day, T0).slot)
        assertEquals("14:00", store.addLog("doses", 1.0, day, T0, notes = "with food").slot)
        assertEquals("with food", store.logsFor("doses").first { it.slot == "14:00" }.notes)
        // A tick made on the time itself is respected, and the next plain tick skips it.
        store.unlogSlot("doses", day, "08:00", T0)
        assertEquals("08:00", store.nextOpenSlot("doses", day))
        store.logSlot("doses", day, "20:00", T0)
        assertEquals("08:00", store.addLog("doses", 1.0, day, T0).slot)
        // Every time ticked: one more is an extra entry with no time.
        assertNull(store.nextOpenSlot("doses", day))
        assertNull(store.addLog("doses", 1.0, day, T0).slot)
        assertEquals(4, store.logsFor("doses").size)
    }

    @Test
    fun otherLogs_areLeftAlone() {
        val store = store()
        assertNull(store.addLog("plain", 1.0, day, T0).slot)
        assertNull(store.addLog("doses", 2.0, day, T0).slot)
        assertNull(store.addLog("doses", 1.0, day, T0, metrics = mapOf("x" to 1.0)).slot)
    }
}

class AccountSettingSyncTest {
    private val later = T0 + kotlin.time.Duration.parse("5m")

    @Test
    fun aChoiceMadeOnOneDeviceReachesAnother_andTheNewestWins() {
        val phone = LocalStore()
        val laptop = LocalStore()
        assertNull(phone.accountSetting("accountCharacter"))

        phone.setAccountSetting("accountCharacter", "OLDER_MAN", T0)
        assertEquals(1, phone.pendingCount)
        val sent = phone.pendingSync("phone")
        assertEquals(listOf("OLDER_MAN"), sent.settings.map { it.value })
        // The server accepted it and has nothing new for the phone.
        phone.applySyncResponse(sent, com.olyxit.mellow.shared.model.SyncResponse(cursor = 1))
        assertEquals(0, phone.pendingCount)

        // The laptop receives it.
        laptop.applySyncResponse(laptop.pendingSync("laptop"), com.olyxit.mellow.shared.model.SyncResponse(cursor = 1, settings = sent.settings))
        assertEquals("OLDER_MAN", laptop.accountSetting("accountCharacter"))

        // A newer choice on the laptop replaces the phone's; an older one coming back does not undo it.
        laptop.setAccountSetting("accountCharacter", "GIRL", later)
        val fromLaptop = laptop.pendingSync("laptop").settings
        phone.applySyncResponse(phone.pendingSync("phone"), com.olyxit.mellow.shared.model.SyncResponse(cursor = 2, settings = fromLaptop))
        assertEquals("GIRL", phone.accountSetting("accountCharacter"))
        laptop.applySyncResponse(laptop.pendingSync("laptop"), com.olyxit.mellow.shared.model.SyncResponse(cursor = 2, settings = sent.settings))
        assertEquals("GIRL", laptop.accountSetting("accountCharacter"))
    }

    @Test
    fun theChoiceSurvivesARestart_andLeavesWithTheAccount() {
        val storage = InMemorySnapshotStorage()
        LocalStore(storage).setAccountSetting("accountCharacter", "WOMAN", T0)
        val reopened = LocalStore(storage)
        assertEquals("WOMAN", reopened.accountSetting("accountCharacter"))
        assertEquals(1, reopened.pendingCount)
        reopened.clearForFreshPull()
        assertNull(reopened.accountSetting("accountCharacter"))
        assertEquals(0, reopened.pendingCount)
    }
}
