package com.olyxit.mellow.ui.milo

import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.canFocusFieldsItself
import com.olyxit.mellow.isOnline
import com.olyxit.mellow.shared.ai.AiActionType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.TargetStatus
import com.olyxit.mellow.startVoice
import com.olyxit.mellow.stopVoice
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.MiloFace
import com.olyxit.mellow.ui.components.PillShape
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SecondaryButton
import com.olyxit.mellow.ui.components.SectionLabel
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.SmallPillButton
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.TwoPane
import com.olyxit.mellow.ui.components.LocalWideLayout
import androidx.compose.ui.unit.Dp
import com.olyxit.mellow.ui.components.glass
import com.olyxit.mellow.ui.components.quietClickable
import com.olyxit.mellow.ui.components.sceneFor
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import com.olyxit.mellow.shared.model.MiloEmotion
import com.olyxit.mellow.voiceAvailable
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The opened Milo bar and the conversation, in one screen. Before anything is typed it offers
 * quick logs and the two ways to make a plan (or, on a task, what Milo can do for it); while
 * typing it is the app's search; after a send it is the chat.
 */
@Composable
fun MiloScreen(
    targetId: String?,
    prefill: String?,
    deep: Boolean,
    startVoice: Boolean = false,
    /** A past exchange to reopen: its thread is shown around it, ready to carry on. */
    openRecordId: String? = null
) {
    val app = LocalAppState.current
    val nav = LocalNavigator.current

    // The route instance this screen was opened for: keeps the chat across a trip to notes and back.
    val owner = remember { nav.current.takeIf { it is Route.Milo } ?: Any() }
    val session = remember(owner) { MiloSessions.forOwner(owner) }

    val ev = app.evaluator
    val target = targetId?.let { ev.target(it) }
    if (targetId != null && target == null) {
        MissingTarget()
        return
    }
    val scene = if (target != null) sceneFor(target, ev) else Scene.HOME

    var input by remember { mutableStateOf(TextFieldValue("")) }
    var planMode by remember { mutableStateOf(deep && session.entries.isEmpty()) }
    var listening by remember { mutableStateOf(false) }
    var voiceNote by remember { mutableStateOf<String?>(null) }
    val focusRequester = remember { FocusRequester() }

    /** Puts the cursor in the input, where the platform can do that and still open a keyboard. */
    fun focusInput() {
        if (canFocusFieldsItself()) runCatching { focusRequester.requestFocus() }
    }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val scroll = rememberScrollState()
    fun isBusy() = session.entries.any { it.thinking }
    val busy = isBusy()

    fun run(entry: MiloEntry, allowOnce: Boolean = false) {
        entry.turn = null
        entry.failed = null
        app.showMood(MiloEmotion.THINKING, forMs = 90_000)
        app.scope.launch {
            try {
                val draft = entry.revises
                val turn = app.askMilo(entry.message, targetId, entry.deep, revising = draft?.turn?.pending.orEmpty(), allowCloudOnce = allowOnce)
                // The reply carries the whole revised plan, so the older card is replaced by it.
                if (draft != null && turn.pending.isNotEmpty()) {
                    draft.pending = Resolution.DISMISSED
                    app.setChatOutcome(draft.turn?.historyId, ChatOutcome.DISMISSED)
                }
                // A typed answer to an open question settles that question's card.
                turn.answersChoiceOf?.let { asked ->
                    session.entries.firstOrNull { it.turn?.historyId == asked }?.let { it.choice = Resolution.ADDED; it.choicePicked = null }
                }
                entry.turn = turn
                // The model's pick from the fixed set; without one, what the turn itself says.
                app.showMood(
                    turn.mood ?: when {
                        turn.error != null || turn.blocked != null -> MiloEmotion.CONCERNED
                        turn.pending.isNotEmpty() -> MiloEmotion.CURIOUS
                        turn.applied.isNotEmpty() -> MiloEmotion.HAPPY
                        else -> null
                    }
                )
            } catch (e: CancellationException) {
                app.showMood(null)
                throw e
            } catch (e: Throwable) {
                app.showMood(MiloEmotion.CONCERNED)
                entry.failed = if (!isOnline()) "You're offline, so Milo couldn't answer. Nothing was changed. Try again when you're back online."
                else "Milo couldn't get an answer just now. Nothing was changed. Try again in a moment."
            }
        }
    }

    fun send(raw: String, forceDeep: Boolean = false) {
        val text = raw.trim()
        if (text.isEmpty() || isBusy()) return
        if (listening) stopVoice()
        // A plan Milo proposed that is still waiting: this message changes it, it does not start over.
        val openDraft = session.entries.lastOrNull { e ->
            e.pending == Resolution.OPEN && e.turn?.pending.orEmpty().any { it.action.type == AiActionType.CREATE_TARGET }
        }
        // A plan asked for in the chat ("make me a 12-week plan") is Plan Builder, as from its row:
        // the same cloud consent card, "Allow once" and plan preview. Milo decides, from the same rule it uses.
        val typedPlan = openDraft == null && app.milo.startsPlan(text)
        val useDeep = forceDeep || planMode || typedPlan
        planMode = false
        voiceNote = null
        input = TextFieldValue("")
        focusManager.clearFocus()
        keyboard?.hide()
        session.scrollTo = null
        val entry = MiloEntry(text, useDeep || openDraft?.deep == true)
        entry.revises = openDraft
        session.entries += entry
        run(entry)
    }

    /** Reopens a past exchange here, with its thread around it, ready to carry on. */
    fun openPast(record: com.olyxit.mellow.shared.store.ChatRecord) {
        if (isBusy()) return
        session.openFrom(record, app.chatHistory(all = true).filter { it.thread == record.thread })
        focusInput()
    }

    fun prefillInput(text: String) {
        input = TextFieldValue(text, TextRange(text.length))
        focusInput()
    }

    fun toggleVoice() {
        if (listening) {
            stopVoice()
            app.showMood(null)
            return
        }
        focusManager.clearFocus()
        voiceNote = null
        listening = true
        app.showMood(MiloEmotion.LISTENING, forMs = 60_000)
        startVoice(
            onPartial = { heard -> input = TextFieldValue(heard, TextRange(heard.length)) },
            onDone = { text, error ->
                listening = false
                app.showMood(null)
                if (!text.isNullOrBlank()) {
                    if (isBusy()) input = TextFieldValue(text, TextRange(text.length)) else send(text)
                } else {
                    voiceNote = error ?: "Nothing was heard."
                }
            }
        )
    }

    LaunchedEffect(owner) {
        if (session.opened) return@LaunchedEffect
        session.opened = true
        val reopen = openRecordId?.let { id -> app.chatHistory(all = true).firstOrNull { it.id == id } }
        when {
            reopen != null -> {
                session.openFrom(reopen, app.chatHistory(all = true).filter { it.thread == reopen.thread })
                focusInput()
            }
            !prefill.isNullOrBlank() -> send(prefill, forceDeep = deep)
            // Opened from a mic button: start listening, and leave the keyboard down.
            startVoice && voiceAvailable() -> toggleVoice()
            else -> focusInput()
        }
    }
    DisposableEffect(Unit) { onDispose { if (listening) stopVoice() } }

    val last = session.entries.lastOrNull()
    LaunchedEffect(session.entries.size, last?.turn, last?.failed) {
        // A reopened conversation scrolls to the exchange that was tapped instead.
        if (session.scrollTo != null) return@LaunchedEffect
        delay(60)
        scroll.animateScrollTo(scroll.maxValue)
    }
    var reopenedAt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(reopenedAt) {
        val y = reopenedAt ?: return@LaunchedEffect
        delay(60)
        scroll.scrollTo(y)
        session.scrollTo = null
    }

    val actions = EntryActions(
        onUndo = { e ->
            e.undoNote = e.turn?.undoBatchId?.let { app.undo(it) }?.leftAsIsNote
            e.undone = true
            app.setChatOutcome(e.turn?.historyId, ChatOutcome.UNDONE)
        },
        onConfirm = { e ->
            val batch = e.turn?.pending?.let { app.confirm(it) }
            e.confirmedBatchId = batch?.id
            e.pending = Resolution.ADDED
            app.setChatOutcome(e.turn?.historyId, ChatOutcome.ADDED)
        },
        onDismissPending = { e ->
            e.pending = Resolution.DISMISSED
            app.setChatOutcome(e.turn?.historyId, ChatOutcome.DISMISSED)
        },
        onChangePlan = { planMode = true; prefillInput("Change the plan: ") },
        onAllowOnce = { e -> run(e, allowOnce = true) },
        onAlwaysAllow = { e -> app.consent = CloudConsent.ALWAYS; run(e) },
        onDeclineCloud = { e -> e.consentDeclined = true },
        onUndoConfirmed = { e ->
            e.undoNote = e.confirmedBatchId?.let { app.undo(it) }?.leftAsIsNote
            e.confirmedUndone = true
            app.setChatOutcome(e.turn?.historyId, ChatOutcome.UNDONE)
        },
        onOpenTarget = { id -> nav.push(Route.Target(id)) },
        onOpenMiloSettings = { nav.push(Route.MiloSettings) },
        onSaveToNotes = if (target == null) null else { e ->
            val reply = e.turn?.reply?.trim().orEmpty()
            val current = app.target(target.id)
            if (reply.isNotEmpty() && current != null) {
                val details = if (current.details.isBlank()) reply else current.details.trimEnd() + "\n\n" + reply
                app.saveTarget(current.copy(details = details))
                e.savedToNotes = true
            }
        },
        onOpenNotes = if (target == null) null else { { nav.push(Route.TargetNotes(target.id)) } },
        onSuggestedChange = { e, change ->
            if (!isBusy() && change.label !in e.proposedChanges) {
                e.proposedChanges = e.proposedChanges + change.label
                // The same preview card, confirm and undo as anything else Milo proposes.
                val entry = MiloEntry(change.label, deep = false)
                entry.turn = app.milo.proposeChange(change, targetId)
                session.entries += entry
            }
        },
        onChoose = { e, option ->
            if (e.choice == Resolution.OPEN) {
                // Exactly the tapped option, as one undoable batch; the history notes the pick.
                val batch = app.mutate { app.milo.choose(e.turn?.historyId, option) }
                e.choiceBatchId = batch?.id
                e.choicePicked = option.title
                e.choice = Resolution.ADDED
            }
        },
        onDismissChoice = { e ->
            app.mutate { app.milo.dismissChoice(e.turn?.historyId) }
            e.choice = Resolution.DISMISSED
        },
        onUndoChoice = { e ->
            e.undoNote = e.choiceBatchId?.let { app.undo(it) }?.leftAsIsNote
            e.choiceUndone = true
            app.setChatOutcome(e.turn?.historyId, ChatOutcome.UNDONE)
        },
        onUndoStored = { e ->
            e.undoNote = e.stored?.undoBatchId?.let { app.undo(it) }?.leftAsIsNote
            e.undone = true
            app.setChatOutcome(e.stored?.id, ChatOutcome.UNDONE)
        },
        canUndo = { batch -> app.store.undoJournal().any { it.id == batch } }
    )

    val typed = input.text.trim()
    val placeholder = when {
        listening -> "Listening…"
        planMode -> "Describe the plan, like gym four times a week"
        target != null -> "Ask about ${target.title}…"
        else -> "Search, log or ask Milo…"
    }

    SceneSheetScaffold(
        scene = scene,
        sheetTop = 110.dp,
        showMilo = false,
        scroll = false,
        bottomBar = {
            if (listening) Note("Listening. Tap stop when you are done.")
            voiceNote?.let { Note(it) }
            if (planMode && !listening) Note("Milo will build this plan in the cloud and show it to you before adding anything.")
            MiloInputPill(
                value = input,
                onValueChange = { input = it },
                placeholder = placeholder,
                focusRequester = focusRequester,
                canSend = typed.isNotEmpty() && !busy,
                voice = voiceAvailable(),
                listening = listening,
                onSend = { send(input.text) },
                onVoice = { toggleVoice() }
            )
        }
    ) {
        var pickingModel by remember { mutableStateOf(false) }
        MiloHeader(
            modelLabel = app.modelChoice.label(),
            onModel = { pickingModel = !pickingModel },
            subtitle = target?.let { "About ${it.title}" } ?: if (planMode) "Building a plan" else "Here when you need me",
            onStartOver = if (session.entries.isNotEmpty() && !busy) {
                { session.entries.clear(); session.scrollTo = null; planMode = false }
            } else null
        )
        if (pickingModel) MiloModelPicker(app)
        Column(
            // On the wide panel the chat area is as tall as the chat, so the panel fits it.
            Modifier.weight(1f, fill = !LocalWideLayout.current).fillMaxWidth().verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            when {
                session.entries.isNotEmpty() -> session.entries.forEach { e ->
                    val focus = e.stored != null && e.stored?.id == session.scrollTo
                    Box(if (focus) Modifier.onGloballyPositioned { reopenedAt = it.positionInParent().y.toInt() } else Modifier) {
                        EntryView(e, actions)
                    }
                }
                target != null -> TaskSuggestions(
                    title = target.title,
                    onSend = { send(it) },
                    onNote = { prefillInput("Add a note: ") }
                ).also { EarlierChats(app, targetId, onOpen = ::openPast) }
                typed.isNotEmpty() && !planMode -> SearchResults(app, typed, onAsk = { send(typed) })
                else -> OpeningContent(
                    app = app,
                    planMode = planMode,
                    typed = typed,
                    onAsk = { send(it) },
                    onBuildPlan = {
                        if (typed.isNotEmpty()) send(typed, forceDeep = true) else {
                            planMode = true
                            focusInput()
                        }
                    }
                )
            }
            // Past conversations, kept on this device, under the opening view.
            if (session.entries.isEmpty() && target == null && (typed.isEmpty() || planMode)) EarlierChats(app, null, onOpen = ::openPast)
            Box(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted), modifier = Modifier.padding(start = 8.dp))
}

@Composable
private fun MiloHeader(subtitle: String, onStartOver: (() -> Unit)?, modelLabel: String, onModel: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.size(36.dp).clip(CircleShape).glass(CircleShape, MellowColors.GlassStrong), contentAlignment = Alignment.Center) {
            MiloFace(size = 28.dp)
        }
        Column(Modifier.weight(1f)) {
            Text("Milo", style = MellowTheme.type.rowTitle)
            Text(subtitle, style = MellowTheme.type.label.copy(color = MellowColors.Muted))
        }
        if (onStartOver != null) TextLink("Start over", onStartOver)
        // Which model answers: Auto unless the user picks one.
        SmallPillButton(modelLabel, onModel, icon = MellowIcons.Sparkle, filled = false)
    }
}

