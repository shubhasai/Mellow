package com.olyxit.mellow.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.olyxit.mellow.remindersAvailable
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.sync.SyncOutcome
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.LocalAppState
import com.olyxit.mellow.ui.MiloVoice
import com.olyxit.mellow.ui.components.CircleAction
import com.olyxit.mellow.ui.components.CircleStyle
import com.olyxit.mellow.ui.components.FieldShape
import com.olyxit.mellow.ui.components.LinkRow
import com.olyxit.mellow.ui.components.ListRow
import com.olyxit.mellow.ui.components.MellowIcons
import com.olyxit.mellow.ui.components.PillShape
import com.olyxit.mellow.ui.components.PrimaryButton
import com.olyxit.mellow.ui.components.Scene
import com.olyxit.mellow.ui.components.SceneSheetScaffold
import com.olyxit.mellow.ui.components.SecondaryButton
import com.olyxit.mellow.ui.components.SheetHeader
import com.olyxit.mellow.ui.components.TextLink
import com.olyxit.mellow.ui.components.Well
import com.olyxit.mellow.ui.nav.LocalNavigator
import com.olyxit.mellow.ui.nav.PlatformBackHandler
import com.olyxit.mellow.ui.settings.AccountChange
import com.olyxit.mellow.ui.settings.ChoiceRow
import com.olyxit.mellow.ui.settings.RowStatus
import com.olyxit.mellow.ui.settings.SageSwitch
import com.olyxit.mellow.ui.settings.changeAccount
import com.olyxit.mellow.ui.settings.description
import com.olyxit.mellow.ui.settings.label
import com.olyxit.mellow.ui.settings.askForMissingAccess
import com.olyxit.mellow.ui.theme.MellowColors
import com.olyxit.mellow.ui.theme.MellowTheme
import kotlinx.coroutines.launch

/** The screens of the first-run flow. */
private enum class Step { WELCOME, THINKS, CLOUD, SPEAK, SAFE, WELCOME_BACK, FAILED, RESTORING }

/** The steps from which Google sign-in starts. */
private val SIGN_IN_STEPS = setOf(Step.SAFE, Step.WELCOME_BACK)

/**
 * The first-run flow, shown by App instead of the normal screens while [AppState.onboarding] is
 * true: Welcome, how Milo thinks, the cloud choice, how much Milo speaks, then sign in or stay a
 * guest. "I already have an account" signs in and brings the account's data back.
 *
 * Before sign-in only Milo appears ([MiloRoom]); the photo scenes, which show the person, are
 * used only once signed in.
 */
@Composable
fun OnboardingFlow() {
    val app = LocalAppState.current
    val nav = LocalNavigator.current
    // Its own little back stack: the flow is not part of the app's navigation.
    val stack = remember { mutableStateListOf(Step.WELCOME) }
    val step = stack.last()
    var signingIn by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun go(next: Step) {
        stack += next
    }

    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex)
    }

    // Whether reminders stayed on in setup; returning accounts never see that step and keep them on.
    var wantsReminders by remember { mutableStateOf(true) }

    fun finish() {
        nav.home()
        app.finishOnboarding()
        // Signed in (or chose to stay a guest): now ask for health and notifications if missing.
        app.scope.launch { askForMissingAccess(app, reminders = wantsReminders) }
    }

    fun restore() {
        stack.clear()
        stack += Step.RESTORING
    }

    fun signIn() {
        if (signingIn) return
        val from = stack.lastOrNull { it in SIGN_IN_STEPS } ?: Step.SAFE
        // Already signed in with Google (the flow shown again from Developer tools): nothing to
        // sign in to, just bring the account's data here.
        if (app.account?.isGuest == false) {
            restore()
            return
        }
        signingIn = true
        app.scope.launch {
            try {
                when (val change = changeAccount(app, discardConfirmed = false, syncAfterSignIn = false)) {
                    is AccountChange.SignedIn ->
                        // A new account keeps this device's (empty) data; an existing one has
                        // things on the server to bring back.
                        if (from == Step.SAFE && change.sameUser) finish() else restore()
                    is AccountChange.Failed -> {
                        failure = change.message
                        if (stack.last() != Step.FAILED) go(Step.FAILED)
                    }
                    // Only possible when signing out, which the check above rules out.
                    else -> finish()
                }
            } catch (e: Throwable) {
                failure = e.message
                if (stack.last() != Step.FAILED) go(Step.FAILED)
            } finally {
                signingIn = false
            }
        }
    }

    val canGoBack = stack.size > 1 && step != Step.RESTORING
    PlatformBackHandler(enabled = canGoBack) { back() }
    val onBack: (() -> Unit)? = if (canGoBack) ({ back() }) else null

    AnimatedContent(
        targetState = step,
        transitionSpec = { fadeIn(tween(260)) togetherWith fadeOut(tween(260)) },
        modifier = Modifier.fillMaxSize()
    ) { shown ->
        when (shown) {
            Step.WELCOME -> WelcomeStep(onStart = { go(Step.THINKS) }, onHaveAccount = { go(Step.WELCOME_BACK) })
            Step.THINKS -> ThinksStep(onBack, onNext = { go(Step.CLOUD) })
            Step.CLOUD -> CloudStep(onBack, onNext = { go(Step.SPEAK) })
            Step.SPEAK -> SpeakStep(onBack, onDone = { remind -> wantsReminders = remind; go(Step.SAFE) })
            Step.SAFE -> SafeStep(onBack, signingIn, onGoogle = ::signIn, onGuest = ::finish)
            Step.WELCOME_BACK -> WelcomeBackStep(
                onBack, signingIn,
                onGoogle = ::signIn,
                // Back to the setup steps, as if "Get started" had been pressed.
                onNew = {
                    back()
                    go(Step.THINKS)
                }
            )
            Step.FAILED -> FailedStep(onBack, failure, signingIn, onRetry = ::signIn, onGuest = ::finish)
            Step.RESTORING -> RestoringStep(onHome = ::finish)
        }
    }
}

