package com.olyxit.mellow

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.ai.MiloTurn
import com.olyxit.mellow.shared.ai.PlannedAction
import com.olyxit.mellow.shared.ai.Platform
import com.olyxit.mellow.shared.connect.HealthSync
import com.olyxit.mellow.shared.engine.ReminderPlanner
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.sync.SyncOutcome
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.settings.AccountChange
import com.olyxit.mellow.ui.settings.changeAccount
import com.olyxit.mellow.ui.settings.describeAccount
import kotlinx.coroutines.launch

/**
 * Engine-first test bench: one prompt box, a few buttons and a log. It exercises the real
 * store, router, bridge and executor through the app's shared [AppState] (one store per app:
 * two stores over the same storage would overwrite each other), and tells it after every write.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugHarness(app: AppState, modifier: Modifier = Modifier) {
    val store = app.store
    val milo = app.milo
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val lines = remember { mutableStateListOf<String>() }
    val listState = rememberLazyListState()
    var input by remember { mutableStateOf("Spent 15 on lunch and took my 8am antibiotic") }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<List<PlannedAction>>(emptyList()) }
    var listening by remember { mutableStateOf(false) }
    var discardConfirmed by remember { mutableStateOf(false) }

    /** Google sign-in, or sign-out back to a guest when already signed in. */
    fun toggleAccount() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val change = changeAccount(app, discardConfirmed)
                lines += ""
                if (change is AccountChange.NeedsDiscardConfirm) {
                    discardConfirmed = true
                    lines += "Sign-out: ${change.unsaved} change(s) on this device are not uploaded and would be lost. Press Sign out again to discard them."
                    return@launch
                }
                discardConfirmed = false
                lines += when (change) {
                    is AccountChange.Failed -> "Sign-in: ✗ ${change.message}"
                    AccountChange.SignedOut -> {
                        pending = emptyList()
                        "Signed out. This device's copy of the account's data was removed; you are now a guest with nothing stored."
                    }
                    is AccountChange.SignedIn -> if (change.sameUser) {
                        "Signed in as ${describeAccount(change.account)}. Your guest data now belongs to this account."
                    } else {
                        "Signed in as ${describeAccount(change.account)}, an existing Mellow account. " +
                            "Sync merges this device into it; Wipe & pull replaces this device's data with the account's."
                    }
                    is AccountChange.NeedsDiscardConfirm -> ""
                }
            } catch (e: Throwable) {
                lines += "Sign-in failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun seed() {
        app.seedDemo()
        pending = emptyList()
        lines += "Seeded ${store.targets().size} targets and ${store.logs().size} logs."
    }

    fun show(turn: MiloTurn) {
        lines += "${turn.badge?.label ?: "—"}  (~${turn.estimatedPromptTokens} prompt tokens)"
        lines += "Milo: ${turn.reply}"
        turn.applied.forEach { lines += "  ✓ ${it.summary}" }
        turn.pending.forEach { lines += "  ? [${it.tier}] ${it.summary}" }
        turn.rejected.forEach { lines += "  ✗ ${it.action.type}: ${it.reason}" }
        turn.error?.let { lines += "  error: $it" }
        if (turn.droppedActions > 0) lines += "  ✗ ${turn.droppedActions} malformed action(s) skipped"
        turn.rawModelText?.let { raw ->
            val flat = raw.replace('\n', ' ')
            lines += "  raw: " + if (flat.length > 2000) flat.take(2000) + " … (${flat.length} chars, cut for display)" else flat
        }
        if (turn.pending.isNotEmpty()) lines += "  → ${turn.pending.size} action(s) waiting: press Confirm pending."
        pending = turn.pending
    }

    fun send(deep: Boolean) {
        val message = input.trim()
        if (message.isEmpty() || busy) return
        // Drop focus so the on-screen keyboard closes and the reply is visible.
        focusManager.clearFocus()
        busy = true
        lines += ""
        lines += "You${if (deep) " (Plan Builder)" else ""}: $message"
        scope.launch {
            try {
                // askMilo checks the connection and tells the app that data may have changed.
                show(app.askMilo(message, deep = deep))
            } catch (e: Throwable) {
                lines += "  failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun toggleVoice() {
        if (listening) {
            stopVoice()
            return
        }
        focusManager.clearFocus()
        listening = true
        lines += ""
        lines += "Listening… press Stop when you are done."
        startVoice(
            onPartial = { heard -> input = heard },
            onDone = { text, error ->
                listening = false
                if (text != null && text.isNotBlank()) {
                    input = text
                    lines += "Heard: $text"
                    send(deep = false)
                } else {
                    lines += "  voice: ${error ?: "nothing was heard"}"
                }
            }
        )
    }

    fun syncHealth() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val read = readHealth(days = 7)
                val result = HealthSync.apply(store, read.samples, app.now(), app.timeZone)
                app.changed()
                lines += ""
                lines += "Health: ${read.samples.size} readings → ${result.logsWritten} logs on ${result.targetsTouched} target(s)" +
                    if (result.manualLogsReplaced > 0) ", replacing ${result.manualLogsReplaced} hand-entered log(s)." else "."
                read.samples.groupBy { it.source }.forEach { (source, list) ->
                    lines += "  $source: ${list.size} buckets, latest ${list.maxBy { it.date }.date}"
                }
                read.message?.let { lines += "  $it" }
            } catch (e: Throwable) {
                lines += "  health failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    /** Uploads the outbox and merges remote changes. [wipeFirst] proves a full restore from the server. */
    fun runSync(wipeFirst: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                lines += ""
                if (wipeFirst) {
                    app.mutate { clearForFreshPull() }
                    pending = emptyList()
                    lines += "Wiped local data (nothing queued for upload). ${store.targets().size} targets left."
                }
                val waiting = store.pendingCount
                val held = store.heldBackHealthCount
                lines += "Sync → ${syncBaseUrl()} ($waiting row(s) waiting" +
                    (if (held > 0) ", $held health reading(s) kept on this device" else "") + ")"
                lines += when (val outcome = app.syncNow()) {
                    is SyncOutcome.Synced ->
                        "  ✓ uploaded ${outcome.uploaded}, downloaded ${outcome.downloaded}. Now ${store.targets().size} targets, ${store.pendingCount} waiting."
                    SyncOutcome.NotSignedIn -> "  ✗ not signed in, so there is nothing to sync against."
                    is SyncOutcome.Failed -> "  ✗ ${outcome.message} Your changes are still queued."
                }
            } catch (e: Throwable) {
                app.changed()
                lines += "  sync failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun syncReminders() {
        scope.launch {
            val now = app.nowLocal()
            val nowTime = now.hour.toString().padStart(2, '0') + ":" + now.minute.toString().padStart(2, '0')
            val planned = ReminderPlanner.plan(store.evaluator(), now.date, nowTime, days = 7)
            lines += ""
            lines += "Reminders: " + try {
                scheduleReminders(planned)
            } catch (e: Throwable) {
                "failed: ${e.message}"
            }
            planned.take(3).forEach { lines += "  ${it.date} ${it.time} · ${it.title}" }
        }
    }

    LaunchedEffect(Unit) {
        // Nothing is seeded on its own any more: a new install starts empty, with onboarding.
        lines += if (store.isEmpty()) "The store is empty. Use Reset demo data to add the demo plans." else "Loaded ${store.targets().size} targets from local storage."
        lines += "Bridge: ${describeBridgeStatus()}"
        app.account = currentAccount()
        lines += "Account: ${describeAccount(app.account)}."
        val remote = fetchRemoteAiConfig()
        if (remote != null) {
            milo.config = remote
            val budget = when (currentPlatform()) {
                Platform.IOS -> remote.iosInputTokenBudget
                Platform.ANDROID -> remote.androidInputTokenBudget
                Platform.WEB -> remote.webInputTokenBudget
            }
            lines += "Remote Config applied: fast=${remote.fastModel}, deep=${remote.deepModel}, on-device budget=$budget."
        } else {
            lines += "Remote Config not available; using built-in defaults."
        }
    }
    LaunchedEffect(lines.size) {
        if (lines.isNotEmpty()) listState.animateScrollToItem(lines.lastIndex)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            // Tapping anywhere outside the text field closes the keyboard.
            .pointerInput(Unit) { detectTapGestures(onTap = { focusManager.clearFocus() }) }
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("Milo debug harness · ${currentPlatformName()}", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Message to Milo") },
            minLines = 2
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { send(deep = false) }, enabled = !busy) { Text(if (busy) "Working…" else "Send") }
            Button(onClick = { send(deep = true) }, enabled = !busy) { Text("Plan Builder (cloud)") }
            if (voiceAvailable()) {
                OutlinedButton(onClick = { toggleVoice() }, enabled = listening || !busy) { Text(if (listening) "Stop" else "Voice") }
            }
            OutlinedButton(onClick = { syncHealth() }, enabled = !busy) { Text("Sync Health") }
            OutlinedButton(onClick = { syncReminders() }) { Text("Schedule reminders") }
            OutlinedButton(onClick = { toggleAccount() }, enabled = !busy) {
                val account = app.account
                Text(if (account?.isGuest == false) "Sign out (${account.label ?: "Google"})" else "Sign in with Google")
            }
            OutlinedButton(onClick = {
                app.healthUpload = !app.healthUpload
                app.changed()
                lines += if (app.healthUpload) "Health readings will be uploaded with the next sync." else "Health readings now stay on this device."
            }) { Text("Health upload: ${if (app.healthUpload) "on" else "off"}") }
            OutlinedButton(onClick = { runSync(wipeFirst = false) }, enabled = !busy) { Text("Sync") }
            OutlinedButton(onClick = { runSync(wipeFirst = true) }, enabled = !busy) { Text("Wipe & pull") }
            OutlinedButton(
                onClick = {
                    val batch = app.confirm(pending)
                    lines += if (batch != null) "Confirmed: ${batch.summary}" else "Nothing to confirm."
                    pending = emptyList()
                },
                enabled = pending.isNotEmpty()
            ) { Text("Confirm pending (${pending.size})") }
            OutlinedButton(onClick = {
                val batch = app.undo()
                lines += if (batch != null) "Undid: ${batch.summary}" else "Nothing to undo."
            }) { Text("Undo") }
            OutlinedButton(onClick = {
                app.consent = CloudConsent.entries[(app.consent.ordinal + 1) % CloudConsent.entries.size]
                lines += "Cloud consent is now ${app.consent}."
            }) { Text("Cloud consent: ${app.consent}") }
            OutlinedButton(onClick = {
                val evaluator = store.evaluator()
                val day = app.today()
                lines += ""
                lines += "Due today:"
                evaluator.targets.forEach { target ->
                    val result = evaluator.evaluate(target.id, day)
                    if (result.isDueOnDate) {
                        val progress = "${result.currentValue ?: "-"}/${result.targetValue ?: "-"}"
                        lines += "  ${target.title}: $progress ${target.unit} · ${result.status}"
                    }
                }
            }) { Text("Show today") }
            OutlinedButton(onClick = { seed() }) { Text("Reset demo data") }
            // Clears the onboarded flag and shows the first-run flow; no data is touched.
            OutlinedButton(onClick = { app.showOnboardingAgain() }) { Text("Show onboarding again") }
        }
        SelectionContainer(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState) {
                items(lines) { line ->
                    Text(line, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                }
            }
        }
    }
}
