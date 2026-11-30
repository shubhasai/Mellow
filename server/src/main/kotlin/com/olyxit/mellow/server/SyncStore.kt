package com.olyxit.mellow.server

import com.olyxit.mellow.shared.model.AccountSetting
import com.olyxit.mellow.shared.model.DeviceRegistration
import com.olyxit.mellow.shared.model.SyncRequest
import com.olyxit.mellow.shared.model.SyncResponse
import com.olyxit.mellow.shared.model.Target
import com.olyxit.mellow.shared.model.TargetLog
import java.sql.Connection
import java.sql.DriverManager
import kotlin.time.Instant
import kotlinx.serialization.json.Json

data class StoredDevice(val deviceId: String, val userId: String, val platform: String, val timezone: String, val fcmToken: String?)

interface SyncStore {
    /** Applies the client's changes (last write wins on updatedAt) and returns what it is missing. */
    fun sync(userId: String, request: SyncRequest): SyncResponse

    /**
     * Adds the device or updates the user's own row. A device id that belongs to another user is
     * not taken over, unless the caller shows the push token already stored for it (the same
     * install after signing in to a different account). Returns false when it was refused.
     */
    fun registerDevice(userId: String, device: DeviceRegistration, nowMs: Long): Boolean

    fun devices(): List<StoredDevice>

    /** Every live (not deleted) row a user has, for the reminder scheduler. */
    fun userData(userId: String): Pair<List<Target>, List<TargetLog>>

    /** Whether a reminder was already recorded as sent to this user. */
    fun wasReminderSent(userId: String, reminderId: String): Boolean

    /** True the first time a reminder id is recorded for a user, so each is pushed once. */
    fun markReminderSent(userId: String, reminderId: String, nowMs: Long): Boolean

    /**
     * Removes everything kept for [userId]: tasks, logs, account settings, devices and the record
     * of reminders sent. Nothing is kept as a tombstone; the rows are gone. Returns how many rows
     * of tasks, logs and settings were removed.
     */
    fun deleteUser(userId: String): Int
}

/**
 * One SQLite file. Rows are stored as JSON with the three columns sync needs beside them:
 * owner, last-write timestamp and a server-wide monotonic sequence number that is the sync cursor.
 * A single connection guarded by a lock is plenty for this workload and keeps sequences gap-free.
 */
