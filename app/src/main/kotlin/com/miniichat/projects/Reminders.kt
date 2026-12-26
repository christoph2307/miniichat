package com.miniichat.projects

import com.miniichat.util.tr
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.miniichat.MainActivity
import com.miniichat.R
import com.miniichat.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalTime

/**
 * Reminder notifications. Only ONE alarm is ever scheduled: the next reminder from
 * [Agenda.reminders]. When it fires, every reminder since the last check is shown and the
 * next one is scheduled. So editing, deleting or completing an item never leaves a stale alarm.
 */
object Reminders {
    const val CHANNEL = "reminders"
    private const val PREFS = "reminders"
    private const val LAST_CHECK = "last_check"
    /** Reminders older than this are not shown any more (phone was off for a long time). */
    private const val MAX_LATE_MS = 6 * 60 * 60 * 1000L
    private const val HORIZON_MS = 14L * 24 * 60 * 60 * 1000

    const val ACTION_FIRE = "com.miniichat.reminders.FIRE"
    const val ACTION_DONE = "com.miniichat.reminders.DONE"
    const val ACTION_SNOOZE = "com.miniichat.reminders.SNOOZE"
    const val EXTRA_ITEM = "item"
    const val EXTRA_MINUTES = "minutes"
    const val EXTRA_NOTIFICATION = "notification"
    /** MainActivity extra: open this project. */
    const val EXTRA_OPEN_PROJECT = "open_project"

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    fun store(context: Context): ProjectStore = ProjectStore.get(File(context.applicationContext.filesDir, "wiki"))

    private fun digestTime(s: String): LocalTime? = s.takeIf { it.isNotBlank() }?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(NotificationManager::class.java)
        // creating it again only updates its name and description (the app language may have changed)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_HIGH).apply { description = context.getString(R.string.reminder_channel_desc) })
    }

    /** Recompute the next alarm (after any change to items or settings). */
    suspend fun reschedule(context: Context) {
        val app = context.applicationContext
        val s = SettingsRepository(app).settings.first()
        val am = app.getSystemService(AlarmManager::class.java)
        val pi = firePending(app)
        am.cancel(pi)
        if (!s.remindersEnabled) return
        val st = store(app).also { it.load() }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!prefs.contains(LAST_CHECK)) prefs.edit().putLong(LAST_CHECK, now).apply()
        val next = Agenda.reminders(st.items.value, st.projects.value, now, now + HORIZON_MS,
            digestTime = digestTime(s.digestTime)).firstOrNull() ?: return
        val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.at, pi)
    }

    fun rescheduleAsync(context: Context) { scope.launch { runCatching { reschedule(context) } } }

    /** The alarm went off: show everything due since the last check, then schedule the next one. */
    suspend fun fire(context: Context) {
        val app = context.applicationContext
        val s = SettingsRepository(app).settings.first()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(LAST_CHECK, now - 60_000)
        prefs.edit().putLong(LAST_CHECK, now).apply()
        if (s.remindersEnabled) {
            val st = store(app).also { it.load(force = true) }
            val due = Agenda.reminders(st.items.value, st.projects.value, maxOf(last, now - MAX_LATE_MS), now,
                digestTime = digestTime(s.digestTime))
            for (r in due) notify(app, r, st.item(r.itemId ?: ""))
        }
        reschedule(app)
    }

    private fun notify(context: Context, r: Agenda.Reminder, item: ProjectItem?) {
        ensureChannel(context)
        val id = if (r.itemId != null) r.itemId.hashCode() else r.key.hashCode()
        val open = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            r.projectId?.let { putExtra(EXTRA_OPEN_PROJECT, it) } ?: putExtra(EXTRA_OPEN_PROJECT, "")
        }
        val b = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(if (item?.kind == ItemKind.APPOINTMENT) "📅 ${r.title}" else if (r.itemId == null) "☀️ ${r.title}" else "☐ ${r.title}")
            .setContentText(r.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(r.text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (item?.kind == ItemKind.APPOINTMENT) NotificationCompat.CATEGORY_EVENT else NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        if (item != null) {
            if (item.kind != ItemKind.APPOINTMENT)
                b.addAction(0, context.getString(R.string.reminder_done), actionPending(context, ACTION_DONE, item.id, 0, id))
            b.addAction(0, context.getString(R.string.reminder_snooze_15), actionPending(context, ACTION_SNOOZE, item.id, 15, id))
            b.addAction(0, context.getString(R.string.reminder_snooze_60), actionPending(context, ACTION_SNOOZE, item.id, 60, id))
        }
        runCatching { NotificationManagerCompat.from(context).notify(id, b.build()) } // SecurityException if notifications are off
    }

    private fun firePending(context: Context): PendingIntent =
        PendingIntent.getBroadcast(context, 1, Intent(context, ReminderReceiver::class.java).setAction(ACTION_FIRE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun actionPending(context: Context, action: String, itemId: String, minutes: Int, notificationId: Int): PendingIntent =
        PendingIntent.getBroadcast(context, (action + itemId + minutes).hashCode(),
            Intent(context, ReminderReceiver::class.java).setAction(action)
                .putExtra(EXTRA_ITEM, itemId).putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_NOTIFICATION, notificationId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** "Done" / "Snooze" tapped on a notification. */
    suspend fun handleAction(context: Context, action: String, itemId: String, minutes: Int, notificationId: Int) {
        val app = context.applicationContext
        NotificationManagerCompat.from(app).cancel(notificationId)
        val st = store(app).also { it.load() }
        val item = st.item(itemId) ?: return
        val now = System.currentTimeMillis()
        when (action) {
            ACTION_DONE -> st.saveItem(ProjectActions.complete(item, now), tr("✓ ${item.title} (notification)", "✓ ${item.title} (Benachrichtigung)"))
            ACTION_SNOOZE -> st.saveItem(item.copy(snoozedUntil = now + minutes * 60_000L, updated = now),
                tr("⏰ ${item.title} snoozed $minutes min", "⏰ ${item.title} um $minutes min verschoben"))
        }
        reschedule(app)
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        Reminders.scope.launch {
            try {
                when (intent.action) {
                    Reminders.ACTION_FIRE -> Reminders.fire(context)
                    Reminders.ACTION_DONE, Reminders.ACTION_SNOOZE -> Reminders.handleAction(
                        context, intent.action!!, intent.getStringExtra(Reminders.EXTRA_ITEM).orEmpty(),
                        intent.getIntExtra(Reminders.EXTRA_MINUTES, 15), intent.getIntExtra(Reminders.EXTRA_NOTIFICATION, 0))
                    else -> {   // boot, time or time zone changed, app updated
                        Reminders.reschedule(context)
                        com.miniichat.whisper.TranscriptionManager.resumePending(context)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                pending.finish()
            }
        }
    }
}
