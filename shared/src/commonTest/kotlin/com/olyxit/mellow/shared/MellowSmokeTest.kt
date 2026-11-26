package com.olyxit.mellow.shared

import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class MellowSmokeTest {
    @Test
    fun metadataRoundTripAndDateSmokeTest() {
        val meta = MellowInfo.metadata()
        assertEquals("Mellow by Olyxit", meta.appName)
        assertEquals("com.olyxit.mellow", meta.packageId)
        assertEquals("Milo", meta.mascotName)

        val json = Json.encodeToString(meta)
        val decoded = Json.decodeFromString<AppMetadata>(json)
        assertEquals(meta, decoded)

        val kickoffDate = LocalDate(2026, 11, 26)
        assertEquals(2026, kickoffDate.year)
        assertEquals(Month.NOVEMBER, kickoffDate.month)
        assertEquals(26, kickoffDate.day)
    }
}
