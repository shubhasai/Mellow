package com.olyxit.mellow.ui

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import com.olyxit.mellow.Account
import com.olyxit.mellow.createInferenceBridge
import com.olyxit.mellow.createSnapshotStorage
import com.olyxit.mellow.createSyncTransport
import com.olyxit.mellow.currentAccount
import com.olyxit.mellow.currentIdToken
import com.olyxit.mellow.currentPlatform
import com.olyxit.mellow.fetchRemoteAiConfig
import com.olyxit.mellow.healthProvider
import com.olyxit.mellow.isOnline
import com.olyxit.mellow.readHealth
import com.olyxit.mellow.healthAvailable as platformHealthAvailable
import com.olyxit.mellow.shared.ai.AiActionType
import com.olyxit.mellow.shared.connect.HealthAutoSync
import com.olyxit.mellow.shared.connect.HealthSync
import com.olyxit.mellow.shared.connect.HealthSyncResult
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.ai.Milo
import com.olyxit.mellow.shared.ai.ModelChoice
import com.olyxit.mellow.shared.ai.MiloTurn
import com.olyxit.mellow.shared.ai.PlannedAction
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.AccountCharacter
import com.olyxit.mellow.shared.model.ChatScope
import com.olyxit.mellow.shared.model.MiloEmotion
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
import com.olyxit.mellow.createMediaSync
import com.olyxit.mellow.shared.media.MediaLinks
import com.olyxit.mellow.shared.media.MediaSync
import com.olyxit.mellow.shared.sync.SyncOutcome
import com.olyxit.mellow.syncBaseUrl
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The last health read. [result] is null when the read failed; [message] is the platform's own
 * explanation of an empty or refused read, shown calmly where the read was asked for.
 */
