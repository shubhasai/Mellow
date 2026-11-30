package com.olyxit.mellow.shared.store

import com.olyxit.mellow.shared.ai.DayLine
import com.olyxit.mellow.shared.ai.LogLine
import com.olyxit.mellow.shared.ai.LogRange
import com.olyxit.mellow.shared.ai.LookBackKind
import com.olyxit.mellow.shared.engine.Finding
import com.olyxit.mellow.shared.engine.TargetEvaluator
import com.olyxit.mellow.shared.model.AccountSetting
import com.olyxit.mellow.shared.model.LogIds
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Where the JSON snapshot lives: a file on Android/iOS, IndexedDB or localStorage on Web. */
interface SnapshotStorage {
    fun read(): String?
    fun write(json: String)

    /**
     * Keeps [raw] somewhere [write] never touches (a second file or key). Called when the saved
     * snapshot could not be read, before anything is written over it, so the data can still be
     * recovered by hand. Does nothing by default; every real storage should override it.
     */
    fun backup(raw: String) {}
}

class InMemorySnapshotStorage(private var json: String? = null) : SnapshotStorage {
    /** The last unreadable snapshot set aside by [backup], if any. */
    var backedUp: String? = null
        private set

    override fun read(): String? = json
    override fun write(json: String) {
        this.json = json
    }

    override fun backup(raw: String) {
        backedUp = raw
    }
}

@Serializable
data class StoreSnapshot(
    val targets: List<Target> = emptyList(),
    val logs: List<TargetLog> = emptyList(),
    val pendingTargetIds: Set<String> = emptySet(),
    val pendingLogIds: Set<String> = emptySet(),
    val cursor: Long = 0,
    /** Random id for this install, sent with every sync. Blank until first generated. */
    val deviceId: String = "",
    /** The signed-in user the cursor and outbox belong to. Blank until the first sync. */
    val accountId: String = "",
    /** Whether readings from the health connector may be uploaded. Off unless the user opts in. */
    val syncHealthData: Boolean = false,
    /** Local only; never sent to the server. */
    val undoJournal: List<UndoBatch> = emptyList(),
    /** Conversations with Milo. Local only; never sent to the server. */
    val chatHistory: List<ChatRecord> = emptyList(),
    /**
     * This device's preferences (cloud consent, model choice, how much Milo speaks, whether the
     * first run happened). Local only; never sent to the server, and kept across sign-out.
     */
    val localSettings: Map<String, String> = emptyMap(),
    /** Preferences that belong to the account and sync with it (the chosen character). */
    val accountSettings: List<AccountSetting> = emptyList(),
    val pendingSettingKeys: Set<String> = emptySet()
)

/** What became of a turn's changes or proposal. */
@Serializable
enum class ChatOutcome {
    /** Nothing to follow up: a plain answer, or changes that were applied and kept. */
    NONE,

    /** Milo proposed something and it is still waiting (or the app closed before an answer). */
    PROPOSED,
    ADDED,
    DISMISSED,

    /** The applied changes were undone. */
    UNDONE
}

/**
 * One exchange with Milo, kept on this device so a conversation can be read again later.
 * It records what was said and what happened in words; it cannot be replayed.
 */
@Serializable
data class ChatRecord(
    val id: String,
    /** "global", or "target:<id>" for a chat opened on one task. */
    val thread: String,
    val at: Instant,
    val message: String,
    val reply: String,
    /** Summaries of what Milo changed straight away. */
    val changes: List<String> = emptyList(),
    val undoBatchId: String? = null,
    /** Summaries of what Milo proposed and asked to confirm. */
    val proposed: List<String> = emptyList(),
    val outcome: ChatOutcome = ChatOutcome.NONE,
    /** Where it ran, e.g. "On-device · Apple Intelligence" or "Cloud · deep". */
    val model: String? = null,
    val deep: Boolean = false,
    /** For a review question: what the logs showed at the time. */
    val findings: List<Finding> = emptyList(),
    /** Set when this turn looked back, so a short follow-up ("more", "every task") carries on from it. */
    val lookBack: LookBackKind? = null,
    /** The task a look-back was about; null for everything. */
    val focusTargetId: String? = null,
    /** For a "show my logs" answer: which logs, and the lines shown. */
    val logRange: LogRange? = null,
    val logs: List<LogLine> = emptyList(),
    /** What a logs answer was about ("spending", a title, a tag), so "more" keeps to it. */
    val logSubject: String? = null,
    /** A question Milo asked because something was not clear, and the options it offered. */
    val asked: String? = null,
    val askedOptions: List<String> = emptyList(),
    /** The option picked; null with outcome DISMISSED for "none of these". */
    val picked: String? = null,
    /** For a "what is left today" answer: the lines shown, and how many came before them ("more"). */
    val dayLines: List<DayLine> = emptyList(),
    val dayOffset: Int = 0
)