/** Mock Milo 2: quick logs for today, then the two ways to make a plan. */
@Composable
private fun OpeningContent(app: AppState, planMode: Boolean, onBuildPlan: () -> Unit, onAsk: (String) -> Unit, typed: String = "") {
    val nav = LocalNavigator.current
    val quick = quickLogs(app.evaluator, app.today())
    // On a wide panel the quick logs and the ways to make a plan sit side by side.
    TwoPane(
        minWidth = if (!planMode && quick.isNotEmpty()) 560.dp else Dp.Infinity,
        start = {
            if (!planMode && quick.isNotEmpty()) {
                Column {
                    SectionLabel("Quick log")
                    quick.forEach { q ->
                        ListRow(
                            title = q.target.title,
                            subtitle = q.subtitle,
                            onClick = { nav.push(Route.Target(q.target.id)) },
                            trailing = {
                                // The same round tick / "+1" as the Today sheet.
                                if (q.buttonLabel == "Tick") {
                                    CircleAction(icon = MellowIcons.Check, contentDescription = "Tick off", onClick = { q.log(app) })
                                } else {
                                    CircleAction(text = q.buttonLabel, onClick = { q.log(app) })
                                }
                            }
                        )
                    }
                }
            }
        },
        end = {
            Column {
                // Looking back is only ever on request: two quiet rows, nothing volunteered.
                if (!planMode) {
                    SectionLabel("Look back")
                    ListRow(
                        title = "How am I doing?",
                        subtitle = "What your logs show, in a few lines",
                        onClick = { onAsk("How am I doing?") },
                        trailing = { Chevron() }
                    )
                    ListRow(
                        title = "What do you notice?",
                        subtitle = "Patterns in when and how often",
                        onClick = { onAsk("What do you notice?") },
                        trailing = { Chevron() }
                    )
                }
                SectionLabel("Make a plan")
                ListRow(
                    title = "Build a plan with Milo",
                    subtitle = "Describe it, like “gym four times a week”",
                    onClick = onBuildPlan,
                    trailing = { Chevron() }
                )
                ListRow(
                    title = "Make one by hand",
                    subtitle = "Name, how often, parts",
                    // Whatever is already typed becomes the name.
                    onClick = { nav.push(Route.Create(title = typed.trim().ifBlank { null })) },
                    trailing = { Chevron() }
                )
            }
        }
    )
}

