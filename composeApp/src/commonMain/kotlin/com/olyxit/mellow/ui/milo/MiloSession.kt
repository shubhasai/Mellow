package com.olyxit.mellow.ui.milo

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.olyxit.mellow.shared.ai.MiloTurn

/** What happened to a turn's preview card. */
internal enum class Resolution { OPEN, ADDED, DISMISSED }

/** One exchange on screen: what the user said and, once it arrives, Milo's turn. */
@Stable
internal class MiloEntry(val message: String, val deep: Boolean) {
    /** The earlier entry whose open draft plan this message changes, if any. */
    var revises: MiloEntry? = null

    var turn by mutableStateOf<MiloTurn?>(null)
    var failed by mutableStateOf<String?>(null)

    /** The applied batch was undone. */
    var undone by mutableStateOf(false)

    var pending by mutableStateOf(Resolution.OPEN)
    var confirmedBatchId by mutableStateOf<String?>(null)
    var confirmedUndone by mutableStateOf(false)

    /** The cloud-consent card was answered ("Not now"); retries reset the turn instead. */
    var consentDeclined by mutableStateOf(false)
    var savedToNotes by mutableStateOf(false)

    /** Labels of the findings' suggested changes already shown as a card to confirm. */
    var proposedChanges by mutableStateOf(emptySet<String>())

    val thinking: Boolean get() = turn == null && failed == null
}

/** The conversation for one opened Milo screen. */
@Stable
internal class MiloSession {
    val entries = mutableStateListOf<MiloEntry>()

    /** The prefill was sent / the opening focus was given. */
    var opened = false
}

/**
 * Keeps each Milo screen's conversation while its route is still on the back stack, so going
 * to a task's notes and back keeps the chat, and a reply still arrives if the user stepped
 * away mid-turn. Keyed by the route instance (identity, not equality): opening Milo again
 * pushes a new instance and starts fresh. Only the last few are kept.
 */
internal object MiloSessions {
    private val held = ArrayList<Pair<Any, MiloSession>>()

    fun forOwner(owner: Any): MiloSession {
        held.firstOrNull { it.first === owner }?.let { return it.second }
        val session = MiloSession()
        held += owner to session
        while (held.size > 4) held.removeAt(0)
        return session
    }
}