/**
 * [writtenAt] is the `updatedAt` the change gave the row. Undo only reverts a row that still
 * carries it; anything else was edited since. Null in journals saved before this was recorded.
 */
@Serializable
data class TargetChange(val id: String, val before: Target?, val writtenAt: Instant? = null)

@Serializable
data class LogChange(val id: String, val before: TargetLog?, val writtenAt: Instant? = null)

/** The rows one batch of changes touched, as they were before it. `before == null` means the row was created. */
@Serializable
data class UndoBatch(
    val id: String,
    val createdAt: Instant,
    val summary: String,
    val targets: List<TargetChange> = emptyList(),
    val logs: List<LogChange> = emptyList(),
    /**
     * Set only on the batch an undo returns: what it did not revert because it was changed
     * since, as short labels ("Morning run", "a log on Steps"). Empty when everything went back.
     */
    val leftAsIs: List<String> = emptyList()
) {
    /** A line to show after an undo that skipped something, or null when it reverted everything. */
    val leftAsIsNote: String?
        get() = if (leftAsIs.isEmpty()) null else "${leftAsIs.joinToString(", ")} changed since, left as it is."
}

/**
 * Offline-first store: an in-memory index, persisted as one JSON snapshot together with the
 * outbox of rows not yet synced. Not thread-safe; call it from a single thread or dispatcher.
 */
class LocalStore(private val storage: SnapshotStorage = InMemorySnapshotStorage()) {

    private val json = Json { ignoreUnknownKeys = true }
    private val targets = LinkedHashMap<String, Target>()
    private val logs = LinkedHashMap<String, TargetLog>()
    private val pendingTargetIds = LinkedHashSet<String>()
    private val pendingLogIds = LinkedHashSet<String>()
    private var cursor: Long = 0
    private var storedDeviceId: String = ""
    private var accountId: String = ""
    private var healthUploadAllowed = false
    private val undoJournal = ArrayList<UndoBatch>()
    private val chatHistory = ArrayList<ChatRecord>()
    private val localSettings = LinkedHashMap<String, String>()
    private val accountSettings = LinkedHashMap<String, AccountSetting>()
    private val pendingSettingKeys = LinkedHashSet<String>()
    private var cachedEvaluator: TargetEvaluator? = null

    /**
     * True when the saved snapshot could not be read at start-up. The store then starts empty,
     * and the unreadable text was handed to [SnapshotStorage.backup] before any write.
     */
    var startedFromUnreadableSnapshot: Boolean = false
        private set

    init {
        val saved = storage.read()
        if (saved != null) {
            val snapshot = runCatching { json.decodeFromString<StoreSnapshot>(saved) }.getOrNull()
            if (snapshot == null) {
                // The next change overwrites the snapshot, so set the unreadable one aside first.
                startedFromUnreadableSnapshot = true
                runCatching { storage.backup(saved) }
            }
            if (snapshot != null) {
                snapshot.targets.forEach { targets[it.id] = it }
                snapshot.logs.forEach { logs[it.id] = it }
                pendingTargetIds += snapshot.pendingTargetIds
                pendingLogIds += snapshot.pendingLogIds
                cursor = snapshot.cursor
                storedDeviceId = snapshot.deviceId
                accountId = snapshot.accountId
                healthUploadAllowed = snapshot.syncHealthData
                undoJournal += snapshot.undoJournal
                chatHistory += snapshot.chatHistory
                localSettings += snapshot.localSettings
                snapshot.accountSettings.forEach { accountSettings[it.key] = it }
                pendingSettingKeys += snapshot.pendingSettingKeys
            }
        }
    }

    // ---------------------------------------------------------------- reads