// ---------------------------------------------------------------------------- layout

/**
 * One step before sign-in: Milo's room with [bubble] beside Milo, and the app's glass sheet
 * reaching [sheetTop] of the screen's height on phones (the panel on wide windows).
 */
@Composable
private fun RoomSheet(
    sheetTop: Float,
    onBack: (() -> Unit)?,
    bubble: String? = null,
    bottomBar: @Composable ColumnScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val top: Dp = maxHeight * sheetTop
        SceneSheetScaffold(
            scene = Scene.HOME,
            sheetTop = top,
            onBack = onBack,
            closesOnBack = false,
            showMenu = false,
            showMilo = false,
            background = { MiloRoom(bubble, top) },
            dismissible = false,
            sheetFills = true,
            panelMaxWidth = 560.dp,
            bottomBar = bottomBar,
            content = content
        )
    }
}

/** The dots of the three setup steps, the current one long and sage. */
@Composable
private fun StepDots(current: Int, count: Int = 3) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) {
        repeat(count) { i ->
            Box(
                Modifier
                    .width(if (i == current) 18.dp else 6.dp)
                    .height(6.dp)
                    .clip(PillShape)
                    .background(if (i == current) MellowColors.Sage else MellowColors.Handle)
            )
        }
    }
}

/** The small print under a sheet's buttons. */
@Composable
private fun FinePrint(text: String) {
    Text(
        text,
        style = MellowTheme.type.bodySmall.copy(color = MellowColors.Muted, textAlign = TextAlign.Center),
        modifier = Modifier.fillMaxWidth()
    )
}

/** An icon in a round well, then a title and a muted sentence. */
@Composable
private fun FactRow(icon: ImageVector, title: String, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(MellowColors.Well), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MellowTheme.type.rowTitle)
            Text(text, style = MellowTheme.type.body.copy(color = MellowColors.Muted))
        }
    }
}

@Composable
private fun GoogleButton(text: String, signingIn: Boolean, onClick: () -> Unit) {
    SecondaryButton(if (signingIn) "Signing in…" else text, onClick, enabled = !signingIn)
}

// ---------------------------------------------------------------------------- steps

