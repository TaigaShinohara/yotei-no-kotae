package com.taigashinohara.yoteinokotae

import android.os.Bundle
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.time.LocalDate
import java.time.YearMonth
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
class MainActivityTest {

    @org.junit.Before fun pastTheFirstRunPages() = OnboardingTest.markDone()

    private fun launch(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun findByTag(root: View, tag: String): View? {
        if (root.tag == tag) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findByTag(root.getChildAt(i), tag)?.let { return it }
        }
        return null
    }

    private fun allText(root: View, out: MutableList<String>) {
        if (root is TextView) root.text?.toString()?.let { out.add(it) }
        if (root is ViewGroup) for (i in 0 until root.childCount) allText(root.getChildAt(i), out)
    }

    private fun findButtonByText(root: View, label: String): Button? {
        if (root is Button && root.text?.toString() == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findButtonByText(root.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    /** The calendar view whose tab is marked as the current one. */
    private fun selectedTab(root: View): String? {
        if (root is Button && root.isSelected) return root.text.toString()
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) selectedTab(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun findFirstEditText(root: View): EditText? {
        if (root is EditText) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findFirstEditText(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    @After fun restoreTheClock() {
        MainActivity.wallClock = java.time.Clock.systemDefaultZone()
    }

    @Test fun homeShowsGridAndEmptyTimeline() {
        val activity = launch()
        val decor = activity.window.decorView
        assertNotNull(findByTag(decor, "month_grid"))
        val texts = mutableListOf<String>()
        allText(decor, texts)
        assertTrue(texts.any { it.contains("予定なし") })
    }

    @Test fun createdEventAppearsInCellAndTimeline() {
        val activity = launch()
        val today = LocalDate.now()
        activity.core.create("クリニック", today, 12 * 60, 13 * 60)
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        val texts = mutableListOf<String>()
        allText(decor, texts)
        // Name appears twice: on its strip in the month and in the day.
        assertTrue(texts.count { it == "クリニック" } >= 2)
        assertNotNull(findByTag(decor, "cell_$today"))
    }

    @Test fun detailScreenShowsEvent() {
        val activity = launch()
        val e = activity.core.create("乗馬レッスン", LocalDate.now(), 10 * 60, 11 * 60)
        activity.showDetail(e.id)
        shadowOf(Looper.getMainLooper()).idle()
        val texts = mutableListOf<String>()
        allText(activity.window.decorView, texts)
        assertTrue(texts.any { it == "乗馬レッスン" })
    }

    @Test fun weekViewRendersSevenDays() {
        // BASIC2-16: the week view is reachable and renders its header.
        val activity = launch()
        activity.showWeek(LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("週", selectedTab(activity.window.decorView))
    }

    @Test fun darkModeHomeRenders() {
        // BASIC2-10: with the device in dark mode the home still builds
        // (palette getters resolve the dark variants without crashing).
        org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        val activity = launch()
        assertNotNull(findByTag(activity.window.decorView, "month_grid"))
    }

    // ----- v0.10.0 transitions review (TRANS-01/02/03/06) -----

    @Suppress("DEPRECATION")
    @Test fun backFromDetailReturnsHome() {
        // TRANS-01: the system Back key walks the in-app back path
        // instead of finishing the activity from every screen.
        val activity = launch()
        val e = activity.core.create("乗馬レッスン", LocalDate.now(), 10 * 60, 11 * 60)
        activity.showDetail(e.id)
        shadowOf(Looper.getMainLooper()).idle()
        activity.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(findByTag(activity.window.decorView, "month_grid"))
    }

    @Suppress("DEPRECATION")
    @Test fun backFromEditorReturnsToTheDetailItCameFrom() {
        // TRANS-01: detail → editor → Back lands back on the detail.
        val activity = launch()
        val e = activity.core.create("編集する予定", LocalDate.now(), 10 * 60, 11 * 60)
        activity.showDetail(e.id)
        activity.showEditor(e, e.date)
        shadowOf(Looper.getMainLooper()).idle()
        activity.onBackPressed() // untouched form: not dirty, no dialog
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(findByTag(activity.window.decorView, "detail_title"))
    }

    @Test fun undoTimerNeverStealsTheCurrentScreen() {
        // TRANS-02: delete an event, leave home, and let far more
        // than the 30s undo window pass — the screen the user is on
        // must still be there afterwards (the old timer force-showed
        // home from anywhere, discarding in-progress edits).
        val activity = launch()
        val e = activity.core.create("消す予定", LocalDate.now(), 10 * 60, 11 * 60)
        activity.showDetail(e.id)
        shadowOf(Looper.getMainLooper()).idle()
        val deleteBtn = findButtonByText(activity.window.decorView, "削除")
        assertNotNull(deleteBtn)
        deleteBtn!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        // Home with the undo bar is showing; move to the week view.
        activity.showWeek(LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(60, TimeUnit.SECONDS)
        assertEquals("the week view must survive the undo window",
            "週", selectedTab(activity.window.decorView))
        assertNull("home must not be force-shown by the undo timer",
            findByTag(activity.window.decorView, "month_grid"))
    }

    @Test fun dayTapKeepsTheGridInstance() {
        // TRANS-06: a day tap updates the selection marks in place —
        // the grid (and any TalkBack focus inside it) is not rebuilt.
        val activity = launch()
        val decor = activity.window.decorView
        val gridBefore = findByTag(decor, "month_grid")
        assertNotNull(gridBefore)
        val today = LocalDate.now()
        val target = if (today.dayOfMonth <= 25) today.plusDays(3) else today.minusDays(3)
        val cell = findByTag(decor, "cell_$target")
        assertNotNull(cell)
        cell!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the grid must not be rebuilt on a day tap",
            gridBefore === findByTag(decor, "month_grid"))
        assertNotNull("the tapped cell carries the selection underline",
            cell.findViewWithTag<View>("selection_underline"))
    }

    @Test fun recreationRestoresTheWeekScreen() {
        // TRANS-03: process-death style save/restore rebuilds the
        // screen the user was on, not today's home.
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        controller.get().showWeek(LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        val bundle = Bundle()
        controller.saveInstanceState(bundle)
        controller.pause().stop().destroy()
        val restored = Robolectric.buildActivity(MainActivity::class.java)
            .create(bundle).start().restoreInstanceState(bundle).resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("the week screen must be restored",
            "週", selectedTab(restored.window.decorView))
    }

    // ----- v0.11.0 device feedback: cell name width + vertical pager -----

    private fun allByTag(root: View, tag: String, out: MutableList<View>) {
        if (root.tag == tag) out.add(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) allByTag(root.getChildAt(i), tag, out)
    }

    /** The centre page's grid (the pager holds three, one per month). */
    private fun centreGrid(decor: View): View {
        val grids = mutableListOf<View>()
        allByTag(decor, "month_grid", grids)
        assertEquals(3, grids.size)
        return grids[1]
    }

    private fun ensureLaidOut(decor: View) {
        if (decor.width > 0) return
        val w = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
        val h = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        decor.measure(w, h)
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
    }

    /** The names shown in a cell, each on its own strip. */
    private fun nameViews(cell: View): List<TextView> {
        val out = mutableListOf<TextView>()
        fun walk(v: View) {
            if (v is TextView && v.tag == "name_band") out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(cell)
        return out
    }

    @Test fun cellNamesShowMoreCharacters() {
        // v0.11.0 (device feedback: too few characters were readable):
        // at the unchanged 10dp size and two-line rule, an 8-character
        // name now fits whole (4 + 4) where the old layout managed
        // roughly 3 + 3 before the ellipsis, and a 4-character first
        // event leaves its line to a second event.
        val zone = java.time.ZoneId.systemDefault()
        MainActivity.wallClock = java.time.Clock.fixed(
            LocalDate.of(2026, 12, 15).atTime(14, 0).atZone(zone).toInstant(), zone)
        val activity = launch()
        val day = LocalDate.now(MainActivity.wallClock).plusDays(1)
        activity.core.create("あいうえおかきく", day, 9 * 60, 10 * 60, Owner.SELF)
        val day2 = day.plusDays(1)
        activity.core.create("れい送り", day2, 8 * 60, 8 * 60 + 20, Owner.COUPLE)
        activity.core.create("クリニック", day2, 12 * 60, 13 * 60, Owner.SELF)
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        ensureLaidOut(decor)
        val grid = centreGrid(decor)

        val cell = findByTag(grid, "cell_$day") as ViewGroup
        val names = nameViews(cell)
        assertEquals(1, names.size)
        val layout = names[0].layout
        assertNotNull(layout)
        assertEquals("the 8-char name wraps to exactly 2 lines", 2, layout.lineCount)
        assertEquals("no character is ellipsized away", 0, layout.getEllipsisCount(1))
        assertTrue(
            "at least 4 name characters ride the first line",
            layout.getLineEnd(0) >= 4
        )

        val cell2 = findByTag(grid, "cell_$day2") as ViewGroup
        val names2 = nameViews(cell2)
        assertEquals("4-char first event + second event both show", 2, names2.size)
        assertEquals(1, names2[0].layout.lineCount)
    }

    @Test fun everyShownNameFitsInsideItsCell() {
        // Whatever the day holds, a name is never cut by the cell's
        // lower edge, and shown names + "+N" add up to the day's count.
        val zone = java.time.ZoneId.systemDefault()
        MainActivity.wallClock = java.time.Clock.fixed(
            LocalDate.of(2026, 5, 13).atTime(14, 0).atZone(zone).toInstant(), zone)
        val activity = launch()
        val core = activity.core
        core.create("長い旅行の名前", LocalDate.of(2026, 5, 1), null, null, endDate = LocalDate.of(2026, 5, 6))
        core.create("ふたりの連休", LocalDate.of(2026, 5, 4), null, null, Owner.COUPLE, endDate = LocalDate.of(2026, 5, 5))
        for (d in 4..8) for (i in 1..3) {
            core.create("打ち合わせの予定$i", LocalDate.of(2026, 5, d), 9 * 60 + i, 10 * 60 + i)
        }
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        ensureLaidOut(decor)
        val grid = centreGrid(decor)
        for (d in 1..31) {
            val day = LocalDate.of(2026, 5, d)
            val cell = findByTag(grid, "cell_$day") as ViewGroup
            val names = nameViews(cell)
            for (n in names) assertTrue("$day: ${n.text} ends at ${n.bottom} of ${cell.height}", n.bottom <= cell.height)
            val more = (cell.findViewWithTag<TextView>("more_count")?.text?.toString() ?: "+0").drop(1).toInt()
            val events = core.eventsOn(day)
            val strips = events.size - names.size - more
            assertTrue("$day: ${names.size} names, +$more of ${events.size}",
                strips in 0..events.count { it.isMultiDay } && names.size + strips <= 2)
            val lines = restLines(cell)
            assertTrue("$day: ${lines.size} lines for +$more", lines.size <= more)
            for (l in lines) assertTrue("$day: line ends at ${l.bottom} of ${cell.height}", l.bottom <= cell.height)
        }
    }

    private fun restLines(cell: ViewGroup): List<View> =
        (0 until cell.childCount).map { cell.getChildAt(it) }.filter { it.tag == "rest_line" }

    private fun assertBusyDaysLookHeavier() {
        val activity = launch()
        val day = LocalDate.now(MainActivity.wallClock).withDayOfMonth(10)
        val counts = listOf(2, 3, 7)
        counts.forEachIndexed { i, n ->
            for (k in 0 until n) activity.core.create(
                if (k == 0) "定例ミーティング" else "予定$k", day.plusDays(i.toLong()), 540 + k * 60, 600 + k * 60
            )
        }
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        val decor = activity.window.decorView
        ensureLaidOut(decor)
        val grid = centreGrid(decor)
        val lines = counts.indices.map { restLines(findByTag(grid, "cell_${day.plusDays(it.toLong())}") as ViewGroup).size }
        assertTrue("lines for 2, 3, 7 events: $lines", lines[1] >= 1 && lines[2] >= lines[1] + 2)
    }

    @Test fun busyDaysLookHeavierThanLightOnes() = assertBusyDaysLookHeavier()

    @Test @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun busyDaysLookHeavierOnALowScreen() = assertBusyDaysLookHeavier()

    @Suppress("DEPRECATION")
    @Test fun viewTabsReplaceEachOtherAndBackReturnsToTheMonth() {
        val activity = launch()
        val decor = activity.window.decorView
        for (label in listOf("週", "リスト", "年", "週")) {
            findButtonByText(decor, label)!!.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(label, selectedTab(decor))
        }
        activity.onBackPressed()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("月", selectedTab(decor))
    }

    @Test fun verticalDragPagesTheMonthAndHorizontalDragDoesNot() {
        // v0.11.0: the month pager runs vertically. A horizontal drag
        // on the grid must not move the track; a vertical drag follows
        // the finger 1:1 and, past half a page, the header title
        // previews the incoming month (TRANS-10, on the Y axis).
        val activity = launch()
        val decor = activity.window.decorView
        ensureLaidOut(decor)
        val grid = centreGrid(decor)
        val track = grid.parent.parent as View // grid -> page -> track
        val clip = track.parent as View
        val restY = track.translationY
        assertTrue(restY < 0f)
        fun event(action: Int, x: Float, y: Float, t: Long) =
            MotionEvent.obtain(0L, t, action, x, y, 0)
        // Horizontal drag: no paging.
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 400f, 0))
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 320f, 400f, 10))
        assertEquals(restY, track.translationY)
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_UP, 320f, 400f, 20))
        // Vertical drag up, past half a page: the track follows the
        // finger and the title previews the next month.
        val pageH = -restY
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_DOWN, 100f, 600f, 30))
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 100f, 560f, 40))
        clip.dispatchTouchEvent(event(MotionEvent.ACTION_MOVE, 100f, 600f - pageH * 0.65f, 50))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(restY - pageH * 0.65f, track.translationY, 1f)
        val next = YearMonth.now().plusMonths(1)
        val texts = mutableListOf<String>()
        allText(decor, texts)
        assertTrue("the title previews the next month", texts.any { it == "${next.monthValue}月" })
    }

    private fun byLabel(root: View, label: String): View? {
        if (root.contentDescription?.toString() == label) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) byLabel(root.getChildAt(i), label)?.let { return it }
        return null
    }

    @Test fun theDayBelowFollowsTheMonthAbove() {
        val zone = java.time.ZoneId.systemDefault()
        MainActivity.wallClock = java.time.Clock.fixed(
            LocalDate.of(2026, 12, 15).atTime(14, 0).atZone(zone).toInstant(), zone)
        val activity = launch()
        val decor = activity.window.decorView
        fun settle() = repeat(150) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(16)) }
        fun title() = (findByTag(decor, "timeline_title") as TextView).text.toString()
        fun marked(day: String) = (findByTag(centreGrid(decor), "cell_$day") as ViewGroup)
            .findViewWithTag<View>("selection_underline") != null
        ensureLaidOut(decor)
        assertTrue(title(), title().startsWith("12月15日"))

        // Another month opens on its first day, marked in the grid.
        byLabel(decor, "次の月")!!.performClick(); settle(); ensureLaidOut(decor)
        assertTrue(title(), title().startsWith("2027年1月1日"))
        assertTrue(marked("2027-01-01"))
        // "+" adds to the month being looked at.
        byLabel(decor, "予定を追加")!!.performClick(); settle()
        val texts = mutableListOf<String>()
        allText(decor, texts)
        assertTrue("$texts", texts.any { it.startsWith("2027年1月1日") })
        activity.showHome(); settle(); ensureLaidOut(decor)

        // The current month opens on today.
        byLabel(decor, "前の月")!!.performClick(); settle(); ensureLaidOut(decor)
        assertTrue(title(), title().startsWith("12月15日"))

        // A day tapped at the month's edge stays the picked day.
        findByTag(centreGrid(decor), "cell_2027-01-02")!!.performClick(); settle(); ensureLaidOut(decor)
        assertTrue(title(), title().startsWith("2027年1月2日"))

        // From the year view as well.
        activity.showYear(2027); settle()
        byLabel(decor, "3月を開く")!!.performClick(); settle(); ensureLaidOut(decor)
        assertTrue(title(), title().startsWith("2027年3月1日"))
    }

    @Test fun recreationRestoresTheEditorDraft() {
        // TRANS-03: text typed into the editor survives a recreation.
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        activity.showEditor(null, LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        val titleInput = findFirstEditText(activity.window.decorView)
        assertNotNull(titleInput)
        titleInput!!.setText("書きかけの予定")
        val bundle = Bundle()
        controller.saveInstanceState(bundle)
        controller.pause().stop().destroy()
        val restored = Robolectric.buildActivity(MainActivity::class.java)
            .create(bundle).start().restoreInstanceState(bundle).resume().visible().get()
        shadowOf(Looper.getMainLooper()).idle()
        val restoredInput = findFirstEditText(restored.window.decorView)
        assertNotNull(restoredInput)
        assertEquals("書きかけの予定", restoredInput!!.text.toString())
    }

    // ----- v0.12.0 gap work (GAP-01/02/09) -----

    @Test fun agendaViewRendersDayList() {
        // GAP-01: the agenda lists days continuously, events included.
        val activity = launch()
        activity.core.create("リストの予定", LocalDate.now().plusDays(3), 10 * 60, 11 * 60)
        activity.showAgenda(LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        val texts = mutableListOf<String>()
        allText(activity.window.decorView, texts)
        assertEquals("リスト", selectedTab(activity.window.decorView))
        assertTrue(texts.any { it.contains("リストの予定") })
    }

    @Test fun yearViewRendersTwelveMonths() {
        // GAP-02: the year view renders its heading and month labels.
        val activity = launch()
        activity.showYear(LocalDate.now().year)
        shadowOf(Looper.getMainLooper()).idle()
        val texts = mutableListOf<String>()
        allText(activity.window.decorView, texts)
        assertTrue(texts.any { it == "${LocalDate.now().year}年" })
        assertTrue(texts.any { it == "1月" })
        assertTrue(texts.any { it == "12月" })
    }

    @Test fun occurrenceDeleteFromDetailRemovesOnlyThatDay() {
        // GAP-09: the detail of one occurrence offers "この回だけ削除";
        // confirming removes that day and keeps the series.
        val activity = launch()
        val today = LocalDate.now()
        val series = activity.core.create("毎週定例", today, 10 * 60, 11 * 60, repeat = Repeat.WEEKLY)
        val second = today.plusDays(7)
        activity.showDetail(series.id, second)
        shadowOf(Looper.getMainLooper()).idle()
        val btn = findButtonByText(activity.window.decorView, "この回だけ削除")
        assertNotNull(btn)
        btn!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(activity.core.eventsOn(second).isEmpty())
        assertEquals(1, activity.core.eventsOn(today).size)
        assertNotNull(activity.core.get(series.id))
    }
}