    fun targets(): List<Target> = targets.values.filter { !it.isDeleted }
    fun target(id: String): Target? = targets[id]?.takeIf { !it.isDeleted }
    fun childrenOf(parentId: String): List<Target> = targets().filter { it.parentId == parentId }.sortedBy { it.sortOrder }
    fun logs(): List<TargetLog> = logs.values.filter { !it.isDeleted }
    fun logsFor(targetId: String): List<TargetLog> = logs().filter { it.targetId == targetId }
    fun log(id: String): TargetLog? = logs[id]?.takeIf { !it.isDeleted }
    fun isEmpty(): Boolean = targets.isEmpty() && logs.isEmpty()
    fun hasPendingChanges(): Boolean = pendingTargetIds.isNotEmpty() || pendingLogIds.isNotEmpty()

    /** Evaluator over the current data; rebuilt after every change. */
    fun evaluator(): TargetEvaluator =
        cachedEvaluator ?: TargetEvaluator(targets.values, logs.values).also { cachedEvaluator = it }

    // ---------------------------------------------------------------- writes

    fun upsertTarget(target: Target) = upsertTargets(listOf(target))

    fun upsertTargets(items: List<Target>) {
        items.forEach {
            targets[it.id] = it
            pendingTargetIds += it.id
        }
        changed()
    }

    fun upsertLog(log: TargetLog) = upsertLogs(listOf(log))

    fun upsertLogs(items: List<TargetLog>) {
        items.forEach {
            logs[it.id] = it
            pendingLogIds += it.id
        }
        changed()
    }

    fun deleteLog(id: String, now: Instant) {
        val existing = logs[id] ?: return
        upsertLog(existing.copy(isDeleted = true, updatedAt = now))
    }

    /** Soft-deletes a target, all of its descendants and their logs. */
    fun deleteTargetTree(id: String, now: Instant) {
        val doomed = LinkedHashSet<String>()
        fun walk(targetId: String) {
            if (!doomed.add(targetId)) return
            targets.values.filter { it.parentId == targetId }.forEach { walk(it.id) }
        }
        if (targets.containsKey(id)) walk(id)
        if (doomed.isEmpty()) return
        doomed.forEach { targetId ->
            targets[targetId]?.let { targets[targetId] = it.copy(isDeleted = true, updatedAt = now) }
            pendingTargetIds += targetId
        }
        logs.values.filter { it.targetId in doomed && !it.isDeleted }.forEach {
            logs[it.id] = it.copy(isDeleted = true, updatedAt = now)
            pendingLogIds += it.id
        }
        changed()
    }

    fun addLog(
        targetId: String,
        value: Double,
        localDate: LocalDate,
        now: Instant,
        metrics: Map<String, Double> = emptyMap(),
        notes: String = ""
    ): TargetLog {
        // A plain tick on something with set times (doses at 8:00, 14:00, 20:00) belongs to the
        // earliest time still open that day, so the times and the total always agree.
        if (value == 1.0 && metrics.isEmpty()) {
            nextOpenSlot(targetId, localDate)?.let { slot ->
                val ticked = logSlot(targetId, localDate, slot, now)
                return if (notes.isEmpty()) ticked else ticked.copy(notes = notes, updatedAt = now).also { upsertLog(it) }
            }
        }
        val log = TargetLog(
            id = LogIds.random(),
            targetId = targetId,
            value = value,
            loggedAt = now,
            localDate = localDate,
            metrics = metrics,
            notes = notes,
            updatedAt = now
        )
        upsertLog(log)
        return log
    }

    /** The earliest reminder time of [targetId] with no tick on [localDate], or null (also when it has no times). */
    fun nextOpenSlot(targetId: String, localDate: LocalDate): String? {
        val times = targets[targetId]?.reminderTimes.orEmpty()
        if (times.isEmpty()) return null
        val done = logs.values.filter { !it.isDeleted && it.targetId == targetId && it.localDate == localDate }.mapNotNull { it.slot }.toSet()
        return times.sorted().firstOrNull { it !in done }
    }

    /** Ticks a reminder slot. Idempotent: the same (target, day, slot) always maps to one log. */
    fun logSlot(targetId: String, localDate: LocalDate, slot: String, now: Instant, value: Double = 1.0): TargetLog {
        val id = LogIds.slot(targetId, localDate, slot)
        logs[id]?.takeIf { !it.isDeleted }?.let { return it }
        val log = TargetLog(
            id = id,
            targetId = targetId,
            value = value,
            loggedAt = now,
            localDate = localDate,
            slot = slot,
            updatedAt = now
        )
        upsertLog(log)
        return log
    }

    fun unlogSlot(targetId: String, localDate: LocalDate, slot: String, now: Instant) =
        deleteLog(LogIds.slot(targetId, localDate, slot), now)

