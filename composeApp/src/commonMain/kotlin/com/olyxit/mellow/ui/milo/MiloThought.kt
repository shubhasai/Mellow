package com.olyxit.mellow.ui.milo

import com.olyxit.mellow.askForNotificationsFromTap
import com.olyxit.mellow.notificationsNeedATap
import com.olyxit.mellow.ui.settings.scheduleRemindersOnDevice
import kotlinx.coroutines.launch
import com.olyxit.mellow.shared.model.DataSource
import com.olyxit.mellow.shared.model.PeriodStatus
import com.olyxit.mellow.shared.model.TrackingMode
import com.olyxit.mellow.ui.AppState
import com.olyxit.mellow.ui.MiloVoice
import com.olyxit.mellow.ui.amount
import com.olyxit.mellow.ui.clockLabel
import com.olyxit.mellow.ui.countWord
import com.olyxit.mellow.ui.nav.Route
import com.olyxit.mellow.ui.progressText
import com.olyxit.mellow.ui.relativeDay

/** What Milo says in the bubble on Home: one or two sentences and at most one action. */
data class MiloThought(
    val text: String,
    val actionLabel: String? = null,
    /** Where the action goes. */
    val action: Route? = null,
    val dismissLabel: String? = "Later",
    /** Runs when the action is tapped, in place of opening [action]. */
    val onAction: (() -> Unit)? = null,
    /** Runs when the dismiss link is tapped, in place of hiding the bubble for this session. */
    val onDismiss: (() -> Unit)? = null
)

/**
 * Milo's thought for right now, worked out from the data with no model call, or null when
 * Milo has nothing worth saying. Respects [AppState.miloVoice].
 *
 * In order: an overdue one-off, a reminder time that has passed today without a tick, an
 * untouched plan day on a light day, a limit close to its edge, and (only when Milo may say
 * more) a quiet word about something finished. Never streaks, never guilt.
 */
