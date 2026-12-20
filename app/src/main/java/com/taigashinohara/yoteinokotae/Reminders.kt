package com.taigashinohara.yoteinokotae

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Reminder scheduling (audit BASIC-01; v0.7.0 BASIC2-05/06/13).
 * Reminders are recomputed from the stored events on every app start,
 * every edit, after reboot, and whenever one fires (so the horizon
 * keeps rolling forward instead of running out). Occurrences come from
 * the core's device-zone reads, so zoned imports notify at the right
 * local time (BASIC2-07). An event may carry several reminder offsets;
 * each becomes its own alarm.
 *
 * Exactness: with SCHEDULE_EXACT_ALARM granted, alarms use
 * setExactAndAllowWhileIdle; without it they fall back to
 * setAndAllowWhileIdle (the settings screen offers the grant path).
 * All-day events remind at 09:00 minus the offset.
 */
object ReminderScheduler {
    private const val PREFS = "reminders"
    private const val KEY_CODES = "codes"
    private const val MAX_SCHEDULED = 256
    private const val HORIZON_DAYS = 180L

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return try { alarm.canScheduleExactAlarms() } catch (e: Exception) { false }
    }

    /** Sets one alarm, exact when permitted, inexact otherwise. */
    fun setAlarm(context: Context, triggerMillis: Long, pi: PendingIntent) {
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        setAlarmWith(alarm, canScheduleExact(context), triggerMillis, pi)
    }

    private fun setAlarmWith(
        alarm: AlarmManager,
        exact: Boolean,
        triggerMillis: Long,
        pi: PendingIntent,
    ) {
        try {
            if (exact) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
            } else {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi)
            }
        } catch (e: SecurityException) {
            try { alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerMillis, pi) }
            catch (e2: Exception) { /* best-effort */ }
        } catch (e: Exception) { /* best-effort */ }
    }

    fun reschedule(context: Context) {
        try {
            val core = CalendarCore(JsonEventStore(File(context.filesDir, "events.json")))
            core.load()
            reschedule(context, core)
        } catch (e: Exception) { /* reminders are best-effort */ }
    }

    fun reschedule(context: Context, core: CalendarCore) {
        rescheduleEvents(context, core.all())
    }

    /**
     * Thread-safe reschedule entry point that works from an immutable
     * snapshot of events so callers can offload alarm IPC off the UI thread.
     */
    fun rescheduleEvents(context: Context, events: List<CalEvent>) {
        try {
            val appContext = context.applicationContext ?: context
            val alarm = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val oldCodes = prefs.getString(KEY_CODES, "")?.split(",")?.mapNotNull { it.toIntOrNull() } ?: emptyList()
            for (code in oldCodes) {
                val pi = PendingIntent.getBroadcast(
                    appContext, code, Intent(appContext, ReminderReceiver::class.java),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                ) ?: continue
                alarm.cancel(pi)
                pi.cancel()
            }
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now()
            val nowMillis = System.currentTimeMillis()
            val horizon = today.plusDays(HORIZON_DAYS)
            val from = today.minusDays(1)
            val triggers = mutableListOf<Triple<Int, Long, Intent>>()
            // Expand only events that actually carry reminders.
            val withReminders = events.filter { it.reminders.isNotEmpty() }
            val occurrences = if (withReminders.isEmpty()) emptyList() else {
                val tmpCore = CalendarCore(InMemoryEventStore(withReminders))
                tmpCore.eventsBetween(from, horizon)
            }
            for (occ in occurrences) {
                val startTime = if (occ.isAllDay) LocalTime.of(9, 0)
                    else LocalTime.of((occ.startMinutes ?: 0) / 60, (occ.startMinutes ?: 0) % 60)
                val startMillis = occ.date.atTime(startTime).atZone(zone).toInstant().toEpochMilli()
                for (before in occ.reminders) {
                    val trigger = startMillis - before.toLong() * 60_000L
                    if (trigger <= nowMillis) continue
                    val code = (occ.id + "@" + occ.date + "#" + before).hashCode()
                    val intent = Intent(appContext, ReminderReceiver::class.java).apply {
                        putExtra(ReminderReceiver.EXTRA_TITLE, occ.title)
                        putExtra(ReminderReceiver.EXTRA_LABEL, labelFor(occ))
                        putExtra(ReminderReceiver.EXTRA_EPOCH_DAY, occ.date.toEpochDay())
                        putExtra(ReminderReceiver.EXTRA_OFFSET, before)
                    }
                    triggers.add(Triple(code, trigger, intent))
                }
            }
            // Soonest first: when the cap bites, the nearest future is
            // what stays scheduled (audit BASIC2-06).
            val chosen = triggers.sortedBy { it.second }.take(MAX_SCHEDULED)
            val exact = canScheduleExact(appContext)
            val codes = ArrayList<Int>(chosen.size)
            for ((code, trigger, intent) in chosen) {
                val pi = PendingIntent.getBroadcast(
                    appContext, code, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                setAlarmWith(alarm, exact, trigger, pi)
                codes.add(code)
            }
            prefs.edit().putString(KEY_CODES, codes.joinToString(",")).apply()
        } catch (e: Exception) { /* best-effort */ }
    }

    private fun labelFor(e: CalEvent): String {
        val datePart = "${e.date.monthValue}月${e.date.dayOfMonth}日"
        return if (e.isAllDay) "$datePart 終日"
        else "$datePart ${formatMinutes(e.startMinutes ?: 0)}から"
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_SNOOZE) {
            scheduleSnooze(context, intent)
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val label = intent.getStringExtra(EXTRA_LABEL) ?: ""
        val epochDay = intent.getLongExtra(EXTRA_EPOCH_DAY, LocalDate.now().toEpochDay())
        val offset = intent.getIntExtra(EXTRA_OFFSET, -1)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(CHANNEL_ID, "予定のリマインダー", NotificationManager.IMPORTANCE_HIGH)
        manager.createNotificationChannel(channel)
        val open = Intent(context, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_FOCUS_DATE, epochDay)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context, notificationId(title, epochDay, offset), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = android.app.Notification.Builder(context, CHANNEL_ID)
        // Snooze (BASIC2-13): one tap re-notifies in 10 minutes.
        val snoozeIntent = Intent(context, ReminderReceiver::class.java).apply {
            action = ACTION_SNOOZE
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_LABEL, label)
            putExtra(EXTRA_EPOCH_DAY, epochDay)
            putExtra(EXTRA_OFFSET, offset)
        }
        val snoozePi = PendingIntent.getBroadcast(
            context, (title + epochDay + "snooze").hashCode(), snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(label)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .addAction(android.R.drawable.ic_lock_idle_alarm, "10分後に再通知", snoozePi)
            .build()
        try {
            manager.notify(notificationId(title, epochDay, offset), notification)
        } catch (e: SecurityException) { /* permission not granted yet */ }
        // Roll the scheduling horizon forward (BASIC2-06): a fired
        // reminder means time passed, so recompute in the background.
        val pending = goAsync()
        kotlin.concurrent.thread {
            try { ReminderScheduler.reschedule(context) } catch (e: Exception) { /* best-effort */ }
            finally { pending.finish() }
        }
    }

    private fun scheduleSnooze(context: Context, intent: Intent) {
        val title = intent.getStringExtra(EXTRA_TITLE) ?: return
        val label = intent.getStringExtra(EXTRA_LABEL) ?: ""
        val epochDay = intent.getLongExtra(EXTRA_EPOCH_DAY, LocalDate.now().toEpochDay())
        val offset = intent.getIntExtra(EXTRA_OFFSET, -1)
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { manager.cancel(notificationId(title, epochDay, offset)) } catch (e: Exception) { /* ignore */ }
        val fire = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_LABEL, label)
            putExtra(EXTRA_EPOCH_DAY, epochDay)
            putExtra(EXTRA_OFFSET, offset)
        }
        val pi = PendingIntent.getBroadcast(
            context, (title + epochDay + "snoozefire").hashCode(), fire,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        ReminderScheduler.setAlarm(context, System.currentTimeMillis() + SNOOZE_MILLIS, pi)
    }

    companion object {
        const val CHANNEL_ID = "yotei_reminders"
        const val EXTRA_TITLE = "title"
        const val EXTRA_LABEL = "label"
        const val EXTRA_EPOCH_DAY = "epoch_day"
        const val EXTRA_OFFSET = "offset"
        const val ACTION_SNOOZE = "com.taigashinohara.yoteinokotae.SNOOZE"
        const val SNOOZE_MILLIS: Long = 10 * 60 * 1000L

        fun notificationId(title: String, epochDay: Long, offset: Int): Int =
            (title + epochDay + "#" + offset).hashCode()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val pending = goAsync()
            kotlin.concurrent.thread {
                try { ReminderScheduler.reschedule(context) } catch (e: Exception) { /* best-effort */ }
                finally { pending.finish() }
            }
        }
    }
}
