package com.olyxit.mellow.ui.settings

import com.olyxit.mellow.Account
import com.olyxit.mellow.signInWithGoogle
import com.olyxit.mellow.signOutToGuest
import com.olyxit.mellow.ui.AppState

/** Who is signed in, in a few words: "a guest", "ana@example.com". */
fun describeAccount(who: Account?): String = when {
    who == null -> "nobody"
    who.isGuest -> "a guest"
    else -> who.label ?: "a Google account"
}

/** What happened when the account button was pressed. */
sealed interface AccountChange {
    /** Signing out would throw away [unsaved] changes that are not uploaded; ask again before discarding. */
    data class NeedsDiscardConfirm(val unsaved: Int) : AccountChange

    /** Signed out; this device's copy of the old account's data was removed. */
    data object SignedOut : AccountChange

    /**
     * Signed in. [sameUser] means the guest was upgraded in place and keeps its data;
     * otherwise a sync with the existing account has already been tried (unless the caller
     * asked to run it itself, see [changeAccount]).
     */
    data class SignedIn(val account: Account?, val sameUser: Boolean) : AccountChange

    data class Failed(val message: String) : AccountChange
}

/**
 * Google sign-in, or sign-out back to a guest when a Google account is signed in.
 *
 * Signing out first uploads what is still waiting, because the data on this device belongs to
 * the account being left. If changes remain after that, nothing happens until the caller asks
 * again with [discardConfirmed] set. After a successful sign-out the local store is cleared so
 * the old account's data cannot end up in the next user's account.
 *
 * Signing in to an existing account syncs straight away unless [syncAfterSignIn] is false, for a
 * caller that runs that sync itself to show its progress (onboarding's "Bringing your things back").
 */
suspend fun changeAccount(app: AppState, discardConfirmed: Boolean, syncAfterSignIn: Boolean = true): AccountChange {
    val before = app.account?.uid
    val signingOut = app.account?.isGuest == false
    if (signingOut) {
        app.syncNow()
        // Only real changes can be lost. Health readings kept on this device are a copy of what
        // the health store holds and come back with the next import, so they do not count.
        // Photos still waiting to upload are changes too.
        val unsaved = app.store.pendingCount + app.media.pendingCount
        if (unsaved > 0 && !discardConfirmed) return AccountChange.NeedsDiscardConfirm(unsaved)
    }
    val result = if (signingOut) signOutToGuest() else signInWithGoogle()
    // Signing out can leave Google and then fail to start a guest (offline, say). The account
    // has still left this device, so its data must go too; only a sign-out that did not happen
    // (the Google account is still signed in) is a failure.
    val left = signingOut && result.account?.isGuest != false
    app.account = if (left) result.account else result.account ?: app.account
    if (!left) result.error?.let { return AccountChange.Failed(it) }
    if (signingOut) {
        app.mutate { clearForFreshPull() }
        // What Milo remembered of the conversations belonged to that account as well.
        app.milo.forgetConversations()
        // So did its reminders: none may fire here with its task names.
        runCatching { clearRemindersOnDevice(app) }
        // The photos kept on this device belonged to the account that left.
        runCatching { app.media.clearDevice() }
        // Its preferences left with it: back to the defaults until the next account brings its own.
        app.applyAccountSettings()
        // Signed out means starting over: back to the welcome and sign-in screens.
        app.showOnboardingAgain()
        return AccountChange.SignedOut
    }
    app.changed()
    val sameUser = result.account?.uid == before
    // An existing account has data on the server: bring it here straight away. A failure is
    // not fatal, the next sync picks it up.
    if (syncAfterSignIn && !sameUser && result.account != null) runCatching { app.syncNow() }
    return AccountChange.SignedIn(result.account, sameUser)
}