class SqliteSyncStore(
    path: String,
    /** The server's own clock, in epoch milliseconds. Replaced in tests. */
    private val nowMs: () -> Long = System::currentTimeMillis
) : SyncStore, AutoCloseable {
    private val json = Json { ignoreUnknownKeys = true }
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    init {
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA journal_mode=WAL")
            statement.execute(
                """CREATE TABLE IF NOT EXISTS rows (
                    kind TEXT NOT NULL, user_id TEXT NOT NULL, id TEXT NOT NULL,
                    updated_at INTEGER NOT NULL, server_seq INTEGER NOT NULL, deleted INTEGER NOT NULL, json TEXT NOT NULL,
                    PRIMARY KEY (kind, user_id, id))"""
            )
            statement.execute("CREATE INDEX IF NOT EXISTS rows_by_seq ON rows (user_id, server_seq)")
            statement.execute("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value INTEGER NOT NULL)")
            statement.execute(
                """CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY, user_id TEXT NOT NULL, platform TEXT NOT NULL,
                    timezone TEXT NOT NULL, fcm_token TEXT, updated_at INTEGER NOT NULL)"""
            )
            statement.execute(
                """CREATE TABLE IF NOT EXISTS sent_reminders (
                    user_id TEXT NOT NULL, reminder_id TEXT NOT NULL, sent_at INTEGER NOT NULL,
                    PRIMARY KEY (user_id, reminder_id))"""
            )
        }
    }

    @Synchronized
    override fun sync(userId: String, request: SyncRequest): SyncResponse = transaction {
        var seq = currentSeq()
        val accepted = HashSet<String>()
        val conflicts = HashSet<String>()
        // A device whose clock runs ahead would otherwise win every later conflict. No write is
        // taken as newer than the server's own time plus a little slack.
        val latest = Instant.fromEpochMilliseconds(nowMs() + MAX_CLOCK_SKEW_MS)

        fun offer(kind: String, id: String, updatedAt: Instant, deleted: Boolean, body: String, restamped: Boolean) {
            val updatedAtMs = updatedAt.toEpochMilliseconds()
            val existing = updatedAt(kind, userId, id)
            if (existing == null || updatedAtMs >= existing) {
                seq += 1
                upsert(kind, userId, id, updatedAtMs, seq, deleted, body)
                accepted += "$kind:$id"
                // The stored row differs from what was sent: send it back so the sender has the same.
                if (restamped) conflicts += "$kind:$id"
            } else {
                // The server already has a newer write: send it back so the client converges.
                conflicts += "$kind:$id"
            }
        }
        request.targets.forEach {
            val row = if (it.updatedAt > latest) it.copy(updatedAt = latest) else it
            offer(TARGET, row.id, row.updatedAt, row.isDeleted, json.encodeToString(Target.serializer(), row), row !== it)
        }
        request.logs.forEach {
            val row = if (it.updatedAt > latest) it.copy(updatedAt = latest) else it
            offer(LOG, row.id, row.updatedAt, row.isDeleted, json.encodeToString(TargetLog.serializer(), row), row !== it)
        }
        request.settings.forEach {
            val row = if (it.updatedAt > latest) it.copy(updatedAt = latest) else it
            offer(SETTING, row.key, row.updatedAt, false, json.encodeToString(AccountSetting.serializer(), row), row !== it)
        }
        setSeq(seq)

        val targets = ArrayList<Target>()
        val logs = ArrayList<TargetLog>()
        val settings = ArrayList<AccountSetting>()
        connection.prepareStatement("SELECT kind, id, server_seq, json FROM rows WHERE user_id = ? ORDER BY server_seq").use { query ->
            query.setString(1, userId)
            query.executeQuery().use { rows ->
                while (rows.next()) {
                    val kind = rows.getString(1)
                    val key = "$kind:${rows.getString(2)}"
                    val isNew = rows.getLong(3) > request.cursor && key !in accepted
                    if (!isNew && key !in conflicts) continue
                    when (kind) {
                        TARGET -> targets += json.decodeFromString(Target.serializer(), rows.getString(4))
                        LOG -> logs += json.decodeFromString(TargetLog.serializer(), rows.getString(4))
                        SETTING -> settings += json.decodeFromString(AccountSetting.serializer(), rows.getString(4))
                    }
                }
            }
        }
        SyncResponse(cursor = seq, targets = targets, logs = logs, settings = settings)
    }

    @Synchronized
    override fun registerDevice(userId: String, device: DeviceRegistration, nowMs: Long): Boolean =
        // The WHERE keeps another user from taking a row over just by naming its device id.
        connection.prepareStatement(
            """INSERT INTO devices (device_id, user_id, platform, timezone, fcm_token, updated_at) VALUES (?, ?, ?, ?, ?, ?)
               ON CONFLICT (device_id) DO UPDATE SET user_id = excluded.user_id, platform = excluded.platform,
               timezone = excluded.timezone, fcm_token = excluded.fcm_token, updated_at = excluded.updated_at
               WHERE devices.user_id = excluded.user_id
                  OR (devices.fcm_token IS NOT NULL AND devices.fcm_token <> '' AND devices.fcm_token = excluded.fcm_token)"""
        ).use { statement ->
            statement.setString(1, device.deviceId)
            statement.setString(2, userId)
            statement.setString(3, device.platform)
            statement.setString(4, device.timezone)
            statement.setString(5, device.fcmToken)
            statement.setLong(6, nowMs)
            statement.executeUpdate() == 1
        }

    @Synchronized
    override fun devices(): List<StoredDevice> {
        val out = ArrayList<StoredDevice>()
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT device_id, user_id, platform, timezone, fcm_token FROM devices").use { rows ->
                while (rows.next()) out += StoredDevice(rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4), rows.getString(5))
            }
        }
        return out
    }

    @Synchronized
    override fun userData(userId: String): Pair<List<Target>, List<TargetLog>> {
        val targets = ArrayList<Target>()
        val logs = ArrayList<TargetLog>()
        connection.prepareStatement("SELECT kind, json FROM rows WHERE user_id = ? AND deleted = 0").use { query ->
            query.setString(1, userId)
            query.executeQuery().use { rows ->
                while (rows.next()) {
                    when (rows.getString(1)) {
                        TARGET -> targets += json.decodeFromString(Target.serializer(), rows.getString(2))
                        LOG -> logs += json.decodeFromString(TargetLog.serializer(), rows.getString(2))
                    }
                }
            }
        }
        return targets to logs
    }

    @Synchronized
    override fun wasReminderSent(userId: String, reminderId: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM sent_reminders WHERE user_id = ? AND reminder_id = ?").use { query ->
            query.setString(1, userId)
            query.setString(2, reminderId)
            query.executeQuery().use { it.next() }
        }

    @Synchronized
    override fun markReminderSent(userId: String, reminderId: String, nowMs: Long): Boolean =
        connection.prepareStatement("INSERT OR IGNORE INTO sent_reminders (user_id, reminder_id, sent_at) VALUES (?, ?, ?)").use { statement ->
            statement.setString(1, userId)
            statement.setString(2, reminderId)
            statement.setLong(3, nowMs)
            statement.executeUpdate() == 1
        }

    @Synchronized
    override fun deleteUser(userId: String): Int = transaction {
        fun delete(sql: String): Int = connection.prepareStatement(sql).use { statement ->
            statement.setString(1, userId)
            statement.executeUpdate()
        }
        val rows = delete("DELETE FROM rows WHERE user_id = ?")
        delete("DELETE FROM devices WHERE user_id = ?")
        delete("DELETE FROM sent_reminders WHERE user_id = ?")
        rows
    }

    @Synchronized
    override fun close() = connection.close()

    private fun <T> transaction(block: () -> T): T {
        connection.autoCommit = false
        try {
            val result = block()
            connection.commit()
            return result
        } catch (e: Throwable) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }

    private fun currentSeq(): Long = connection.createStatement().use { statement ->
        statement.executeQuery("SELECT value FROM meta WHERE key = 'seq'").use { rows -> if (rows.next()) rows.getLong(1) else 0L }
    }

    private fun setSeq(value: Long) {
        connection.prepareStatement("INSERT INTO meta (key, value) VALUES ('seq', ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value").use {
            it.setLong(1, value)
            it.executeUpdate()
        }
    }

    private fun updatedAt(kind: String, userId: String, id: String): Long? =
        connection.prepareStatement("SELECT updated_at FROM rows WHERE kind = ? AND user_id = ? AND id = ?").use { query ->
            query.setString(1, kind)
            query.setString(2, userId)
            query.setString(3, id)
            query.executeQuery().use { rows -> if (rows.next()) rows.getLong(1) else null }
        }

    private fun upsert(kind: String, userId: String, id: String, updatedAtMs: Long, seq: Long, deleted: Boolean, body: String) {
        connection.prepareStatement(
            """INSERT INTO rows (kind, user_id, id, updated_at, server_seq, deleted, json) VALUES (?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT (kind, user_id, id) DO UPDATE SET updated_at = excluded.updated_at,
               server_seq = excluded.server_seq, deleted = excluded.deleted, json = excluded.json"""
        ).use { statement ->
            statement.setString(1, kind)
            statement.setString(2, userId)
            statement.setString(3, id)
            statement.setLong(4, updatedAtMs)
            statement.setLong(5, seq)
            statement.setInt(6, if (deleted) 1 else 0)
            statement.setString(7, body)
            statement.executeUpdate()
        }
    }

    private companion object {
        /** How far ahead of the server's clock a row's `updatedAt` may be before it is pulled back. */
        const val MAX_CLOCK_SKEW_MS = 5 * 60 * 1000L
        const val TARGET = "target"
        const val LOG = "log"
        const val SETTING = "setting"
    }
}
