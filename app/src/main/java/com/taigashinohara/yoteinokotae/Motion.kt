package com.taigashinohara.yoteinokotae

import android.content.Context
import android.provider.Settings
import android.view.View
import android.view.animation.Interpolator
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motion for 予定のこたえ (v0.9.0). The design inventory lives in
 * docs/MOTION.md; every value here comes from the pleasant-motion
 * skill's tokens — no numbers are invented locally.
 *
 * Tokens (skill): motion.fast 150ms / motion.base 250ms /
 * motion.slow 350ms / exit = enter × 0.7 / ease.out =
 * cubic-bezier(0.22, 1, 0.36, 1). Springs (w rad/s, z damping ratio):
 * spring.snappy w22 z0.80, spring.soft w13 z0.86, spring.firm w32 z1.00.
 * Only transform / opacity are ever animated.
 */
object MotionTokens {
    const val FAST_MS = 150L
    const val BASE_MS = 250L
    const val SLOW_MS = 350L
    const val EXIT_FACTOR = 0.7f

    /** Exit duration for an enter token (skill: exit = enter × 0.7). */
    fun exitOf(enterMs: Long): Long = (enterMs * EXIT_FACTOR).toLong()

    val EASE_OUT: Interpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    /** Horizontal entry slide for screen transitions (a slight shift,
     * not a full-page travel — the screens are rebuilt, not stacked). */
    const val ENTER_SLIDE_DP = 12
}

object Motion {
    /**
     * Reduced motion, judged in one place: the system animator duration
     * scale is 0 (developer/accessibility "remove animations"). When
     * true, every animation in the app lands instantly.
     */
    fun reducedMotion(context: Context): Boolean =
        Settings.Global.getFloat(
            context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f

    /**
     * Entry animation for a freshly built screen root: fade in, plus a
     * slight horizontal slide when [slide] is set. There is no matching
     * exit animation for full-screen swaps — the old hierarchy is
     * discarded by setContentView, so only the entering side exists
     * (documented in docs/MOTION.md). Reduced motion: final state at
     * once.
     */
    fun animateScreenIn(view: View, slidePx: Float, durationMs: Long = MotionTokens.BASE_MS) {
        if (reducedMotion(view.context)) {
            view.alpha = 1f
            view.translationX = 0f
            return
        }
        view.alpha = 0f
        view.translationX = slidePx
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(durationMs)
            .setInterpolator(MotionTokens.EASE_OUT)
            .start()
    }
}

/** How a screen's root should appear (see docs/MOTION.md). ENTER
 * slides in from +12dp (forward); BACK is its mirror from −12dp, so
 * returning reads spatially as "going back" (TRANS-08). */
enum class ScreenAnim { NONE, ENTER, FADE, BACK }

/**
 * Analytic damped spring (unit mass), the closed-form solution of the
 * damped harmonic oscillator — the same formulation as the skill's
 * assets/spring.mjs. Stepping is frame-rate independent: the value at a
 * given elapsed time does not depend on how the interval was split.
 * Retargeting mid-flight carries position AND velocity over, which is
 * what makes interruption continuous.
 *
 * [precision] is in the value's own units (0.5 suits pixels).
 */
class Spring(
    initial: Float,
    val w: Float,
    val z: Float,
    val precision: Float = 0.5f
) {
    var value: Float = initial
    var velocity: Float = 0f
    var target: Float = initial

    /** Advance by [dtSeconds]; returns true while still moving. */
    fun step(dtSeconds: Float): Boolean {
        if (!(dtSeconds > 0f) || !dtSeconds.isFinite()) return value != target
        val wD = w.toDouble()
        val zD = z.toDouble()
        val dt = dtSeconds.toDouble()
        val d = (value - target).toDouble()
        val v = velocity.toDouble()
        val t = target.toDouble()
        var nx: Double
        var nv: Double
        when {
            zD < 1.0 - EPS -> {
                val wd = wD * sqrt(1.0 - zD * zD)
                val e = exp(-zD * wD * dt)
                val c = cos(wd * dt)
                val s = sin(wd * dt)
                val b = (v + zD * wD * d) / wd
                nx = t + e * (d * c + b * s)
                nv = e * (v * c - ((zD * wD * v + wD * wD * d) / wd) * s)
            }
            zD <= 1.0 + EPS -> {
                val e = exp(-wD * dt)
                val b = v + wD * d
                nx = t + e * (d + b * dt)
                nv = e * (v - wD * b * dt)
            }
            else -> {
                val k = wD * sqrt(zD * zD - 1.0)
                val r1 = -zD * wD + k
                val r2 = -zD * wD - k
                val a = (v - r2 * d) / (r1 - r2)
                val b = d - a
                val e1 = exp(r1 * dt)
                val e2 = exp(r2 * dt)
                nx = t + a * e1 + b * e2
                nv = a * r1 * e1 + b * r2 * e2
            }
        }
        value = nx.toFloat()
        velocity = nv.toFloat()
        if (abs(value - target) < precision && abs(velocity) < precision * 10f) {
            value = target
            velocity = 0f
            return false
        }
        return true
    }

    /** Jump to a value with no motion (reduced motion, first paint). */
    fun snap(v: Float = target) {
        value = v
        target = v
        velocity = 0f
    }

    companion object {
        private const val EPS = 1e-9

        /** spring.snappy — the default (selection, dialogs). */
        fun snappy(initial: Float, precision: Float = 0.001f): Spring = Spring(initial, 22f, 0.80f, precision)

        /** spring.soft — large surfaces; the month pager uses this. */
        fun soft(initial: Float, precision: Float = 0.5f): Spring = Spring(initial, 13f, 0.86f, precision)

        /** spring.firm — zero overshoot. */
        fun firm(initial: Float, precision: Float = 0.001f): Spring = Spring(initial, 32f, 1.00f, precision)
    }
}

/**
 * Pure settle logic for the month pager (unit-tested). The pager shows
 * three pages — previous / current / next month — and [offsetPx] is how
 * far the track has been dragged away from the centred rest position
 * along the scroll axis (vertical since v0.11.0): positive = dragged
 * down = the previous month is coming in; negative = dragged up = the
 * next month.
 */
object PagerLogic {
    /** How far a release velocity is projected ahead when deciding the
     * landing page (seconds). With zero velocity the decision reduces
     * to "past half a page switches the month". */
    const val PROJECTION_SECONDS = 0.22f

    /**
     * Which page the pager should settle to, as a shift from the centre
     * page: +1 = previous month, 0 = stay, -1 = next month. The result
     * is always in -1..1 (the pager holds exactly three pages).
     */
    fun settleShift(offsetPx: Float, velocityPxPerSec: Float, pageSizePx: Int): Int {
        if (pageSizePx <= 0) return 0
        val projected = offsetPx + velocityPxPerSec * PROJECTION_SECONDS
        return when {
            projected > pageSizePx / 2f -> 1
            projected < -pageSizePx / 2f -> -1
            else -> 0
        }
    }
}
