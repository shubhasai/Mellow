package com.olyxit.mellow

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.olyxit.mellow.shared.engine.PlannedReminder
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "MellowReminders"

/** The pure part of scheduling: when each reminder fires, which are already past, and the cap. */
internal object ReminderTimes {
    /** Like iOS, which keeps at most 64 pending local notifications per app. */
    const val LIMIT = 64

    data class Armed(val reminder: PlannedReminder, val atMillis: Long)

    data class Plan(val armed: List<Armed>, val past: Int, val leftOut: Int)

    /** Epoch millis for [date] at local "HH:mm" [time] in [zone], or null when [time] cannot be read. */
    fun triggerAt(date: LocalDate, time: String, zone: ZoneId): Long? {
        val parts = time.trim().split(":")
        val hour = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val minute = parts.getOrNull(1)?.toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        return date.toJavaLocalDate().atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant().toEpochMilli()
    }

    /** Drops unreadable and past times, keeps the earliest [limit]. */
    fun plan(reminders: List<PlannedReminder>, nowMillis: Long, zone: ZoneId, limit: Int = LIMIT): Plan {
        var past = 0
        val upcoming = reminders.mapNotNull { reminder ->
            val at = triggerAt(reminder.date, reminder.time, zone)
            if (at == null || at <= nowMillis) {
                past += 1
                null
            } else {
                Armed(reminder, at)
            }
        }.sortedBy { it.atMillis }
        val kept = upcoming.take(limit)
        return Plan(kept, past, upcoming.size - kept.size)
    }
}

/**
 * Local reminders with AlarmManager. Scheduling is a full replace, like iOS: the alarms from the
 * last plan are cancelled and the new plan is armed. The plan is kept so it can be re-armed after
 * a restart, when Android forgets every alarm.
 */
object AndroidReminders {
    private const val PREFS = "mellow_reminders"
    private const val KEY_PLAN = "planned"
    private const val CHANNEL = "reminders"
    private const val ACTION_FIRE = "com.olyxit.mellow.REMINDER"
    internal const val EXTRA_ID = "id"
    internal const val EXTRA_TITLE = "title"
    internal const val EXTRA_TIME = "time"

    private const val NOT_ALLOWED = "Notifications are not allowed. Turn them on in Settings → Apps → Mellow."

    suspend fun schedule(context: Context?, reminders: List<PlannedReminder>): String {
        val app = context?.applicationContext ?: return "Reminders are not available right now."
        return try {
            val now = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            val plan = ReminderTimes.plan(reminders, now, zone)
            // An empty plan only cancels, so it never asks for anything.
            if (plan.armed.isNotEmpty()) {
                if (Build.VERSION.SDK_INT >= 33 && !AndroidPermissions.await(app, Manifest.permission.POST_NOTIFICATIONS)) return NOT_ALLOWED
                if (!notificationManager(app).areNotificationsEnabled()) return NOT_ALLOWED
            }
            val previous = readPlan(app)
            previous.forEach { cancel(app, it.id) }
            arm(app, plan.armed)
            savePlan(app, plan.armed.map { it.reminder })
            // Reminders that already went off are no longer pending.
            val replaced = ReminderTimes.plan(previous, now, zone, limit = Int.MAX_VALUE).armed.size

            var summary = "scheduled ${plan.armed.size}, replacing $replaced pending"
            if (plan.past > 0) summary += " (${plan.past} already past were skipped)"
            if (plan.leftOut > 0) summary += " (${plan.leftOut} beyond the limit of ${ReminderTimes.LIMIT} were left out)"
            "$summary."
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Could not schedule reminders", e)
            "Reminders could not be scheduled: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    /** Arms the saved plan again, after a restart or a time zone change. Asks for nothing. */
    fun rearm(context: Context) {
        runCatching {
            val plan = ReminderTimes.plan(readPlan(context), System.currentTimeMillis(), ZoneId.systemDefault())
            arm(context, plan.armed)
        }.onFailure { Log.w(TAG, "Could not re-arm reminders", it) }
    }

    // Inexact on purpose: no exact-alarm permission is needed, so a reminder may arrive a few
    // minutes late, more so when the phone is idle.
    private fun arm(context: Context, armed: List<ReminderTimes.Armed>) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        for (item in armed) {
            val intent = fireIntent(context, item.reminder.id)
                .putExtra(EXTRA_TITLE, item.reminder.title)
                .putExtra(EXTRA_TIME, item.reminder.time)
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, item.atMillis, pending)
        }
    }

    private fun cancel(context: Context, id: String) {
        val pending = PendingIntent.getBroadcast(
            context, 0, fireIntent(context, id), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) ?: return
        context.getSystemService(AlarmManager::class.java)?.cancel(pending)
        pending.cancel()
    }

    /** The id is in the data URI so every reminder gets its own alarm. */
    private fun fireIntent(context: Context, id: String): Intent =
        Intent(context, ReminderReceiver::class.java)
            .setAction(ACTION_FIRE)
            .setData(Uri.Builder().scheme("mellow-reminder").authority("local").appendPath(id).build())
            .putExtra(EXTRA_ID, id)

    /** Posts one reminder; tapping it opens Mellow. */
    internal fun show(context: Context, id: String, title: String, time: String) {
        val manager = notificationManager(context)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Reminders for the tasks you set a time on."
            }
        )
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val tap = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText("Due at $time. Tap to log it in Mellow.")
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        runCatching { manager.notify(id.hashCode(), notification) }.onFailure { Log.w(TAG, "Could not post a reminder", it) }
    }

    private fun notificationManager(context: Context): NotificationManager =
        context.getSystemService(NotificationManager::class.java)

    private fun readPlan(context: Context): List<PlannedReminder> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PLAN, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            PlannedReminder(
                id = item.getString("id"),
                targetId = item.optString("targetId"),
                title = item.getString("title"),
                date = LocalDate.parse(item.getString("date")),
                time = item.getString("time")
            )
        }
    }.onFailure { Log.w(TAG, "Could not read the saved reminder plan", it) }.getOrDefault(emptyList())

    private fun savePlan(context: Context, reminders: List<PlannedReminder>) {
        val array = JSONArray()
        reminders.forEach { reminder ->
            array.put(
                JSONObject()
                    .put("id", reminder.id)
                    .put("targetId", reminder.targetId)
                    .put("title", reminder.title)
                    .put("date", reminder.date.toString())
                    .put("time", reminder.time)
            )
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PLAN, array.toString()).apply()
    }
}

/** Fires when a reminder's alarm goes off. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(AndroidReminders.EXTRA_ID) ?: return
        val title = intent.getStringExtra(AndroidReminders.EXTRA_TITLE) ?: "Mellow"
        val time = intent.getStringExtra(AndroidReminders.EXTRA_TIME).orEmpty()
        AndroidReminders.show(context, id, title, time)
    }
}

/** Android drops every alarm on restart; this arms the saved plan again. */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED -> AndroidReminders.rearm(context)
        }
    }
}