/** Mock Milo 3: the user's matching tasks, then ask Milo, then make it new. */
@Composable
private fun SearchResults(app: AppState, query: String, onAsk: () -> Unit) {
    val nav = LocalNavigator.current
    val matches = app.targets
        .filter { it.title.contains(query, ignoreCase = true) && it.status != TargetStatus.ARCHIVED && it.archivedAt == null }
        .sortedBy { if (it.title.startsWith(query, ignoreCase = true)) 0 else 1 }
        .take(6)
    if (matches.isNotEmpty()) {
        Column {
            SectionLabel("Your tasks")
            matches.forEach { t ->
                val parent = t.parentId?.let { app.target(it) }
                val sub = listOfNotNull(parent?.title, if (t.status == TargetStatus.PAUSED) "Paused" else null)
                    .joinToString(" · ").ifBlank { null }
                ListRow(title = t.title, subtitle = sub, onClick = { nav.push(Route.Target(t.id)) }, trailing = { Chevron() })
            }
        }
    }
    Column {
        SectionLabel("Milo")
        ListRow(
            title = "Ask Milo: “$query”",
            subtitle = "Log it, change something, or ask how it is going",
            onClick = onAsk,
            trailing = { Chevron() }
        )
    }
    Column {
        SectionLabel("New")
        ListRow(
            title = "New: “$query”",
            subtitle = "Set it up by hand",
            onClick = { nav.push(Route.Create(title = query)) },
            trailing = { CircleAction(icon = MellowIcons.Plus, contentDescription = "New") }
        )
    }
}

