package com.taigashinohara.yoteinokotae

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate

/**
 * The first-run screen (v0.16.0, docs/ONBOARDING.md). The top row —
 * back, dots, skip — stays put for the whole flow; only the page under
 * it changes. An answer is met in three separate beats: the reaction on
 * this page, a pause to read it, then the next page.
 */
@SuppressLint("ViewConstructor")
class OnboardingView(
    context: Context,
    initial: OnboardingState,
    private val today: LocalDate,
    private val weekStartMonday: Boolean,
    private val night: Boolean,
    private val host: Host,
) : FrameLayout(context) {

    interface Host {
        /** Every move and answer, so the place survives a rebuild. */
        fun onOnboardingState(state: OnboardingState)
        fun onOnboardingSkip()
        fun onOnboardingTryLater()
        fun onOnboardingFinish(state: OnboardingState)
        /** Back from the first page. */
        fun onOnboardingLeave()
        fun pressFeedback(v: View)
    }

    var state: OnboardingState = initial
        private set

    private val tok = if (night) YohakuDark else YohakuLight
    private val handler = Handler(Looper.getMainLooper())
    private val total = OnboardingPage.entries.size
    private val dots = DotsView()
    private val header = LinearLayout(context)
    private val stage = FrameLayout(context)
    private val backButton: ImageButton
    private var pendingAdvance: Runnable? = null
    private var lastPraise: String? = null
    private var swallowGesture = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private val flings = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val from = e1 ?: return false
            val dx = e2.x - from.x
            if (kotlin.math.abs(dx) < dp(48) || kotlin.math.abs(dx) < kotlin.math.abs(e2.y - from.y) * 1.5f) return false
            if (dx < 0) forward() else back()
            return true
        }
    })

    init {
        header.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
            backButton = ImageButton(context).apply {
                setImageDrawable(LineIcon(LineIcon.Shape.BACK, tok.Ink, dp(24)))
                scaleType = android.widget.ImageView.ScaleType.CENTER
                background = null
                setPadding(0, 0, 0, 0)
                contentDescription = "戻る"
                host.pressFeedback(this)
                setOnClickListener { back() }
            }
            addView(backButton, LinearLayout.LayoutParams(dp(80), dp(48)))
            addView(dots, LinearLayout.LayoutParams(0, dp(48), 1f))
            addView(quietButton("スキップ") { cancelPending(); host.onOnboardingSkip() }
                .apply { minimumWidth = dp(80) }, LinearLayout.LayoutParams(-2, -2))
        }
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        column.addView(header, LinearLayout.LayoutParams(-1, -2))
        column.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f))
        addView(column, LayoutParams(-1, -1))
        dots.jumpTo(OnboardingFlow.indexOf(state))
        showPage(direction = 0)
    }

    // ---------- Moving ----------

    /** True when the flow handled it; false on the first page. */
    fun back(): Boolean {
        cancelPending()
        val prev = OnboardingFlow.previous(state)
        if (prev == null) { host.onOnboardingLeave(); return false }
        moveTo(prev, -1)
        return true
    }

    private fun forward() {
        cancelPending()
        OnboardingFlow.next(state)?.let { moveTo(it, 1) }
    }

    private fun moveTo(next: OnboardingState, direction: Int) {
        state = next
        host.onOnboardingState(next)
        dots.moveTo(OnboardingFlow.indexOf(next))
        showPage(direction)
    }

    private fun cancelPending() {
        pendingAdvance?.let { handler.removeCallbacks(it) }
        pendingAdvance = null
    }

    override fun onDetachedFromWindow() {
        cancelPending()
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
            swallowGesture = false
            // Touching the page while the reply is being read ends the
            // wait. The whole gesture is spent on that, so it cannot
            // also press something on the page that arrives.
            if (pendingAdvance != null && ev.y > header.bottom) {
                swallowGesture = true
                forward()
            }
        }
        if (swallowGesture) return true
        if (flings.onTouchEvent(ev) && ev.actionMasked == MotionEvent.ACTION_UP) {
            // A flick that began on a button must not press it as well.
            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    // ---------- Reactions ----------

    private fun tick(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun confirm(v: View) {
        v.performHapticFeedback(
            if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM
            else HapticFeedbackConstants.CONTEXT_CLICK
        )
    }

    private fun spoken(): Boolean =
        (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
            ?.isTouchExplorationEnabled == true

    /** Reaction, then the pause, then the page — never at once. */
    private fun answer(next: OnboardingState, pressed: View, reply: TextView, praise: String) {
        state = next
        host.onOnboardingState(next)
        lastPraise = praise
        confirm(pressed)
        // Two lines break between the sentences, not inside a word.
        reply.text = if (reply.minLines < 2) praise else praise.replace("。", "。\n").trimEnd()
        if (!Motion.reducedMotion(context)) {
            pressed.animate().cancel()
            pressed.scaleX = 0.97f
            pressed.scaleY = 0.97f
            pressed.alpha = 1f
            pressed.animate().scaleX(1f).scaleY(1f)
                .setDuration(MotionTokens.BASE_MS)
                .setInterpolator(android.view.animation.OvershootInterpolator(3f))
                .start()
            reply.alpha = 0f
            reply.animate().alpha(1f).setDuration(MotionTokens.BASE_MS)
                .setInterpolator(MotionTokens.EASE_OUT).start()
        }
        val run = Runnable { forward() }
        pendingAdvance = run
        handler.postDelayed(run, if (spoken()) OnboardingFlow.LINGER_SPOKEN_MS else OnboardingFlow.LINGER_MS)
    }

    // ---------- One page ----------

    private fun showPage(direction: Int) {
        val page = state.page
        val copy = OnboardingFlow.copy(state)
        val c = resources.configuration
        val wide = c.screenHeightDp < 480 && c.screenWidthDp >= 560

        val heading = text(copy.heading, 24f, tok.Ink, bold = true).apply {
            id = View.generateViewId()
            tag = "onboarding_heading"
            page.step?.let { contentDescription = "使い方の${it}つめ、${copy.heading}" }
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        val words = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        page.step?.let {
            words.addView(text("$it", 40f, tok.Ink, bold = true).apply {
                includeFontPadding = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        words.addView(heading)
        val note = copy.note?.let { text(it, 15f, tok.TextSecondary).apply { id = View.generateViewId() } }
        if (note != null) words.addView(note, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(20))
        }
        // The reply belongs right under what was pressed. Where the page
        // may have to scroll, it keeps to the bottom, always in sight.
        val roomy = !wide && c.screenHeightDp >= 600 && c.fontScale <= 1.3f
        var underSubject: View? = null
        fun placeReply(reply: TextView) {
            if (roomy) underSubject = reply else footer.addView(reply, LinearLayout.LayoutParams(-1, -2))
        }
        val subject: View
        var art: OnboardingArt? = null
        when (page) {
            OnboardingPage.CHOICE -> {
                val reply = replyLine(if (wide) 1 else 2)
                subject = choices(reply, compact = wide)
                placeReply(reply)
            }
            OnboardingPage.TRY_DAY -> {
                val reply = replyLine(if (wide) 1 else 2)
                subject = tryDays(reply, weeks = if (wide) 3 else OnboardingFlow.TRY_WEEKS)
                placeReply(reply)
                footer.addView(quietButton("あとで試す") { cancelPending(); host.onOnboardingTryLater() },
                    LinearLayout.LayoutParams(-1, -2))
            }
            else -> {
                art = OnboardingArt(context, page, state, today, weekStartMonday, tok, night)
                subject = art
                val last = page == OnboardingPage.START
                footer.addView(mainButton(if (last) "最初の予定を入れる" else "次へ") { b ->
                    if (last) { confirm(b); host.onOnboardingFinish(state) } else { tick(b); forward() }
                }, LinearLayout.LayoutParams(-1, -2))
            }
        }
        // Read in the order heading, note, picture; the picture stands
        // above the words only for the eye.
        art?.accessibilityTraversalAfter = (note ?: heading).id

        val asks = page == OnboardingPage.CHOICE || page == OnboardingPage.TRY_DAY
        val body = LinearLayout(context).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (wide) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        subject.minimumHeight = dp(if (wide) 180 else 230)
        when {
            wide -> {
                body.addView(words, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(24) })
                body.addView(subject, LinearLayout.LayoutParams(0, if (asks) -2 else -1, 1.2f))
            }
            // A question comes before its answers; a claim comes under
            // the picture that makes it.
            asks -> {
                body.addView(words, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(16), 0, dp(24)) })
                body.addView(subject, LinearLayout.LayoutParams(-1, -2))
                underSubject?.let { body.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) }) }
            }
            else -> {
                body.addView(subject, LinearLayout.LayoutParams(-1, 0, 1f))
                body.addView(words, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(20), 0, dp(12)) })
            }
        }
        if (page == OnboardingPage.HOOK) {
            // The opening page moves on from a touch anywhere. "次へ" is
            // the same action for a screen reader.
            body.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            body.isClickable = true
            body.setOnClickListener { tick(it); forward() }
        }

        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            // With large text a page may run on: its edge fades there.
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(32))
            addView(body, LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(footer, LinearLayout.LayoutParams(-1, -2))

        stage.removeAllViews()
        stage.addView(content, LayoutParams(-1, -1))
        backButton.visibility =
            if (page == OnboardingPage.HOOK) View.INVISIBLE else View.VISIBLE

        if (direction == 0) {
            art?.rest()
            if (page == OnboardingPage.HOOK) art?.play(MotionTokens.SLOW_MS)
        } else {
            enter(heading, 0, direction)
            enter(subject, 1, direction)
            if (note != null) enter(note, 2, direction)
            art?.play(MotionTokens.FAST_MS)
        }
        heading.post {
            heading.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    /** Heading, picture, note — each one short step after the last. */
    private fun enter(v: View, order: Int, direction: Int) {
        if (Motion.reducedMotion(context)) return
        v.alpha = 0f
        v.translationX = (direction * dp(MotionTokens.ENTER_SLIDE_DP)).toFloat()
        v.animate().alpha(1f).translationX(0f)
            .setStartDelay(order * MotionTokens.FAST_MS)
            .setDuration(MotionTokens.BASE_MS)
            .setInterpolator(MotionTokens.EASE_OUT)
            .start()
    }

    private fun choices(reply: TextView, compact: Boolean): View {
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rows = mutableListOf<Button>()
        fun paint(b: Button, choice: OnboardingChoice, selected: Boolean) {
            b.background = flat(if (selected) tok.Ink else tok.Chip, 12)
            b.setTextColor(if (selected) tok.OnAccent else tok.Ink)
            b.isSelected = selected
            b.setCompoundDrawablesWithIntrinsicBounds(GlyphDrawable(choice, selected), null, null, null)
        }
        for (choice in OnboardingChoice.entries) {
            val b = Button(context).apply {
                text = choice.label
                textSize = 16f
                isAllCaps = false
                typeface = Typeface.DEFAULT
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                stateListAnimator = null
                elevation = 0f
                minimumHeight = dp(if (compact) 52 else 76)
                compoundDrawablePadding = dp(14)
                setPadding(dp(16), dp(if (compact) 4 else 12), dp(16), dp(if (compact) 4 else 12))
                phraseBreaks(this)
                accessibilityDelegate = advancesOnPress
                host.pressFeedback(this)
            }
            // Coming back shows the earlier answer; it can be changed.
            paint(b, choice, state.choice == choice)
            b.setOnClickListener {
                if (pendingAdvance != null) { forward(); return@setOnClickListener }
                rows.forEachIndexed { i, r ->
                    val mine = r === b
                    paint(r, OnboardingChoice.entries[i], mine)
                    if (!mine) r.alpha = 0.4f
                }
                answer(state.copy(choice = choice), b, reply, OnboardingFlow.praiseForChoice(choice, lastPraise))
            }
            rows.add(b)
            list.addView(b, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        return list
    }

    /** The month's own gesture, for real: press a day to choose it. */
    private fun tryDays(reply: TextView, weeks: Int): View {
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val back = if (weekStartMonday) today.dayOfWeek.value - 1 else today.dayOfWeek.value % 7
        val from = today.minusDays(back.toLong())
        val names = LinearLayout(context)
        for (i in 0L..6L) {
            val d = from.plusDays(i)
            names.addView(text(weekday(d), 12f, if (d.dayOfWeek.value == 7) tok.SundayText else tok.TextSecondary).apply {
                gravity = Gravity.CENTER
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        grid.addView(names)
        val cells = mutableMapOf<LocalDate, Button>()
        fun paint(b: Button, d: LocalDate, picked: Boolean) {
            b.background = if (!picked) null else DayDisc()
            b.setTextColor(
                when {
                    picked -> tok.OnAccent
                    d.isBefore(today) -> tok.TextSecondary
                    d.dayOfWeek.value == 7 -> tok.SundayText
                    else -> tok.Ink
                }
            )
            b.setTypeface(Typeface.DEFAULT, if (picked) Typeface.BOLD else Typeface.NORMAL)
            b.isSelected = picked
        }
        for (week in 0 until weeks) {
            val row = LinearLayout(context)
            for (i in 0..6) {
                val d = from.plusDays((week * 7 + i).toLong())
                val b = Button(context).apply {
                    text = "${d.dayOfMonth}"
                    // Seven to a row: sized like the month, not the prose.
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 18f)
                    minWidth = 0
                    minimumWidth = 0
                    minimumHeight = 0
                    setPadding(0, 0, 0, 0)
                    stateListAnimator = null
                    elevation = 0f
                    tag = "try_$d"
                    contentDescription = "${OnboardingFlow.dayText(d)}（${weekday(d)}）" + if (d == today) "、今日" else ""
                    accessibilityDelegate = advancesOnPress
                    host.pressFeedback(this)
                }
                paint(b, d, d == state.pickedDay)
                b.setOnClickListener {
                    if (pendingAdvance != null) { forward(); return@setOnClickListener }
                    cells.forEach { (day, cell) -> paint(cell, day, day == d) }
                    answer(state.copy(pickedDay = d), b, reply, OnboardingFlow.praiseForDay(d, lastPraise))
                }
                cells[d] = b
                row.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f))
            }
            grid.addView(row)
        }
        return grid
    }

    private val advancesOnPress = object : AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "選んで次へ進む")
            )
        }
    }

    // ---------- Small parts ----------

    private fun weekday(d: LocalDate): String = "月火水木金土日"[d.dayOfWeek.value - 1].toString()

    /** Japanese breaks between phrases, not inside a word (API 33+). */
    private fun phraseBreaks(v: TextView) {
        if (Build.VERSION.SDK_INT >= 33) {
            v.lineBreakWordStyle = android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
        }
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(context).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            phraseBreaks(this)
        }

    /** Holds its height while empty, so the reply moves nothing. */
    private fun replyLine(lines: Int): TextView = text("", 15f, tok.Ink).apply {
        tag = "onboarding_reply"
        minLines = lines
        gravity = Gravity.CENTER
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }

    private fun flat(color: Int, radiusDp: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun mainButton(label: String, onPress: (View) -> Unit): Button = Button(context).apply {
        text = label
        textSize = 16f
        isAllCaps = false
        setTextColor(tok.OnAccent)
        minimumHeight = dp(52)
        background = flat(tok.Ink, 999)
        stateListAnimator = null
        elevation = 0f
        host.pressFeedback(this)
        setOnClickListener { onPress(it) }
    }

    private fun quietButton(label: String, onPress: () -> Unit): Button = Button(context).apply {
        text = label
        textSize = 14f
        isAllCaps = false
        isSingleLine = true
        minWidth = 0
        minimumWidth = 0
        minimumHeight = dp(48)
        setPadding(dp(8), 0, dp(8), 0)
        setTextColor(tok.TextSecondary)
        background = null
        stateListAnimator = null
        elevation = 0f
        host.pressFeedback(this)
        setOnClickListener { onPress() }
    }

    private abstract class Mark : android.graphics.drawable.Drawable() {
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private inner class GlyphDrawable(private val choice: OnboardingChoice, private val onInk: Boolean) : Mark() {
        override fun getIntrinsicWidth(): Int = dp(32)
        override fun getIntrinsicHeight(): Int = dp(32)
        override fun draw(canvas: Canvas) = ChoiceGlyph.draw(
            canvas, choice, bounds.exactCenterX(), bounds.exactCenterY(), dp(32).toFloat(), tok, night, onInk
        )
    }

    private inner class DayDisc : Mark() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tok.Ink }
        override fun draw(canvas: Canvas) = canvas.drawCircle(
            bounds.exactCenterX(), bounds.exactCenterY(),
            minOf(dp(20).toFloat(), bounds.width() / 2f), paint
        )
    }

    /** Decoration only: the heading says where one is. On the last page
     * every visible dot turns ink — done. */
    private inner class DotsView : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var at = 0f
        private var running: ValueAnimator? = null

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        fun jumpTo(page: Int) { running?.cancel(); at = page.toFloat(); invalidate() }

        fun moveTo(page: Int) {
            running?.cancel()
            if (Motion.reducedMotion(context)) { jumpTo(page); return }
            running = ValueAnimator.ofFloat(at, page.toFloat()).apply {
                duration = MotionTokens.BASE_MS
                interpolator = MotionTokens.EASE_OUT
                addUpdateListener { at = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDetachedFromWindow() { running?.cancel(); super.onDetachedFromWindow() }

        override fun onDraw(canvas: Canvas) {
            val n = DotWindow.size(total)
            val start = DotWindow.start(at, total)
            val gap = dp(14).toFloat()
            val left = width / 2f - gap * (n - 1) / 2f
            for (i in 0 until total) {
                val slot = i - start
                val inside = (minOf(slot + 1f, n - slot)).coerceIn(0f, 1f)
                if (inside <= 0f) continue
                val near = (1f - kotlin.math.abs(i - at)).coerceIn(0f, 1f)
                // The edge dot shrinks only while more pages lie beyond it.
                val more = (slot < 0.5f && start > 0.5f) || (slot > n - 1.5f && start < total - n - 0.5f)
                val r = (if (more) dp(4) / 2f else dp(6) / 2f) + dp(1) / 2f * near
                val half = r + dp(5) * near
                val x = left + slot * gap
                val lit = near > 0.5f || at > total - 1.5f
                paint.color = if (lit) tok.Ink else tok.TextTertiary
                paint.alpha = (inside * 255).toInt()
                canvas.drawRoundRect(x - half, height / 2f - r, x + half, height / 2f + r, r, r, paint)
            }
        }
    }
}
