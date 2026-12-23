package com.taigashinohara.yoteinokotae

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** The on/off mark at the end of a settings row. The row itself is the
 * control (and speaks its state); this only draws it. */
class SwitchMark(
    context: Context,
    private val onColor: Int,
    private val offColor: Int,
    private val thumbColor: Int,
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var position = 0f
    private var running: ValueAnimator? = null

    fun set(on: Boolean, animate: Boolean) {
        val target = if (on) 1f else 0f
        running?.cancel()
        if (!animate || Motion.reducedMotion(context)) {
            position = target
            invalidate()
            return
        }
        running = ValueAnimator.ofFloat(position, target).apply {
            duration = MotionTokens.FAST_MS
            interpolator = MotionTokens.EASE_OUT
            addUpdateListener { position = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val r = height / 2f
        paint.color = if (position >= 0.5f) onColor else offColor
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.color = thumbColor
        canvas.drawCircle(r + (width - 2 * r) * position, r, r * 0.76f, paint)
    }
}
