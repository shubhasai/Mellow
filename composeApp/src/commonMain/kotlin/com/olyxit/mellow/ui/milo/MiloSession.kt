package com.olyxit.mellow.ui.milo

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.olyxit.mellow.shared.ai.MiloTurn
import com.olyxit.mellow.shared.store.ChatRecord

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

    /** Set when an undo left something as it is because it had been changed since. */
    var undoNote by mutableStateOf<String?>(null)

    var pending by mutableStateOf(Resolution.OPEN)
    var confirmedBatchId by mutableStateOf<String?>(null)
    var confirmedUndone by mutableStateOf(false)

    /** The cloud-consent card was answered ("Not now"); retries reset the turn instead. */
    var consentDeclined by mutableStateOf(false)
    var savedToNotes by mutableStateOf(false)

    /** Labels of the findings' suggested changes already shown as a card to confirm. */
    var proposedChanges by mutableStateOf(emptySet<String>())

    /** A question Milo asked ("Which part of Medications?"): OPEN until an option or "none" is picked. */
    var choice by mutableStateOf(Resolution.OPEN)
    var choicePicked by mutableStateOf<String?>(null)
    var choiceBatchId by mutableStateOf<String?>(null)
    var choiceUndone by mutableStateOf(false)

    /** Set for an exchange reopened from the history: it is shown as it was, not re-run. */
    var stored: ChatRecord? = null

    val thinking: Boolean get() = stored == null && turn == null && failed == null
}

/** The conversation for one opened Milo screen. */
@Stable
internal class MiloSession {
    val entries = mutableStateListOf<MiloEntry>()

    /** The prefill was sent / the opening focus was given. */
    var opened = false

    /** The id of a reopened exchange to scroll to once it is laid out; null once done. */
    var scrollTo by mutableStateOf<String?>(null)

    /**
     * Shows the stored exchanges of [record]'s thread around it as this conversation, so the
     * user can read it again and carry on from it.
     */
    fun openFrom(record: ChatRecord, thread: List<ChatRecord>) {
        val at = thread.indexOfFirst { it.id == record.id }.takeIf { it >= 0 } ?: return
        entries.clear()
        thread.subList(maxOf(0, at - 10), minOf(thread.size, at + 6)).forEach { r ->
            entries += MiloEntry(r.message, r.deep).also { it.stored = r }
        }
        scrollTo = record.id
    }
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