    /** Writes or updates a connector bucket (e.g. one hour of steps). Idempotent per [externalId]. */
    fun upsertExternalLog(targetId: String, externalId: String, value: Double, loggedAt: Instant, localDate: LocalDate, now: Instant): TargetLog {
        val log = TargetLog(
            id = LogIds.external(targetId, externalId),
            targetId = targetId,
            value = value,
            loggedAt = loggedAt,
            localDate = localDate,
            externalId = externalId,
            updatedAt = now
        )
        upsertLog(log)
        return log
    }

    /** Logs of the most recent day before [onDate] that has any, in the order they were logged. */
    fun lastSession(targetId: String, onDate: LocalDate): List<TargetLog> {
        val earlier = logsFor(targetId).filter { it.localDate < onDate }
        val lastDay = earlier.maxOfOrNull { it.localDate } ?: return emptyList()
        return earlier.filter { it.localDate == lastDay }.sortedBy { it.loggedAt }
    }

    /** "Repeat Last Session": copies the previous session's values and metrics onto [onDate]. */
    fun repeatLastSession(targetId: String, onDate: LocalDate, now: Instant): List<TargetLog> {
        val copies = lastSession(targetId, onDate).map {
            TargetLog(
                id = LogIds.random(),
                targetId = targetId,
                value = it.value,
                loggedAt = now,
                localDate = onDate,
                metrics = it.metrics,
                updatedAt = now
            )
        }
        if (copies.isNotEmpty()) upsertLogs(copies)
        return copies
    }

    /** Replaces everything (used for demo seed data). Marks all rows as pending sync. */
    fun replaceAll(newTargets: List<Target>, newLogs: List<TargetLog>) {
        targets.clear()
        logs.clear()
        pendingTargetIds.clear()
        pendingLogIds.clear()
        cursor = 0
        undoJournal.clear()
        newTargets.forEach { targets[it.id] = it }
        newLogs.forEach { logs[it.id] = it }
        pendingTargetIds += targets.keys
        pendingLogIds += logs.keys
        changed()
    }

    // ---------------------------------------------------------------- undo journal

    /** Rows including soft-deleted ones, for capturing "before" state. */
    fun rawTarget(id: String): Target? = targets[id]
    fun rawLog(id: String): TargetLog? = logs[id]

    fun undoJournal(): List<UndoBatch> = undoJournal.toList()

    /** Persists a batch so it can be undone after a restart. Keeps the most recent [MAX_UNDO_BATCHES]. */
    fun recordUndo(batch: UndoBatch) {
        undoJournal += batch
        while (undoJournal.size > MAX_UNDO_BATCHES) undoJournal.removeAt(0)
        changed()
    }

    fun removeUndo(id: String) {
        if (undoJournal.removeAll { it.id == id }) changed()
    }

    /** Rewrites the journal entries in place; used when an undo changes what an older batch should expect. */
    fun reviseUndoJournal(revise: (UndoBatch) -> UndoBatch) {
        var touched = false
        for (i in undoJournal.indices) {
            val revised = revise(undoJournal[i])
            if (revised != undoJournal[i]) {
                undoJournal[i] = revised
                touched = true
            }
        }
        if (touched) changed()
    }

    // ---------------------------------------------------------------- Milo's history (local only)

    /** Exchanges with Milo, oldest first. [thread] null returns every thread. */
    fun chatHistory(thread: String? = null): List<ChatRecord> =
        if (thread == null) chatHistory.toList() else chatHistory.filter { it.thread == thread }

    /** Adds an exchange, then drops what is older than [CHAT_KEEP_DAYS] or beyond [MAX_CHAT_RECORDS]. */
    fun recordChat(record: ChatRecord) {
        chatHistory += record
        val oldest = record.at.minus(kotlin.time.Duration.parse("${CHAT_KEEP_DAYS}d"))
        chatHistory.removeAll { it.at < oldest }
        while (chatHistory.size > MAX_CHAT_RECORDS) chatHistory.removeAt(0)
        changed()
    }

    fun setChatOutcome(id: String, outcome: ChatOutcome) {
        val index = chatHistory.indexOfFirst { it.id == id }
        if (index < 0 || chatHistory[index].outcome == outcome) return
        chatHistory[index] = chatHistory[index].copy(outcome = outcome)
        changed()
    }

