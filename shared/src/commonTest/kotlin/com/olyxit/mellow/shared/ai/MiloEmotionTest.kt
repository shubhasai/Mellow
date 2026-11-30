package com.olyxit.mellow.shared.ai

import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.shared.model.MiloMood
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MiloEmotionTest {

    @Test
    fun aModelCanOnlyPickFromTheFixedSet() {
        assertEquals(MiloEmotion.HAPPY, MiloEmotion.fromModel(" happy "))
        assertNull(MiloEmotion.fromModel("ecstatic"))
        assertNull(MiloEmotion.fromModel(null))
        // States only the app can know are not the model's to choose.
        assertNull(MiloEmotion.fromModel("LISTENING"))
        assertNull(MiloEmotion.fromModel("ASLEEP"))
    }

    @Test
    fun aReplyCarriesItsMoodAndWorksWithoutOne() {
        val with = AiResponseParser.parse("""{"mentions":[],"actions":[],"reply":"Nice work.","mood":"CHEERING"}""")
        assertEquals("CHEERING", with.response.mood)
        assertEquals("Nice work.", with.response.reply)
        assertNull(AiResponseParser.parse("""{"mentions":[],"actions":[],"reply":"Hi."}""").response.mood)
    }

    @Test
    fun theDayPicksMilosEmotion() {
        assertEquals(MiloEmotion.CALM, MiloMood.fromDay(hour = 10, minutesToNext = null, openCount = 3, doneCount = 0))
        assertEquals(MiloEmotion.NUDGING, MiloMood.fromDay(hour = 10, minutesToNext = 20, openCount = 3, doneCount = 0))
        assertEquals(MiloEmotion.NUDGING, MiloMood.fromDay(hour = 10, minutesToNext = -10, openCount = 3, doneCount = 0))
        assertEquals(MiloEmotion.CONCERNED, MiloMood.fromDay(hour = 10, minutesToNext = -45, openCount = 3, doneCount = 0))
        assertEquals(MiloEmotion.HAPPY, MiloMood.fromDay(hour = 18, minutesToNext = null, openCount = 0, doneCount = 4))
        assertEquals(MiloEmotion.SLEEPY, MiloMood.fromDay(hour = 22, minutesToNext = null, openCount = 0, doneCount = 4))
        assertEquals(MiloEmotion.ASLEEP, MiloMood.fromDay(hour = 3, minutesToNext = null, openCount = 0, doneCount = 0))
        // A dose due at night still wakes Milo.
        assertEquals(MiloEmotion.NUDGING, MiloMood.fromDay(hour = 23, minutesToNext = 5, openCount = 1, doneCount = 0))
    }

    @Test
    fun miloIsAwakeWhileItHasSomethingToSay() {
        assertEquals(MiloEmotion.CALM, MiloMood.fromDay(hour = 3, minutesToNext = null, openCount = 0, doneCount = 0, speaking = true))
        assertEquals(MiloEmotion.CALM, MiloMood.fromDay(hour = 23, minutesToNext = null, openCount = 2, doneCount = 1, speaking = true))
        // By day a thought changes nothing.
        assertEquals(MiloEmotion.HAPPY, MiloMood.fromDay(hour = 18, minutesToNext = null, openCount = 0, doneCount = 4, speaking = true))
    }

    @Test
    fun finishingTasksMovesMiloForAMoment() {
        assertEquals(MiloEmotion.HAPPY, MiloMood.onProgress(openBefore = 3, doneBefore = 1, open = 2, done = 2))
        assertEquals(MiloEmotion.DANCING, MiloMood.onProgress(openBefore = 1, doneBefore = 3, open = 0, done = 4))
        // An undo, a new task, or a new day is not a reason to celebrate.
        assertNull(MiloMood.onProgress(openBefore = 2, doneBefore = 2, open = 3, done = 1))
        assertNull(MiloMood.onProgress(openBefore = 2, doneBefore = 2, open = 3, done = 2))
        assertNull(MiloMood.onProgress(openBefore = 0, doneBefore = 4, open = 5, done = 0))
    }
}
