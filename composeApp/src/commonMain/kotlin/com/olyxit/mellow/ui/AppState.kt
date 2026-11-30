package com.olyxit.mellow.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.olyxit.mellow.Account
import com.olyxit.mellow.createInferenceBridge
import com.olyxit.mellow.createSnapshotStorage
import com.olyxit.mellow.createSyncTransport
import com.olyxit.mellow.currentAccount
import com.olyxit.mellow.currentIdToken
import com.olyxit.mellow.currentPlatform
import com.olyxit.mellow.fetchRemoteAiConfig
import com.olyxit.mellow.isOnline
import com.olyxit.mellow.shared.ai.Milo
import com.olyxit.mellow.shared.ai.ModelChoice
import com.olyxit.mellow.shared.ai.MiloTurn
import com.olyxit.mellow.shared.ai.PlannedAction
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.CloudConsent
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import com.olyxit.mellow.shared.store.ChatOutcome
import com.olyxit.mellow.shared.store.ChatRecord
import com.olyxit.mellow.shared.store.DemoSeedData
import com.olyxit.mellow.shared.store.LocalStore
import com.olyxit.mellow.shared.store.Template
import com.olyxit.mellow.shared.store.UndoBatch
import com.olyxit.mellow.shared.sync.SyncClient
import com.olyxit.mellow.shared.sync.SyncOutcome
import com.olyxit.mellow.syncBaseUrl
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** How often Milo speaks up on its own (the bubble on Home). */
enum class MiloVoice { ONLY_WHEN_ASKED, A_LITTLE, MORE }

/**
 * The one object screens talk to. It owns the store, Milo and sync, and tells Compose when
 * data changed.
 *
 * Read through [evaluator], [targets] and [store]'s read methods inside a composable and the
 * screen recomposes after every write made through this class. Never write to [store]
 * directly from a screen: use [mutate] or the helpers below.
 */
@Stable
class AppState(val store: LocalStore, val milo: Milo, val sync: SyncClient, val scope: CoroutineScope) {

    /** Bumped on every write. Reading it (which [evaluator] does) subscribes the caller. */
    var revision by mutableIntStateOf(0)
        private set

    var account by mutableStateOf<Account?>(null)

    // The three preferences below are kept on this device (never synced) and survive a restart.

    private var miloVoiceState by mutableStateOf(saved(KEY_VOICE, MiloVoice.A_LITTLE))
    var miloVoice: MiloVoice
        get() = miloVoiceState
        set(value) {
            miloVoiceState = value
            store.setSetting(KEY_VOICE, value.name)
        }

    private var consentState by mutableStateOf(saved(KEY_CONSENT, CloudConsent.ASK))
    var consent: CloudConsent
        get() = consentState
        set(value) {
            consentState = value
            milo.consent = value
            store.setSetting(KEY_CONSENT, value.name)
        }

    private var modelChoiceState by mutableStateOf(saved(KEY_MODEL, ModelChoice.AUTO))

    /** Which model Milo uses: Auto, or the user's override. */
    var modelChoice: ModelChoice
        get() = modelChoiceState
        set(value) {
            modelChoiceState = value
            milo.modelChoice = value
            store.setSetting(KEY_MODEL, value.name)
        }

    init {
        milo.consent = consentState
        milo.modelChoice = modelChoiceState
    }

    private inline fun <reified T : Enum<T>> saved(key: String, default: T): T =
        store.setting(key)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    private var healthUploadState by mutableStateOf(store.syncHealthData)
    var healthUpload: Boolean
        get() = healthUploadState
        set(value) {
            healthUploadState = value
            store.syncHealthData = value
        }

    val timeZone: TimeZone get() = TimeZone.currentSystemDefault()
    fun now(): Instant = Clock.System.now()
    fun nowLocal(): LocalDateTime = now().toLocalDateTime(timeZone)
    fun today(): LocalDate = nowLocal().date

    /** A fresh evaluator for the current data. Do not hold on to it across writes. */
    val evaluator: TargetEvaluator
        get() {
            revision
            return store.evaluator()
        }

    /** All targets that are not deleted, in sort order. */
    val targets: List<Target>
        get() {
            revision
            return store.targets().sortedBy { it.sortOrder }
        }

    fun target(id: String): Target? {
        revision
        return store.target(id)
    }

    /** Runs a write against the store and tells the UI. */
    fun <T> mutate(block: LocalStore.() -> T): T {
        val result = store.block()
        revision++
        return result
    }

    /** Call after something outside this class wrote to the store (sync, health import). */
    fun changed() {
        revision++
    }

    // ---------------------------------------------------------------- common writes

    fun addLog(
        targetId: String,
        value: Double = 1.0,
        date: LocalDate = today(),
        metrics: Map<String, Double> = emptyMap(),
        notes: String = ""
    ): TargetLog = mutate { addLog(targetId, value, date, now(), metrics, notes) }

    /** Ticks a reminder slot ("08:00") for today. Safe to call twice. */
    fun logSlot(targetId: String, slot: String, date: LocalDate = today()): TargetLog = mutate { logSlot(targetId, date, slot, now()) }
    fun unlogSlot(targetId: String, slot: String, date: LocalDate = today()) = mutate { unlogSlot(targetId, date, slot, now()) }
    fun saveLog(log: TargetLog) = mutate { upsertLog(log.copy(updatedAt = now())) }
    fun deleteLog(id: String) = mutate { deleteLog(id, now()) }
    fun saveTarget(target: Target) = mutate { upsertTarget(target.copy(updatedAt = now())) }
    fun saveTargets(targets: List<Target>) = mutate { upsertTargets(targets.map { it.copy(updatedAt = now()) }) }
    fun deleteTarget(id: String) = mutate { deleteTargetTree(id, now()) }