    /** Notes the answer to a question Milo asked: the option picked, or null for none. */
    fun setChatChoice(id: String, picked: String?) {
        val index = chatHistory.indexOfFirst { it.id == id }
        if (index < 0) return
        chatHistory[index] = chatHistory[index].copy(picked = picked, outcome = if (picked != null) ChatOutcome.ADDED else ChatOutcome.DISMISSED)
        changed()
    }

    /** Forgets one thread, or everything when [thread] is null. */
    fun clearChatHistory(thread: String? = null) {
        val removed = if (thread == null) chatHistory.isNotEmpty().also { chatHistory.clear() } else chatHistory.removeAll { it.thread == thread }
        if (removed) changed()
    }

    // ---------------------------------------------------------------- sync

    /** A random id for this install, created on first use and kept across restarts and resets. */
    val deviceId: String
        get() {
            if (storedDeviceId.isBlank()) {
                storedDeviceId = LogIds.random()
                changed()
            }
            return storedDeviceId
        }

    /**
     * Health readings (logs written by a health connector) stay on this device unless the user
     * opts in. While this is off they are kept in the outbox but never sent; turning it on
     * uploads them with the next sync.
     */
    var syncHealthData: Boolean
        get() = healthUploadAllowed
        set(value) {
            if (healthUploadAllowed != value) {
                healthUploadAllowed = value
                changed()
            }
        }

    /** A preference kept on this device only; null when it was never set. */
    fun setting(key: String): String? = localSettings[key]

    /** A preference that belongs to the account and follows it to other devices; null when never set. */
    fun accountSetting(key: String): String? = accountSettings[key]?.value

    fun setAccountSetting(key: String, value: String, now: Instant) {
        if (accountSettings[key]?.value == value) return
        accountSettings[key] = AccountSetting(key, value, now)
        pendingSettingKeys += key
        changed()
    }

    /**
     * Moves a preference that used to be kept on this device only onto the account, so it syncs.
     * A choice the account already has wins. The moved value is stamped as old as a value can be,
     * so when this device first meets a choice made on another device, that one wins too.
     * Returns true when there was a device value to move.
     */
    fun moveSettingToAccount(key: String): Boolean {
        val local = localSettings[key] ?: return false
        localSettings.remove(key)
        if (local.isNotBlank() && key !in accountSettings) {
            accountSettings[key] = AccountSetting(key, local, MOVED_FROM_DEVICE_AT)
            pendingSettingKeys += key
        }
        changed()
        return true
    }

    fun setSetting(key: String, value: String) {
        if (localSettings[key] != value) {
            localSettings[key] = value
            changed()
        }
    }

    private fun isHeldBack(logId: String): Boolean = !syncHealthData && logs[logId]?.externalId != null

    /** How many rows the next sync will upload. */
    val pendingCount: Int get() = pendingTargetIds.size + pendingLogIds.count { !isHeldBack(it) } + pendingSettingKeys.size

    /** Health readings waiting on this device because health upload is off. */
    val heldBackHealthCount: Int get() = pendingLogIds.count { isHeldBack(it) }

    /**
     * Forgets all local rows without queueing anything for upload, and rewinds the cursor so the
     * next sync downloads everything again. Unlike [replaceAll], nothing is pushed to the server.
     */
    fun clearForFreshPull() {
        targets.clear()
        logs.clear()
        pendingTargetIds.clear()
        pendingLogIds.clear()
        // Account preferences leave with the account; the next sign-in brings its own.
        accountSettings.clear()
        pendingSettingKeys.clear()
        cursor = 0
        undoJournal.clear()
        // The conversations belonged to the account that is leaving this device.
        chatHistory.clear()
        changed()
    }

    /**
     * Call before syncing as [userId]. The cursor and the outbox only make sense for one account,
     * so when the user changes (a guest signs in to an existing account, say) every local row is
     * queued again and the cursor rewinds: the next sync merges this device into the new account.
     * Returns true when that happened.
     */
    fun adoptAccount(userId: String): Boolean {
        if (userId == accountId) return false
        // A cursor with no recorded owner comes from before accounts were tracked; treat it as foreign.
        val switched = accountId.isNotBlank() || cursor != 0L
        accountId = userId
        if (switched) {
            cursor = 0
            pendingTargetIds += targets.keys
            pendingLogIds += logs.keys
            pendingSettingKeys += accountSettings.keys
        }
        changed()
        return switched
    }

