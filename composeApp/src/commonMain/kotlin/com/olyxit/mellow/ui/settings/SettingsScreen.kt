package com.olyxit.mellow.ui.settings

import kotlinx.coroutines.delay

import androidx.compose.runtime.LaunchedEffect

import androidx.compose.ui.platform.LocalUriHandler

import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.home.hhmm
import kotlinx.datetime.toLocalDateTime
import com.olyxit.mellow.shared.ai.ModelChoice
import com.olyxit.mellow.ui.milo.autoModelSummary
import com.olyxit.mellow.ui.milo.label
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.DebugHarness
import com.olyxit.mellow.currentPlatformName
import com.olyxit.mellow.isDeveloperBuild
import com.olyxit.mellow.askForNotifications
import com.olyxit.mellow.healthAvailable
import com.olyxit.mellow.readHealth
import com.olyxit.mellow.remindersAvailable
import com.olyxit.mellow.notificationsNeedATap
import com.olyxit.mellow.scheduleReminders
import com.olyxit.mellow.shared.MellowInfo
import com.olyxit.mellow.ui.health.ago
import com.olyxit.mellow.shared.engine.ReminderPlanner
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.sync.SyncOutcome
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.MiloVoice
import com.olyxit.mellow.ui.components.GlassIconButton
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TwoPane
import com.olyxit.mellow.ui.components.panelSplits
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.coroutines.launch

private enum class Op { ACCOUNT, SYNC, HEALTH, REMINDERS, DELETE }

private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

fun MiloVoice.label(): String = when (this) {
    MiloVoice.ONLY_WHEN_ASKED -> "Only when asked"
    MiloVoice.A_LITTLE -> "A little"
    MiloVoice.MORE -> "More"
}

fun CloudConsent.label(): String = when (this) {
    CloudConsent.ASK -> "Ask each time"
    CloudConsent.ALWAYS -> "Always allow"
    CloudConsent.NEVER -> "Never, on-device only"
}

/** The sentence under each choice, the same in Milo's settings and in onboarding. */
fun MiloVoice.description(): String = when (this) {
    MiloVoice.ONLY_WHEN_ASKED -> "Milo stays quiet on Home until you ask"
    MiloVoice.A_LITTLE -> "One thought at a time, beside Milo on Home"
    MiloVoice.MORE -> "Milo also speaks up after a log and as the week goes on"
}

fun CloudConsent.description(): String = when (this) {
    CloudConsent.ASK -> "Milo answers on this device. Cloud features like Plan Builder ask first"
    CloudConsent.ALWAYS -> "Milo tries this device first and uses the cloud when it needs to"
    CloudConsent.NEVER -> "Nothing leaves this device. Plan Builder is switched off"
}

/**
 * Plans the next 7 days of reminders and hands them to this device (asking for permission the
 * first time). Returns the platform's one-line summary. Settings and onboarding both use it.
 */
suspend fun scheduleRemindersOnDevice(app: AppState): String {
    // The person asked for reminders here: from now on the app keeps them up to date itself.
    app.store.setSetting(KEY_REMINDERS_ON, "1")
    return planReminders(app)
}

/** Set on this device once the person has asked for reminders (Settings or onboarding). */
private const val KEY_REMINDERS_ON = "remindersOn"

/**
 * Brings this device's reminders up to date with the tasks as they are now, if the person has
 * turned reminders on here. Never asks for permission by itself. The app calls it when it comes
 * to the front and when it is left, so a new or changed task is covered without a trip to Settings.
 */
suspend fun refreshRemindersOnDevice(app: AppState) {
    if (!remindersAvailable() || app.store.setting(KEY_REMINDERS_ON) != "1") return
    runCatching { planReminders(app) }
}

/**
 * Right after sign-in (onboarding, or Google sign-in from Settings): asks for the access this
 * device does not have yet, one system screen after the other, health first. Health Connect or
 * Apple Health shows its screen only for permissions not granted, and only once per install;
 * the notification prompt only appears when notifications are off. With [reminders] false (the
 * person switched reminders off during setup) only health is asked for.
 */
