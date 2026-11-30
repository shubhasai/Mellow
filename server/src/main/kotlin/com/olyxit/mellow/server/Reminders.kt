package com.olyxit.mellow.server

import com.olyxit.mellow.shared.engine.PlannedReminder
import com.olyxit.mellow.shared.engine.ReminderPlanner
import com.olyxit.mellow.shared.engine.TargetEvaluator
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory

/** Delivers one reminder to one device. The FCM implementation plugs in here. */
fun interface PushSender {
    fun send(device: StoredDevice, reminder: PlannedReminder)
}

/**
 * Once a minute, pushes the reminders that came due in the last few minutes in each device's own time zone. It reuses
 * the shared evaluator, so a dose that was logged (and synced) is never nagged about, and records
 * what it sent so a reminder goes out once per user even with several devices polling.
 */
class ReminderPusher(private val store: SyncStore, private val sender: PushSender, private val clock: () -> Instant = { Clock.System.now() }) {
    private val log = LoggerFactory.getLogger(ReminderPusher::class.java)

    /** Runs one pass; returns how many pushes were sent. */
    fun tick(): Int {
        val now = clock()
        var sent = 0
        for ((userId, devices) in store.devices().filter { !it.fcmToken.isNullOrBlank() }.groupBy { it.userId }) {
            val (targets, logs) = store.userData(userId)
            if (targets.isEmpty()) continue
            val evaluator = TargetEvaluator(targets, logs)
            for ((zoneId, inZone) in devices.groupBy { it.timezone }) {
                val zone = runCatching { TimeZone.of(zoneId) }.getOrNull() ?: continue
                // The last few minutes, not only this one: a pass that ran late, was skipped, or
                // could not send still delivers. The window may reach back across midnight.
                val window = (0 until LOOK_BACK_MINUTES).map { (now - it.minutes).toLocalDateTime(zone) }
                    .groupBy({ it.date }, { it.hour.toString().padStart(2, '0') + ":" + it.minute.toString().padStart(2, '0') })
                val due = window.flatMap { (date, times) ->
                    ReminderPlanner.plan(evaluator, date, nowTime = null, days = 1).filter { it.time in times }
                }
                for (reminder in due) {
                    if (store.wasReminderSent(userId, reminder.id)) continue
                    var delivered = false
                    for (device in inZone) {
                        runCatching { sender.send(device, reminder) }
                            .onSuccess { sent++; delivered = true }
                            .onFailure { log.warn("Push to device {} failed: {}", device.deviceId, it.message) }
                    }
                    // Recorded only once it reached a device, so a failed send is tried again next pass.
                    if (delivered) store.markReminderSent(userId, reminder.id, now.toEpochMilliseconds())
                }
            }
        }
        return sent
    }

    private companion object {
        /** How many minutes back a pass looks for reminders that were not sent yet. */
        const val LOOK_BACK_MINUTES = 5
    }

    fun start(scope: CoroutineScope): Job = scope.launch {
        while (isActive) {
            runCatching { tick() }.onFailure { log.warn("Reminder pass failed", it) }
            // Wake at the start of the next minute.
            delay(60_000 - clock().toEpochMilliseconds() % 60_000)
        }
    }
}