/** Mock Ask 1: what Milo can do for the task on screen. */
@Composable
private fun TaskSuggestions(title: String, onSend: (String) -> Unit, onNote: () -> Unit) {
    MiloBubble("You're on $title. What would you like?")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SuggestionRow("How am I doing on this?") { onSend("How am I doing on this?") }
        SuggestionRow("What do you notice?") { onSend("What do you notice about this?") }
        SuggestionRow("Suggest an improvement") { onSend("Suggest an improvement") }
        SuggestionRow("Add a note") { onNote() }
    }
}

@Composable
private fun Chevron() {
    Icon(MellowIcons.ChevronRight, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp))
}

@Composable
private fun MissingTarget() {
    val nav = LocalNavigator.current
    SceneSheetScaffold(Scene.HOME, showMilo = false) {
        SheetHeader(title = "This task is gone", kicker = "Milo", subtitle = "It may have been deleted or undone.")
        SecondaryButton("Ask Milo about everything", { nav.replace(Route.Milo()) })
    }
}

/** The opened bar: a glass pill with the text, and send, or mic / stop when voice is available. */
@Composable
private fun MiloInputPill(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    placeholder: String,
    focusRequester: FocusRequester,
    canSend: Boolean,
    voice: Boolean,
    listening: Boolean,
    onSend: () -> Unit,
    onVoice: () -> Unit
) {
    val style = MellowTheme.type.bodyLarge
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(MellowColors.Sage),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
        decorationBox = { inner ->
            Row(
                Modifier.fillMaxWidth().height(52.dp).glass(PillShape, MellowColors.GlassStrong).padding(start = 20.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.weight(1f)) {
                    if (value.text.isEmpty()) Text(placeholder, style = style.copy(color = MellowColors.Muted), maxLines = 1)
                    inner()
                }
                when {
                    listening -> CircleAction(icon = MellowIcons.Stop, style = CircleStyle.Done, contentDescription = "Stop listening", onClick = onVoice)
                    value.text.isNotBlank() || !voice -> CircleAction(
                        modifier = Modifier.alpha(if (canSend) 1f else 0.45f),
                        icon = MellowIcons.Send,
                        style = if (canSend) CircleStyle.Done else CircleStyle.Plain,
                        contentDescription = "Send",
                        onClick = { if (canSend) onSend() }
                    )
                    else -> Box(
                        Modifier.size(40.dp).clip(CircleShape).quietClickable(role = Role.Button, onClick = onVoice),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(MellowIcons.Mic, "Speak to Milo", tint = MellowColors.Label, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    )
}

/** The last few past exchanges for this thread, and a way to all of them. */
@Composable
private fun EarlierChats(app: AppState, targetId: String?, onOpen: (com.olyxit.mellow.shared.store.ChatRecord) -> Unit) {
    val nav = LocalNavigator.current
    val past = app.chatHistory(targetId)
    if (past.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionLabel("Earlier")
        past.takeLast(2).asReversed().forEach { record -> HistoryExchange(record, compact = true, onOpen = { onOpen(record) }) }
        TextLink(if (past.size > 2) "See all ${past.size}" else "See history", { nav.push(Route.MiloHistory(targetId)) })
    }
}
