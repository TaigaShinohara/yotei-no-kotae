package com.taigashinohara.yoteinokotae

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import java.io.File
import java.io.FileOutputStream
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Screenshot tests for the main screens (Robolectric + Roborazzi) — the
 * no-emulator pre-delivery standard. Coverage: month home (launch screen,
 * seeded events so cell names and the timeline are visible) and detail.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class MainActivityScreenshotTest {

    @Before fun pastTheFirstRunPages() = OnboardingTest.markDone()

    private val picturedDay: LocalDate = LocalDate.of(2026, 12, 15)

    /** Goldens show 2026-12-15, 14:00. A new event that day starts at
     *  15:00, so the editor picture does not follow the clock. */
    @Before fun pinTheDayThePicturesWereTaken() {
        val zone = ZoneId.systemDefault()
        MainActivity.wallClock = Clock.fixed(
            LocalDateTime.of(2026, 12, 15, 14, 0).atZone(zone).toInstant(),
            zone
        )
    }

    @After fun restoreTheClock() {
        MainActivity.wallClock = Clock.systemDefaultZone()
    }

    /**
     * Golden capture/compare (same approach as tenki-no-kotae's
     * ScreenshotSupport): the golden lives in src/test/roborazzi; when it
     * is missing, or -Dyotei.record.golden=true is set, the current render
     * becomes the golden. Otherwise pixels are compared with a small
     * tolerance for font-rendering wobble.
     */
    private fun capture(view: View, name: String) {
        if (view.width == 0 || view.height == 0) {
            val w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            val h = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
            view.measure(w, h)
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        }
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val golden = File("src/test/roborazzi/$name.png")
        if (!golden.exists() || System.getProperty("yotei.record.golden") == "true" ||
            System.getenv("YOTEI_RECORD_GOLDEN") == "1"
        ) {
            golden.parentFile?.mkdirs()
            FileOutputStream(golden).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return
        }
        val expected = BitmapFactory.decodeFile(golden.absolutePath)
        assertEquals("golden width", expected.width, bitmap.width)
        assertEquals("golden height", expected.height, bitmap.height)
        val w = bitmap.width
        val h = bitmap.height
        val actualPx = IntArray(w * h)
        val expectedPx = IntArray(w * h)
        bitmap.getPixels(actualPx, 0, w, 0, 0, w, h)
        expected.getPixels(expectedPx, 0, w, 0, 0, w, h)
        var diff = 0
        for (i in actualPx.indices) {
            val a = actualPx[i]
            val e = expectedPx[i]
            val dr = kotlin.math.abs(android.graphics.Color.red(a) - android.graphics.Color.red(e))
            val dg = kotlin.math.abs(android.graphics.Color.green(a) - android.graphics.Color.green(e))
            val db = kotlin.math.abs(android.graphics.Color.blue(a) - android.graphics.Color.blue(e))
            if (dr > 8 || dg > 8 || db > 8) diff++
        }
        val ratio = diff.toDouble() / actualPx.size
        assertTrue("golden $name differs in ${(ratio * 100).toInt()}% of pixels", ratio < 0.01)
    }

    @Test fun monthHome() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val today = picturedDay
        activity.core.create("クリニック", today, 12 * 60, 13 * 60, Owner.SELF)
        activity.core.create("れい送り", today, 8 * 60, 8 * 60 + 20, Owner.COUPLE)
        activity.core.create("乗馬", today.plusDays(3), 10 * 60, 11 * 60, Owner.SELF)
        activity.core.create("ハローワーク", today.plusDays(3), 14 * 60, 15 * 60, Owner.SELF)
        activity.core.create("買い物", today.plusDays(3), 17 * 60, 18 * 60, Owner.COUPLE)
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        capture(activity.window.decorView, "monthHome")
    }

    @Test fun emptyHome() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        capture(activity.window.decorView, "emptyHome")
    }

    @Test fun editorSimple() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.showEditor(null, picturedDay)
        shadowOf(Looper.getMainLooper()).idle()
        capture(activity.window.decorView, "editorSimple")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-night-xhdpi")
    fun darkHome() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        capture(activity.window.decorView, "darkHome")
    }

    @Test fun detail() {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        val e = activity.core.create("クリニック", picturedDay, 12 * 60, 13 * 60,
            Owner.SELF, location = "大阪の病院", memo = "保険証を持つ")
        activity.showDetail(e.id)
        shadowOf(Looper.getMainLooper()).idle()
        capture(activity.window.decorView, "detail")
    }
}