suspend fun askForMissingAccess(app: AppState, reminders: Boolean = true) {
    // Let the screen settle (the sheet sliding to Home) before a system screen covers it.
    delay(700)
    if (healthAvailable()) runCatching { readHealth(1) }
    // A browser only asks from a tap: there Milo offers it on Home instead (see miloThought).
    if (reminders && remindersAvailable() && !notificationsNeedATap()) {
        // Asked for even with no tasks yet (planning nothing would never show the prompt).
        runCatching { askForNotifications() }
        runCatching { scheduleRemindersOnDevice(app) }
    }
}

/** Removes every reminder this device has waiting (the account is leaving). */
suspend fun clearRemindersOnDevice(app: AppState) {
    if (!remindersAvailable() || app.store.setting(KEY_REMINDERS_ON) != "1") return
    scheduleReminders(emptyList())
}

private suspend fun planReminders(app: AppState): String {
    val now = app.nowLocal()
    val nowTime = now.hour.toString().padStart(2, '0') + ":" + now.minute.toString().padStart(2, '0')
    val planned = ReminderPlanner.plan(app.evaluator, now.date, nowTime, days = 7)
    return scheduleReminders(planned)
}

@Composable
fun SettingsScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf<Op?>(null) }
    var accountNote by remember { mutableStateOf<String?>(null) }
    var discardConfirmed by remember { mutableStateOf(false) }
    var syncNote by remember { mutableStateOf<String?>(null) }
    var healthNote by remember { mutableStateOf<String?>(null) }
    var remindersNote by remember { mutableStateOf<String?>(null) }
    var resetArmed by remember { mutableStateOf(false) }
    var deleteArmed by remember { mutableStateOf(false) }
    var deleteNote by remember { mutableStateOf<String?>(null) }
    val uri = LocalUriHandler.current
    // "Tap again to delete" stays armed for a few seconds only.
    LaunchedEffect(deleteArmed) {
        if (deleteArmed) {
            delay(8_000)
            deleteArmed = false
        }
    }
    var resetNote by remember { mutableStateOf<String?>(null) }

    /** Runs [block] once at a time; a failure becomes a calm line instead of a crash. */
    fun run(op: Op, onError: (String) -> Unit, block: suspend () -> Unit) {
        if (busy != null) return
        busy = op
        scope.launch {
            try {
                block()
            } catch (e: Throwable) {
                onError(e.message?.let { "That did not work: $it" } ?: "That did not work. Try again in a moment.")
            } finally {
                busy = null
            }
        }
    }

    // Reading the revision makes the counts below refresh after every write.
    app.revision
    val waiting = app.store.pendingCount
    val heldBack = app.store.heldBackHealthCount
    val account = app.account
    val signedInWithGoogle = account?.isGuest == false

    SceneSheetScaffold(Scene.HOME, showMilo = false) {
        SheetHeader(title = "Settings")

        // On a wide panel the groups sit in two columns.
        TwoPane(
            start = {
                // ------------------------------------------------------------ Account
                Group("Account") {
                    SettingsRow(
                        title = when {
                            account == null -> "Not signed in"
                            account.isGuest -> "Guest"
                            else -> account.label ?: "Google account"
                        },
                        subtitle = when {
                            account == null -> "Your data is kept on this device"
                            account.isGuest -> "Sign in with Google to keep your data across devices"
                            else -> "Signed in with Google"
                        }
                    )
                    SettingsRow(
                        title = when {
                            !signedInWithGoogle -> "Sign in with Google"
                            discardConfirmed -> "Sign out and discard"
                            else -> "Sign out"
                        },
                        note = accountNote,
                        enabled = busy == null || busy == Op.ACCOUNT,
                        onClick = {
                            run(Op.ACCOUNT, { accountNote = it }) {
                                when (val change = changeAccount(app, discardConfirmed)) {
                                    is AccountChange.NeedsDiscardConfirm -> {
                                        discardConfirmed = true
                                        accountNote = "${plural(change.unsaved, "change")} on this device ${if (change.unsaved == 1) "has" else "have"} not been uploaded " +
                                            "and would be lost. Tap again to sign out anyway."
                                    }
                                    AccountChange.SignedOut -> {
                                        discardConfirmed = false
                                        accountNote = "Signed out. This device's copy of the account's data was removed."
                                    }
                                    is AccountChange.SignedIn -> {
                                        discardConfirmed = false
                                        app.scope.launch { askForMissingAccess(app) }
                                        accountNote = if (change.sameUser) {
                                            "Signed in as ${describeAccount(change.account)}. Your data now belongs to this account."
                                        } else {
                                            "Signed in as ${describeAccount(change.account)}, an existing account. Its data is syncing to this device."
                                        }
                                    }
                                    is AccountChange.Failed -> {
                                        discardConfirmed = false
                                        accountNote = change.message
                                    }
                                }
                            }
                        },
                        trailing = if (busy == Op.ACCOUNT) ({ RowStatus("Working…") }) else null
                    )
                    if (account != null) SettingsRow(
                        title = when {
                            deleteArmed -> "Tap again to delete for good"
                            signedInWithGoogle -> "Delete account"
                            else -> "Delete my data"
                        },
                        subtitle = if (deleteArmed) {
                            "Removes every task, log, note and photo from Mellow's server and this device. This cannot be undone."
                        } else {
                            "Removes your tasks, logs, notes and photos everywhere"
                        },
                        note = deleteNote,
                        color = MellowColors.Error,
                        enabled = busy == null || busy == Op.DELETE,
                        onClick = {
                            if (!deleteArmed) {
                                deleteArmed = true
                                deleteNote = null
                            } else {
                                deleteArmed = false
                                run(Op.DELETE, { deleteNote = it }) {
                                    deleteNote = deleteAccount(app)
                                }
                            }
                        },
                        trailing = if (busy == Op.DELETE) ({ RowStatus("Deleting…") }) else null
                    )
                }

                // ------------------------------------------------------------ Sync
                Group("Sync") {
                    SettingsRow(
                        title = "Back up on its own",
                        subtitle = when {
                            app.autoSync != true -> "Changes wait until you tap Sync now"
                            app.syncProblem != null && waiting > 0 -> "Could not reach the server; it will try again. Nothing is lost"
                            else -> "Changes upload a few seconds after you make them"
                        },
                        trailing = { SageSwitch(checked = app.autoSync == true, onCheckedChange = { app.chooseAutoSync(it) }) }
                    )
                    SettingsRow(
                        title = "Sync now",
                        subtitle = buildString {
                            append(if (waiting == 0) "Everything is uploaded" else "${plural(waiting, "change")} waiting")
                            if (heldBack > 0) append(" · ${plural(heldBack, "health reading")} kept on this device")
                            app.lastSyncedAt?.let { append(" · last synced ${clockLabel(hhmm(it.toLocalDateTime(app.timeZone)))}") }
                        },
                        note = syncNote,
                        enabled = busy == null || busy == Op.SYNC,
                        onClick = {
                            run(Op.SYNC, { syncNote = it }) {
                                syncNote = when (val outcome = app.syncNow()) {
                                    is SyncOutcome.Synced -> "Uploaded ${outcome.uploaded}, downloaded ${outcome.downloaded}."
                                    SyncOutcome.NotSignedIn -> "Not signed in, so there is nothing to sync with."
                                    is SyncOutcome.Failed -> "Could not sync: ${outcome.message} Your changes are still queued."
                                }
                            }
                        },
                        trailing = if (busy == Op.SYNC) ({ RowStatus("Syncing…") }) else null
                    )
                }

                // ------------------------------------------------------------ Health
                Group("Health") {
                    SettingsRow(
                        title = "Import from ${app.healthLabel}",
                        subtitle = when {
                            !app.healthAvailable -> "Not available on this device"
                            app.healthSyncing -> "Reading now"
                            app.healthUpdatedAt != null -> "Connected tasks, last 7 days · updated ${ago(app.healthUpdatedAt!!, app.now(), app.timeZone)}"
                            else -> "Connected tasks, the last 7 days. It also runs on its own."
                        },
                        note = healthNote,
                        enabled = busy == null || busy == Op.HEALTH,
                        onClick = {
                            run(Op.HEALTH, { healthNote = it }) {
                                val status = app.syncHealth(force = true)
                                healthNote = when {
                                    !app.healthAvailable -> "${app.healthLabel} cannot be read on this device."
                                    status == null -> "No task is connected yet. Choose “Fill in from” when you create or edit a task."
                                    status.result == null -> status.message ?: "Could not read ${app.healthLabel} just now."
                                    else -> buildString {
                                        val result = status.result
                                        append("${plural(status.readings, "reading")}, ${plural(result.logsWritten, "entry", "entries")} ")
                                        append("on ${plural(result.targetsTouched, "task")}")
                                        if (result.manualLogsReplaced > 0) append(", replacing ${result.manualLogsReplaced} entered by hand")
                                        append(".")
                                        status.message?.let { append(" $it") }
                                    }
                                }
                            }
                        },
                        trailing = if (busy == Op.HEALTH || app.healthSyncing) ({ RowStatus("Reading…") }) else null
                    )
                    SettingsRow(
                        title = "Share health readings across devices",
                        subtitle = if (app.healthUpload) {
                            "Steps and other readings sync with your account, so your other devices show them"
                        } else {
                            "Steps and other readings stay on this device only"
                        },
                        trailing = { SageSwitch(checked = app.healthUpload, onCheckedChange = { app.healthUpload = it; app.changed() }) }
                    )
                }
            },
            end = {
                // ------------------------------------------------------------ Reminders
                if (remindersAvailable()) Group("Reminders") {
                    SettingsRow(
                        title = "Reminders on this device",
                        subtitle = "Turns them on and plans the next 7 days. Mellow keeps them up to date after that.",
                        note = remindersNote,
                        enabled = busy == null || busy == Op.REMINDERS,
                        onClick = {
                            run(Op.REMINDERS, { remindersNote = it }) {
                                remindersNote = scheduleRemindersOnDevice(app)
                            }
                        },
                        trailing = if (busy == Op.REMINDERS) ({ RowStatus("Scheduling…") }) else null
                    )
                }

                // ------------------------------------------------------------ Templates
                Group("Templates") {
                    SettingsRow(
                        title = "Template library",
                        subtitle = "Ready-made targets to start from",
                        onClick = { nav.push(Route.Templates) }
                    )
                }

                // ------------------------------------------------------------ Character
                Group("Your character") {
                    CharacterPicker(selected = app.character, onSelect = { app.character = it })
                }

                // ------------------------------------------------------------ Milo
                Group("Milo") {
                    SettingsRow(
                        title = "How much Milo speaks",
                        subtitle = "${app.miloVoice.label()} · cloud: ${app.consent.label().lowercase()} · model: ${app.modelChoice.label().lowercase()}",
                        onClick = { nav.push(Route.MiloSettings) }
                    )
                }

                // ------------------------------------------------------------ About
                Group("About") {
                    SettingsRow(title = MellowInfo.APP_NAME, subtitle = "Version ${MellowInfo.VERSION} · ${currentPlatformName()}")
                    SettingsRow(title = "Privacy policy", onClick = { runCatching { uri.openUri(MellowInfo.PRIVACY_URL) } })
                    SettingsRow(title = "Terms of use", onClick = { runCatching { uri.openUri(MellowInfo.TERMS_URL) } })
                    // Development builds only: both of these can replace or drop real data.
                    if (isDeveloperBuild()) SettingsRow(title = "Developer tools", subtitle = "The test bench for Milo, sync and health", onClick = { nav.push(Route.Debug) })
                    if (isDeveloperBuild()) SettingsRow(
                        title = if (resetArmed) "Tap again to reset" else "Reset demo data",
                        subtitle = if (resetArmed) "Replaces everything on this device with the demo plans" else "Start over with the sample plans",
                        note = resetNote,
                        enabled = busy == null,
                        onClick = {
                            if (!resetArmed) {
                                resetArmed = true
                                resetNote = null
                            } else {
                                resetArmed = false
                                resetNote = try {
                                    app.seedDemo()
                                    "Demo data restored."
                                } catch (e: Throwable) {
                                    "That did not work: ${e.message}"
                                }
                            }
                        }
                    )
                }
            }
        )
    }
}

