package com.taigashinohara.yoteinokotae

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileOutputStream
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/** The first-run flow against its page map (docs/ONBOARDING.md). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class OnboardingTest {

    companion object {
        fun prefs(): SharedPreferences =
            RuntimeEnvironment.getApplication().getSharedPreferences("yotei_prefs", Context.MODE_PRIVATE)

        /** For tests about the calendar itself. */
        fun markDone() {
            prefs().edit().putInt(MainActivity.PREF_ONBOARDING_VERSION, OnboardingFlow.VERSION).commit()
        }
    }

    private val day = LocalDate.of(2026, 12, 15)

    @Before fun pinTheDay() {
        val zone = ZoneId.systemDefault()
        MainActivity.wallClock = Clock.fixed(LocalDateTime.of(2026, 12, 15, 14, 0).atZone(zone).toInstant(), zone)
    }

    @After fun restoreTheClock() { MainActivity.wallClock = Clock.systemDefaultZone() }

    // ---------- Helpers ----------

    private fun settle(ms: Long = 900) = shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS)

    private fun launch(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).setup().get().also { settle(1500) }

    private fun views(root: View): Sequence<View> = sequence {
        if (root.visibility != View.VISIBLE) return@sequence
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }

    private fun MainActivity.views() = views(window.decorView)
    private fun MainActivity.flow() = views().filterIsInstance<OnboardingView>().firstOrNull()
    private fun MainActivity.page() = flow()?.state?.page
    private fun MainActivity.button(label: String) =
        views().filterIsInstance<Button>().firstOrNull { it.text.toString() == label }

    private fun MainActivity.press(label: String) {
        val b = button(label)
        assertNotNull("button $label on ${page()}", b)
        b!!.performClick()
        settle()
    }

    private fun MainActivity.answer(choice: OnboardingChoice) {
        button(choice.label)!!.performClick()
        settle(OnboardingFlow.LINGER_MS + 900)
    }

    private fun MainActivity.pick(d: LocalDate) {
        window.decorView.findViewWithTag<View>("try_$d")!!.performClick()
        settle(OnboardingFlow.LINGER_MS + 900)
    }

    private fun MainActivity.goTo(target: OnboardingPage, choice: OnboardingChoice = OnboardingChoice.READ) {
        while (page() != target) when (page()) {
            OnboardingPage.CHOICE -> answer(choice)
            OnboardingPage.TRY_DAY -> pick(LocalDate.of(2026, 12, 25))
            else -> press("次へ")
        }
    }

    // ---------- The page map ----------

    @Test fun threeStepsExactlyAndTheAnswerLeadsTheValues() {
        for (c in listOf(null) + OnboardingChoice.entries) {
            val p = OnboardingFlow.pages(c)
            assertEquals(12, p.size)
            assertEquals(OnboardingPage.entries.toSet(), p.toSet())
            assertEquals(listOf(1, 2, 3), p.mapNotNull { it.step })
        }
        assertEquals(OnboardingPage.VALUE_READ, OnboardingFlow.pages(OnboardingChoice.READ)[4])
        assertEquals(OnboardingPage.VALUE_FREE, OnboardingFlow.pages(OnboardingChoice.FREE)[4])
    }

    @Test fun questionsCannotBePassedWithoutAnAnswer() {
        assertNull(OnboardingFlow.next(OnboardingState(OnboardingPage.CHOICE)))
        assertNull(OnboardingFlow.next(OnboardingState(OnboardingPage.TRY_DAY)))
        assertNull(OnboardingFlow.next(OnboardingState(OnboardingPage.START)))
    }

    @Test fun noPagePromisesAResult() {
        for (c in OnboardingChoice.entries) for (p in OnboardingPage.entries) {
            val copy = OnboardingFlow.copy(OnboardingState(p, c, day))
            for (word in listOf("必ず", "絶対", "誰でも", "だれでも")) {
                assertFalse("$p: $word", (copy.heading + copy.note.orEmpty()).contains(word))
            }
        }
    }

    @Test fun praiseNeverRepeatsItself() {
        for (c in OnboardingChoice.entries) {
            val first = OnboardingFlow.praiseForChoice(c, null)
            assertNotEquals(first, OnboardingFlow.praiseForChoice(c, first))
        }
        val first = OnboardingFlow.praiseForDay(day, null)
        assertNotEquals(first, OnboardingFlow.praiseForDay(day, first))
    }

    @Test fun litDotMovesOnEveryPageInsideFive() {
        val seen = (0 until 12).map { it - DotWindow.start(it.toFloat(), 12) to DotWindow.start(it.toFloat(), 12) }
        assertEquals(12, seen.toSet().size)
        assertTrue(seen.all { it.first in 0f..4f })
        assertEquals(4f, seen.last().first)
        assertEquals(3, DotWindow.size(3))
    }

    // ---------- The flow on screen ----------

    @Test fun firstLaunchRunsFromTheHookToTheFirstEvent() {
        val a = launch()
        assertEquals(OnboardingPage.HOOK, a.page())
        a.press("次へ")
        assertEquals(OnboardingPage.CHOICE, a.page())
        assertNull("a question has no next button", a.button("次へ"))

        // The reply comes on this page; the next one only after a pause.
        a.button(OnboardingChoice.FREE.label)!!.performClick()
        settle(300)
        assertEquals(OnboardingPage.CHOICE, a.page())
        assertTrue(a.window.decorView.findViewWithTag<TextView>("onboarding_reply").text.isNotEmpty())
        settle(OnboardingFlow.LINGER_MS)
        assertEquals(OnboardingPage.MATCH, a.page())

        a.goTo(OnboardingPage.START, OnboardingChoice.FREE)
        assertEquals("12月25日に、\n最初の1件を", a.window.decorView.findViewWithTag<TextView>("onboarding_heading").text.toString())
        assertEquals(0, prefs().getInt(MainActivity.PREF_ONBOARDING_VERSION, 0))
        a.press("最初の予定を入れる")

        // Lands in the real form, on the day that was pressed.
        assertNull(a.flow())
        assertEquals(1, prefs().getInt(MainActivity.PREF_ONBOARDING_VERSION, 0))
        assertFalse(prefs().getBoolean("first_event_saved", false))
        a.views().filterIsInstance<EditText>().first().setText("歯医者")
        a.press("保存する")
        assertEquals(LocalDate.of(2026, 12, 25), a.core.all().single().date)
        assertTrue(prefs().getBoolean("first_event_saved", false))
        assertTrue(ShadowToast.getTextOfLatestToast().contains("最初の1件"))
    }

    @Test fun aSecondPressDuringThePauseMovesOnceOnly() {
        val a = launch()
        a.press("次へ")
        val b = a.button(OnboardingChoice.READ.label)!!
        b.performClick()
        b.performClick()
        settle(OnboardingFlow.LINGER_MS * 3)
        assertEquals(OnboardingPage.MATCH, a.page())
    }

    @Test fun flickMovesPagesButNotPastAQuestion() {
        val a = launch()
        fun flick(fromX: Float, toX: Float) {
            val v = a.flow()!!
            val t = android.os.SystemClock.uptimeMillis()
            fun send(action: Int, x: Float, dt: Long) =
                MotionEvent.obtain(t, t + dt, action, x, 600f, 0).let { v.dispatchTouchEvent(it); it.recycle() }
            send(MotionEvent.ACTION_DOWN, fromX, 0)
            for (i in 1..4) send(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / 5f, i * 12L)
            send(MotionEvent.ACTION_UP, toX, 60)
            settle()
        }
        flick(600f, 100f)
        assertEquals(OnboardingPage.CHOICE, a.page())
        flick(600f, 100f)
        assertEquals(OnboardingPage.CHOICE, a.page())
        flick(100f, 600f)
        assertEquals(OnboardingPage.HOOK, a.page())
    }

    @Test fun skipAndTryLaterBothLandOnTheEmptyMonthForGood() {
        val a = launch()
        a.press("スキップ")
        assertNotNull(a.window.decorView.findViewWithTag<View>("month_grid"))
        assertNull(launch().flow())

        prefs().edit().clear().commit()
        val b = launch()
        b.goTo(OnboardingPage.TRY_DAY)
        b.press("あとで試す")
        assertNull(b.flow())
        assertTrue(b.views().filterIsInstance<TextView>().any { it.text.startsWith("＋ボタンから最初の予定") })
        assertFalse(prefs().getBoolean("first_event_saved", false))
        assertNull(launch().flow())
    }

    @Test fun backWalksThePagesThenLeavesWithoutFinishing() {
        val a = launch()
        a.goTo(OnboardingPage.IDENTITY)
        @Suppress("DEPRECATION") a.onBackPressed()
        assertEquals(OnboardingPage.MATCH, a.page())
        repeat(2) { @Suppress("DEPRECATION") a.onBackPressed() }
        assertEquals(OnboardingPage.HOOK, a.page())
        assertFalse(a.isFinishing)
        @Suppress("DEPRECATION") a.onBackPressed()
        assertTrue(a.isFinishing)
        assertEquals(0, prefs().getInt(MainActivity.PREF_ONBOARDING_VERSION, 0))
    }

    @Test fun someoneWithEventsNeverSeesItUnasked() {
        CalendarCore(JsonEventStore(File(RuntimeEnvironment.getApplication().filesDir, "events.json")))
            .create("会議", day, 600, 660, Owner.SELF)
        val a = launch()
        assertNull(a.flow())
        assertEquals(1, prefs().getInt(MainActivity.PREF_ONBOARDING_VERSION, 0))

        // Settings can open it, and Back returns to settings.
        a.views().first { it.contentDescription == "設定" && it.isClickable }.performClick()
        settle()
        a.views().first { it.isClickable && it is ViewGroup && views(it).any { t -> (t as? TextView)?.text == "使い方を見る" } }
            .performClick()
        settle()
        assertEquals(OnboardingPage.HOOK, a.page())
        a.press("スキップ")
        assertTrue(a.views().filterIsInstance<TextView>().any { it.text == "設定" })
    }

    @Test fun widgetLandingIsNotInterrupted() {
        val i = Intent(RuntimeEnvironment.getApplication(), MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_ADD, true)
        val a = Robolectric.buildActivity(MainActivity::class.java, i).setup().get()
        settle()
        assertNull(a.flow())
        assertNotNull(a.button("保存する"))
    }

    @Test fun rebuildKeepsThePageAndTheAnswers() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        settle()
        c.get().goTo(OnboardingPage.OUTLOOK, OnboardingChoice.FREE)
        val before = c.get().flow()!!.state
        val out = Bundle()
        c.saveInstanceState(out).pause().stop().destroy()
        val again = Robolectric.buildActivity(MainActivity::class.java).setup(out).get()
        settle()
        assertEquals(before, again.flow()!!.state)
    }

    // ---------- Fit and pictures ----------

    /** Every word is shown whole and the button stays on the screen. */
    private fun assertFits(a: MainActivity) {
        val decor = a.window.decorView
        for (v in a.views().filterIsInstance<TextView>()) {
            val l = v.layout ?: continue
            for (i in 0 until l.lineCount) {
                assertEquals("${a.page()} ${v.text}", 0, l.getEllipsisCount(i))
                assertTrue("${a.page()} ${v.text} wide", l.getLineWidth(i) <= v.width - v.totalPaddingLeft - v.totalPaddingRight + 1)
            }
            assertTrue("${a.page()} ${v.text} tall", l.height <= v.height)
            val at = IntArray(2).also { v.getLocationInWindow(it) }
            assertTrue("${a.page()} ${v.text} right", at[0] >= 0 && at[0] + v.width <= decor.width)
        }
        for (label in listOf("次へ", "最初の予定を入れる", "あとで試す", "スキップ")) {
            val b = a.button(label) ?: continue
            val at = IntArray(2).also { b.getLocationInWindow(it) }
            assertTrue("${a.page()} $label bottom", at[1] + b.height <= decor.height)
        }
    }

    /** YOTEI_ONBOARDING_PICTURES=1 writes app/build/onboarding/ for a
     * look by eye; the suite itself only checks the fit. */
    private fun picture(v: View, name: String) {
        if (System.getenv("YOTEI_ONBOARDING_PICTURES") != "1") return
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        val dir = File("build/onboarding").apply { mkdirs() }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun walk(prefix: String, choice: OnboardingChoice) {
        val a = launch()
        for ((i, p) in OnboardingFlow.pages(choice).withIndex()) {
            a.goTo(p, choice)
            assertFits(a)
            val v = a.window.decorView
            picture(v, "$prefix-%02d".format(i + 1))
            // The reply, caught during the pause.
            val asked = when (p) {
                OnboardingPage.CHOICE -> a.button(choice.label)
                OnboardingPage.TRY_DAY -> v.findViewWithTag<View>("try_2026-12-25")
                else -> null
            } ?: continue
            asked.performClick()
            settle(600)
            assertFits(a)
            picture(v, "$prefix-%02d-reply".format(i + 1))
            settle(OnboardingFlow.LINGER_MS + 900)
        }
    }

    @Test fun fitsLight() = walk("light", OnboardingChoice.READ)

    @Test @Config(sdk = [35], qualifiers = "w360dp-h800dp-night-xhdpi")
    fun fitsDark() = walk("dark", OnboardingChoice.FREE)

    @Test @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi", fontScale = 1.3f)
    fun fitsShortScreenWithLargeText() = walk("short13", OnboardingChoice.READ)

    @Test @Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi", fontScale = 2.0f)
    fun fitsSmallestScreenWithLargestText() = walk("small20", OnboardingChoice.UNSURE)

    @Test @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xhdpi")
    fun fitsOnItsSide() {
        walk("land", OnboardingChoice.READ)
        // On its side nothing needs scrolling at the ordinary text size.
        val a = launch()
        for (p in OnboardingFlow.pages(OnboardingChoice.READ)) {
            a.goTo(p, OnboardingChoice.READ)
            assertFalse("$p scrolls", a.views().filterIsInstance<android.widget.ScrollView>().any { it.canScrollVertically(1) })
        }
    }
}
