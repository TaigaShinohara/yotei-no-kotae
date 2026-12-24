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
 * Month mini widget (GAP-13): the current month with names, in the
 * app's own language (v0.15.0) — today in ink, each day's first event
 * as a name on a pale strip, a trip as one strip across its days, and
 * a thin line for each of the rest, and "+N". RemoteViews cannot host a real grid, so the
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
            fun startOf(d: LocalDate) =
                d.minusDays((if (mondayStart) d.dayOfWeek.value - 1 else d.dayOfWeek.value % 7).toLong())
            val gridStart = startOf(monthStart)
            val weeks = ((startOf(monthEnd).toEpochDay() - gridStart.toEpochDay()) / 7 + 1).toInt()
            val occurrences = core.eventsBetween(monthStart, monthEnd).filter { visible(it) }
            val byDay = AgendaLogic.group(occurrences, monthStart, monthEnd).toMap()
            fun eventColor(e: CalEvent): Int =
                EventPalette.resolveKey(e, book)?.let { EventPalette.argb(it, night) } ?: when (e.owner) {
                    Owner.SELF -> tok.DotSelf
                    Owner.COUPLE -> tok.DotPair
                    Owner.OTHER -> tok.DotOther
                }
            fun stripColor(e: CalEvent): Int = BandColor.of(eventColor(e), night)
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
            paint.textSize = 10f * density
            paint.typeface = Typeface.DEFAULT
            paint.textAlign = Paint.Align.CENTER
            order.forEachIndexed { i, dowIdx ->
                paint.color = if (dowIdx == 0) tok.SundayText else tok.TextSecondary
                canvas.drawText(labels[dowIdx], colW * i + 11f * density, gridTop + 10f * density, paint)
            }
            val rowTop = gridTop + 16f * density
            val weekH = (h - rowTop) / weeks
            val stripH = 14f * density
            val stripTop = 19f * density
            val inset = 1f * density
            val radius = 4f * density
            val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            /** One name strip; [opens] / [closes] round only real ends. */
            fun strip(e: CalEvent, x0: Float, x1: Float, top: Float, opens: Boolean, closes: Boolean) {
                val left = if (opens) x0 + inset else x0
                val right = if (closes) x1 - inset else x1
                val l = if (opens) radius else 0f
                val r = if (closes) radius else 0f
                paint.color = stripColor(e)
                canvas.drawPath(android.graphics.Path().apply {
                    addRoundRect(left, top, right, top + stripH,
                        floatArrayOf(l, l, r, r, r, r, l, l), android.graphics.Path.Direction.CW)
                }, paint)
                val label = Paint(paint).apply {
                    color = tok.Ink
                    textSize = 9f * density
                    typeface = medium
                    textAlign = Paint.Align.LEFT
                }
                val room = right - left - 5f * density
                // Whole characters that fit, without "…": in a strip this
                // narrow the mark would cost a readable character.
                val name = e.title.take(label.breakText(e.title, true, room, null))
                canvas.drawText(name, left + 3f * density, top + 10.3f * density, label)
            }
            for (r in 0 until weeks) {
                val weekStart = gridStart.plusDays(r * 7L)
                val top = rowTop + weekH * r
                val bands = BandLogic.weekBands(weekStart, byDay, maxLanes = 1)
                for (b in bands) strip(
                    b.event, colW * b.startCol, colW * (b.endCol + 1), top + stripTop, b.opens, b.closes
                )
                for (c in 0 until 7) {
                    val day = weekStart.plusDays(c.toLong())
                    if (YearMonth.from(day) != ym) continue
                    val cx = colW * c + 11f * density
                    val cy = top + 9f * density
                    val isToday = day == today
                    if (isToday) {
                        paint.color = tok.Ink
                        canvas.drawCircle(cx, cy, 9.5f * density, paint)
                    }
                    val holiday = if (showHolidays) JapaneseHolidays.nameOn(day) else null
                    paint.color = when {
                        isToday -> tok.OnAccent
                        day.dayOfWeek.value == 7 || holiday != null -> tok.SundayText
                        day.isBefore(today) -> tok.TextSecondary
                        else -> tok.Ink
                    }
                    paint.textAlign = Paint.Align.CENTER
                    paint.textSize = 12f * density
                    paint.typeface = if (isToday) boldTypeface else Typeface.DEFAULT
                    canvas.drawText(day.dayOfMonth.toString(), cx, cy + 4.3f * density, paint)
                    val events = CellLogic.sortedForCell(byDay[day].orEmpty(), day)
                    var shown = 1
                    var named: CalEvent? = bands.firstOrNull { c in it.startCol..it.endCol }?.event
                    if (bands.none { c in it.startCol..it.endCol }) {
                        val first = events.firstOrNull { !it.isMultiDay }
                        named = first
                        if (first != null) strip(first, colW * c, colW * (c + 1), top + stripTop, true, true)
                        else shown = 0
                    }
                    val linesTop = top + stripTop + stripH + 2f * density
                    val line = RestLines.LINE_DP * density
                    val pitch = line + RestLines.GAP_DP * density
                    val rest = events.filter { it.id != named?.id || it.date != named?.date }
                    val room = (top + weekH - linesTop).toInt()
                    val fits = RestLines.fit(room, rest.size, line.toInt(), (pitch - line).toInt())
                    rest.take(fits).forEachIndexed { i, e ->
                        paint.color = BandColor.line(eventColor(e), night)
                        val y = linesTop + i * pitch
                        canvas.drawRoundRect(
                            colW * c + inset, y, colW * (c + 1) - inset, y + line, density, density, paint
                        )
                    }
                    if (events.size > shown) {
                        paint.color = tok.TextSecondary
                        paint.textAlign = Paint.Align.RIGHT
                        paint.textSize = 9f * density
                        paint.typeface = Typeface.DEFAULT
                        canvas.drawText("+${events.size - shown}", colW * (c + 1) - 3f * density, cy + 3.5f * density, paint)
                    }
                }
            }
            return bmp
        }
    }
}