/** A section name with its rows. */
@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(title)
        content()
    }
}

@Composable
fun MiloSettingsScreen() {
    val nav = LocalNavigator.current
    val app = LocalAppState.current
    SceneSheetScaffold(Scene.HOME) {
        SheetHeader(title = "How much Milo speaks up", kicker = "Settings · Milo")

        // On a wide panel how much Milo speaks and the cloud choice sit side by side.
        val split = panelSplits()
        TwoPane(
            start = {
                Column(Modifier.fillMaxWidth()) {
                    if (split) SectionLabel("Speaking")
                    ChoiceRow(
                        title = MiloVoice.ONLY_WHEN_ASKED.label(),
                        description = MiloVoice.ONLY_WHEN_ASKED.description(),
                        selected = app.miloVoice == MiloVoice.ONLY_WHEN_ASKED,
                        onSelect = { app.miloVoice = MiloVoice.ONLY_WHEN_ASKED }
                    )
                    ChoiceRow(
                        title = MiloVoice.A_LITTLE.label(),
                        description = MiloVoice.A_LITTLE.description(),
                        selected = app.miloVoice == MiloVoice.A_LITTLE,
                        onSelect = { app.miloVoice = MiloVoice.A_LITTLE }
                    )
                    ChoiceRow(
                        title = MiloVoice.MORE.label(),
                        description = MiloVoice.MORE.description(),
                        selected = app.miloVoice == MiloVoice.MORE,
                        onSelect = { app.miloVoice = MiloVoice.MORE }
                    )
                }
            },
            end = {
                Column(Modifier.fillMaxWidth()) {
                    SectionLabel("Cloud")
                    ChoiceRow(
                        title = CloudConsent.ASK.label(),
                        description = CloudConsent.ASK.description(),
                        selected = app.consent == CloudConsent.ASK,
                        onSelect = { app.consent = CloudConsent.ASK }
                    )
                    ChoiceRow(
                        title = CloudConsent.ALWAYS.label(),
                        description = CloudConsent.ALWAYS.description(),
                        selected = app.consent == CloudConsent.ALWAYS,
                        onSelect = { app.consent = CloudConsent.ALWAYS }
                    )
                    ChoiceRow(
                        title = CloudConsent.NEVER.label(),
                        description = CloudConsent.NEVER.description(),
                        selected = app.consent == CloudConsent.NEVER,
                        onSelect = { app.consent = CloudConsent.NEVER }
                    )
                }

                Column(Modifier.fillMaxWidth()) {
                    SectionLabel("Model")
                    ChoiceRow(
                        title = "Auto",
                        description = "Milo picks. Right now: ${autoModelSummary(app)}",
                        selected = app.modelChoice == ModelChoice.AUTO,
                        onSelect = { app.modelChoice = ModelChoice.AUTO }
                    )
                    ChoiceRow(
                        title = "This device",
                        description = "Always the model on this device. Nothing is sent anywhere",
                        selected = app.modelChoice == ModelChoice.ON_DEVICE,
                        onSelect = { app.modelChoice = ModelChoice.ON_DEVICE }
                    )
                    ChoiceRow(
                        title = "Cloud",
                        description = if (app.consent == CloudConsent.NEVER) "Not available while cloud is set to never" else "Always the cloud model, for every message",
                        selected = app.modelChoice == ModelChoice.CLOUD,
                        onSelect = { app.modelChoice = ModelChoice.CLOUD }
                    )
                }

                Column(Modifier.fillMaxWidth()) {
                    SectionLabel("History")
                    val kept = app.chatHistory(all = true).size
                    SettingsRow(
                        title = "Earlier with Milo",
                        subtitle = if (kept == 0) "Nothing kept yet. Conversations stay on this device" else "$kept kept on this device, for 90 days. Never uploaded",
                        onClick = { nav.push(Route.MiloHistory()) }
                    )
                }

                Text(
                    "When Milo uses the cloud, your message and the parts of your plans it needs to answer are sent to " +
                        "Google's Gemini models through Firebase. When it answers on this device, nothing is sent anywhere.",
                    style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted)
                )
            }
        )
    }
}

@Composable
fun DebugScreen() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    Box(Modifier.fillMaxSize().background(MellowColors.Cream).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GlassIconButton(MellowIcons.Back, "Back", { nav.pop() })
                Text("Developer tools", style = MellowTheme.type.title)
            }
            MiloEmotionBench(app)
            DebugHarness(app, Modifier.weight(1f))
        }
    }
}
