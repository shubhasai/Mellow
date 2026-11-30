package com.olyxit.mellow.shared.model

/**
 * The fixed set of ways Milo can look. Each one has its own animation in the UI (see
 * `AnimatedMilo`); nothing outside this list can be shown, whoever picks it.
 *
 * Two things pick an emotion. Rules ([MiloMood.fromDay]) give the one Milo wears on its own,
 * from the time and what is due. A model may name one in its reply ("mood"), which is read with
 * [fromModel] and shown for a short while over the rule's choice.
 */
enum class MiloEmotion(val hint: String) {
    CALM("nothing needs saying"),
    HAPPY("something went well"),
    CHEERING("a goal was reached"),
    CURIOUS("asking the user a question"),
    THINKING("working something out"),
    LISTENING("the user is speaking"),
    NUDGING("something is due soon"),
    CONCERNED("something was missed or is slipping"),
    SLEEPY("it is late"),
    ASLEEP("it is night");

    companion object {
        /** The emotions a model may choose from; the others are states only the app can know. */
        val FOR_MODEL: List<MiloEmotion> = listOf(CALM, HAPPY, CHEERING, CURIOUS, NUDGING, CONCERNED, SLEEPY)

        /** What a model wrote, as an emotion; null for nothing, or anything outside [FOR_MODEL]. */
        fun fromModel(text: String?): MiloEmotion? {
            val name = text?.trim()?.uppercase() ?: return null
            return FOR_MODEL.firstOrNull { it.name == name }
        }
    }
}

/** The fixed set of people the account's character can be. Chosen once by the user. */
enum class AccountCharacter { MAN, WOMAN, BOY, GIRL, OLDER_MAN, OLDER_WOMAN }

/** The rules that pick Milo's emotion when no model has. */
object MiloMood {
    /** From this hour Milo is drowsy; from [ASLEEP_FROM] to [AWAKE_FROM] it sleeps. */
    const val SLEEPY_FROM = 22
    const val ASLEEP_FROM = 0
    const val AWAKE_FROM = 6

    /** Something due within this many minutes makes Milo nudge. */
    const val SOON_MINUTES = 30

    /** True in the hours Milo (and the bedroom scene) keep for the night. */
    fun isNight(hour: Int): Boolean = hour >= SLEEPY_FROM || hour < AWAKE_FROM

    /**
     * Milo's emotion from the day alone.
     *
     * [minutesToNext] is how long until the next task with a time (negative once it has passed),
     * null when nothing open has a time. [openCount] and [doneCount] are today's tasks.
     */
    fun fromDay(hour: Int, minutesToNext: Int?, openCount: Int, doneCount: Int): MiloEmotion = when {
        // Something timed is close or just passed: that outranks the hour.
        minutesToNext != null && minutesToNext < -SOON_MINUTES -> MiloEmotion.CONCERNED
        minutesToNext != null && minutesToNext <= SOON_MINUTES -> MiloEmotion.NUDGING
        hour in ASLEEP_FROM until AWAKE_FROM -> MiloEmotion.ASLEEP
        hour >= SLEEPY_FROM -> MiloEmotion.SLEEPY
        openCount == 0 && doneCount > 0 -> MiloEmotion.HAPPY
        else -> MiloEmotion.CALM
    }
}
