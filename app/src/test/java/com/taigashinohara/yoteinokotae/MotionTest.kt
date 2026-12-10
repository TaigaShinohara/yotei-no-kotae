package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Motion tests (v0.9.0): the analytic spring's metrics against the
 * pleasant-motion skill's preset table, frame-rate independence,
 * interruption continuity, and the pager settle decision. Pure logic —
 * no Android runtime needed. Feel on a real device stays 実機待ち.
 */
class MotionTest {

    /** Run a spring at a fixed step until it reports rest (or timeout). */
    private fun runUntilRest(s: Spring, dt: Float, maxSeconds: Float = 3f): Float {
        var t = 0f
        while (t < maxSeconds) {
            if (!s.step(dt)) return t + dt
            t += dt
        }
        return t
    }

    @Test fun snappySettlesFastWithSmallOvershoot() {
        // spring.snappy (w22, z0.80): skill table says ~1.5% overshoot,
        // 2% settling ≈170ms. Daily-UI gate: overshoot ≤ 2%.
        val s = Spring.snappy(0f, precision = 0.01f)
        s.target = 100f
        var max = Float.NEGATIVE_INFINITY
        var lastOutsideBand = 0f
        var t = 0f
        val dt = 1f / 240f
        while (t < 2f) {
            val moving = s.step(dt)
            t += dt
            if (s.value > max) max = s.value
            if (abs(s.value - 100f) > 2f) lastOutsideBand = t
            if (!moving) break
        }
        assertEquals(100f, s.value, 0.001f)
        assertTrue("overshoot ${max - 100f} must be > 0 (it is an underdamped spring)", max > 100f)
        assertTrue("overshoot ${max - 100f} must be ≤ 2% (2.0)", max - 100f <= 2.0f)
        assertTrue("2% settling ${lastOutsideBand}s must be ≤ 0.35s", lastOutsideBand <= 0.35f)
    }

    @Test fun softSpringOvershootsLessThanSnappy() {
        // spring.soft (w13, z0.86): skill table says ~0.5% overshoot.
        val s = Spring.soft(0f, precision = 0.05f)
        s.target = 100f
        var max = Float.NEGATIVE_INFINITY
        var t = 0f
        val dt = 1f / 240f
        while (t < 3f) {
            val moving = s.step(dt)
            t += dt
            if (s.value > max) max = s.value
            if (!moving) break
        }
        assertEquals(100f, s.value, 0.001f)
        assertTrue("soft overshoot ${max - 100f} must be ≤ 1%", max - 100f <= 1.0f)
    }

    @Test fun firmSpringNeverOvershoots() {
        // spring.firm (w32, z1.00): critically damped, 0% overshoot.
        val s = Spring.firm(0f, precision = 0.01f)
        s.target = 100f
        var max = Float.NEGATIVE_INFINITY
        var t = 0f
        val dt = 1f / 240f
        while (t < 2f) {
            val moving = s.step(dt)
            t += dt
            if (s.value > max) max = s.value
            if (!moving) break
        }
        assertEquals(100f, s.value, 0.001f)
        assertTrue("firm overshoot must be ~0, was ${max - 100f}", max - 100f <= 0.01f)
    }

    @Test fun springIsFrameRateIndependent() {
        // The same elapsed time split differently must land on the
        // same value: the solution is analytic, not integrated.
        fun valueAfter(dt: Float, steps: Int): Float {
            val s = Spring.snappy(0f, precision = 0.0001f)
            s.target = 100f
            repeat(steps) { s.step(dt) }
            return s.value
        }
        val coarse = valueAfter(1f / 30f, 3)     // 0.1s in 3 steps
        val fine = valueAfter(1f / 240f, 24)     // 0.1s in 24 steps
        val single = valueAfter(0.1f, 1)         // 0.1s in 1 step
        assertEquals(coarse, fine, 0.5f)
        assertEquals(coarse, single, 0.5f)
    }

    @Test fun interruptionCarriesPositionAndVelocity() {
        val s = Spring.soft(0f, precision = 0.05f)
        s.target = 100f
        repeat(12) { s.step(1f / 240f) } // 0.05s of flight toward 100
        val valueAtGrab = s.value
        val velocityAtGrab = s.velocity
        assertTrue("spring must be moving at grab time", velocityAtGrab > 0f)
        // Retarget mid-flight (the pager grab / re-aim): nothing jumps.
        s.target = 0f
        assertEquals(valueAtGrab, s.value, 0.0f)
        assertEquals(velocityAtGrab, s.velocity, 0.0f)
        // One small step later the value has moved continuously —
        // by roughly velocity*dt, never teleporting.
        s.step(1f / 240f)
        val moved = abs(s.value - valueAtGrab)
        assertTrue("one frame must move only a frame's worth ($moved)", moved < velocityAtGrab / 240f + 1f)
        // And it still settles, on the new target.
        runUntilRest(s, 1f / 240f)
        assertEquals(0f, s.value, 0.001f)
    }

    @Test fun pagerSettlesVertically() {
        // v0.11.0: the pager runs on the Y axis — the same settle math
        // read vertically, with a page height in place of the width:
        // dragged down past half a page → previous month, dragged up
        // past half → next month, and flicks project the same way.
        val h = 768
        assertEquals(1, PagerLogic.settleShift(500f, 0f, h))
        assertEquals(-1, PagerLogic.settleShift(-500f, 0f, h))
        assertEquals(0, PagerLogic.settleShift(300f, 0f, h))
        assertEquals(-1, PagerLogic.settleShift(-100f, -3000f, h)) // flick up
        assertEquals(1, PagerLogic.settleShift(100f, 3000f, h))    // flick down
    }

    @Test fun pagerSettlesByPositionAlone() {
        val w = 1000
        assertEquals(0, PagerLogic.settleShift(0f, 0f, w))
        assertEquals(0, PagerLogic.settleShift(400f, 0f, w))   // 40%: stay
        assertEquals(1, PagerLogic.settleShift(600f, 0f, w))   // 60%: previous month
        assertEquals(-1, PagerLogic.settleShift(-600f, 0f, w)) // 60% the other way: next month
        assertEquals(0, PagerLogic.settleShift(-400f, 0f, w))
        // Exactly half does not switch ("半分を超えたら").
        assertEquals(0, PagerLogic.settleShift(500f, 0f, w))
        assertEquals(0, PagerLogic.settleShift(-500f, 0f, w))
    }

    @Test fun pagerSettlesWithVelocity() {
        val w = 1000
        // A flick carries a short drag over the line.
        assertEquals(1, PagerLogic.settleShift(200f, 3000f, w))  // 0.2w + 0.66w projected
        assertEquals(-1, PagerLogic.settleShift(-200f, -3000f, w))
        // A strong opposing flick cancels a long drag.
        assertEquals(0, PagerLogic.settleShift(800f, -3000f, w)) // 0.8w − 0.66w projected
        assertEquals(0, PagerLogic.settleShift(-800f, 3000f, w))
        // Degenerate width never moves.
        assertEquals(0, PagerLogic.settleShift(600f, 3000f, 0))
    }

    @Test fun exitTokenIsPointSevenOfEnter() {
        assertEquals(175L, MotionTokens.exitOf(MotionTokens.BASE_MS))
        assertEquals(105L, MotionTokens.exitOf(MotionTokens.FAST_MS))
        assertFalse(MotionTokens.exitOf(MotionTokens.BASE_MS) == MotionTokens.BASE_MS)
    }
}
