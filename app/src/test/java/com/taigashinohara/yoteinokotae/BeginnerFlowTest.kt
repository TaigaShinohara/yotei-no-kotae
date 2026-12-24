package com.taigashinohara.yoteinokotae

import android.app.NotificationManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.time.LocalDate

/**
 * What a first visit has to be able to do: open the calendar, read the
 * empty day, add one event, and leave settings without hitting a wall
 * of file formats. Asserts behaviour, not which view class drew it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BeginnerFlowTest {

    @org.junit.Before fun pastTheFirstRunPages() = OnboardingTest.markDone()

    private fun launch(): MainActivity {
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    private fun allText(root: View, out: MutableList<String>) {
        if (root is TextView && root.visibility == View.VISIBLE) {
            root.text?.toString()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }
        if (root is ViewGroup && root.visibility == View.VISIBLE) {
            for (i in 0 until root.childCount) allText(root.getChildAt(i), out)
        }
    }

    private fun texts(activity: MainActivity): List<String> {
        val out = mutableListOf<String>()
        allText(activity.window.decorView, out)
        return out
    }

    private fun findButton(root: View, label: String): Button? {
        if (root is Button && root.visibility == View.VISIBLE && root.text?.toString() == label) return root
        if (root is ViewGroup && root.visibility == View.VISIBLE) {
            for (i in 0 until root.childCount) findButton(root.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    private fun click(activity: MainActivity, label: String) {
        val b = findButton(activity.window.decorView, label)
        assertNotNull("button $label", b)
        b!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun findByLabel(root: View, label: String): View? {
        if (root.visibility != View.VISIBLE) return null
        if (root.isClickable && root.contentDescription?.toString() == label) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) findByLabel(root.getChildAt(i), label)?.let { return it }
        }
        return null
    }

    /** Presses a control that is an icon and is known by its spoken name. */
    private fun clickIcon(activity: MainActivity, label: String) {
        val v = findByLabel(activity.window.decorView, label)
        assertNotNull("icon $label", v)
        v!!.performClick()
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** One line, and not wider than the row it sits in. */
    private fun assertOneLineInItsRow(activity: MainActivity, label: String) {
        val b = findButton(activity.window.decorView, label)
        assertNotNull(label, b)
        assertEquals("$label stays one line", 1, b!!.lineCount)
        val parent = b.parent as View
        val bLoc = IntArray(2)
        val pLoc = IntArray(2)
        b.getLocationOnScreen(bLoc)
        parent.getLocationOnScreen(pLoc)
        assertTrue(
            "$label right ${bLoc[0] + b.width} past row ${pLoc[0] + parent.width}",
            bLoc[0] + b.width <= pLoc[0] + parent.width + 1
        )
    }

    /** The control is fully inside the window, on one line. */
    private fun assertFullyReadable(activity: MainActivity, label: String) {
        val b = findButton(activity.window.decorView, label)
        assertNotNull(label, b)
        assertEquals("$label stays one line", 1, b!!.lineCount)
        assertFalse(b.text.toString().contains("\n"))
        val loc = IntArray(2)
        b.getLocationOnScreen(loc)
        val decor = activity.window.decorView
        assertTrue(
            "$label left ${loc[0]}",
            loc[0] >= 0
        )
        assertTrue(
            "$label right ${loc[0] + b.width} > ${decor.width}",
            loc[0] + b.width <= decor.width + 1
        )
        assertTrue(
            "$label bottom ${loc[1] + b.height} > ${decor.height}",
            loc[1] + b.height <= decor.height + 1
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun launchDoesNotAskForNotifications() {
        val activity = launch()
        val requested = shadowOf(activity).lastRequestedPermission
        val perms = requested?.requestedPermissions?.toList().orEmpty()
        assertFalse(perms.contains(android.Manifest.permission.POST_NOTIFICATIONS))
        assertTrue(texts(activity).any { it.contains("この日は予定なし") })
        // Moving between months does not depend on knowing the swipe.
        assertNotNull(findByLabel(activity.window.decorView, "前の月"))
        assertNotNull(findByLabel(activity.window.decorView, "次の月"))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
    fun shortScreenKeepsTheEmptyDayOnScreen() {
        val activity = launch()
        val decor = activity.window.decorView
        fun find(v: View): TextView? {
            if (v is TextView && v.text?.toString()?.contains("この日は予定なし") == true) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        val empty = find(decor)
        assertNotNull(empty)
        val loc = IntArray(2)
        empty!!.getLocationOnScreen(loc)
        assertTrue(
            "empty-day line sits at ${loc[1] + empty.height}, window is ${decor.height}",
            loc[1] >= 0 && loc[1] + empty.height <= decor.height
        )
        val add = findByLabel(decor, "予定を追加")
        assertNotNull(add)
        add!!.getLocationOnScreen(loc)
        assertTrue(loc[1] >= 0 && loc[1] + add.height <= decor.height)
        assertTrue(loc[0] + add.width <= decor.width)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w800dp-h360dp-land-xhdpi")
    fun sidewaysMonthStillShowsNames() {
        val activity = launch()
        activity.core.create("歯医者", LocalDate.now(), 10 * 60, 11 * 60)
        activity.showHome()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("once in the month, once in the day", texts(activity).count { it == "歯医者" } >= 2)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun newEventStartsShortAndTimeChipsFit() {
        val activity = launch()
        activity.showEditor(null, LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        val before = texts(activity)
        assertTrue(before.any { it == "予定を入れる" })
        assertTrue(before.any { it.contains("くわしく") })
        assertFalse(before.any { it == "毎年" })
        assertFalse(before.any { it == "繰り返し" })
        assertFullyReadable(activity, "18:00")
        assertFullyReadable(activity, "9:00")
        click(activity, "くわしく（繰り返し・通知・場所）")
        val after = texts(activity)
        assertTrue(after.any { it == "繰り返し" })
        // These sit below the fold; what matters is that the row does not
        // crush the last chip. Scroll them into view is the form's job.
        assertOneLineInItsRow(activity, "毎年")
        assertOneLineInItsRow(activity, "毎月")
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun whoseEventIsOnePressOnTheShortForm() {
        val activity = launch()
        val day = LocalDate.now()
        activity.showEditor(null, day)
        shadowOf(Looper.getMainLooper()).idle()
        fun selected(label: String) = findButton(activity.window.decorView, "● $label")!!.isSelected
        assertTrue(selected("自分"))
        click(activity, "● 2人")
        assertTrue(selected("2人"))
        assertFalse(selected("自分"))
        findField(activity.window.decorView)!!.setText("映画")
        click(activity, "保存する")
        val saved = activity.core.eventsOn(day).single { it.title == "映画" }
        assertEquals(Owner.COUPLE, saved.owner)
        // Opening it again shows the choice, still on the short form.
        activity.showEditor(saved, day)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(selected("2人"))
        assertNotNull(findButton(activity.window.decorView, "くわしく（繰り返し・通知・場所）"))
    }

    private fun darkMarks(activity: MainActivity): Boolean {
        val marks = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
        return activity.window.insetsController!!.systemBarsAppearance and marks != 0
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-notnight-xhdpi")
    fun clockAndBatteryAreReadableOnBothGrounds() {
        val activity = launch()
        assertTrue(darkMarks(activity))
        // A dark-mode flip keeps the activity: the marks follow it.
        val config = android.content.res.Configuration(activity.resources.configuration)
        fun flip(mode: Int) {
            config.uiMode = (config.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            @Suppress("DEPRECATION")
            activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
            activity.onConfigurationChanged(config)
            shadowOf(Looper.getMainLooper()).idle()
        }
        flip(android.content.res.Configuration.UI_MODE_NIGHT_YES)
        assertFalse(darkMarks(activity))
        flip(android.content.res.Configuration.UI_MODE_NIGHT_NO)
        assertTrue(darkMarks(activity))
    }

    private fun openNew(activity: MainActivity, event: CalEvent? = null) {
        activity.showEditor(event, event?.date ?: LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", fontScale = 1.3f)
    fun aUsualReminderKeepsTheFormShort() {
        val activity = launch()
        val plain = "くわしく（繰り返し・通知・場所）"
        val named = "くわしく（繰り返し・通知10分前・場所）"
        val prefs = activity.getSharedPreferences("yotei_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().putInt("default_remind", 10).apply()
        openNew(activity)
        val row = findButton(activity.window.decorView, named)
        assertNotNull(row)
        for (line in 0 until row!!.layout.lineCount) assertEquals(0, row.layout.getEllipsisCount(line))
        // The reminder is on the saved event without having been opened.
        findField(activity.window.decorView)!!.setText("会議")
        click(activity, "保存する")
        val saved = activity.core.eventsOn(LocalDate.now()).single { it.title == "会議" }
        assertEquals(listOf(10), saved.reminders)
        openNew(activity, saved)
        assertNotNull(findButton(activity.window.decorView, named))
        // A reminder that is not the usual one is still shown.
        openNew(activity, saved.copy(reminders = listOf(60)))
        assertNull(findButton(activity.window.decorView, plain))
        assertNull(findButton(activity.window.decorView, named))
        assertTrue(texts(activity).any { it == "1時間前" })
        // The usual calendar keeps the form short too.
        prefs.edit().remove("default_remind").putString("default_calendar", "work").apply()
        activity.calendarBook.upsert(CalDef("work", "仕事", null))
        openNew(activity)
        assertNotNull(findButton(activity.window.decorView, plain))
    }

    private fun findField(root: View): android.widget.EditText? {
        if (root is android.widget.EditText) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) findField(root.getChildAt(i))?.let { return it }
        return null
    }

    private fun assertOwnerChipsReadable(activity: MainActivity) {
        for (label in listOf("● 自分", "● 2人", "● その他")) {
            assertFullyReadable(activity, label)
            assertEquals("$label is cut off", 0, findButton(activity.window.decorView, label)!!.layout.getEllipsisCount(0))
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", fontScale = 1.3f)
    fun largeTextKeepsTimeChipsOnOneLine() {
        val activity = launch()
        activity.showEditor(null, LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        assertFullyReadable(activity, "18:00")
        assertFullyReadable(activity, "9:00")
        assertOwnerChipsReadable(activity)
        val toggle = findButton(activity.window.decorView, "くわしく（繰り返し・通知・場所）")
        assertNotNull(toggle)
        val layout = toggle!!.layout
        assertNotNull(layout)
        for (line in 0 until layout!!.lineCount) {
            assertEquals("くわしく is cut off", 0, layout.getEllipsisCount(line))
        }
        val loc = IntArray(2)
        toggle.getLocationOnScreen(loc)
        val decor = activity.window.decorView
        assertTrue(loc[1] + toggle.height <= decor.height)
        assertTrue(loc[0] + toggle.width <= decor.width + 1)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun searchExplainsAnEmptyQueryAndFitsFilters() {
        val activity = launch()
        clickIcon(activity, "予定を検索")
        assertFullyReadable(activity, "その他")
        assertTrue(texts(activity).any { it.contains("探す言葉を入れてください") })
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun searchResultsFollowTheTyping() {
        val activity = launch()
        activity.core.create("歯医者", LocalDate.now().plusDays(2), 10 * 60, 11 * 60)
        clickIcon(activity, "予定を検索")
        fun findInput(v: View): EditText? {
            if (v is EditText) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) findInput(v.getChildAt(i))?.let { return it }
            }
            return null
        }
        findInput(activity.window.decorView)!!.setText("歯")
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        assertTrue(texts(activity).any { it == "歯医者" })
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun allDaySwitchHidesAndRestoresTheTime() {
        val activity = launch()
        activity.showEditor(null, LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(texts(activity).any { it == "開始" })
        val before = texts(activity)
        clickIcon(activity, "終日")
        assertFalse(texts(activity).any { it == "開始" || it == "終了" })
        clickIcon(activity, "終日")
        assertEquals("the time that was set comes back", before, texts(activity))
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun settingsSpeaksPlainlyAndBackIsAtTheTop() {
        val activity = launch()
        clickIcon(activity, "設定")
        val shown = texts(activity)
        assertTrue(shown.any { it == "設定" })
        assertFalse(shown.any { it.contains("設定・つながる") })
        assertFalse(shown.any { it.contains(".ics") })
        assertFalse(shown.any { it.contains("ダミー") })
        assertFalse(shown.any { it.contains("API") })
        assertTrue(shown.any { it.contains("予定をファイルに書き出す") })
        assertTrue(shown.any { it.contains("サンプルの予定を入れて見る") })
        val back = findByLabel(activity.window.decorView, "戻る")
        assertNotNull(back)
        val loc = IntArray(2)
        back!!.getLocationOnScreen(loc)
        assertTrue("back sits at the top", loc[1] < activity.window.decorView.height / 3)
    }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun reminderSaveAsksInPlainWordsInsteadOfAtLaunch() {
        val activity = launch()
        val nm = activity.getSystemService(NotificationManager::class.java)
        shadowOf(nm).setNotificationsEnabled(false)
        activity.getSharedPreferences("yotei_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putInt("default_remind", 10).apply()
        activity.showEditor(null, LocalDate.now())
        shadowOf(Looper.getMainLooper()).idle()
        val input = run {
            fun find(v: View): EditText? {
                if (v is EditText && v.visibility == View.VISIBLE) return v
                if (v is ViewGroup && v.visibility == View.VISIBLE) {
                    for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
                }
                return null
            }
            find(activity.window.decorView)!!
        }
        input.setText("歯医者")
        click(activity, "保存する")
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        val message = dialog.findViewById<TextView>(android.R.id.message)?.text?.toString().orEmpty()
        assertTrue(message, message.contains("通知がオフ"))
        assertNull(shadowOf(activity).lastRequestedPermission?.requestedPermissions)
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val perms = shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList().orEmpty()
        assertTrue(perms.contains(android.Manifest.permission.POST_NOTIFICATIONS))
    }
}
