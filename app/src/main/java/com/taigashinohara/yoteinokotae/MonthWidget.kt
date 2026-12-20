package com.taigashinohara.yoteinokotae

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.widget.RemoteViews
import java.io.File
import java.time.LocalDate
import java.time.YearMonth

/**
 * Month mini widget (GAP-13): the current month as a small map —
 * day numbers, today circled, one colour dot under each day that
 * carries an event. RemoteViews cannot host a real grid, so the
 * month is drawn into a bitmap with the yohaku tokens (the same
 * values the app and the glance widget use). Tapping opens the app
 * on the month home. Real-device rendering is unverified — it sits
 * in the device-check queue like the other widget work.
 */
class MonthWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val views = buildViews(context)
        for (id in ids) manager.updateAppWidget(id, views)
    }

    companion object {
        fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_month)
            views.setImageViewBitmap(R.id.widget_month_image, renderMonth(context))
            val openIntent = PendingIntent.getActivity(
                context, 2,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            views.setOnClickPendingIntent(R.id.widget_month_root, openIntent)
            return views
        }

        private fun renderMonth(context: Context): Bitmap {
            val density = context.resources.displayMetrics.density
            val w = (340 * density).toInt().coerceAtLeast(340)
            val h = (300 * density).toInt().coerceAtLeast(300)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val night = (context.resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val tok = if (night) YohakuDark else YohakuLight
            val prefs = context.getSharedPreferences("yotei_prefs", Context.MODE_PRIVATE)
            val mondayStart = prefs.getBoolean("week_start_monday", false)
            val showHolidays = prefs.getBoolean("show_holidays", true)
            val core = CalendarCore(JsonEventStore(File(context.filesDir, "events.json")))
            core.load()
            val book = CalendarBook(File(context.filesDir, "calendars.json"))
            book.load()
            fun visible(e: CalEvent): Boolean {
                if (!prefs.getBoolean(CalendarBuckets.prefKey(CalendarBuckets.of(e)), true)) return false
                val cid = e.calendarId ?: return true
                if (book.byId(cid) == null) return true
                return prefs.getBoolean("show_cald_$cid", true)
            }
            val today = LocalDate.now()
            val ym = YearMonth.from(today)
            val monthStart = ym.atDay(1)
            val monthEnd = ym.atEndOfMonth()
            // One dot per busy day, in the first event's resolved colour.
            val dotColorByDay = HashMap<LocalDate, Int>(32)
            val occurrences = core.eventsBetween(monthStart, monthEnd).filter { visible(it) }
            for (occ in occurrences) {
                var d = maxOf(occ.date, monthStart)
                val last = minOf(occ.endDate, monthEnd)
                while (!d.isAfter(last)) {
                    if (d !in dotColorByDay) {
                        dotColorByDay[d] = EventPalette.resolveKey(occ, book)
                            ?.let { EventPalette.argb(it, night) }
                            ?: when (occ.owner) {
                                Owner.SELF -> tok.DotSelf
                                Owner.COUPLE -> tok.DotPair
                                Owner.OTHER -> tok.DotOther
                            }
                    }
                    d = d.plusDays(1)
                }
            }
            val boldTypeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            // Title: the same big quiet month title as the app header.
            paint.color = tok.Ink
            paint.textSize = 21f * density
            paint.typeface = boldTypeface
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText("${ym.year}年${ym.monthValue}月", 4f * density, 26f * density, paint)
            // Weekday header, honouring the week-start setting.
            val labels = listOf("日", "月", "火", "水", "木", "金", "土")
            val order = if (mondayStart) listOf(1, 2, 3, 4, 5, 6, 0) else (0..6).toList()
            val gridTop = 40f * density
            val colW = w / 7f
            val rowH = (h - gridTop) / 6.4f
            paint.textSize = 10f * density
            paint.typeface = Typeface.DEFAULT
            paint.textAlign = Paint.Align.CENTER
            order.forEachIndexed { i, dowIdx ->
                paint.color = if (dowIdx == 0) tok.SundayText else tok.TextSecondary
                canvas.drawText(labels[dowIdx], colW * (i + 0.5f), gridTop + 10f * density, paint)
            }
            // Day numbers: today circled, Sundays/holidays tinted,
            // busy days bold with their dot underneath.
            val lead = if (mondayStart) monthStart.dayOfWeek.value - 1 else monthStart.dayOfWeek.value % 7
            var day = monthStart.minusDays(lead.toLong())
            paint.textSize = 12.5f * density
            for (r in 0 until 6) {
                for (c in 0 until 7) {
                    val cx = colW * (c + 0.5f)
                    val cy = gridTop + 24f * density + rowH * r
                    val inMonth = day.year == ym.year && day.monthValue == ym.monthValue
                    if (inMonth && day == today) {
                        paint.color = tok.Today
                        canvas.drawCircle(cx, cy - 4.5f * density, 11f * density, paint)
                    }
                    val holiday = if (showHolidays) JapaneseHolidays.nameOn(day) else null
                    paint.color = when {
                        !inMonth -> tok.TextTertiary
                        day.dayOfWeek.value == 7 || holiday != null -> tok.SundayText
                        else -> tok.Ink
                    }
                    val dotColor = if (inMonth) dotColorByDay[day] else null
                    paint.typeface = if (dotColor != null) boldTypeface else Typeface.DEFAULT
                    canvas.drawText(day.dayOfMonth.toString(), cx, cy, paint)
                    if (dotColor != null) {
                        paint.color = dotColor
                        canvas.drawCircle(cx, cy + 5.5f * density, 2.2f * density, paint)
                    }
                    day = day.plusDays(1)
                }
            }
            return bmp
        }
    }
}