    // ---------------------------------------------------------------- Milo

    /** One turn with Milo. Low-risk actions are already applied when this returns. */
    suspend fun askMilo(
        message: String,
        targetId: String? = null,
        deep: Boolean = false,
        /** An open draft plan this message should change; see [Milo.send]. */
        revising: List<PlannedAction> = emptyList(),
        /** "Allow once": this turn may use the cloud without changing the saved consent. */
        allowCloudOnce: Boolean = false
    ): MiloTurn {
        milo.online = isOnline()
        val turn = milo.send(
            message,
            scope = if (targetId != null) ChatScope.TARGET_SCOPED else ChatScope.GLOBAL,
            targetId = targetId,
            deep = deep,
            revising = revising,
            allowCloudOnce = allowCloudOnce
        )
        revision++
        return turn
    }

    /** Applies the actions Milo asked to confirm. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = milo.confirm(pending).also { revision++ }

    /** Undoes one batch of Milo's changes, or the latest. */
    fun undo(batchId: String? = null): UndoBatch? = milo.undo(batchId).also { revision++ }

    // ---------------------------------------------------------------- Milo's history

    /** Past exchanges with Milo, oldest first: one task's thread, or everything when null. */
    fun chatHistory(targetId: String? = null, all: Boolean = false): List<ChatRecord> {
        revision
        return store.chatHistory(if (all) null else threadOf(targetId))
    }

    fun setChatOutcome(id: String?, outcome: ChatOutcome) {
        if (id != null) mutate { setChatOutcome(id, outcome) }
    }

    /** Forgets every conversation kept on this device. */
    fun clearChatHistory() {
        mutate { clearChatHistory() }
        milo.forgetConversations()
    }

    private fun threadOf(targetId: String?) = if (targetId != null) "target:$targetId" else "global"

    // ---------------------------------------------------------------- sync, start-up

    suspend fun syncNow(): SyncOutcome = sync.sync().also { revision++ }

    /** Replaces everything on this device with the demo plans (Settings and Developer tools). */
    fun seedDemo() {
        val data = DemoSeedData.build(today(), now())
        mutate { replaceAll(data.targets, data.logs) }
    }

    /** Saves a template's targets after the user's own and returns the new root's id. */
    fun useTemplate(template: Template): String {
        val built = template.build(today(), now())
        val root = built.first()
        val after = (store.targets().filter { it.parentId == null }.maxOfOrNull { it.sortOrder } ?: -1) + 1
        saveTargets(listOf(root.copy(sortOrder = after)) + built.drop(1))
        return root.id
    }

    // ---------------------------------------------------------------- onboarding

    /**
     * Whether the first-run flow is showing instead of the app: null until [start] has decided
     * (show nothing yet), then true or false.
     */
    var onboarding by mutableStateOf<Boolean?>(null)
        private set

    /** The flow is finished (or skipped): remember it on this device and show the app. */
    fun finishOnboarding() {
        store.setSetting(KEY_ONBOARDED, DONE)
        onboarding = false
    }

    /** After signing out, and from the Debug screen: shows the flow again without touching any data. */
    fun showOnboardingAgain() {
        store.setSetting(KEY_ONBOARDED, "")
        onboarding = true
    }

    /** Called once when the app opens. */
    suspend fun start() {
        // The first-run flow is for a new install: nothing stored yet and never finished. A device
        // that already has data is an existing install and skips it. Signing out resets the flag, so the flow shows again.
        val onboarded = store.setting(KEY_ONBOARDED) == DONE
        // Only a flag that was never written counts as "existing install"; one that was reset
        // (sign-out, or the Debug screen) shows the flow again, also after a restart.
        val neverSet = store.setting(KEY_ONBOARDED) == null
        if (neverSet && !store.isEmpty()) {
            store.setSetting(KEY_ONBOARDED, DONE)
            onboarding = false
        } else {
            onboarding = !onboarded
        }
        runCatching { account = currentAccount() }
        runCatching { fetchRemoteAiConfig()?.let { milo.config = it } }
    }

    companion object {
        private const val KEY_VOICE = "miloVoice"
        private const val KEY_CONSENT = "cloudConsent"
        private const val KEY_MODEL = "modelChoice"
        /** Set by earlier builds on their first open (they seeded the demo plans then). */
        // "onboarded" was the key in the first build of the flow; it marked signed-out, empty
        // installs as finished, so it is no longer read.
        private const val KEY_ONBOARDED = "onboardingFinished"
        private const val DONE = "done"

        fun create(scope: CoroutineScope): AppState {
            val store = LocalStore(createSnapshotStorage())
            val milo = Milo(store, createInferenceBridge(), currentPlatform())
            val sync = SyncClient(store, createSyncTransport(), syncBaseUrl(), ::currentIdToken, userId = { currentAccount()?.uid })
            return AppState(store, milo, sync, scope)
        }
    }
}

val LocalAppState = staticCompositionLocalOf<AppState> { error("AppState is missing") }