data class HealthStatus(val at: Instant, val readings: Int, val result: HealthSyncResult?, val message: String?)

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

    /** Photos on notes: kept on this device, queued, and moved to and from storage with each sync. */
    val media: MediaSync = createMediaSync()

    // The preferences below belong to the account: they sync with it, so every device signed in
    // behaves the same way. Reading one subscribes the caller, because a sync can change it.

    /** An account preference, or the copy an earlier build kept on this device until [start] moves it. */
    private fun pref(key: String): String? {
        revision
        return store.accountSetting(key) ?: store.setting(key)?.takeIf { it.isNotBlank() }
    }

    private fun setPref(key: String, value: String) {
        store.setAccountSetting(key, value, now())
        revision++
    }

    private inline fun <reified T : Enum<T>> enumPref(key: String, default: T): T =
        pref(key)?.let { name -> enumValues<T>().firstOrNull { it.name == name } } ?: default

    var miloVoice: MiloVoice
        get() = enumPref(KEY_VOICE, MiloVoice.A_LITTLE)
        set(value) = setPref(KEY_VOICE, value.name)

    var consent: CloudConsent
        get() = enumPref(KEY_CONSENT, CloudConsent.ASK)
        set(value) {
            setPref(KEY_CONSENT, value.name)
            milo.consent = value
        }

    /** Which model Milo uses: Auto, or the user's override. */
    var modelChoice: ModelChoice
        get() = enumPref(KEY_MODEL, ModelChoice.AUTO)
        set(value) {
            setPref(KEY_MODEL, value.name)
            milo.modelChoice = value
        }

    /**
     * Earlier builds kept these preferences on the device only. Moves them onto the account once,
     * before anything reads them. A choice already on the account wins, and so does a choice made
     * on another device when this one first syncs (see [LocalStore.moveSettingToAccount]).
     */
    private fun moveDeviceSettingsToAccount() {
        // The health answer was a flag plus the store's own switch; it becomes one on/off value.
        if (store.accountSetting(KEY_HEALTH_UPLOAD) == null && (store.syncHealthData || store.setting(KEY_HEALTH_UPLOAD_ASKED) == DONE)) {
            store.setSetting(KEY_HEALTH_UPLOAD, if (store.syncHealthData) ON else OFF)
        }
        if (store.setting(KEY_HEALTH_UPLOAD_ASKED) != null) store.setSetting(KEY_HEALTH_UPLOAD_ASKED, "")
        listOf(KEY_VOICE, KEY_CONSENT, KEY_MODEL, KEY_AUTO_SYNC, KEY_HEALTH_UPLOAD).forEach { store.moveSettingToAccount(it) }
    }

    /**
     * Hands the account's preferences to the parts that keep their own copy (Milo, and the store's
     * rule for health readings). Call after anything that can change them underneath: a sync, or
     * the account's data leaving this device at sign-out.
     */
    fun applyAccountSettings() {
        milo.consent = consent
        milo.modelChoice = modelChoice
        if (store.syncHealthData != healthUpload) store.syncHealthData = healthUpload
    }

    /**
     * Who stands in the scenes for this account: one of the fixed characters. The choice belongs
     * to the account and syncs with it, so every device signed in shows the same person.
     */
    var character: AccountCharacter
        get() {
            revision // a sync can bring another device's choice
            val name = store.accountSetting(KEY_CHARACTER) ?: store.setting(KEY_CHARACTER)
            return AccountCharacter.entries.firstOrNull { it.name == name } ?: AccountCharacter.MAN
        }
        set(value) {
            store.setAccountSetting(KEY_CHARACTER, value.name, now())
            // Earlier builds kept the choice on the device only; that copy is no longer needed.
            if (store.setting(KEY_CHARACTER) != null) store.setSetting(KEY_CHARACTER, "")
            revision++
        }

    /**
     * An emotion Milo wears for a moment, over the one the day's rules give: picked by a model in
     * its reply, or set by the app while Milo listens or thinks. Null: the rules decide.
     */
    var miloMood by mutableStateOf<MiloEmotion?>(null)
        private set
    private var moodJob: Job? = null

    /** Shows [emotion] on Milo for [forMs] (0: until changed); null hands back to the rules. */
    fun showMood(emotion: MiloEmotion?, forMs: Long = MOOD_MS) {
        moodJob?.cancel()
        miloMood = emotion
        if (emotion != null && forMs > 0) moodJob = scope.launch {
            delay(forMs)
            miloMood = null
        }
    }

    init {
        moveDeviceSettingsToAccount()
        applyAccountSettings()
        // Automatic sync: a few seconds after the last change, upload what is waiting.
        scope.launch {
            snapshotFlow { revision }.drop(1).collectLatest { at ->
                if (at == revisionAfterSync) return@collectLatest // our own sync bumped it
                delay(AUTO_SYNC_QUIET_MS)
                // Started on its own, so a write that arrives while it runs cannot cancel it
                // half-way (the upload would land and its reply be lost).
                if (store.pendingCount > 0) scope.launch { autoSyncNow(force = true) }
            }
        }
    }

    /** Whether health readings may be shared across devices. One answer for the account, on every device. */
    var healthUpload: Boolean
        get() = pref(KEY_HEALTH_UPLOAD) == ON
        set(value) {
            // Any answer, from the one-time ask or from Settings, settles the question.
            setPref(KEY_HEALTH_UPLOAD, if (value) ON else OFF)
            store.syncHealthData = value
            if (value) scope.launch { autoSyncNow(force = true) }
        }

    /** Whether the user has already been asked (or decided in Settings, on any device) about sharing health readings. */
    val healthUploadAsked: Boolean
        get() = pref(KEY_HEALTH_UPLOAD) != null

    /** Health readings waiting on this device because sharing them is off. */
    val healthReadingsKeptHere: Int
        get() {
            revision
            return store.heldBackHealthCount
        }

    /**
     * Whether Milo has offered, on this device, to turn on reminders where the system only asks
     * from a tap (a browser). Kept on the device: each browser has its own permission.
     */
    var remindersOffered by mutableStateOf(store.setting(KEY_REMINDERS_OFFERED) == ON)
        private set

    fun markRemindersOffered() {
        store.setSetting(KEY_REMINDERS_OFFERED, ON)
        remindersOffered = true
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
    ): TargetLog = mutate { addLog(targetId, value, date, now(), metrics, notes) }.also { userLoggedAt = now() }

    /** Ticks a reminder slot ("08:00") for today. Safe to call twice. */
    fun logSlot(targetId: String, slot: String, date: LocalDate = today()): TargetLog =
        mutate { logSlot(targetId, date, slot, now()) }.also { userLoggedAt = now() }
    fun unlogSlot(targetId: String, slot: String, date: LocalDate = today()) = mutate { unlogSlot(targetId, date, slot, now()) }
    fun saveLog(log: TargetLog) = mutate { upsertLog(log.copy(updatedAt = now())) }.also { userLoggedAt = now() }

    /** When the user last logged something by hand here; not set by sync or a health import. */
    private var userLoggedAt: Instant? = null

    /**
     * True for a few seconds after the user logs something themself. Milo celebrates a task
     * getting done only then: numbers that arrive from health data or another device are not
     * something the user just did.
     */
    fun userJustLogged(): Boolean = userLoggedAt?.let { now() - it < USER_LOG_WINDOW } ?: false
    fun deleteLog(id: String) = mutate { deleteLog(id, now()) }
    fun saveTarget(target: Target) = mutate { upsertTarget(target.copy(updatedAt = now())) }
    fun saveTargets(targets: List<Target>) = mutate { upsertTargets(targets.map { it.copy(updatedAt = now()) }) }
    fun deleteTarget(id: String) {
        // The task's photos (and its subtasks') leave storage with it.
        val doomed = LinkedHashSet<String>()
        fun walk(targetId: String) {
            if (doomed.add(targetId)) store.childrenOf(targetId).forEach { walk(it.id) }
        }
        walk(id)
        val photos = doomed.flatMap { store.target(it)?.attachments.orEmpty() }.filter(MediaLinks::isUploadedPhoto)
        mutate { deleteTargetTree(id, now()) }
        if (photos.isNotEmpty()) scope.launch { photos.forEach { media.remove(it) } }
    }

    // ---------------------------------------------------------------- health

    /** Whether this device can read health data, so tasks can be connected to it. */
    val healthAvailable: Boolean = platformHealthAvailable().also { milo.healthAvailable = it }

    /** "Apple Health" on iOS; "Health" where the platform has no store. */
    val healthLabel: String = healthProvider()?.label ?: "Health"

    /** The last read on this device, for the task screen and Settings. Null until one ran. */
    var healthStatus by mutableStateOf<HealthStatus?>(null)
        private set

    /** When a read last brought data in on this device; kept across restarts. */
    var healthUpdatedAt by mutableStateOf(store.setting(KEY_HEALTH_UPDATED)?.let { runCatching { Instant.parse(it) }.getOrNull() })
        private set

    /** A read is running now. */
    var healthSyncing by mutableStateOf(false)
        private set

    private var lastHealthAttempt: Instant? = null
    private val healthLock = Mutex()

    /**
     * Reads recent health data onto every connected task. Does nothing (and asks for no permission)
     * unless health is available here and a live task is connected; otherwise at most once every
     * [HealthAutoSync.THROTTLE] unless [force]. Never throws: a failure becomes [healthStatus].
     * Returns null when nothing was read.
     */
    suspend fun syncHealth(force: Boolean = false, days: Int = HealthAutoSync.DAYS): HealthStatus? = healthLock.withLock {
        val bound = HealthAutoSync.boundTargets(store.targets())
        if (!HealthAutoSync.shouldSync(healthAvailable, bound.size, lastHealthAttempt, now(), force)) return@withLock null
        lastHealthAttempt = now()
        healthSyncing = true
        val status = try {
            val read = readHealth(days)
            val result = HealthSync.apply(store, read.samples, now(), timeZone)
            HealthStatus(now(), read.samples.size, result, read.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            HealthStatus(now(), 0, null, "Could not read $healthLabel just now.")
        } finally {
            healthSyncing = false
        }
        if (status.result != null && (status.readings > 0 || status.message == null)) {
            healthUpdatedAt = status.at
            store.setSetting(KEY_HEALTH_UPDATED, status.at.toString())
        }
        healthStatus = status
        revision++
        status
    }

    /**
     * The first read for a task that was just connected: a month back, so it starts with some
     * history. This is what shows the platform's permission prompt the first time.
     */
    fun importForNewConnection() {
        scope.launch { syncHealth(force = true, days = HealthAutoSync.FIRST_IMPORT_DAYS) }
    }

    /** After Milo created or connected a task, run its first import like the screens do. */
    private fun importIfConnected(actions: List<PlannedAction>) {
        val connects = actions.any { planned ->
            val source = planned.action.draft?.dataSource?.trim()?.uppercase()
            (planned.action.type == AiActionType.CREATE_TARGET || planned.action.type == AiActionType.UPDATE_TARGET) &&
                source != null && source != DataSource.MANUAL.name && planned.targetWrites.any { it.dataSource != DataSource.MANUAL }
        }
        if (connects) importForNewConnection()
    }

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
        importIfConnected(turn.applied)
        return turn
    }

    /** Applies the actions Milo asked to confirm. */
    fun confirm(pending: List<PlannedAction>): UndoBatch? = milo.confirm(pending).also {
        revision++
        if (it != null) importIfConnected(pending)
    }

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

    /**
     * Whether changes upload on their own: null until the user has answered the one-time ask
     * (Milo's bubble on Home), then their choice. It belongs to the account, so a device that
     * signs in to an account with this on backs up on its own from its first sync.
     */
    val autoSync: Boolean?
        get() = pref(KEY_AUTO_SYNC)?.let { it == ON }

    fun chooseAutoSync(on: Boolean) {
        setPref(KEY_AUTO_SYNC, if (on) ON else OFF)
        if (on) scope.launch { autoSyncNow(force = true) } else retryJob?.cancel()
    }

    /** When the last sync that reached the server finished. */
    var lastSyncedAt by mutableStateOf(store.setting(KEY_LAST_SYNC)?.let { runCatching { Instant.parse(it) }.getOrNull() })
        private set

    /** Why the last sync did not go through, in the server's or the network's words; null when it did. */
    var syncProblem by mutableStateOf<String?>(null)
        private set

    /** How many changes are waiting to upload. */
    val waitingToSync: Int
        get() {
            revision
            return store.pendingCount + media.pendingCount
        }

    private val syncLock = Mutex()
    private var lastSyncAttempt: Instant? = null
    private var syncFailures = 0
    private var retryJob: Job? = null
    private var revisionAfterSync = -1

    suspend fun syncNow(): SyncOutcome = syncLock.withLock {
        lastSyncAttempt = now()
        val outcome = try {
            sync.sync()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            SyncOutcome.Failed(e.message ?: "The sync could not finish.")
        }
        when (outcome) {
            is SyncOutcome.Synced -> {
                syncProblem = null
                syncFailures = 0
                lastSyncedAt = now().also { store.setSetting(KEY_LAST_SYNC, it.toString()) }
            }
            is SyncOutcome.Failed -> {
                syncProblem = outcome.message
                syncFailures++
            }
            SyncOutcome.NotSignedIn -> syncProblem = null
        }
        // A sync can bring preferences another device changed.
        applyAccountSettings()
        // Photos travel beside the rows: send what is waiting and delete what was removed. A
        // failure keeps them queued for the next sync.
        if (outcome is SyncOutcome.Synced) {
            try {
                media.drain()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
            }
        }
        revision++
        revisionAfterSync = revision
        outcome
    }

    /**
     * The automatic sync. Does nothing until the user has turned it on. Without [force] it
     * skips when nothing is waiting and the last attempt was under a minute ago (app open and
     * return to the foreground call it that way, to pick up changes from other devices). A
     * failure keeps everything queued and tries again later, waiting longer each time.
     */
    suspend fun autoSyncNow(force: Boolean = false) {
        if (autoSync != true) return
        val last = lastSyncAttempt
        if (!force && store.pendingCount == 0 && last != null && now() - last < AUTO_SYNC_MIN_GAP) return
        if (!isOnline()) {
            scheduleRetry()
            return
        }
        retryJob?.cancel()
        val outcome = syncNow()
        if (outcome is SyncOutcome.Failed && store.pendingCount > 0) scheduleRetry()
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        val wait = (AUTO_SYNC_RETRY_MS shl syncFailures.coerceIn(0, 4)).coerceAtMost(AUTO_SYNC_RETRY_MAX_MS)
        retryJob = scope.launch {
            delay(wait)
            retryJob = null
            if (store.pendingCount > 0) autoSyncNow(force = true)
        }
    }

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
        // A character chosen on an earlier build lived in this device's settings only: move it
        // to the account so it syncs. A choice already on the account wins.
        store.setting(KEY_CHARACTER)?.takeIf { it.isNotBlank() }?.let { local ->
            if (store.accountSetting(KEY_CHARACTER) == null) store.setAccountSetting(KEY_CHARACTER, local, now())
            store.setSetting(KEY_CHARACTER, "")
        }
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
        // Also run on every return to the foreground (App.kt); throttled, and a no-op with no connected task.
        syncHealth()
        autoSyncNow(force = true)
    }

    companion object {
        private const val KEY_HEALTH_UPLOAD_ASKED = "healthUploadAsked"
        private const val KEY_REMINDERS_OFFERED = "remindersOffered"
        private const val KEY_AUTO_SYNC = "autoSync"
        private const val KEY_LAST_SYNC = "lastSyncedAt"
        private const val KEY_HEALTH_UPLOAD = "healthUpload"
        private const val ON = "on"
        private const val OFF = "off"
        private const val AUTO_SYNC_QUIET_MS = 4_000L
        private const val AUTO_SYNC_RETRY_MS = 30_000L
        private const val AUTO_SYNC_RETRY_MAX_MS = 300_000L
        private val AUTO_SYNC_MIN_GAP = 60.seconds
        private const val KEY_VOICE = "miloVoice"
        private const val KEY_CONSENT = "cloudConsent"
        private const val KEY_MODEL = "modelChoice"
        private const val KEY_CHARACTER = "accountCharacter"
        private val USER_LOG_WINDOW = 5.seconds

        /** How long an emotion a reply picked stays on Milo before the day's rules take over. */
        private const val MOOD_MS = 12_000L
        /** Set by earlier builds on their first open (they seeded the demo plans then). */
        // "onboarded" was the key in the first build of the flow; it marked signed-out, empty
        // installs as finished, so it is no longer read.
        private const val KEY_ONBOARDED = "onboardingFinished"
        private const val DONE = "done"
        private const val KEY_HEALTH_UPDATED = "healthUpdatedAt"

        fun create(scope: CoroutineScope): AppState {
            val store = LocalStore(createSnapshotStorage())
            val milo = Milo(store, createInferenceBridge(), currentPlatform())
            val sync = SyncClient(store, createSyncTransport(), syncBaseUrl(), ::currentIdToken, userId = { currentAccount()?.uid })
            return AppState(store, milo, sync, scope)
        }
    }
}

val LocalAppState = staticCompositionLocalOf<AppState> { error("AppState is missing") }