@Composable
private fun WelcomeStep(onStart: () -> Unit, onHaveAccount: () -> Unit) {
    RoomSheet(
        sheetTop = 0.6f,
        onBack = null,
        bubble = "Hi, I'm Milo. I'll help you keep up the things that matter to you.",
        bottomBar = {
            PrimaryButton("Get started", onStart)
            LinkRow { TextLink("I already have an account", onHaveAccount) }
        }
    ) {
        Column {
            Text("Mellow", style = MellowTheme.type.display)
            Text(
                "A calm place for your habits, plans and goals.",
                style = MellowTheme.type.bodyLarge.copy(color = MellowColors.Muted),
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        Row(
            Modifier.clip(PillShape).background(MellowColors.SageWash).padding(start = 8.dp, end = 10.dp, top = 5.dp, bottom = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(MellowIcons.Lock, null, tint = MellowColors.SageDeep, modifier = Modifier.size(14.dp))
            Text("Private by design · Milo thinks on this device", style = MellowTheme.type.label.copy(color = MellowColors.SageDeep))
        }
    }
}

@Composable
private fun ThinksStep(onBack: (() -> Unit)?, onNext: () -> Unit) {
    RoomSheet(
        sheetTop = 0.28f,
        onBack = onBack,
        bubble = "I do my thinking right here, on this device.",
        bottomBar = { PrimaryButton("Next", onNext) }
    ) {
        StepDots(current = 0)
        SheetHeader(
            kicker = "Step 1 of 3",
            title = "How Milo thinks",
            subtitle = "Milo is the intelligence in Mellow. Here is where it runs."
        )
        FactRow(
            MellowIcons.Lock,
            "On this device, by default",
            "Logging, search, quick answers and suggestions run on this device. Nothing leaves it."
        )
        FactRow(
            MellowIcons.Cloud,
            "In the cloud, only if you say so",
            "Bigger jobs, like building a full plan, need more power. With your permission, Milo uses the cloud for those."
        )
        FactRow(
            MellowIcons.Sparkle,
            "You always see which",
            "Milo's suggestions are marked made on your device or made in the cloud."
        )
    }
}

@Composable
private fun CloudStep(onBack: (() -> Unit)?, onNext: () -> Unit) {
    val app = LocalAppState.current
    RoomSheet(
        sheetTop = 0.24f,
        onBack = onBack,
        bottomBar = {
            PrimaryButton("Next", onNext)
            FinePrint("Change this any time in Settings › Milo.")
        }
    ) {
        StepDots(current = 1)
        SheetHeader(
            kicker = "Step 2 of 3",
            title = "When may Milo use the cloud?",
            subtitle = "Only for things this device can't do alone."
        )
        Column(Modifier.fillMaxWidth()) {
            CloudConsent.entries.forEach { choice ->
                ChoiceRow(
                    title = choice.label(),
                    description = choice.description(),
                    selected = app.consent == choice,
                    onSelect = { app.consent = choice }
                )
            }
        }
        Well {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("If you allow it, what leaves this device", style = MellowTheme.type.label)
                Text(
                    "Your message, and only the parts of your plans Milo needs to answer. They go to Google's Gemini models through Firebase.",
                    style = MellowTheme.type.body
                )
            }
        }
    }
}

@Composable
private fun SpeakStep(onBack: (() -> Unit)?, onDone: (reminders: Boolean) -> Unit) {
    val app = LocalAppState.current
    val canRemind = remindersAvailable()
    var remind by remember { mutableStateOf(canRemind) }
    RoomSheet(
        sheetTop = 0.24f,
        onBack = onBack,
        bottomBar = {
            // Permission is asked for after sign-in, not here (see askForMissingAccess).
            PrimaryButton("Done", { onDone(canRemind && remind) })
        }
    ) {
        StepDots(current = 2)
        SheetHeader(
            kicker = "Step 3 of 3",
            title = "How much should Milo speak?",
            subtitle = "You can change this any time in Settings."
        )
        Column(Modifier.fillMaxWidth()) {
            MiloVoice.entries.forEach { choice ->
                ChoiceRow(
                    title = choice.label(),
                    description = choice.description(),
                    selected = app.miloVoice == choice,
                    onSelect = { app.miloVoice = choice }
                )
            }
        }
        if (canRemind) {
            ListRow(
                title = "Reminders",
                subtitle = "This device will ask for permission after you sign in",
                leading = {
                    Box(Modifier.size(40.dp).clip(CircleShape).background(MellowColors.Well), contentAlignment = Alignment.Center) {
                        Icon(MellowIcons.Bell, null, tint = MellowColors.Muted, modifier = Modifier.size(20.dp))
                    }
                },
                trailing = { SageSwitch(checked = remind, onCheckedChange = { remind = it }) }
            )
        }
    }
}

@Composable
private fun SafeStep(onBack: (() -> Unit)?, signingIn: Boolean, onGoogle: () -> Unit, onGuest: () -> Unit) {
    RoomSheet(
        sheetTop = 0.46f,
        onBack = onBack,
        bottomBar = {
            GoogleButton("Continue with Google", signingIn, onGoogle)
            LinkRow { TextLink("Not now, stay as a guest", onGuest) }
            FinePrint("As a guest, your targets live only on this device. Signing in backs them up; it doesn't change what Milo sends to the cloud.")
        }
    ) {
        SheetHeader(
            kicker = "One last thing",
            title = "Keep your targets safe",
            subtitle = "Sign in to back up your targets and see them on your other devices."
        )
    }
}

@Composable
private fun WelcomeBackStep(onBack: (() -> Unit)?, signingIn: Boolean, onGoogle: () -> Unit, onNew: () -> Unit) {
    RoomSheet(
        sheetTop = 0.5f,
        onBack = onBack,
        bubble = "Good to see you again. Sign in and I'll bring everything back.",
        bottomBar = {
            GoogleButton("Continue with Google", signingIn, onGoogle)
            LinkRow { TextLink("I'm new here", onNew) }
            FinePrint("Mellow only uses your account to keep your targets in sync.")
        }
    ) {
        SheetHeader(kicker = "Sign in", title = "Welcome back", subtitle = "Use the account you signed in with before.")
    }
}

@Composable
private fun FailedStep(onBack: (() -> Unit)?, failure: String?, signingIn: Boolean, onRetry: () -> Unit, onGuest: () -> Unit) {
    RoomSheet(
        sheetTop = 0.46f,
        onBack = onBack,
        bottomBar = {
            GoogleButton("Try Google again", signingIn, onRetry)
            LinkRow { TextLink("Stay as a guest", onGuest) }
        }
    ) {
        SheetHeader(
            kicker = "Sign in",
            title = "That didn't go through",
            subtitle = "Nothing was lost. You can keep going as a guest, with your targets on this device."
        )
        Box(Modifier.fillMaxWidth().clip(FieldShape).background(MellowColors.AmberWash).padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(
                failure?.takeIf { it.isNotBlank() } ?: "Google sign-in was cancelled or the connection dropped.",
                style = MellowTheme.type.body.copy(color = MellowColors.AmberText)
            )
        }
    }
}

// ---------------------------------------------------------------------------- after sign-in

private sealed interface Restore {
    data object Running : Restore
    data object Done : Restore
    data class Failed(val message: String) : Restore
}

private fun plural(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

/**
 * Signed in: the account's data comes down while this shows, with the real counts after. The
 * sync runs on the app's scope, so "Go to Home" leaves it running.
 */
@Composable
private fun RestoringStep(onHome: () -> Unit) {
    val app = LocalAppState.current
    var state by remember { mutableStateOf<Restore>(Restore.Running) }

    fun run() {
        state = Restore.Running
        app.scope.launch {
            state = try {
                when (val outcome = app.syncNow()) {
                    is SyncOutcome.Synced -> Restore.Done
                    SyncOutcome.NotSignedIn -> Restore.Failed("This device is not signed in yet, so there is nothing to bring back.")
                    is SyncOutcome.Failed -> Restore.Failed(outcome.message)
                }
            } catch (e: Throwable) {
                Restore.Failed(e.message ?: "The connection dropped.")
            }
        }
    }
    LaunchedEffect(Unit) { run() }

    // Reading the revision makes the counts follow the sync.
    app.revision
    val targets = app.targets
    val plans = targets.count { it.parentId == null }
    val logs = app.store.logs().size
    val account = app.account

    // Signed in now, so the person may appear: the normal Home scene.
    SceneSheetScaffold(
        scene = Scene.HOME,
        onBack = null,
        showMenu = false,
        showMilo = false,
        dismissible = false,
        panelMaxWidth = 560.dp,
        bottomBar = { PrimaryButton("Go to Home", onHome) }
    ) {
        ListRow(
            title = "Signed in",
            subtitle = account?.label ?: "Google account",
            leading = { CircleAction(icon = MellowIcons.Person) }
        )
        SheetHeader(
            title = "Bringing your things back",
            subtitle = when (state) {
                Restore.Running -> "This takes a few seconds. You can start using Mellow while it finishes."
                Restore.Done -> "Everything in your account is on this device now."
                is Restore.Failed -> "It didn't finish this time. Nothing is lost: your things stay in your account."
            }
        )
        when (val s = state) {
            Restore.Running -> ListRow(title = "Syncing with your account", trailing = { RowStatus("Working…") })
            Restore.Done -> {
                ListRow(
                    title = if (plans == 0) "No targets in this account yet" else plural(plans, "target"),
                    subtitle = if (targets.size > plans) "${targets.size} with their parts" else null,
                    trailing = { CircleAction(icon = MellowIcons.Check, style = CircleStyle.Done) }
                )
                ListRow(
                    title = if (logs == 0) "No logs yet" else plural(logs, "log entry", "log entries"),
                    trailing = { CircleAction(icon = MellowIcons.Check, style = CircleStyle.Done) }
                )
            }
            is Restore.Failed -> {
                Text("Could not sync: ${s.message}", style = MellowTheme.type.body.copy(color = MellowColors.Muted))
                LinkRow { TextLink("Try again", { run() }, color = MellowColors.Sage) }
            }
        }
    }
}