fun miloThought(app: AppState): MiloThought? {
    // Asked once, whatever Milo's voice setting: may changes be backed up on their own?
    if (app.autoSync == null && app.account != null && app.waitingToSync > 0) {
        return MiloThought(
            text = "Shall I back up your changes on their own, so nothing gets lost? They go to your Mellow account as you make them.",
            actionLabel = "Yes, back up",
            dismissLabel = "Not now",
            onAction = { app.chooseAutoSync(true) },
            onDismiss = { app.chooseAutoSync(false) }
        )
    }

    // Asked once: health readings stay on this device unless the user wants them everywhere.
    if (!app.healthUploadAsked && !app.healthUpload && app.account != null && app.healthReadingsKeptHere > 0) {
        return MiloThought(
            text = "Your health readings, like steps, are staying on this device. Shall I share them with your other devices too?",
            actionLabel = "Yes, share them",
            dismissLabel = "Keep them here",
            onAction = { app.healthUpload = true },
            onDismiss = { app.healthUpload = false }
        )
    }

    // Asked once per browser: browsers only show the notification prompt after a tap, so the
    // sign-in flow cannot ask by itself as the phones do. Only once there is something to remind.
    if (!app.remindersOffered && app.account != null && notificationsNeedATap() &&
        app.targets.any { it.isLive() && it.reminderTimes.isNotEmpty() }
    ) {
        return MiloThought(
            text = "Want me to remind you here when something's due? Reminders show while Mellow is open in this browser.",
            actionLabel = "Turn on reminders",
            dismissLabel = "Not now",
            onAction = {
                app.markRemindersOffered()
                // Straight from the tap, so the browser shows its prompt.
                askForNotificationsFromTap { allowed ->
                    if (allowed) app.scope.launch { runCatching { scheduleRemindersOnDevice(app) } }
                }
            },
            onDismiss = { app.markRemindersOffered() }
        )
    }

    val voice = app.miloVoice
    if (voice == MiloVoice.ONLY_WHEN_ASKED) return null

    // Nothing here yet: a welcome, pointing at the "Start here" card and the Milo bar.
    if (app.targets.isEmpty()) {
        return MiloThought("Welcome in. Pick something ready-made, or just tell me what you want to keep up.")
    }

    val ev = app.evaluator
    val now = app.nowLocal()
    val today = now.date
    val clock = now.hour.toString().padStart(2, '0') + ":" + now.minute.toString().padStart(2, '0')
    val live = ev.targets.filter { it.isLive() }
    val evals = live.associate { it.id to ev.evaluate(it.id, today) }

    // 1. An overdue one-off: the most recently due, so it never reads as a pile-up.
    live.filter { evals[it.id]?.isOverdue == true && it.endDate != null }
        .maxByOrNull { it.endDate!! }
        ?.let { t ->
            val since = relativeDay(t.endDate!!, today).let { if (it == "Yesterday") "yesterday" else it }
            return MiloThought("“${t.title}” is still open from $since. Want to do it now?", "Start it", Route.Target(t.id))
        }

    // 2. A reminder time that has passed today and is not ticked.
    live.mapNotNull { t ->
        val e = evals[t.id] ?: return@mapNotNull null
        if (t.reminderTimes.isEmpty() || !e.isDueOnDate || e.status !in OPEN_STATUSES) return@mapNotNull null
        val done = slotsDone(ev, t.id, today)
        t.reminderTimes.filter { it <= clock && it !in done }.maxOrNull()?.let { t to it }
    }.maxByOrNull { it.second }?.let { (t, slot) ->
        val e = evals[t.id]
        val text = when {
            // Filled in from health data: there is nothing to tick, so say where it stands.
            t.dataSource != DataSource.MANUAL -> healthNudge(t, e?.currentValue, e?.targetValue)
            // One tick per set time (doses, say), or a plain tick.
            t.trackingMode == TrackingMode.CHECKLIST || (t.targetValue ?: 1.0) <= t.reminderTimes.size ->
                "${t.title} was set for ${clockLabel(slot)}. Tick it off when it's done."
            else -> "${t.title} was set for ${clockLabel(slot)}. Add it when you have."
        }
        return MiloThought(text, "Open it", Route.Target(t.id))
    }

    // 3. A plan day due today and not started, when the rest of the day looks light.
    if (now.hour in 6..20) {
        val day = live.firstOrNull { t ->
            val kids = ev.childrenOf(t.id)
            val e = evals[t.id]
            kids.isNotEmpty() && kids.all { ev.childrenOf(it.id).isEmpty() } &&
                e != null && e.isDueOnDate && e.status in OPEN_STATUSES && (e.currentValue ?: 0.0) == 0.0 &&
                ev.hasChildOccurrences(t.id, today)
        }
        if (day != null) {
            val others = openDueLeaves(ev, today).count { (leaf, _) -> leaf.parentId != day.id }
            if (others <= 3) return MiloThought("Today looks light. A good day for ${day.title}?", "Start it", Route.Target(day.id))
        }
    }

    // 4. A limit close to its edge.
    live.firstNotNullOfOrNull { t ->
        val e = evals[t.id] ?: return@firstNotNullOfOrNull null
        val cur = e.currentValue
        val goal = e.targetValue
        val left = e.remaining
        if (t.trackingMode != TrackingMode.STAY_UNDER || cur == null || goal == null || goal <= 0.0 || left == null) return@firstNotNullOfOrNull null
        if (e.status == PeriodStatus.EXCEEDED || left <= 0.0 || cur / goal < 0.85) return@firstNotNullOfOrNull null
        MiloThought(
            "${t.title} is at ${progressText(cur, goal, t.unit)}. There is ${amount(left, t.unit)} of room left.",
            "See it",
            Route.Target(t.id)
        )
    }?.let { return it }

    // 5. Something finished today, a quiet word (only when Milo may say more).
    if (voice == MiloVoice.MORE) {
        val finished = live.filter { t ->
            ev.childrenOf(t.id).isEmpty() && t.trackingMode != TrackingMode.STAY_UNDER &&
                evals[t.id]?.status == PeriodStatus.COMPLETED && ev.logsFor(t.id).any { it.localDate == today }
        }
        val latest = finished.maxByOrNull { t -> ev.logsFor(t.id).filter { it.localDate == today }.maxOf { it.loggedAt } }
        if (latest != null) {
            val text = if (finished.size == 1) {
                "${latest.title} is done for today. Nicely done."
            } else {
                "${countWord(finished.size)} things done today, most recently ${latest.title}. A good, steady day."
            }
            return MiloThought(text, dismissLabel = "Thanks")
        }
    }
    return null
}

/**
 * What Milo says about a task that fills in from health data once its reminder time has passed:
 * how much is still to go before the period ends, or how much room a limit has left.
 */
private fun healthNudge(t: com.olyxit.mellow.shared.model.Target, current: Double?, goal: Double?): String {
    val ends = when (t.recurrence.type) {
        com.olyxit.mellow.shared.model.RecurrenceType.DAILY -> "before the day ends"
        com.olyxit.mellow.shared.model.RecurrenceType.WEEKLY -> "before the week ends"
        com.olyxit.mellow.shared.model.RecurrenceType.MONTHLY -> "before the month ends"
        else -> ""
    }
    val now = current ?: 0.0
    val adds = t.aggregation == com.olyxit.mellow.shared.model.Aggregation.SUM
    return when {
        goal == null || !adds -> "${t.title} is at ${progressText(current, goal, t.unit)}."
        t.trackingMode == TrackingMode.STAY_UNDER ->
            if (now <= goal) "${t.title}: ${amount(goal - now, t.unit)} left $ends".trim() + "." else "${t.title} is ${amount(now - goal, t.unit)} over."
        now <= 0.0 -> "${t.title}: ${amount(goal, t.unit)} to go $ends".trim() + "."
        else -> "${amount(goal - now, t.unit)} to go on ${t.title} $ends".trim() + ". ${amount(now, t.unit)} so far."
    }
}
