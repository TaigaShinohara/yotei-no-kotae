package com.taigashinohara.yoteinokotae

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/**
 * Home-screen widget: the glance surface (concept v4, 土台条件「サッと」).
 * Shows the next event plus today's remaining events (up to 3), and a +
 * button that jumps straight to the add screen.
 */
class YoteiWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = buildViews(context)
        for (id in ids) manager.updateAppWidget(id, views)
    }

    companion object {
        fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_yotei)
            val core = CalendarCore(JsonEventStore(File(context.filesDir, "events.json")))
            core.load()
            val today = LocalDate.now()
            val now = LocalTime.now()
            val nowMinutes = now.hour * 60 + now.minute

            // Hidden calendars stay off the widget too (BASIC2-11),
            // including the named ones (GAP-11).
            val prefs = context.getSharedPreferences("yotei_prefs", Context.MODE_PRIVATE)
            val calendarBook = CalendarBook(File(context.filesDir, "calendars.json"))
            calendarBook.load()
            fun visible(e: CalEvent): Boolean {
                if (!prefs.getBoolean(CalendarBuckets.prefKey(CalendarBuckets.of(e)), true)) return false
                val cid = e.calendarId ?: return true
                if (calendarBook.byId(cid) == null) return true
                return prefs.getBoolean("show_cald_$cid", true)
            }
            val next = core.nextEvent(today, nowMinutes, ::visible)
            // The only colour in the widget is the next event's colour
            // bar, the same mark as in the app's rows (YOHAKU-14); its value comes from the same generated
            // tokens as the app, picked by the device dark setting.
            val night = (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val tok = if (night) YohakuDark else YohakuLight
            if (next == null) {
                views.setViewVisibility(R.id.widget_next_bar, android.view.View.GONE)
                views.setTextViewText(R.id.widget_next, "次の予定はありません")
                views.setTextViewText(R.id.widget_today, "")
            } else {
                views.setViewVisibility(R.id.widget_next_bar, android.view.View.VISIBLE)
                // The bar carries the resolved colour (GAP-04/11):
                // the event's own, its calendar's, or the owner's.
                val resolved = EventPalette.resolveKey(next, calendarBook)
                    ?.let { EventPalette.argb(it, night) }
                views.setInt(R.id.widget_next_bar, "setBackgroundColor", resolved ?: when (next.owner) {
                    Owner.SELF -> tok.DotSelf
                    Owner.COUPLE -> tok.DotPair
                    Owner.OTHER -> tok.DotOther
                })
                val timeLabel = if (next.isAllDay) "終日" else formatMinutes(next.startMinutes!!)
                val dateLabel = if (next.date == today) "今日" else "${next.date.monthValue}/${next.date.dayOfMonth}"
                val until = if (next.date == today && !next.isAllDay) {
                    val diff = next.startMinutes!! - nowMinutes
                    if (diff >= 60) "（あと${diff / 60}時間${if (diff % 60 > 0) "${diff % 60}分" else ""}）"
                    else if (diff > 0) "（あと${diff}分）" else ""
                } else ""
                views.setTextViewText(R.id.widget_next, "$dateLabel $timeLabel ${next.title}$until")
                val remaining = core.eventsOn(today)
                    .filter { visible(it) }
                    .filter { it.id != next.id }
                    .filter { it.isAllDay || (it.startMinutes ?: 0) >= nowMinutes }
                    .sortedBy { it.startMinutes ?: 0 }
                    .take(3)
                views.setTextViewText(
                    R.id.widget_today,
                    remaining.joinToString("\n") { e ->
                        val t = if (e.isAllDay) "終日" else formatMinutes(e.startMinutes!!)
                        "$t ${e.title}"
                    }
                )
            }

            // TRANS-05: reuse the running activity (singleTop +
            // CLEAR_TOP/SINGLE_TOP, the same landing as notifications)
            // instead of stacking a new instance per tap.
            val openTarget = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            if (next != null) openTarget.putExtra(MainActivity.EXTRA_FOCUS_DATE, next.date.toEpochDay())
            val openIntent = PendingIntent.getActivity(
                context, 0,
                openTarget,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_root, openIntent)
            val addIntent = PendingIntent.getActivity(
                context, 1,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_OPEN_ADD, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_add, addIntent)
            return views
        }
    }
}