    /**
     * The next part of the outbox as a request: at most [maxRows] rows, tasks first (a parent
     * before its parts), then logs, then settings. A large outbox goes up over several requests.
     * Pass the same request back to [applySyncResponse].
     */
    fun pendingSync(deviceId: String, maxRows: Int = SYNC_BATCH_ROWS): SyncRequest {
        val limit = maxRows.coerceAtLeast(1)
        val sendTargets = pendingTargetIds.mapNotNull { targets[it] }.sortedBy(::depthOf).take(limit)
        val sendLogs = pendingLogIds.asSequence().filterNot(::isHeldBack).mapNotNull { logs[it] }.take(limit - sendTargets.size).toList()
        val sendSettings = pendingSettingKeys.asSequence().mapNotNull { accountSettings[it] }.take(limit - sendTargets.size - sendLogs.size).toList()
        return SyncRequest(deviceId = deviceId, cursor = cursor, targets = sendTargets, logs = sendLogs, settings = sendSettings)
    }

    /** How many parents sit above [target]; the walk stops at a missing parent or a loop. */
    private fun depthOf(target: Target): Int {
        var depth = 0
        var parent = target.parentId?.let { targets[it] }
        while (parent != null && depth < 32) {
            depth++
            parent = parent.parentId?.let { targets[it] }
        }
        return depth
    }

    /**
     * Merges server rows (last write wins on updatedAt) and clears the outbox entries that were
     * in [sent] and have not been edited again since. Rows that were not in [sent] stay queued.
     * A row that was sent, not edited since, and comes back the same but for an earlier
     * `updatedAt` was re-stamped by the server (this device's clock runs ahead); its stamp is taken.
     */
    fun applySyncResponse(sent: SyncRequest, response: SyncResponse) {
        val settledTargets = sent.targets.filter { targets[it.id]?.updatedAt == it.updatedAt }.map { it.id }.toSet()
        val settledLogs = sent.logs.filter { logs[it.id]?.updatedAt == it.updatedAt }.map { it.id }.toSet()
        val settledSettings = sent.settings.filter { accountSettings[it.key]?.updatedAt == it.updatedAt }.map { it.key }.toSet()
        pendingTargetIds -= settledTargets
        pendingLogIds -= settledLogs
        pendingSettingKeys -= settledSettings
        response.targets.forEach { remote ->
            val local = targets[remote.id]
            if (local == null || remote.updatedAt >= local.updatedAt || (remote.id in settledTargets && remote.copy(updatedAt = local.updatedAt) == local)) targets[remote.id] = remote
        }
        response.logs.forEach { remote ->
            val local = logs[remote.id]
            if (local == null || remote.updatedAt >= local.updatedAt || (remote.id in settledLogs && remote.copy(updatedAt = local.updatedAt) == local)) logs[remote.id] = remote
        }
        response.settings.forEach { remote ->
            val local = accountSettings[remote.key]
            if (local == null || remote.updatedAt >= local.updatedAt || (remote.key in settledSettings && remote.copy(updatedAt = local.updatedAt) == local)) accountSettings[remote.key] = remote
        }
        cursor = response.cursor
        changed()
    }

    fun snapshot(): StoreSnapshot = StoreSnapshot(
        targets = targets.values.toList(),
        logs = logs.values.toList(),
        pendingTargetIds = pendingTargetIds.toSet(),
        pendingLogIds = pendingLogIds.toSet(),
        cursor = cursor,
        deviceId = storedDeviceId,
        accountId = accountId,
        syncHealthData = syncHealthData,
        undoJournal = undoJournal.toList(),
        chatHistory = chatHistory.toList(),
        localSettings = localSettings.toMap(),
        accountSettings = accountSettings.values.toList(),
        pendingSettingKeys = pendingSettingKeys.toSet()
    )

    companion object {
        const val MAX_UNDO_BATCHES = 20
        const val MAX_CHAT_RECORDS = 200
        const val CHAT_KEEP_DAYS = 90

        /** Rows sent in one sync request. Well under the server's limit of 5,000 rows per request. */
        const val SYNC_BATCH_ROWS = 1_000

        /** The timestamp of a setting moved from the device to the account: older than any real choice. */
        val MOVED_FROM_DEVICE_AT: Instant = Instant.fromEpochMilliseconds(1)
    }

    private fun changed() {
        cachedEvaluator = null
        storage.write(json.encodeToString(StoreSnapshot.serializer(), snapshot()))
    }
}
