package com.taigashinohara.yoteinokotae

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import java.time.LocalDate
import java.time.YearMonth

/**
 * The picture on each onboarding page: the app's own month, day sheet
 * and form, drawn small. Each plays once from 0 to 1 and then rests;
 * the resting picture alone carries the page's one claim.
 */
class OnboardingArt(
    context: Context,
    private val page: OnboardingPage,
    private val state: OnboardingState,
    private val today: LocalDate,
    private val weekStartMonday: Boolean,
    private val tok: YohakuPalette,
    private val night: Boolean,
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val type = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var progress = 0f
    private var running: ValueAnimator? = null
    private val day: LocalDate get() = state.pickedDay ?: today

    init {
        contentDescription = when (page) {
            OnboardingPage.HOOK -> "予定が点だけで示された月の図"
            OnboardingPage.MATCH -> "困りごとと月の画面が重なる図"
            OnboardingPage.IDENTITY -> "予定の名前が入った1か月の図"
            OnboardingPage.VALUE_READ -> "マスの中に予定の名前が並ぶ図"
            OnboardingPage.VALUE_FREE -> "名前のない日に枠が付いた月の図"
            OnboardingPage.STEP_ADD -> "日付の右に＋がある図"
            OnboardingPage.STEP_NAME -> "予定の名前に歯医者と書いた入力画面の図"
            OnboardingPage.STEP_READ -> "月のマスに歯医者と出ている図"
            OnboardingPage.OUTLOOK -> "予定の名前で埋まった4週間の図"
            OnboardingPage.START -> "${OnboardingFlow.dayText(day)}のマスに、名前の入る枠がある図"
            else -> null
        }
    }

    fun play(delayMs: Long) {
        running?.cancel()
        if (Motion.reducedMotion(context)) { rest(); return }
        progress = 0f
        invalidate()
        running = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionTokens.SLOW_MS * 2
            startDelay = delayMs
            interpolator = MotionTokens.EASE_OUT
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** The finished picture, with nothing left to move. */
    fun rest() {
        running?.cancel()
        progress = 1f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        running?.cancel()
        super.onDetachedFromWindow()
    }

    /** The part of the whole move that belongs to item [i] of [n]. */
    private fun share(i: Int, n: Int): Float = (progress * n - i).coerceIn(0f, 1f)

    override fun onDraw(canvas: Canvas) {
        if (width == 0 || height == 0) return
        when (page) {
            OnboardingPage.HOOK -> drawDots(canvas)
            OnboardingPage.MATCH -> drawMatch(canvas)
            OnboardingPage.IDENTITY -> drawMonth(canvas) { row, rows -> share(row, rows) }
            OnboardingPage.VALUE_READ -> drawNames(canvas)
            OnboardingPage.VALUE_FREE -> drawFree(canvas)
            OnboardingPage.STEP_ADD -> drawSheet(canvas)
            OnboardingPage.STEP_NAME -> drawForm(canvas)
            OnboardingPage.STEP_READ -> drawResult(canvas)
            OnboardingPage.OUTLOOK -> drawOutlook(canvas)
            OnboardingPage.START -> drawSlot(canvas)
            else -> {}
        }
    }

    // ---------- Shared pieces ----------

    private fun label(
        c: Canvas, s: String, x: Float, centerY: Float, sizeDp: Float, color: Int,
        bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT, alpha: Float = 1f
    ) {
        type.textSize = dp(sizeDp)
        type.color = color
        type.alpha = (alpha * 255).toInt()
        type.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        type.textAlign = align
        c.drawText(s, x, centerY - (type.ascent() + type.descent()) / 2f, type)
    }

    private fun box(c: Canvas, l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int, alpha: Float = 1f) {
        fill.color = color
        fill.alpha = (alpha * 255).toInt()
        rect.set(l, t, r, b)
        c.drawRoundRect(rect, radius, radius, fill)
    }

    private fun disc(c: Canvas, x: Float, y: Float, r: Float, color: Int, alpha: Float = 1f) {
        fill.color = color
        fill.alpha = (alpha * 255).toInt()
        c.drawCircle(x, y, r, fill)
    }

    /** A name on its pale strip, exactly as the month draws it. */
    private fun band(
        c: Canvas, name: String, color: Int, l: Float, t: Float, w: Float, h: Float,
        sizeDp: Float, alpha: Float = 1f
    ) {
        if (alpha <= 0f) return
        box(c, l, t, l + w, t + h, dp(4f), BandColor.of(color, night), alpha)
        c.save()
        c.clipRect(l, t, l + w, t + h)
        label(c, name, l + dp(4f), t + h / 2f, sizeDp, tok.Ink, alpha = alpha)
        c.restore()
    }

    /** The largest centred area no wider than a phone's month. */
    private fun area(maxWidthDp: Float, maxHeightDp: Float): RectF {
        val w = minOf(width.toFloat(), dp(maxWidthDp))
        val h = minOf(height.toFloat(), dp(maxHeightDp))
        val l = (width - w) / 2f
        val t = (height - h) / 2f
        return RectF(l, t, l + w, t + h)
    }

    private class Sample(val row: Int, val col: Int, val name: String, val tone: Int, val span: Int = 1)

    /** Invented events. Every week has some, and three days next to
     * them stay empty for the page about free days. */
    private val samples = listOf(
        Sample(0, 3, "会議", 0), Sample(0, 5, "映画", 1),
        Sample(1, 1, "歯医者", 0), Sample(1, 2, "会議", 0), Sample(1, 4, "ランチ", 1),
        Sample(2, 0, "買い物", 1), Sample(2, 3, "美容院", 0), Sample(2, 5, "旅行", 1, span = 2),
        Sample(3, 1, "会議", 0), Sample(3, 2, "ジム", 0), Sample(3, 4, "誕生日", 1),
        Sample(4, 2, "健診", 0),
    )
    private val freeCells = listOf(1 to 5, 2 to 2, 3 to 6)

    private fun tone(t: Int): Int = if (t == 0) tok.DotSelf else tok.DotPair

    private fun weekStart(d: LocalDate): LocalDate {
        val back = if (weekStartMonday) d.dayOfWeek.value - 1 else d.dayOfWeek.value % 7
        return d.minusDays(back.toLong())
    }

    /** The month grid shared by several pages: dates, then [inCell]. */
    private fun grid(
        c: Canvas, r: RectF, from: LocalDate, rows: Int, month: YearMonth?,
        marked: LocalDate? = null, rowAlpha: (Int) -> Float = { 1f },
        inCell: (row: Int, col: Int, cell: RectF, alpha: Float) -> Unit
    ) {
        val cw = r.width() / 7f
        val ch = r.height() / rows
        for (row in 0 until rows) {
            val a = rowAlpha(row)
            if (a <= 0f) continue
            for (col in 0 until 7) {
                val d = from.plusDays((row * 7 + col).toLong())
                val cell = RectF(r.left + cw * col, r.top + ch * row, r.left + cw * (col + 1), r.top + ch * (row + 1))
                val x = cell.left + dp(12f)
                val y = cell.top + dp(11f)
                val isMarked = d == (marked ?: today)
                if (isMarked) disc(c, x, y, dp(11f), tok.Ink, a)
                val color = when {
                    isMarked -> tok.OnAccent
                    month != null && YearMonth.from(d) != month -> tok.TextTertiary
                    d.dayOfWeek.value == 7 -> tok.SundayText
                    else -> tok.Ink
                }
                label(c, "${d.dayOfMonth}", x, y, 13f, color, isMarked, Paint.Align.CENTER, a)
                inCell(row, col, cell, a)
            }
        }
    }

    private fun sampleBand(c: Canvas, s: Sample, cell: RectF, alpha: Float) {
        // On a low screen the name moves up to the date; it never goes.
        val top = cell.top + minOf(dp(24f), cell.height() - dp(14f))
        val h = minOf(dp(16f), cell.bottom - top - dp(1f))
        band(c, s.name, tone(s.tone), cell.left + dp(1f), top, cell.width() * s.span - dp(2f), h, 10f, alpha)
    }

    private fun monthRows(m: YearMonth): Int {
        val from = weekStart(m.atDay(1))
        return ((m.atEndOfMonth().toEpochDay() - from.toEpochDay()) / 7 + 1).toInt()
    }

    private fun drawMonth(c: Canvas, rowAlpha: (Int, Int) -> Float) {
        val m = YearMonth.from(today)
        val rows = monthRows(m)
        val r = area(328f, 26f + rows * 56f)
        label(c, "${m.monthValue}月", r.left + dp(4f), r.top + dp(10f), 18f, tok.Ink, true)
        r.top += dp(26f)
        grid(c, r, weekStart(m.atDay(1)), rows, m, rowAlpha = { rowAlpha(it, rows) }) { row, col, cell, a ->
            samples.firstOrNull { it.row == row && it.col == col }?.let { sampleBand(c, it, cell, a) }
        }
    }

    // ---------- Pages ----------

    private fun drawDots(c: Canvas) {
        val m = YearMonth.from(today)
        val rows = monthRows(m)
        val r = area(328f, rows * 56f)
        var asked: RectF? = null
        grid(c, r, weekStart(m.atDay(1)), rows, m) { row, col, cell, _ ->
            val s = samples.firstOrNull { it.row == row && col >= it.col && col < it.col + it.span }
            if (s != null) {
                disc(c, cell.left + dp(12f), cell.top + dp(28f), dp(3f), tone(s.tone))
                if (row == 2 && col == 3) asked = cell
            }
        }
        // The one dot in question grows into the question.
        val cell = asked ?: return
        val x = cell.left + dp(12f)
        val room = cell.height() - dp(20f)
        val rad = dp(3f) + (minOf(dp(15f), room / 2f) - dp(3f)) * progress
        val y = cell.top + dp(28f) + (dp(19f) + room / 2f - dp(28f)) * progress
        disc(c, x, y, rad, tok.Ink, progress)
        label(c, "？", x, y, 17f, tok.OnAccent, true, Paint.Align.CENTER, progress)
    }

    private fun drawMatch(c: Canvas) {
        val side = minOf(dp(124f), height * 0.6f, width * 0.36f)
        val cy = height / 2f
        // Two cards come together until they overlap: a fit.
        val apart = side * (0.72f - 0.36f * progress)
        val lx = width / 2f - apart
        val rx = width / 2f + apart
        val h = side / 2f
        box(c, lx - h, cy - h, lx + h, cy + h, dp(20f), tok.Today)
        ChoiceGlyph.draw(c, state.choice ?: OnboardingChoice.UNSURE, lx - side * 0.12f, cy, side * 0.4f, tok, night)
        box(c, rx - h - dp(3f), cy - h - dp(3f), rx + h + dp(3f), cy + h + dp(3f), dp(22f), tok.Ground)
        box(c, rx - h, cy - h, rx + h, cy + h, dp(20f), tok.Ink)
        val gap = side * 0.24f
        for (row in 0..2) for (col in 0..2) {
            val x = rx + (col - 1) * gap
            val y = cy + (row - 1) * gap
            val named = (row == 0 && col == 1) || (row == 1 && col == 2) || (row == 2 && col == 0)
            val half = gap * 0.36f
            if (named) box(c, x - half, y - half * 0.6f, x + half, y + half * 0.6f, dp(3f), BandColor.of(tone(col % 2), night))
            else disc(c, x, y, gap * 0.1f, tok.OnAccent)
        }
    }

    private fun drawNames(c: Canvas) {
        val r = area(328f, 210f)
        val cw = r.width() / 3f
        val names = listOf(listOf("歯医者"), listOf("ランチ", "美容院"), listOf("買い出し"))
        for (i in 0..2) {
            val l = r.left + cw * i
            val d = today.plusDays(i.toLong())
            val cx = l + dp(22f)
            if (i == 0) disc(c, cx, r.top + dp(20f), dp(18f), tok.Ink)
            label(c, "${d.dayOfMonth}", cx, r.top + dp(20f), 20f,
                if (i == 0) tok.OnAccent else if (d.dayOfWeek.value == 7) tok.SundayText else tok.Ink,
                i == 0, Paint.Align.CENTER)
            names[i].forEachIndexed { j, name ->
                val color = tone((i + j) % 2)
                val p = share(i, 3)
                val top = r.top + dp(52f) + j * dp(44f)
                val full = cw - dp(8f)
                val w = dp(8f) + (full - dp(8f)) * p
                val h = dp(8f) + dp(28f) * p
                // The dot itself opens into the name it stood for.
                val mid = top + dp(18f)
                box(c, l + dp(2f), mid - h / 2f, l + dp(2f) + w, mid + h / 2f, dp(6f),
                    if (p < 0.15f) color else BandColor.of(color, night))
                if (p > 0.5f) label(c, name, l + dp(10f), mid, 16f, tok.Ink, alpha = (p - 0.5f) * 2f)
            }
        }
    }

    private fun drawFree(c: Canvas) {
        val m = YearMonth.from(today)
        val rows = monthRows(m)
        val r = area(328f, rows * 56f)
        grid(c, r, weekStart(m.atDay(1)), rows, m) { row, col, cell, a ->
            samples.firstOrNull { it.row == row && it.col == col }?.let { sampleBand(c, it, cell, a) }
            val i = freeCells.indexOf(row to col)
            if (i >= 0) {
                stroke.color = tok.Ink
                stroke.alpha = (share(i, freeCells.size) * 255).toInt()
                stroke.strokeWidth = dp(2f)
                stroke.pathEffect = null
                rect.set(cell.left + dp(1f), cell.top - dp(2f), cell.right - dp(2f), cell.bottom - dp(5f))
                c.drawRoundRect(rect, dp(10f), dp(10f), stroke)
            }
        }
    }

    /** The three how-to pages share one card, so only its content changes. */
    private fun card(c: Canvas): RectF {
        val r = area(312f, 200f)
        box(c, r.left, r.top, r.right, r.bottom, dp(20f), tok.Surface)
        if (night) {
            stroke.color = tok.Hairline
            stroke.strokeWidth = dp(1f)
            stroke.pathEffect = null
            c.drawRoundRect(r, dp(20f), dp(20f), stroke)
        }
        return r
    }

    private fun weekdayText(d: LocalDate): String = "（${"月火水木金土日"[d.dayOfWeek.value - 1]}）"

    private fun drawSheet(c: Canvas) {
        val r = card(c)
        val y = r.top + dp(44f)
        label(c, OnboardingFlow.dayText(today) + weekdayText(today), r.left + dp(20f), y, 18f, tok.Ink, true)
        val x = r.right - dp(44f)
        // One ring opens from "+" and is gone: press here.
        if (progress > 0f && progress < 1f) {
            stroke.color = tok.Ink
            stroke.alpha = ((1f - progress) * 160).toInt()
            stroke.strokeWidth = dp(2f)
            stroke.pathEffect = null
            c.drawCircle(x, y, dp(24f) + dp(14f) * progress, stroke)
        }
        disc(c, x, y, dp(24f), tok.Ink)
        stroke.color = tok.OnAccent
        stroke.alpha = 255
        stroke.strokeWidth = dp(2.2f)
        stroke.pathEffect = null
        c.drawLine(x - dp(8f), y, x + dp(8f), y, stroke)
        c.drawLine(x, y - dp(8f), x, y + dp(8f), stroke)
        val barTop = y + dp(44f)
        val seg = (r.width() - dp(40f)) / 24f
        for (h in 0 until 24) {
            val l = r.left + dp(20f) + seg * h
            box(c, l, barTop, l + seg - dp(2f), barTop + dp(4f), dp(2f), tok.Hairline)
        }
        label(c, "この日は予定なし", r.left + dp(20f), barTop + dp(34f), 14f, tok.TextSecondary)
    }

    private fun drawForm(c: Canvas) {
        val r = card(c)
        val l = r.left + dp(20f)
        val right = r.right - dp(20f)
        val name = "歯医者"
        val shown = name.take(Math.ceil((progress * name.length).toDouble()).toInt())
        val y = r.top + dp(38f)
        if (shown.isEmpty()) label(c, "予定の名前", l, y, 22f, tok.TextSecondary, true)
        else label(c, shown, l, y, 22f, tok.Ink, true)
        box(c, l, r.top + dp(60f), right, r.top + dp(62f), 0f, tok.Ink)
        label(c, "日付", l, r.top + dp(84f), 14f, tok.TextSecondary)
        label(c, OnboardingFlow.dayText(today) + weekdayText(today), right, r.top + dp(84f), 14f, tok.Ink, align = Paint.Align.RIGHT)
        box(c, l, r.top + dp(102f), right, r.top + dp(103f), 0f, tok.Hairline)
        label(c, "開始", l, r.top + dp(121f), 14f, tok.TextSecondary)
        label(c, "15:00", right, r.top + dp(121f), 14f, tok.Ink, align = Paint.Align.RIGHT)
        box(c, l, r.top + dp(144f), right, r.top + dp(184f), dp(20f), tok.Ink)
        label(c, "保存する", r.centerX(), r.top + dp(164f), 15f, tok.OnAccent, align = Paint.Align.CENTER)
    }

    private fun drawResult(c: Canvas) {
        val r = card(c)
        val inner = RectF(r.left + dp(12f), r.top + dp(20f), r.right - dp(12f), r.bottom - dp(12f))
        val from = weekStart(today)
        val at = (today.toEpochDay() - from.toEpochDay()).toInt()
        grid(c, inner, from, 3, null) { row, col, cell, _ ->
            if (row == 0 && col == at) {
                band(c, "歯医者", tok.DotSelf, cell.left + dp(1f), cell.top + dp(25f) + dp(6f) * (1f - progress),
                    cell.width() - dp(2f), dp(18f), 11f, progress)
            }
        }
    }

    private fun drawOutlook(c: Canvas) {
        val rows = OnboardingFlow.TRY_WEEKS
        val r = area(328f, rows * 60f)
        val from = weekStart(today)
        grid(c, r, from, rows, null, marked = day) { row, col, cell, _ ->
            val i = samples.indexOfFirst { it.row == row && it.col == col }
            val d = from.plusDays((row * 7 + col).toLong())
            when {
                // The picked day holds the slot its own event will fill.
                d == day -> slot(c, cell.left + dp(1f), cell.top + dp(25f), cell.width() - dp(2f), dp(16f), dp(4f), 1f)
                i >= 0 -> {
                    val s = samples[i]
                    val covers = s.span > 1 && d.plusDays(1) == day
                    if (!covers) sampleBand(c, s, cell, share(i, samples.size))
                }
            }
        }
    }

    private fun slot(c: Canvas, l: Float, t: Float, w: Float, h: Float, radius: Float, alpha: Float) {
        stroke.color = tok.Ink
        stroke.alpha = (alpha * 255).toInt()
        stroke.strokeWidth = dp(1.5f)
        stroke.pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
        rect.set(l, t, l + w, t + h)
        c.drawRoundRect(rect, radius, radius, stroke)
        stroke.pathEffect = null
    }

    private fun drawSlot(c: Canvas) {
        val r = area(220f, 190f)
        val cx = r.centerX()
        val cy = r.top + dp(56f)
        disc(c, cx, cy, dp(48f), tok.Ink)
        label(c, "${day.dayOfMonth}", cx, cy, 44f, tok.OnAccent, true, Paint.Align.CENTER)
        val t = r.top + dp(128f)
        slot(c, r.left + dp(10f), t, r.width() - dp(20f), dp(48f), dp(10f), progress)
        label(c, "予定の名前", cx, t + dp(24f), 18f, tok.TextSecondary, align = Paint.Align.CENTER, alpha = progress)
    }
}

/** The sign of each answer, used on its choice and again on the match. */
object ChoiceGlyph {
    fun draw(
        c: Canvas, choice: OnboardingChoice, cx: Float, cy: Float, size: Float,
        tok: YohakuPalette, night: Boolean, onInk: Boolean = false
    ) {
        val ink = if (onInk) tok.OnAccent else tok.Ink
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = size * 0.075f
        }
        val h = size / 2f
        when (choice) {
            // A dot in a ring: something is there, unreadable.
            OnboardingChoice.READ -> {
                c.drawCircle(cx, cy, h * 0.8f, p)
                p.style = Paint.Style.FILL
                p.color = tok.DotSelf
                c.drawCircle(cx, cy, h * 0.28f, p)
            }
            // Four days, one of them open.
            OnboardingChoice.FREE -> {
                val g = h * 0.46f
                val s = h * 0.34f
                for (row in 0..1) for (col in 0..1) {
                    val x = cx + (col * 2 - 1) * g
                    val y = cy + (row * 2 - 1) * g
                    p.style = if (row == 1 && col == 0) Paint.Style.STROKE else Paint.Style.FILL
                    c.drawRoundRect(x - s, y - s, x + s, y + s, s * 0.4f, s * 0.4f, p)
                }
            }
            OnboardingChoice.UNSURE -> {
                p.style = Paint.Style.FILL
                for (i in -1..1) c.drawCircle(cx + i * h * 0.6f, cy, h * 0.15f, p)
            }
        }
    }
}
