package com.taigashinohara.yoteinokotae

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth

/**
 * 予定のこたえ v0.5.0 — screens are built with plain Views and pure
 * FrameLayout layering (no weight children; see ANDROID_BUILD_NOTES).
 * Screens: 1) month home (grid + selected-day timeline), 2) add/edit,
 * 3) detail, plus search and a settings sheet folded behind icons.
 * v0.4.0 applied the basic-features audit pack (docs/REVIEW_BASIC_v1.md).
 * v0.5.0 restyles the whole app in the yohaku design language at the
 * user's direct request (2026-12-03): warm gray ground, no cell fills,
 * whitespace-first, black as the accent, colour only as small owner
 * dots/bars. See docs/DESIGN_YOHAKU.md.
 * v0.7.0 applies the second basic-features audit pack in full
 * (docs/REVIEW_BASIC_v2.md, BASIC2-01..23): interval/weekday/count
 * recurrence editing, multiple reminders, exact alarms + snooze, time
 * zones kept on imports, dark mode, calendar visibility, week view,
 * trash bin, occurrence-level detail/search, and the .ics details.
 * v0.8.0 applies the yohaku design review in full
 * (docs/REVIEW_YOHAKU_v1.md, YOHAKU-01..20): all colours now come
 * from the generated tokens (YohakuTokens.kt), blue is gone, the
 * week view is a ground list, and radii/shadows/dialogs follow the
 * skill's recipes. No functional changes.
 * v0.9.0 adds motion (docs/MOTION.md is the inventory): the month
 * grid becomes a three-page horizontal pager that follows the finger
 * and settles on a spring (spring.soft), and a minimal set of
 * token-based animations (screen entries, sheet swaps, the undo bar,
 * press feedback) follows the pleasant-motion skill. Resting-state
 * visuals are unchanged.
 * v0.10.0 applies the transitions review in full (docs/
 * REVIEW_TRANSITIONS_v1.md, TRANS-01..12): a real back stack (the
 * system Back key/gesture now walks the same landings as the in-app
 * back buttons, with the editor's discard confirmation), an undo
 * window measured from the deletion that can no longer steal the
 * current screen, save/restore of screen + month + selection +
 * editor draft across recreation (uiMode is handled in place), a
 * sheet height that follows size changes, singleTop widget landing,
 * TalkBack focus moves on screen changes, in-place selection marks
 * on day taps, press feedback on every editor chip, mirrored BACK
 * entries, a live month title while pager-dragging, and sheet scroll
 * restoration across month settles.
 * v0.11.0 answers two pieces of device feedback: cell event names
 * showed too few characters (the owner dot became an inline span so
 * a wrapped second line — and the second event's line — use the
 * cell's full width, cell/grid padding shrank, and the name line
 * metrics tightened; the 10dp size and the two-line rule are
 * unchanged), and month paging turned vertical (the same three-page
 * pager and spring on the Y axis; horizontal swipes no longer switch
 * months).
 * v0.12.0 closes the feature gaps of docs/REVIEW_GAP_v1.md: an
 * agenda (list) view and a year view next to the week view, named
 * local calendars with colours, per-event colours, a URL/meeting
 * field, full JSON backup/restore, "this occurrence only" edit and
 * delete for recurrences, named templates, a month widget, a quick
 * settings tile, a holiday visibility toggle, default length /
 * default calendar settings, search filters, natural-language quick
 * add, and monthly ordinal-weekday rules in the editor.
 * v0.13.0 applies the usability audit in full (docs/
 * REVIEW_USABLE_v1.md, USE-01..14): daily automatic backups inside
 * the app storage with a settings restore path (and a snapshot
 * before any restore), batched import writes, arithmetic skip-ahead
 * in recurrence expansion, save failures surfaced instead of
 * swallowed, the notification-permission state shown in settings
 * (with a warning when a reminded event is saved without it),
 * editor drafts stashed across external landings, deterministic
 * ids for UID-less .ics events, .bak recovery when the main store
 * parses to zero, capped import reads, a silent-refresh home
 * rebuild, and first-run guidance in the empty sheet.
 * v0.15.0 gives every screen one design language (docs/
 * DESIGN_YOHAKU.md, "名前の帯"): names sit on pale strips and a trip
 * is one strip across its days, week / list / year share the month's
 * header and tabs, one event row serves every list, back is the
 * arrow at the top left, and settings, form and detail use the same
 * ruled rows.
 * v0.16.0 adds the first-run flow (docs/ONBOARDING.md): twelve short
 * pages for an empty calendar only, ending in the form for the day
 * the person pressed.
 */
class MainActivity : Activity() {

    lateinit var core: CalendarCore
    /** Durable trash bin (BASIC2-14); the undo bar sits on top of it. */
    val trashBin: TrashBin by lazy { TrashBin(File(filesDir, "trash.json")) }
    /** Named local calendars (GAP-11) and event templates (GAP-12). */
    val calendarBook: CalendarBook by lazy { CalendarBook(File(filesDir, "calendars.json")) }
    val templateStore: TemplateStore by lazy { TemplateStore(File(filesDir, "templates.json")) }
    private var displayedMonth: YearMonth = YearMonth.now(wallClock)
    private var selectedDate: LocalDate = LocalDate.now(wallClock)
    private val handler = Handler(Looper.getMainLooper())
    /** Undoable deletions, each stamped with its deletion time; the
     * 30s window is measured from that stamp (TRANS-02). */
    private val undoStack = ArrayDeque<UndoEntry>()
    private var onHome = false

    // Navigation (TRANS-01): a real back stack. show* functions record
    // themselves via enterScreen; goBack() walks the stack with the
    // same landings as the in-app back buttons.
    private val nav = ScreenStack()
    private var restoringNav = false
    /** Set by showEditor: the form's dirty check and draft snapshot,
     * used by the Back key (discard confirmation) and by recreation
     * restore (TRANS-01/03). Cleared when the editor is left. */
    private var editorDirtyCheck: (() -> Boolean)? = null
    private var editorSnapshot: (() -> EditorDraft)? = null
    /** A dirty editor's input stashed by an external landing
     * (USE-06): the next "add event" form reopens with it. */
    private var stashedDraft: EditorDraft? = null
    /** The undo expiry is one named runnable so it can always be
     * cancelled — leaving home disarms it (TRANS-02). */
    private val undoExpireRunnable = Runnable { expireUndo() }
    /** Night mask seen at build time; uiMode is in configChanges, so
     * a dark-mode flip arrives via onConfigurationChanged and only
     * the palette repaint needs a rebuild (TRANS-03). */
    private var lastNightMask = -1
    // Home pieces kept for live updates: the month title preview while
    // pager-dragging (TRANS-10) and the sheet scroll position across
    // month settles (TRANS-11) and size changes (TRANS-04).
    private var homeTitleView: TextView? = null
    private var homeYearView: TextView? = null
    private var pagerPreviewShift = 0
    private var homeScrollView: ScrollView? = null
    private var settingsScroll: ScrollView? = null
    private var dragScrollCapture: Pair<LocalDate, Int>? = null
    private var settleScrollRestore: Pair<LocalDate, Int>? = null
    private var pendingSheetScroll: Pair<LocalDate, Int>? = null

    // Month pager state (v0.9.0, vertical since v0.11.0,
    // docs/MOTION.md). The pager shows three pages (prev / current /
    // next month); [pagerSpring] animates the track's translationY,
    // whose rest position is -pagerSize (the centre page).
    private var pagerClipView: MonthPagerClip? = null
    private var pagerTrack: LinearLayout? = null
    private var pagerPages: List<FrameLayout> = emptyList()
    private var pagerSize: Int = 0
    private var pagerSpring: Spring = Spring.soft(0f)
    private var pagerSpringActive = false
    private var pagerDragging = false
    private var pagerLastFrameNanos = 0L
    private val pagerFrameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) = stepPagerFrame(frameTimeNanos)
    }

    // Home sheet parts kept for in-place selection refreshes.
    private var sheetTitleView: TextView? = null
    private var sheetBodyView: LinearLayout? = null
    private var undoBarView: View? = null
    private var onboardingView: OnboardingView? = null

    // Yohaku palette: every colour comes from the generated tokens
    // (YohakuTokens.kt, from the yohaku_design skill's tokens.json) —
    // no hand-written colour literals anywhere (YOHAKU-11). The palette
    // follows the device dark setting (BASIC2-10); in both themes the
    // accent is the ink token (near-black in light, near-white in dark).
    private val night: Boolean
        get() = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    private val tok: YohakuPalette get() = if (night) YohakuDark else YohakuLight
    private val purple: Int get() = tok.DotSelf       // owner colour: self (dot/bar only)
    private val pink: Int get() = tok.DotPair         // owner colour: couple / selected underline
    private val dotOther: Int get() = tok.DotOther    // owner colour: other (dot/bar only)
    private val danger: Int get() = tok.Danger        // destructive text
    private val sundayText: Int get() = tok.SundayText // Sunday / holiday date numerals
    private val controlBorder: Int get() = tok.ControlBorder // outlines of controls (form underlines)
    private val dark: Int get() = tok.Ink             // ink = accent in both themes
    private val onAccent: Int get() = tok.OnAccent    // text on the ink fill
    private val surface: Int get() = tok.Surface      // the one white surface
    private val grayText: Int get() = tok.TextSecondary // informative sub-text (≥4.5:1)
    private val lightGray: Int get() = tok.TextTertiary // tertiary: out-of-month dates / disabled ONLY (YOHAKU-02)
    private val groupedBg: Int get() = tok.Ground     // ground
    private val chipBg: Int get() = tok.Chip
    private val separator: Int get() = tok.Hairline   // decorative hairlines only

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        core = CalendarCore(JsonEventStore(File(filesDir, "events.json")))
        core.load()
        lastNightMask = resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        // Defer non-blocking startup work (auto-backup & reminder alarm IPC)
        // until after the first frame is posted so cold start stays snappy.
        val initialEvents = core.all()
        handler.post {
            if (!isDestroyed) {
                maybeAutoBackup()
                val appCtx = applicationContext ?: this
                kotlin.concurrent.thread(isDaemon = true) {
                    ReminderScheduler.rescheduleEvents(appCtx, initialEvents)
                }
            }
        }
        // Notifications are asked only when a reminder is actually saved
        // (see explainNotificationsIfNeeded). Asking at launch, before
        // any event exists, is the first thing a new person sees.
        maybeAutoFetchIcal()
        // Process-death restore (TRANS-03): rebuild the screen the
        // user was on — month, selection, and the editor's draft
        // included — instead of always landing on today's home.
        val restored = savedInstanceState?.let { bundle ->
            val map = HashMap<String, String>()
            for (key in bundle.keySet()) {
                if (key.startsWith("nav_")) bundle.getString(key)?.let { map[key] = it }
            }
            ScreenStateCodec.decode(map)
        }
        if (restored != null) {
            displayedMonth = restored.month
            selectedDate = restored.selectedDate
            showScreen(restored.screen, ScreenAnim.NONE, restored.draft)
        } else {
            handleLaunchIntent(intent)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val draft = if (nav.current is ScreenState.Editor) editorSnapshot?.invoke() else null
        for ((k, v) in ScreenStateCodec.encode(nav.current, displayedMonth, selectedDate, draft)) {
            outState.putString(k, v)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(undoExpireRunnable)
        super.onDestroy()
    }

    /**
     * uiMode is in configChanges (TRANS-03): a dark-mode flip no
     * longer recreates the activity. When the night bit actually
     * changes, repaint by re-showing the current screen — screen,
     * month, selection, and the editor's draft all carry over. Other
     * configuration changes (rotation) leave the views alone; the
     * home layout follows size changes itself (TRANS-04).
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val mask = newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
        if (mask != lastNightMask) {
            lastNightMask = mask
            val draft = if (nav.current is ScreenState.Editor) editorSnapshot?.invoke() else null
            showScreen(nav.current, ScreenAnim.NONE, draft)
        } else if (nav.current == ScreenState.Home) {
            // Turning the phone moves the day beside or below the month.
            showHome()
        } else if (nav.current is ScreenState.Onboarding) {
            // The words move beside or below the picture.
            showScreen(nav.current, ScreenAnim.NONE)
        }
    }

    /** Daily automatic backup (USE-01): best-effort, off the UI thread. */
    private fun maybeAutoBackup() {
        val dir = AutoBackup.dir(filesDir)
        val now = System.currentTimeMillis()
        kotlin.concurrent.thread(isDaemon = true) {
            try {
                val newest = AutoBackup.generations(dir).firstOrNull()?.first
                if (newest != null && now - newest < AutoBackup.INTERVAL_MILLIS) return@thread
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val snapshot = try { collectBackup() } catch (e: Exception) { return@runOnUiThread }
                    kotlin.concurrent.thread(isDaemon = true) {
                        try { AutoBackup.maybeDaily(dir, now) { snapshot } }
                        catch (e: Exception) { /* best-effort */ }
                    }
                }
            } catch (e: Exception) { /* a failed auto-backup never blocks startup */ }
        }
    }

    /**
     * Whether notifications may be shown at all (USE-05). Without
     * the grant, reminders are scheduled but never appear, so the
     * settings screen states it and the editor warns once at save.
     */
    private fun notificationsEnabled(): Boolean = try {
        (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .areNotificationsEnabled()
    } catch (e: Exception) { true }

    /** Asked at most once from inside the app. After that, the system
     *  settings screen is the only way back. */
    private var notifPrompted: Boolean
        get() = prefs.getBoolean("notif_prompted", false)
        set(v) = prefs.edit().putBoolean("notif_prompted", v).apply()

    /**
     * A reminder that can never appear should be said in plain words,
     * at the moment it is saved — not as a permission dialog on launch.
     */
    private fun explainNotificationsIfNeeded(hasReminder: Boolean) {
        if (!hasReminder || notificationsEnabled()) return
        val openSettings = {
            try {
                startActivity(
                    Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                )
            } catch (e: Exception) {
                Toast.makeText(this, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
            }
        }
        showStyledDialog(
            android.app.AlertDialog.Builder(this)
                .setMessage("通知がオフなので、この予定の知らせは届きません。許可しますか？")
                .setPositiveButton("許可する") { _, _ ->
                    if (android.os.Build.VERSION.SDK_INT >= 33 && !notifPrompted) {
                        notifPrompted = true
                        try {
                            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 501)
                        } catch (e: Exception) { openSettings() }
                    } else {
                        openSettings()
                    }
                }
                .setNegativeButton("今はしない", null)
        )
    }

    /**
     * USE-04: a failed save must not look like success. Called after
     * mutations; the stores keep their own failure flags.
     */
    private fun notifyIfSaveFailed() {
        if (core.lastPersistFailed || trashBin.lastPersistFailed ||
            calendarBook.lastPersistFailed || templateStore.lastPersistFailed
        ) {
            Toast.makeText(
                this, "保存できませんでした（端末の空き容量を確認してください）",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    /** Read a picked file with a size cap (USE-12); null = too large
     * or unreadable, so a huge file cannot wedge an import. */
    private fun readUriTextCapped(uri: Uri, maxBytes: Long = 32L * 1024 * 1024): String? {
        return try {
            contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        } catch (e: Exception) { null }
    }

    private val prefs by lazy { getSharedPreferences("yotei_prefs", MODE_PRIVATE) }
    /** The first-run flow last finished, skipped or not needed. */
    private var onboardingVersion: Int
        get() = prefs.getInt(PREF_ONBOARDING_VERSION, 0)
        set(v) = prefs.edit().putInt(PREF_ONBOARDING_VERSION, v).apply()
    /** Kept on the device only; it words the empty home's hint. */
    private var onboardingChoice: OnboardingChoice?
        get() = OnboardingChoice.of(prefs.getString("onboarding_choice", null))
        set(v) = prefs.edit().putString("onboarding_choice", v?.name).apply()
    /** The first success, apart from having finished the flow. */
    private var firstEventSaved: Boolean
        get() = prefs.getBoolean("first_event_saved", false)
        set(v) = prefs.edit().putBoolean("first_event_saved", v).apply()
    private var weekStartMonday: Boolean
        get() = prefs.getBoolean("week_start_monday", false)
        set(v) = prefs.edit().putBoolean("week_start_monday", v).apply()
    private var icalUrl: String
        get() = prefs.getString("ical_url", "") ?: ""
        set(v) = prefs.edit().putString("ical_url", v).apply()
    private var icalLastFetch: Long
        get() = prefs.getLong("ical_last_fetch", 0L)
        set(v) = prefs.edit().putLong("ical_last_fetch", v).apply()
    /** Default reminder for new events, minutes before start (BASIC2-09); null = none. */
    private var defaultRemind: Int?
        get() = prefs.getInt("default_remind", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE }
        set(v) = prefs.edit().putInt("default_remind", v ?: Int.MIN_VALUE).apply()
    private var showWeekNumbers: Boolean
        get() = prefs.getBoolean("show_week_numbers", false)
        set(v) = prefs.edit().putBoolean("show_week_numbers", v).apply()
    /** Holiday names/dots can be hidden (GAP-14); default on. */
    private var showHolidays: Boolean
        get() = prefs.getBoolean("show_holidays", true)
        set(v) = prefs.edit().putBoolean("show_holidays", v).apply()
    /** Default length of a new timed event, minutes (GAP-15). */
    private var defaultDuration: Int
        get() = prefs.getInt("default_duration", 60)
        set(v) = prefs.edit().putInt("default_duration", v).apply()
    /** Calendar a new event starts in (GAP-15); null = standard. */
    private var defaultCalendarId: String?
        get() = prefs.getString("default_calendar", null)
        set(v) = prefs.edit().putString("default_calendar", v).apply()

    /** Calendar visibility (BASIC2-11): owner buckets + imports. */
    private fun bucketVisible(bucket: String): Boolean =
        prefs.getBoolean(CalendarBuckets.prefKey(bucket), true)

    /** Named-calendar visibility (GAP-11); default on. */
    private fun calendarVisible(calendarId: String): Boolean =
        prefs.getBoolean("show_cald_$calendarId", true)

    private fun eventVisible(e: CalEvent): Boolean {
        if (!bucketVisible(CalendarBuckets.of(e))) return false
        val cid = e.calendarId ?: return true
        // A dangling id (its calendar was deleted) reads as standard.
        if (calendarBook.byId(cid) == null) return true
        return calendarVisible(cid)
    }

    /** Holiday name for a day, honouring the visibility toggle (GAP-14). */
    private fun holidayName(d: LocalDate): String? =
        if (showHolidays) JapaneseHolidays.nameOn(d) else null

    /**
     * The colour an event is drawn with (GAP-04/11): the event's own
     * palette choice, else its calendar's colour, else the owner
     * colour. Colour is only ever spent on dots and thin bars.
     */
    private fun eventColor(e: CalEvent): Int {
        val key = EventPalette.resolveKey(e, calendarBook)
        if (key != null) EventPalette.argb(key, night)?.let { return it }
        return when (e.owner) {
            Owner.SELF -> purple
            Owner.COUPLE -> pink
            Owner.OTHER -> dotOther
        }
    }

    /** Refresh the iCal subscription at most every 6 hours, in the background. */
    private fun maybeAutoFetchIcal() {
        val url = icalUrl
        if (url.isEmpty()) return
        if (System.currentTimeMillis() - icalLastFetch < 6 * 60 * 60 * 1000L) return
        fetchIcal(url, silent = true)
    }

    private fun fetchIcal(url: String, silent: Boolean) {
        kotlin.concurrent.thread(isDaemon = true) {
            var conn: java.net.HttpURLConnection? = null
            try {
                conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 20000
                conn.instanceFollowRedirects = true
                val status = conn.responseCode
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                val imported = IcsCodec.import(text, origin = ORIGIN_ICAL)
                // BASIC2-22: an empty/broken 200 response must not wipe
                // the imported events we already have.
                if (status != 200 || imported.isEmpty()) {
                    if (!silent) runOnUiThread {
                        Toast.makeText(this@MainActivity, "取り込める予定がありませんでした（既存の取り込みはそのままです）", Toast.LENGTH_LONG).show()
                        showSettings()
                    }
                    return@thread
                }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    val count = core.replaceOrigin(ORIGIN_ICAL, imported)
                    icalLastFetch = System.currentTimeMillis()
                    refreshWidgets()
                    val snapshot = core.all()
                    val appCtx = applicationContext ?: this@MainActivity
                    kotlin.concurrent.thread(isDaemon = true) {
                        ReminderScheduler.rescheduleEvents(appCtx, snapshot)
                    }
                    if (!silent) {
                        Toast.makeText(this@MainActivity, "${count}件 取り込みました", Toast.LENGTH_SHORT).show()
                        showSettings()
                    } else if (onHome && undoStack.isEmpty()) {
                        // USE-10: a silent refresh used to leave the
                        // open home showing the old data. Rebuild it
                        // quietly — unless the undo bar is up, which a
                        // rebuild would disturb.
                        showHome()
                    }
                }
            } catch (e: Exception) {
                if (!silent) runOnUiThread {
                    Toast.makeText(this@MainActivity, "取り込みに失敗しました（URLを確認してください）", Toast.LENGTH_LONG).show()
                }
            } finally {
                conn?.disconnect()
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        // singleTop landing (TRANS-05): the newest intent becomes the
        // activity's intent, and the existing screen stack is reused.
        if (intent != null) setIntent(intent)
        handleLaunchIntent(intent)
    }

    private fun handleLaunchIntent(intent: Intent?) {
        // USE-06: an external landing (notification / widget / tile)
        // replaces the screen without walking the Back key's
        // protections, so a dirty editor's input is stashed first —
        // the next "add event" form reopens with it — instead of
        // vanishing without a word.
        if (nav.current is ScreenState.Editor && editorDirtyCheck?.invoke() == true) {
            editorSnapshot?.invoke()?.let { draft ->
                stashedDraft = draft
                Toast.makeText(
                    this, "編集中の下書きを残しました（予定を入れるときに戻ります）",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        // .ics file opened from another app (BASIC2-19): confirm, then
        // run the same import as the settings file picker. Home is
        // built first so the confirmation dialog never floats over a
        // blank screen (TRANS-09).
        if (intent?.action == Intent.ACTION_VIEW && intent.data != null) {
            val uri = intent.data!!
            setIntent(Intent()) // consume: a recreation must not re-ask
            showHome()
            importIcsFromUri(uri, askFirst = true)
            return
        }
        val focus = intent?.getLongExtra(EXTRA_FOCUS_DATE, Long.MIN_VALUE) ?: Long.MIN_VALUE
        if (focus != Long.MIN_VALUE) {
            selectedDate = LocalDate.ofEpochDay(focus)
            displayedMonth = YearMonth.from(selectedDate)
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_ADD, false) == true) {
            showHome()
            showEditor(null, selectedDate)
        } else if (focus == Long.MIN_VALUE && needsOnboarding()) {
            // Opened again from the launcher midway: stay on the page.
            if (nav.current !is ScreenState.Onboarding) showOnboarding(OnboardingState())
        } else {
            showHome()
        }
    }

    // ---------- First run (v0.16.0, docs/ONBOARDING.md) ----------

    /** Only for a calendar nobody has used. Someone who already has
     * events is marked as past it, so emptying the calendar later does
     * not bring the flow up. */
    private fun needsOnboarding(): Boolean {
        if (onboardingVersion >= OnboardingFlow.VERSION) return false
        if (core.all().isEmpty() && trashBin.entries().isEmpty()) return true
        onboardingVersion = OnboardingFlow.VERSION
        firstEventSaved = true
        return false
    }

    private fun showOnboarding(state: OnboardingState, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        // First run has nothing behind it; from settings, Back returns.
        val firstRun = nav.current == ScreenState.Home && nav.depth == 0
        if (firstRun && !restoringNav) nav.reset(ScreenState.Onboarding(state))
        else enterScreen(ScreenState.Onboarding(state))
        val root = rootFrame(groupedBg, anim)
        val view = OnboardingView(
            this, state, LocalDate.now(wallClock), weekStartMonday, night, onboardingHost
        )
        onboardingView = view
        root.addView(view, FrameLayout.LayoutParams(-1, -1))
    }

    private val onboardingHost = object : OnboardingView.Host {
        override fun onOnboardingState(state: OnboardingState) {
            nav.replace(ScreenState.Onboarding(state))
        }
        override fun onOnboardingSkip() = leaveOnboarding()
        override fun onOnboardingTryLater() {
            Toast.makeText(this@MainActivity, "あとで、＋ボタンから入れられます", Toast.LENGTH_SHORT).show()
            leaveOnboarding()
        }
        override fun onOnboardingFinish(state: OnboardingState) {
            closeOnboarding(state)
            // The pressed day is the first event's day.
            state.pickedDay?.let { selectedDate = it; displayedMonth = YearMonth.from(it) }
            showHome()
            showEditor(null, selectedDate, ScreenAnim.ENTER)
        }
        override fun onOnboardingLeave() = doGoBack()
        override fun pressFeedback(v: View) = addPressFeedback(v)
    }

    private fun closeOnboarding(state: OnboardingState?) {
        onboardingVersion = OnboardingFlow.VERSION
        state?.choice?.let { onboardingChoice = it }
    }

    /** Skipped or put off: no praise, no blame, just the calendar (or
     * the settings the flow was opened from). */
    private fun leaveOnboarding() {
        closeOnboarding(onboardingView?.state)
        if (nav.depth > 0) doGoBack() else showHome(ScreenAnim.FADE)
    }

    /** The one big moment: the person's own event is in the month. */
    private fun celebrateFirstEvent() {
        if (firstEventSaved) return
        firstEventSaved = true
        if (core.all().size != 1) return
        window.decorView.performHapticFeedback(
            if (android.os.Build.VERSION.SDK_INT >= 30) android.view.HapticFeedbackConstants.CONFIRM
            else android.view.HapticFeedbackConstants.CONTEXT_CLICK
        )
        Toast.makeText(this, "最初の1件が入りました。月に名前が出ています", Toast.LENGTH_LONG).show()
        // The new name settles into its day once.
        val name = pagerPages.getOrNull(1)
            ?.findViewWithTag<View>("cell_$selectedDate")?.findViewWithTag<View>("name_band") ?: return
        if (Motion.reducedMotion(this)) return
        name.scaleX = 1.35f
        name.scaleY = 1.35f
        name.animate().scaleX(1f).scaleY(1f)
            .setStartDelay(MotionTokens.BASE_MS)
            .setDuration(MotionTokens.SLOW_MS)
            .setInterpolator(android.view.animation.OvershootInterpolator(2f))
            .start()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    // ---------- Navigation core (TRANS-01/02/06) ----------

    /**
     * Record a show* call in the back stack. Forward calls remember
     * where we came from; a goBack/restore rebuild replaces without
     * remembering; a same-kind rebuild (week paging) also replaces.
     * Leaving the editor drops its dirty check and draft snapshot.
     */
    private fun enterScreen(state: ScreenState, selfReplace: Boolean = false) {
        when {
            restoringNav -> nav.replace(state)
            // Week / list / year are tabs of one place, so moving between
            // them is not a step to walk back through.
            selfReplace && isCalendarTab(nav.current) -> nav.replace(state)
            else -> nav.forward(state)
        }
        if (state !is ScreenState.Editor) {
            editorDirtyCheck = null
            editorSnapshot = null
        }
    }

    private fun isCalendarTab(s: ScreenState): Boolean =
        s is ScreenState.Week || s is ScreenState.Agenda || s is ScreenState.Year

    /** Rebuild an arbitrary screen (back navigation, restore). */
    private fun showScreen(state: ScreenState, anim: ScreenAnim, draft: EditorDraft? = null) {
        restoringNav = true
        try {
            when (state) {
                ScreenState.Home -> showHome(anim)
                is ScreenState.Detail -> showDetail(state.eventId, state.focusDate, anim)
                is ScreenState.Editor -> {
                    val ev = state.eventId?.let { core.get(it) }
                    if (state.eventId != null && ev == null && draft == null) showHome(anim)
                    else if (state.occurrenceDate != null && ev != null) {
                        // "This occurrence only" form (GAP-09): the
                        // form edits the occurrence copy; saving
                        // detaches it from the series.
                        val occ = Recurrence.occurrences(ev, state.occurrenceDate, state.occurrenceDate)
                            .firstOrNull()
                        if (occ == null) showHome(anim)
                        else showEditor(occ, state.initialDate, anim, draft, ev.id, state.occurrenceDate)
                    } else showEditor(ev, state.initialDate, anim, draft)
                }
                ScreenState.Settings -> showSettings(anim)
                ScreenState.Search -> showSearch(anim)
                is ScreenState.Week -> showWeek(state.anchor, anim)
                is ScreenState.Agenda -> showAgenda(state.anchor, anim)
                is ScreenState.Year -> showYear(state.year, anim)
                ScreenState.Trash -> showTrash(anim)
                is ScreenState.Onboarding -> showOnboarding(state.state, anim)
            }
        } finally {
            restoringNav = false
        }
    }

    /**
     * The one way back (TRANS-01): the system Back key/gesture and
     * every in-app back button land in the same place — the screen
     * the user came from. From the editor with unsaved changes, the
     * discard confirmation (UX2-16) runs first, exactly as the
     * in-app "やめる" always did. At home, Back finishes as usual.
     */
    private fun goBack() {
        if (nav.current is ScreenState.Onboarding) {
            // One page at a time; from the first page, out of the flow.
            onboardingView?.back()
            return
        }
        if (nav.current is ScreenState.Editor && editorDirtyCheck?.invoke() == true) {
            showStyledDialog(
                android.app.AlertDialog.Builder(this)
                    .setMessage("入力をやめますか？ここまでの内容は残りません。")
                    .setPositiveButton("やめて戻る") { _, _ -> doGoBack() }
                    .setNegativeButton("続ける", null),
                destructivePositive = true
            )
            return
        }
        doGoBack()
    }

    private fun doGoBack() {
        val prev = nav.back() ?: run { finish(); return }
        showScreen(prev, ScreenAnim.BACK)
    }

    @Deprecated("Plain Activity without AndroidX: the framework callback is the back route.")
    override fun onBackPressed() {
        goBack()
    }

    /**
     * TalkBack focus follows the screen change (TRANS-06): after a
     * transition, the new screen's heading takes accessibility focus
     * so the reading position never gets lost in a rebuilt hierarchy.
     */
    private fun focusForScreenReader(v: View) {
        v.post {
            v.performAccessibilityAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null
            )
        }
    }

    // ---------- Undo window (TRANS-02) ----------

    private fun cancelUndoExpiry() {
        handler.removeCallbacks(undoExpireRunnable)
    }

    /** (Re)arm the single expiry timer from the newest deletion's
     * timestamp — rebuilding home never extends the window. */
    private fun scheduleUndoExpiry() {
        cancelUndoExpiry()
        val latest = undoStack.lastOrNull()?.deletedAtMillis ?: return
        val delay = UndoWindow.remainingMillis(latest, System.currentTimeMillis())
        if (delay <= 0L) expireUndo() else handler.postDelayed(undoExpireRunnable, delay)
    }

    /**
     * The window closed: finalize the deletions (the durable trash
     * bin keeps its own 30-day record) and dismiss the bar if it is
     * on screen. This NEVER navigates — the failure mode of the old
     * implementation was dragging the user home from mid-edit.
     */
    private fun expireUndo() {
        if (undoStack.isEmpty()) return
        undoStack.clear()
        val bar = undoBarView ?: return
        undoBarView = null
        if (!onHome) return
        if (!Motion.reducedMotion(this)) {
            bar.animate().alpha(0f).translationY(dp(24).toFloat())
                .setDuration(MotionTokens.exitOf(MotionTokens.BASE_MS))
                .setInterpolator(MotionTokens.EASE_OUT)
                .withEndAction { (bar.parent as? android.view.ViewGroup)?.removeView(bar) }
                .start()
        } else {
            (bar.parent as? android.view.ViewGroup)?.removeView(bar)
        }
    }

    private fun rootFrame(bg: Int, anim: ScreenAnim = ScreenAnim.NONE): FrameLayout {
        val root = FrameLayout(this)
        root.setBackgroundColor(bg)
        @Suppress("DEPRECATION")
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom
            )
            insets
        }
        // Every screen rebuild disarms the undo timer (TRANS-02);
        // showHome re-arms it for the bar it actually shows.
        cancelUndoExpiry()
        onboardingView = null
        setContentView(root)
        when (anim) {
            ScreenAnim.ENTER -> Motion.animateScreenIn(root, dp(MotionTokens.ENTER_SLIDE_DP).toFloat())
            ScreenAnim.BACK -> Motion.animateScreenIn(root, -dp(MotionTokens.ENTER_SLIDE_DP).toFloat())
            ScreenAnim.FADE -> Motion.animateScreenIn(root, 0f)
            ScreenAnim.NONE -> {}
        }
        return root
    }

    /**
     * Press feedback for buttons (docs/MOTION.md): a slight scale +
     * alpha dip that starts on the touch-down frame itself (no lead-in)
     * and releases over motion.fast. Transform/opacity only. The touch
     * listener never consumes, so clicks keep working as before.
     */
    private fun addPressFeedback(v: View) {
        v.setOnTouchListener { view, ev ->
            if (!Motion.reducedMotion(this)) {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> view.animate()
                        .scaleX(0.97f).scaleY(0.97f).alpha(0.88f)
                        // Token value only (TRANS-12): press and
                        // release are both motion.fast.
                        .setDuration(MotionTokens.FAST_MS)
                        .setInterpolator(MotionTokens.EASE_OUT)
                        .start()
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate()
                        .scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(MotionTokens.FAST_MS)
                        .setInterpolator(MotionTokens.EASE_OUT)
                        .start()
                }
            }
            false
        }
    }

    private fun text(s: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    /** Cell text sized in dp so system font scaling cannot overflow the
     * fixed-height grid cells (UX2-14, partial: grid only). */
    private fun cellText(s: String, sizeDp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = s
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private val mediumType: Typeface by lazy { Typeface.create("sans-serif-medium", Typeface.NORMAL) }

    /**
     * An event's name in the month: the name itself on a pale strip of
     * the event's colour (v0.15.0). The name stays ink on every strip;
     * [strong] (today and later) only changes the weight.
     */
    private fun nameBand(
        e: CalEvent, sizeDp: Float, strong: Boolean, opens: Boolean = true, closes: Boolean = true
    ): TextView = cellText(e.title, sizeDp, dark).apply {
        tag = "name_band"
        if (strong) typeface = mediumType
        includeFontPadding = false
        if (android.os.Build.VERSION.SDK_INT >= 28) isFallbackLineSpacing = false
        breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(BAND_PAD_START), 0, dp(BAND_PAD_END), 0)
        val start = if (opens) dp(4).toFloat() else 0f
        val end = if (closes) dp(4).toFloat() else 0f
        background = GradientDrawable().apply {
            setColor(BandColor.of(eventColor(e), night))
            cornerRadii = floatArrayOf(start, start, end, end, end, end, start, start)
        }
    }

    /** Flat solid background (iOS style: no shadow, no gradient). */
    private fun flat(color: Int, radiusDp: Int = 12, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    /** Flat button: solid fill, rounded corners, zero elevation. The
     * corner radius is a required argument so every call site states
     * its role (YOHAKU-13): 999 = chip / primary pill, 12 = row surface,
     * 20 = floating surface. No silent default. */
    private fun flatButton(label: String, bg: Int, txtColor: Int, radiusDp: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            setTextColor(txtColor)
            isAllCaps = false
            background = flat(bg, radiusDp)
            stateListAnimator = null
            elevation = 0f
            addPressFeedback(this)
            setOnClickListener { onClick() }
        }

    /**
     * A chip that shares a row equally with its siblings. The platform
     * button min-width (88dp) otherwise crushes the last chip
     * ("18:00" / "その他") onto several lines.
     */
    private fun crowdChip(label: String, onClick: () -> Unit): Button =
        flatButton(label, chipBg, dark, 999, onClick).apply {
            textSize = 14f
            minWidth = 0
            minimumWidth = 0
            minimumHeight = 0
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(2), 0, dp(2), 0)
        }

    /** Selected choice = ink fill, everywhere a choice is made. */
    private fun paintChoice(b: Button, selected: Boolean) {
        b.background = flat(if (selected) dark else chipBg, 999)
        b.setTextColor(if (selected) onAccent else dark)
        b.isSelected = selected
    }

    private fun addCrowdRow(row: LinearLayout, buttons: List<Button>) {
        buttons.forEachIndexed { i, b ->
            val lp = LinearLayout.LayoutParams(0, dp(48), 1f)
            if (i < buttons.lastIndex) lp.marginEnd = dp(6)
            row.addView(b, lp)
        }
    }

    /** Borderless flat text button (iOS nav-bar style). */
    private fun plainButton(label: String, sizeSp: Float, txtColor: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = sizeSp
            setTextColor(txtColor)
            isAllCaps = false
            background = null
            stateListAnimator = null
            elevation = 0f
            addPressFeedback(this)
            setOnClickListener { onClick() }
        }

    /** AlertDialog brought to the dialog recipe (YOHAKU-17): surface
     * face with radius 20; the positive button in accent ink, or in
     * danger when it destroys something; negatives in text-secondary.
     * (Button order itself is the platform's.) The framework date/time
     * pickers are system UI and stay untouched. */
    private fun showStyledDialog(
        builder: android.app.AlertDialog.Builder,
        destructivePositive: Boolean = false
    ): android.app.AlertDialog {
        val dialog = builder.create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(flat(surface, 20))
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            ?.setTextColor(if (destructivePositive) danger else dark)
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(grayText)
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL)?.setTextColor(grayText)
        return dialog
    }

    /** Icon button: the drawn line icon in a 48dp target. [fill] is only
     * for the one add button on the day sheet. */
    private fun iconButton(
        shape: LineIcon.Shape, label: String, color: Int = dark, fill: Int? = null, onClick: () -> Unit
    ): android.widget.ImageButton = android.widget.ImageButton(this).apply {
        setImageDrawable(LineIcon(shape, color, dp(24)))
        scaleType = android.widget.ImageView.ScaleType.CENTER
        background = if (fill == null) null else android.graphics.drawable.InsetDrawable(
            GradientDrawable().apply { this.shape = GradientDrawable.OVAL; setColor(fill) }, dp(2)
        )
        stateListAnimator = null
        elevation = 0f
        setPadding(0, 0, 0, 0)
        contentDescription = label
        addPressFeedback(this)
        setOnClickListener { onClick() }
    }

    private fun iconSize() = LinearLayout.LayoutParams(dp(48), dp(48))

    /** Top of every screen that is not one of the four calendar views:
     * the way back at the left, the title, at most one action. */
    private fun topBar(
        title: String,
        anim: ScreenAnim,
        icon: LineIcon.Shape = LineIcon.Shape.BACK,
        backLabel: String = "戻る",
        action: View? = null
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(4), dp(8), dp(4))
        addView(iconButton(icon, backLabel) { goBack() }, iconSize())
        val heading = text(title, 20f, dark, true).apply { setPadding(dp(4), 0, 0, 0) }
        addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null) addView(action, iconSize())
        if (title.isNotEmpty() && (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK)) focusForScreenReader(heading)
    }

    private enum class CalendarView(val label: String) { MONTH("月"), WEEK("週"), AGENDA("リスト"), YEAR("年") }

    /** The underline of the selected view tab, drawn under its label. */
    private inner class TabLine(private val left: Int, private val right: Int, private val drop: Float) :
        android.graphics.drawable.Drawable() {
        private val paint = Paint().apply { color = dark }
        override fun draw(canvas: android.graphics.Canvas) {
            val y = bounds.exactCenterY() + drop
            canvas.drawRect(
                (bounds.left + left).toFloat(), y, (bounds.right - right).toFloat(), y + dp(2), paint
            )
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Suppress("DEPRECATION")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    /**
     * The shared top of month / week / list / year (v0.15.0): the same
     * title line, the same tabs and the same ‹ › in the same place, so
     * switching the view never moves the controls. [anchor] is the day
     * the next view opens on. Returns the title and its small label.
     */
    private fun addCalendarHeader(
        column: LinearLayout, view: CalendarView, title: String, small: String, anchor: LocalDate,
        anim: ScreenAnim, stepLabel: String, onToday: () -> Unit, onStep: (Int) -> Unit
    ): Pair<TextView, TextView> {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(8), dp(8), 0)
        }
        val titleView = text(title, 32f, dark, true).apply { maxLines = 1; tag = "calendar_title" }
        header.addView(titleView)
        val smallView = text(small, 13f, grayText).apply {
            setPadding(dp(8), dp(10), 0, 0)
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            tag = "calendar_range"
        }
        header.addView(smallView, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(plainButton("今日", 14f, dark) { onToday() }.apply {
            contentDescription = "今日へ戻る"
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(10), 0, dp(10), 0)
        }, LinearLayout.LayoutParams(-2, dp(48)))
        header.addView(iconButton(LineIcon.Shape.SEARCH, "予定を検索") { showSearch(ScreenAnim.ENTER) }, iconSize())
        header.addView(iconButton(LineIcon.Shape.MENU, "設定") { showSettings(ScreenAnim.ENTER) }, iconSize())
        column.addView(header)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(titleView)

        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
        }
        for (v in CalendarView.values()) {
            val current = v == view
            tabs.addView(plainButton(v.label, 14f, if (current) dark else grayText) {
                if (!current) openCalendarView(v, anchor)
            }.apply {
                minWidth = 0
                minimumWidth = 0
                setPadding(dp(12), 0, dp(12), 0)
                isSelected = current
                typeface = if (current) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                if (current) background =
                    TabLine(dp(12), dp(12), dp(12) * resources.configuration.fontScale)
            }, LinearLayout.LayoutParams(-2, dp(48)))
        }
        tabs.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        tabs.addView(iconButton(LineIcon.Shape.BACK, "前の$stepLabel", grayText) { onStep(-1) }, iconSize())
        tabs.addView(iconButton(LineIcon.Shape.NEXT, "次の$stepLabel", grayText) { onStep(1) }, iconSize())
        column.addView(tabs)
        return titleView to smallView
    }

    private fun openCalendarView(view: CalendarView, anchor: LocalDate) {
        when (view) {
            CalendarView.MONTH -> {
                selectedDate = anchor
                displayedMonth = YearMonth.from(anchor)
                showHome(ScreenAnim.FADE)
            }
            CalendarView.WEEK -> showWeek(anchor, ScreenAnim.FADE)
            CalendarView.AGENDA -> showAgenda(anchor, ScreenAnim.FADE)
            CalendarView.YEAR -> showYear(anchor.year, ScreenAnim.FADE)
        }
    }

    private fun dowName(d: LocalDate): String = "月火水木金土日"[d.dayOfWeek.value - 1].toString()

    /** "12月15日（火）", with the year only when it is not this year. */
    private fun dayLabel(d: LocalDate): String {
        val year = if (d.year != LocalDate.now(wallClock).year) "${d.year}年" else ""
        return "$year${d.monthValue}月${d.dayOfMonth}日（${dowName(d)}）"
    }

    /** Day heading in the week, the list and the search results. Today
     * is the ink fill here too, as in the month. */
    private fun addDayHeading(list: LinearLayout, day: LocalDate, first: Boolean) {
        val holiday = holidayName(day)
        val isToday = day == LocalDate.now(wallClock)
        val label = dayLabel(day) + (if (isToday) "・今日" else "") + (holiday?.let { "・$it" } ?: "")
        val color = when {
            isToday -> onAccent
            day.dayOfWeek.value == 7 || holiday != null -> sundayText
            else -> grayText
        }
        list.addView(text(label, 13f, color, isToday).apply {
            if (isToday) {
                background = flat(dark, 999)
                setPadding(dp(10), dp(2), dp(10), dp(2))
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(if (first) 4 else 18), 0, dp(2)) })
    }

    /**
     * The one event row (v0.15.0), the same in the day sheet, the week,
     * the list and the search results: time, colour bar, name, and a
     * quiet line for what the time column cannot say.
     */
    private fun eventRow(e: CalEvent, day: LocalDate): LinearLayout {
        val startsBefore = e.date.isBefore(day)
        val endsAfter = e.endDate.isAfter(day)
        val endMinutes = e.endMinutes ?: ((e.startMinutes ?: 0) + 60)
        val startText = when {
            e.isAllDay || (startsBefore && endsAfter) -> "終日"
            startsBefore -> formatMinutes(0)
            else -> formatMinutes(e.startMinutes ?: 0)
        }
        val endText = if (e.isAllDay || endsAfter) "" else formatMinutes(endMinutes)
        val sub = mutableListOf<String>()
        if (endsAfter) sub.add("${e.endDate.monthValue}月${e.endDate.dayOfMonth}日まで")
        else if (startsBefore) sub.add("${e.date.monthValue}月${e.date.dayOfMonth}日から")
        if (!e.isAllDay && !e.isMultiDay) {
            val dur = endMinutes - (e.startMinutes ?: 0)
            if (dur >= 60) sub.add("${dur / 60}時間" + if (dur % 60 > 0) "${dur % 60}分" else "")
            else if (dur > 0) sub.add("${dur}分")
        }
        if (e.repeat != Repeat.NONE) sub.add("繰り返し")
        if (e.location.isNotEmpty()) sub.add(e.location)
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(7), 0, dp(7))
            minimumHeight = dp(48)
            isClickable = true
            tag = "event_${e.id}"
            contentDescription = listOf(
                if (endText.isEmpty()) startText else "${startText}から$endText", e.title, sub.joinToString("、")
            ).filter { it.isNotEmpty() }.joinToString("、")
            addPressFeedback(this)
            setOnClickListener { showDetail(e.id, day, ScreenAnim.ENTER) }
            val times = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            times.addView(text(startText, 13f, dark, true))
            if (endText.isNotEmpty()) times.addView(text(endText, 12f, grayText))
            val timeWidth = (dp(44) * resources.configuration.fontScale.coerceIn(1f, 2f)).toInt()
            addView(times, LinearLayout.LayoutParams(timeWidth, -2))
            addView(View(this@MainActivity).apply { background = flat(eventColor(e), 2) },
                LinearLayout.LayoutParams(dp(4), -1).apply { marginEnd = dp(12) })
            val names = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            names.addView(text(e.title, 15f, dark).apply { typeface = mediumType })
            if (sub.isNotEmpty()) names.addView(text(sub.joinToString("・"), 12f, grayText))
            addView(names, LinearLayout.LayoutParams(0, -2, 1f))
        }
    }

    // ---------- Rows of the settings, the form and the detail ----------

    private class ValueRow(val view: LinearLayout, val value: TextView)

    private fun rowLine(): View = View(this).apply { setBackgroundColor(separator) }

    private fun rowFrame(label: String, swatch: Int?): Pair<LinearLayout, LinearLayout> {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(0, dp(6), 0, dp(6))
        }
        if (swatch != null) inner.addView(View(this).apply { background = flat(swatch, 2) },
            LinearLayout.LayoutParams(dp(4), dp(20)).apply { marginEnd = dp(12) })
        inner.addView(text(label, 15f, dark), LinearLayout.LayoutParams(0, -2, 1f))
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(inner, LinearLayout.LayoutParams(-1, -2))
            addView(rowLine(), LinearLayout.LayoutParams(-1, dp(1)))
        }
        return outer to inner
    }

    /** Label at the left, current value at the right; a chevron only
     * when pressing it opens something. */
    private fun valueRow(
        label: String, value: String, swatch: Int? = null, onClick: (() -> Unit)?
    ): ValueRow {
        val (outer, inner) = rowFrame(label, swatch)
        val valueView = text(value, 14f, if (onClick == null) grayText else dark).apply {
            maxWidth = dp(210)
            gravity = Gravity.END
        }
        inner.addView(valueView)
        if (onClick != null) {
            inner.addView(android.widget.ImageView(this).apply {
                setImageDrawable(LineIcon(LineIcon.Shape.NEXT, grayText, dp(20)))
            }, LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(4) })
            outer.isClickable = true
            addPressFeedback(outer)
            outer.setOnClickListener { onClick() }
        }
        return ValueRow(outer, valueView)
    }

    private inner class SwitchRow(
        label: String, var on: Boolean, swatch: Int?, private val onChange: (Boolean) -> Unit
    ) {
        private val mark = SwitchMark(this@MainActivity, dark, controlBorder, surface)
        val view: LinearLayout

        init {
            val (outer, inner) = rowFrame(label, swatch)
            inner.addView(mark, LinearLayout.LayoutParams(dp(44), dp(26)))
            mark.set(on, animate = false)
            outer.isClickable = true
            outer.contentDescription = label
            outer.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View, info: android.view.accessibility.AccessibilityNodeInfo
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = on
                }
            }
            addPressFeedback(outer)
            outer.setOnClickListener { set(!on); onChange(on) }
            view = outer
        }

        fun set(value: Boolean) {
            if (value == on) return
            on = value
            mark.set(value, animate = true)
            view.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }
    }

    /** A row that does one thing when pressed. */
    private fun actionRow(label: String, color: Int = dark, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(plainButton(label, 15f, color, onClick).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                typeface = Typeface.DEFAULT
                minimumHeight = dp(52)
                setPadding(0, dp(6), 0, dp(6))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(rowLine(), LinearLayout.LayoutParams(-1, dp(1)))
        }

    private fun sectionLabel(label: String): TextView = text(label, 13f, grayText).apply {
        setPadding(0, dp(24), 0, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    /** The one main action of a screen, fixed at the bottom. */
    private fun bottomBar(main: Button, side: Button? = null): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(10), dp(20), dp(16))
        if (side != null) addView(side, LinearLayout.LayoutParams(-2, dp(52)).apply { marginEnd = dp(12) })
        main.textSize = 16f
        addView(main, LinearLayout.LayoutParams(0, dp(52), 1f))
    }

    /** The day's 24h mini bar: one cell per hour, coloured where an event sits. */
    private fun buildDayBar(): LinearLayout {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dayEvents = core.eventsOn(selectedDate).filter { eventVisible(it) }
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (h in 0 until 24) {
            val seg = View(this)
            val ev = dayEvents.firstOrNull { e ->
                !e.isAllDay && e.date == selectedDate &&
                    (e.startMinutes ?: 0) < (h + 1) * 60 && h * 60 < (e.endMinutes ?: ((e.startMinutes ?: 0) + 60))
            }
            val color = if (ev == null) separator else eventColor(ev)
            seg.background = flat(color, 2)
            bar.addView(seg, LinearLayout.LayoutParams(0, dp(4), 1f).apply { setMargins(dp(1), 0, dp(1), 0) })
        }
        wrap.addView(bar)
        // Each label starts at its own hour; 24 closes the bar.
        val labels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (hour in listOf(0, 6, 12, 18)) {
            val quarter = FrameLayout(this)
            quarter.addView(text("$hour", 11f, grayText))
            if (hour == 18) quarter.addView(text("24", 11f, grayText), FrameLayout.LayoutParams(-2, -2, Gravity.END))
            labels.addView(quarter, LinearLayout.LayoutParams(0, -2, 1f))
        }
        wrap.addView(labels, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(3), 0, 0) })
        return wrap
    }

    private fun refreshWidgets() {
        val mgr = AppWidgetManager.getInstance(this)
        // Both widget providers refresh together (GAP-13).
        for (provider in listOf(YoteiWidgetProvider::class.java, MonthWidgetProvider::class.java)) {
            val ids = mgr.getAppWidgetIds(ComponentName(this, provider))
            if (ids.isNotEmpty()) {
                val intent = Intent(this, provider)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                sendBroadcast(intent)
            }
        }
    }

    // ---------- Screen 1: month home ----------

    fun showHome(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = true
        // Home is the root of the back stack (TRANS-01): arriving by
        // navigation resets it; arriving via Back just replaces.
        if (restoringNav) nav.replace(ScreenState.Home) else nav.reset()
        editorDirtyCheck = null
        editorSnapshot = null
        // Any pager spring from a previous hierarchy must not leak
        // into this one: cancel its frames and reset the pager state.
        pagerSpringActive = false
        pagerDragging = false
        Choreographer.getInstance().removeFrameCallback(pagerFrameCallback)
        pagerClipView = null
        pagerTrack = null
        pagerPages = emptyList()
        sheetTitleView = null
        sheetBodyView = null
        undoBarView = null
        homeTitleView = null
        homeYearView = null
        pagerPreviewShift = 0
        homeScrollView = null
        dragScrollCapture = null
        settleScrollRestore = null
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))

        val (title, yearLabel) = addCalendarHeader(
            column, CalendarView.MONTH, "${displayedMonth.monthValue}月", yearChoiceLabel(displayedMonth.year),
            anchor = selectedDate, anim = anim, stepLabel = "月",
            onToday = {
                val prevDate = selectedDate
                selectedDate = LocalDate.now(wallClock)
                if (YearMonth.now(wallClock) == displayedMonth) refreshHomeSelection(prevDate)
                else goToMonth(YearMonth.now(wallClock), selectionChanged = prevDate != selectedDate)
            },
            onStep = { goToMonth(displayedMonth.plusMonths(it.toLong())) }
        )
        title.contentDescription = "${displayedMonth.monthValue}月、年月を選ぶ"
        for (v in listOf(title, yearLabel)) {
            v.isClickable = true
            v.setOnClickListener { showMonthJump() }
        }
        homeTitleView = title
        homeYearView = yearLabel

        // Month grid sits directly on the ground (no card, no cell fills).
        val gridArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(GRID_INSET), 0, dp(GRID_INSET), 0)
        }
        val weekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (showWeekNumbers) weekRow.addView(View(this), LinearLayout.LayoutParams(dp(16), 1))
        val firstWeekday = gridStartDate(displayedMonth)
        for (i in 0L..6L) {
            val d = firstWeekday.plusDays(i)
            // The label sits right above the column's date numbers.
            val holder = FrameLayout(this)
            holder.addView(cellText(dowName(d), 11f, if (d.dayOfWeek.value == 7) sundayText else grayText).apply {
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(dp(22), dp(18)).apply { marginStart = dp(1) })
            weekRow.addView(holder, LinearLayout.LayoutParams(0, -2, 1f))
        }
        gridArea.addView(weekRow)
        // Month pager (v0.9.0, vertical since v0.11.0): three month
        // grids stacked vertically inside a clipping frame; the track
        // rests with the centre page showing.
        val pageHeight = homeGridHeight(resources.displayMetrics.heightPixels - dp(HOME_CHROME))
        pagerSize = pageHeight
        val clip = MonthPagerClip()
        val track = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pages = mutableListOf<FrameLayout>()
        repeat(3) {
            val page = FrameLayout(this)
            track.addView(page, LinearLayout.LayoutParams(-1, pageHeight))
            pages.add(page)
        }
        fillMonthPages(pages, pageHeight)
        track.translationY = -pageHeight.toFloat()
        // The track gets an explicit 3-page height: as a wrap-content
        // child it would be measured AT_MOST the clip's height and then
        // clip the two side pages away (its own bounds are the clip
        // region for its children).
        clip.addView(track, FrameLayout.LayoutParams(-1, pageHeight * 3))
        pagerClipView = clip
        // M1: TalkBack users get the swipe's month step as scroll
        // actions on the pager itself.
        clip.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View, info: android.view.accessibility.AccessibilityNodeInfo
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.isScrollable = true
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                when (action) {
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ->
                        { goToMonth(displayedMonth.plusMonths(1)); return true }
                    android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD ->
                        { goToMonth(displayedMonth.minusMonths(1)); return true }
                }
                return super.performAccessibilityAction(host, action, args)
            }
        }
        pagerTrack = track
        pagerPages = pages
        pagerSpring = Spring.soft(-pageHeight.toFloat())
        gridArea.addView(clip, LinearLayout.LayoutParams(-1, pageHeight))
        // On a wide, low screen the day stands beside the month; below
        // it, neither would have room for a single name.
        val dayWidth = sideDayWidth()
        val body = if (dayWidth > 0) LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL } else null
        if (body == null) column.addView(gridArea)
        else {
            body.addView(gridArea, LinearLayout.LayoutParams(0, -1, 1f))
            column.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }

        // Selected-day sheet, the one white surface of the screen. It
        // stands on the bottom edge and fills whatever the month leaves;
        // only the day's rows scroll, the date and "+" stay put.
        val sheetOverhang = dp(20) // hides the lower corners below the edge
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // One shadow spec (YOHAKU-12): light = a small elevation;
            // dark = no shadow, a hairline carries the outline instead.
            background = flat(surface, 20, if (night) separator else null)
            (background as GradientDrawable).cornerRadii = dp(20).toFloat().let {
                floatArrayOf(it, it, it, it, 0f, 0f, 0f, 0f)
            }
            elevation = if (night) 0f else dp(2).toFloat()
            setPadding(dp(16), dp(6), dp(8), 0)
        }
        val sheetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sheetTitle = text(timelineTitleText(), 17f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            tag = "timeline_title"
        }
        sheetTitleView = sheetTitle
        sheetHeader.addView(sheetTitle)
        sheetHeader.addView(iconButton(LineIcon.Shape.PLUS, "予定を追加", onAccent, dark) {
            showEditor(null, selectedDate, ScreenAnim.ENTER)
        }, iconSize())
        sheet.addView(sheetHeader)
        // The sheet body (day bar + timeline) is one replaceable block
        // so a day selection can swap it with a short fade (MOTION.md).
        val sheetBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(8), sheetOverhang + dp(16) + (if (undoStack.isNotEmpty()) dp(72) else 0))
        }
        sheetBodyView = sheetBody
        rebuildSheetBody()
        val timelineScroll = ScrollView(this).apply { addView(sheetBody) }
        sheet.addView(timelineScroll, LinearLayout.LayoutParams(-1, 0, 1f))
        if (body == null) column.addView(sheet, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            setMargins(dp(12), dp(6), dp(12), -sheetOverhang)
        }) else body.addView(sheet, LinearLayout.LayoutParams(dayWidth - dp(12), -1).apply {
            setMargins(0, 0, dp(12), -sheetOverhang)
        })
        homeScrollView = timelineScroll
        // Rotation, split screen and larger fonts change what is left
        // for the month (TRANS-04): re-measure and redraw the cells for
        // the new height, so names are counted against the real space.
        column.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (column.height <= 0 || pagerTrack !== track) return@addOnLayoutChangeListener
            var chrome = weekRow.height
            for (i in 0 until column.childCount) {
                val child = column.getChildAt(i)
                if (child !== gridArea && child !== sheet && child !== body) chrome += child.height
            }
            val height = homeGridHeight(column.height - chrome)
            if (kotlin.math.abs(clip.layoutParams.height - height) <= 2) return@addOnLayoutChangeListener
            column.post {
                if (pagerTrack !== track) return@post
                clip.layoutParams = clip.layoutParams.apply { this.height = height }
                fillMonthPages(pages, height)
            }
        }
        // Month settle with an unchanged selection restores the
        // sheet's scroll position (TRANS-11); a changed selection
        // starts at the top, as before.
        val pendingScroll = pendingSheetScroll
        pendingSheetScroll = null
        if (pendingScroll != null && pendingScroll.first == selectedDate && pendingScroll.second > 0) {
            timelineScroll.post { timelineScroll.scrollTo(0, pendingScroll.second) }
        }

        // Undo bar (after delete; the stack keeps every delete undoable
        // within the window, newest first — UX2-15). Entries whose
        // window already closed while the user was elsewhere are
        // finalized silently instead of showing a stillborn bar.
        if (undoStack.isNotEmpty() &&
            UndoWindow.isExpired(undoStack.last().deletedAtMillis, System.currentTimeMillis())
        ) {
            undoStack.clear()
        }
        if (undoStack.isNotEmpty()) {
            val bar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                // Undo bar (YOHAKU-18): ink fill in light; in dark the
                // fill becomes the surface token with a hairline so the
                // bar keeps an outline against the near-black ground.
                background = if (night) flat(surface, 12, separator) else flat(dark, 12)
                setPadding(dp(16), dp(10), dp(8), dp(10))
                gravity = Gravity.CENTER_VERTICAL
            }
            val label = if (undoStack.size > 1) "削除しました（${undoStack.size}件）" else "削除しました"
            val barText = if (night) dark else onAccent
            bar.addView(text(label, 14f, barText).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
            bar.addView(plainButton("元に戻す", 14f, barText) {
                val restored = undoStack.removeLastOrNull()
                if (restored != null) {
                    if (restored.isOccurrence) {
                        core.update(restored.event)
                    } else {
                        core.restore(restored.event)
                        trashBin.remove(restored.event.id)
                    }
                }
                refreshWidgets(); ReminderScheduler.reschedule(this@MainActivity, core); showHome()
            })
            root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(12), 0, dp(12), dp(16)) })
            undoBarView = bar
            // Appearance (MOTION.md): slide up + fade over motion.base.
            if (!Motion.reducedMotion(this)) {
                bar.alpha = 0f
                bar.translationY = dp(24).toFloat()
                bar.animate().alpha(1f).translationY(0f)
                    .setDuration(MotionTokens.BASE_MS)
                    .setInterpolator(MotionTokens.EASE_OUT)
                    .start()
            }
            // The window is armed from the deletion timestamps and
            // bound to this bar only (TRANS-02): leaving home disarms
            // it (rootFrame), and firing finalizes + dismisses the
            // bar — it never rebuilds or navigates.
            scheduleUndoExpiry()
        }
    }

    /** Width of the day beside the month on a wide, low screen (a phone
     * on its side), or 0 when the day stands below the month. */
    private fun sideDayWidth(): Int {
        val c = resources.configuration
        return if (c.screenHeightDp < 480 && c.screenWidthDp >= 560) dp(300) else 0
    }

    /** Month height out of what the header leaves: the day sheet keeps
     * its date, bar and first row, and the month takes the rest up to
     * the size two names and the lines under them need. */
    private fun homeGridHeight(available: Int): Int {
        if (sideDayWidth() > 0) return available.coerceIn(dp(120), dp(384))
        val height = (available - dp(MIN_SHEET)).coerceAtMost(dp(MAX_MONTH))
        return if (height >= dp(200)) height else (available - dp(120)).coerceIn(dp(120), dp(200))
    }

    /** (Re)draw the previous, current and next month at [height]. */
    private fun fillMonthPages(pages: List<FrameLayout>, height: Int) {
        // Expand all 3 visible pager months in a single core pass.
        val byDay = buildDayEventMap(
            gridStartDate(displayedMonth.minusMonths(1)),
            gridStartDate(displayedMonth.plusMonths(1)).plusDays(41)
        )
        pages.forEachIndexed { i, page ->
            page.removeAllViews()
            page.addView(
                buildGrid(displayedMonth.plusMonths(i - 1L), byDay, height), FrameLayout.LayoutParams(-1, -1)
            )
        }
    }

    /** The year next to the big month name. The mark says it can be tapped. */
    private fun yearChoiceLabel(year: Int): String = "$year ▾"

    private fun timelineTitleText(): String {
        val d = selectedDate
        val todayMark = if (d == LocalDate.now(wallClock)) "今日" else ""
        val yearPart = if (d.year != LocalDate.now(wallClock).year) "${d.year}年" else ""
        val holiday = holidayName(d)?.let { "・$it" } ?: ""
        return "$yearPart${d.monthValue}月${d.dayOfMonth}日（${dowName(d)}）$todayMark$holiday"
    }

    private fun gridStartDate(month: YearMonth): LocalDate {
        val first = month.atDay(1)
        val offset = if (weekStartMonday) first.dayOfWeek.value - 1 else first.dayOfWeek.value % 7
        return first.minusDays(offset.toLong())
    }

    private fun buildDayEventMap(from: LocalDate, to: LocalDate): Map<LocalDate, List<CalEvent>> {
        val byDay = HashMap<LocalDate, MutableList<CalEvent>>()
        for (occ in core.eventsBetween(from, to)) {
            if (!eventVisible(occ)) continue
            var d = maxOf(occ.date, from)
            val last = minOf(occ.endDate, to)
            while (!d.isAfter(last)) {
                byDay.getOrPut(d) { mutableListOf() }.add(occ)
                d = d.plusDays(1)
            }
        }
        return byDay
    }

    private class PlacedName(val event: CalEvent, val top: Int, val height: Int)

    /** One day's names, where they end, how many events are left
     * without one, and how many of those get a line. */
    private class CellPlan(val names: List<PlacedName>, val bottom: Int, val rest: Int, val lines: Int)

    private fun buildGrid(
        month: YearMonth,
        byDay: Map<LocalDate, List<CalEvent>>,
        gridHeight: Int,
    ): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "month_grid" }
        // H6: cell names scale with the system font size, capped at 1.3x so
        // the fixed-height grid cells still hold their names.
        val density = resources.displayMetrics.density
        val nameScale = resources.configuration.fontScale.coerceIn(1f, 1.3f)
        val nameDp = 10f * nameScale
        val startDate = gridStartDate(month)
        val today = LocalDate.now(wallClock)
        // Only the weeks the month needs: five-week months give each day
        // the height a sixth, empty week used to take.
        val lead = (month.atDay(1).toEpochDay() - startDate.toEpochDay()).toInt()
        val weeks = (lead + month.lengthOfMonth() + 6) / 7
        val rowHeight = gridHeight / weeks
        val namePaint = Paint().apply { textSize = nameDp * density; typeface = mediumType }
        val weekNumWidth = if (showWeekNumbers) dp(16) else 0
        val cellWidth = (resources.displayMetrics.widthPixels - sideDayWidth() - dp(GRID_INSET) * 2 - weekNumWidth) / 7f
        val nameWidth = cellWidth - dp(BAND_PAD_START + BAND_PAD_END + 2)
        val dateHeight = dp(24)
        val holidayHeight = (dp(13) * nameScale).toInt()
        val oneLine = (dp(16) * nameScale).toInt()
        val twoLines = (dp(28) * nameScale).toInt()
        val gap = dp(2)
        val slot = oneLine + gap
        val restLine = dp(RestLines.LINE_DP)
        val restGap = dp(RestLines.GAP_DP)

        repeat(weeks) { weekIndex ->
            val weekStart = startDate.plusDays(weekIndex * 7L)
            val days = (0L..6L).map { weekStart.plusDays(it) }
            val holidays = days.map { d -> if (YearMonth.from(d) == month) holidayName(d) else null }
            fun contentTop(col: Int) = dateHeight + if (holidays[col] != null) holidayHeight else 0
            // The strips of one week share one top edge, below the tallest
            // date line they pass under (a holiday name takes a line).
            val bandTop = BandLogic.weekBands(weekStart, byDay)
                .flatMap { it.startCol..it.endCol }.maxOfOrNull { contentTop(it) } ?: dateHeight
            val lanes = ((rowHeight - bandTop + gap) / slot).coerceIn(0, BandLogic.MAX_PER_DAY)
            val bands = BandLogic.weekBands(weekStart, byDay, lanes)

            val week = FrameLayout(this)
            val cells = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            // Week numbers (BASIC2-20, opt-in setting): a small quiet
            // label at the row's left edge, ISO week of the row's first day.
            if (showWeekNumbers) {
                val weekNo = weekStart.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear())
                cells.addView(cellText("$weekNo", 11f, grayText).apply {
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(weekNumWidth, dp(22)))
            }
            days.forEachIndexed { col, day ->
                cells.addView(
                    buildCell(
                        day, YearMonth.from(day) == month, day == today, holidays[col],
                        CellLogic.sortedForCell(byDay[day].orEmpty()),
                        bands.filter { col in it.startCol..it.endCol }
                    ) { cell, dayEvents, shownBands ->
                        // Names under the date: free lanes first, then the
                        // space below the strips. A long name may take two
                        // lines. What finds no room for its name is a thin
                        // line below the names, and counted in "+N".
                        val singles = dayEvents.filter { !it.isMultiDay }
                        val lanesUsed = shownBands.maxOfOrNull { it.lane + 1 } ?: 0
                        fun plan(wrap: Boolean): CellPlan {
                            val names = mutableListOf<PlacedName>()
                            val queue = ArrayDeque(singles)
                            if (lanesUsed > shownBands.size && queue.isNotEmpty()) {
                                names.add(PlacedName(queue.removeFirst(), bandTop, oneLine))
                            }
                            var y = if (lanesUsed == 0) contentTop(col) else bandTop + lanesUsed * slot
                            while (shownBands.size + names.size < BandLogic.MAX_PER_DAY && queue.isNotEmpty()) {
                                val long = wrap && namePaint.measureText(queue.first().title) > nameWidth
                                val height = if (long && y + twoLines <= rowHeight) twoLines else oneLine
                                if (y + height > rowHeight) break
                                names.add(PlacedName(queue.removeFirst(), y, height))
                                y += height + gap
                            }
                            val rest = dayEvents.size - shownBands.size - names.size
                            return CellPlan(names, y, rest, RestLines.fit(rowHeight - y, rest, restLine, restGap))
                        }
                        val roomy = plan(wrap = true)
                        val wanted = minOf(roomy.rest, RestLines.ENOUGH)
                        val chosen = if (roomy.lines >= wanted) roomy
                            else plan(wrap = false).takeIf { it.lines >= minOf(it.rest, RestLines.ENOUGH) } ?: roomy
                        for (n in chosen.names) {
                            cell.addView(nameBand(n.event, nameDp, !day.isBefore(today)).apply {
                                maxLines = if (n.height == twoLines) 2 else 1
                            }, FrameLayout.LayoutParams(-1, n.height).apply {
                                setMargins(dp(1), n.top, dp(1), 0)
                            })
                        }
                        val named = (chosen.names.map { it.event } + shownBands.map { it.event })
                            .map { it.id to it.date }.toSet()
                        dayEvents.filter { (it.id to it.date) !in named }.take(chosen.lines)
                            .forEachIndexed { i, ev ->
                                cell.addView(View(this).apply {
                                    tag = "rest_line"
                                    background = flat(BandColor.line(eventColor(ev), night), 1)
                                }, FrameLayout.LayoutParams(-1, restLine).apply {
                                    setMargins(dp(1), chosen.bottom + i * (restLine + restGap), dp(1), 0)
                                })
                            }
                        holidays[col]?.let {
                            cell.addView(cellText(it, nameDp, sundayText).apply {
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                                includeFontPadding = false
                            }, FrameLayout.LayoutParams(-1, holidayHeight).apply {
                                setMargins(dp(2), dateHeight - dp(1), 0, 0)
                            })
                        }
                        chosen.names.size + shownBands.size
                    },
                    LinearLayout.LayoutParams(0, -1, 1f)
                )
            }
            week.addView(cells, FrameLayout.LayoutParams(-1, -1))
            for (b in bands) week.addView(
                bandStrip(b, nameDp, !b.event.endDate.isBefore(today)),
                FrameLayout.LayoutParams(-1, oneLine).apply {
                    setMargins(weekNumWidth, bandTop + b.lane * slot, 0, 0)
                }
            )
            grid.addView(week, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        return grid
    }

    /** One multi-day strip, placed over its columns. It is not a target
     * itself: touches fall through to the days beneath it. */
    private fun bandStrip(b: BandLogic.Band, nameDp: Float, strong: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            fun space(cols: Int) {
                if (cols > 0) addView(View(this@MainActivity), LinearLayout.LayoutParams(0, 1, cols.toFloat()))
            }
            space(b.startCol)
            val holder = FrameLayout(this@MainActivity).apply {
                setPadding(if (b.opens) dp(1) else 0, 0, if (b.closes) dp(1) else 0, 0)
                addView(
                    nameBand(b.event, nameDp, strong, b.opens, b.closes).apply { maxLines = 1 },
                    FrameLayout.LayoutParams(-1, -1)
                )
            }
            addView(holder, LinearLayout.LayoutParams(0, -1, (b.endCol - b.startCol + 1).toFloat()))
            space(6 - b.endCol)
        }

    private fun buildCell(
        day: LocalDate, inMonth: Boolean, isToday: Boolean, holiday: String?,
        events: List<CalEvent>, bands: List<BandLogic.Band>,
        addNames: (FrameLayout, List<CalEvent>, List<BandLogic.Band>) -> Int
    ): FrameLayout {
        val cell = FrameLayout(this).apply {
            isClickable = true
            tag = "cell_$day"
            contentDescription = buildString {
                append("${day.monthValue}月${day.dayOfMonth}日")
                holiday?.let { append("、$it") }
                if (isToday) append("、今日")
                if (events.isNotEmpty()) {
                    append("、予定${events.size}件")
                    events.take(2).forEach { append("、${it.title}") }
                    if (events.size > 2) append("、ほか${events.size - 2}件")
                }
            }
            setOnClickListener {
                // A tap that lands while the pager is moving was
                // a grab, not a day selection (MOTION.md).
                if (!pagerIsAtRest()) return@setOnClickListener
                val prevDate = selectedDate
                selectedDate = day
                val tappedMonth = YearMonth.from(day)
                if (tappedMonth != displayedMonth) goToMonth(tappedMonth, selectionChanged = true)
                else refreshHomeSelection(prevDate)
            }
        }
        val dateColor = when {
            isToday -> onAccent
            !inMonth -> grayText
            day.dayOfWeek.value == 7 || holiday != null -> sundayText
            // Past days are quieter by colour here and by weight in names.
            day.isBefore(LocalDate.now(wallClock)) -> grayText
            else -> dark
        }
        cell.addView(cellText(day.dayOfMonth.toString(), 13f, dateColor).apply {
            tag = "date_number"
            gravity = Gravity.CENTER
            // H4: today is the strongest mark: ink disc, inverted numeral.
            if (isToday) background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(dark)
            }
        }, FrameLayout.LayoutParams(dp(22), dp(22)).apply { marginStart = dp(1) })
        val shown = addNames(cell, events, bands)
        if (events.size > shown) {
            cell.addView(cellText("+${events.size - shown}", 10f, grayText).apply {
                tag = "more_count"
                gravity = Gravity.CENTER_VERTICAL
            }, FrameLayout.LayoutParams(-2, dp(22), Gravity.END).apply { marginEnd = dp(3) })
        }
        markCell(cell, isToday, selected = day == selectedDate)
        return cell
    }

    /** The selection mark: a bold date with a short ink line under it.
     * Today keeps its disc. Nothing in the cell moves for it. */
    private fun markCell(cell: FrameLayout, isToday: Boolean, selected: Boolean) {
        cell.findViewWithTag<TextView>("date_number")?.setTypeface(
            Typeface.DEFAULT, if (isToday || selected) Typeface.BOLD else Typeface.NORMAL
        )
        val line = cell.findViewWithTag<View>("selection_underline")
        val marked = selected && !isToday
        if (marked && line == null) {
            cell.addView(View(this).apply {
                background = flat(dark, 2)
                tag = "selection_underline"
            }, FrameLayout.LayoutParams(dp(14), dp(2)).apply { setMargins(dp(5), dp(20), 0, 0) })
        } else if (!marked && line != null) {
            cell.removeView(line)
        }
    }

    private fun buildTimeline(): LinearLayout {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
            tag = "timeline"
        }
        val dayEvents = core.eventsOn(selectedDate).filter { eventVisible(it) }
        if (dayEvents.isEmpty()) {
            list.addView(text("この日は予定なし", 14f, grayText).apply { setPadding(0, dp(12), 0, dp(8)) })
            // USE-11: with a completely empty calendar, say how the
            // first event gets in — the only guidance a first launch needs.
            if (core.all().isEmpty()) {
                list.addView(text(OnboardingFlow.emptyHint(onboardingChoice), 12f, grayText))
            }
        }
        for (e in CellLogic.sortedForCell(dayEvents)) list.addView(eventRow(e, selectedDate))
        return list
    }

    // ---------- Month pager (v0.9.0, vertical since v0.11.0) ----------

    private fun pagerIsAtRest(): Boolean {
        if (pagerDragging || pagerSpringActive) return false
        val track = pagerTrack ?: return true
        if (pagerSize <= 0) return true
        return kotlin.math.abs(track.translationY + pagerSize) < 1f
    }

    /**
     * Selection changed within the displayed month (TRANS-06): move
     * only the selection marks — the grids are NOT rebuilt, so the
     * tapped cell (and TalkBack's focus on it) survives — and swap
     * the sheet body with a short fade.
     */
    private fun refreshHomeSelection(previousDate: LocalDate) {
        if (previousDate != selectedDate) {
            for (page in pagerPages) {
                updateCellMark(page, previousDate, selected = false)
                updateCellMark(page, selectedDate, selected = true)
            }
        }
        swapSheetContent()
    }

    /** Set or clear one cell's selection mark in place, with the same
     * [markCell] the grid is built with. */
    private fun updateCellMark(page: FrameLayout, date: LocalDate, selected: Boolean) {
        val cell = page.findViewWithTag<FrameLayout>("cell_$date") ?: return
        markCell(cell, isToday = date == LocalDate.now(wallClock), selected = selected)
    }

    private fun rebuildSheetBody() {
        sheetTitleView?.text = timelineTitleText()
        val body = sheetBodyView ?: return
        body.removeAllViews()
        body.addView(buildDayBar(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })
        body.addView(buildTimeline())
    }

    private fun swapSheetContent() {
        val body = sheetBodyView ?: return
        if (Motion.reducedMotion(this)) { rebuildSheetBody(); return }
        body.animate().cancel()
        body.animate()
            .alpha(0f)
            .setDuration(MotionTokens.exitOf(MotionTokens.FAST_MS))
            .setInterpolator(MotionTokens.EASE_OUT)
            .withEndAction {
                rebuildSheetBody()
                body.animate().alpha(1f)
                    .setDuration(MotionTokens.FAST_MS)
                    .setInterpolator(MotionTokens.EASE_OUT)
                    .start()
            }
            .start()
    }

    /**
     * Programmatic month move (today button, month jump, spill-day
     * tap): an adjacent month rides the pager spring; a far month
     * cross-fades (MOTION.md). selectedDate is the caller's business,
     * exactly as before. When the caller did not just change the
     * selection, the sheet's scroll position is carried across the
     * rebuild (TRANS-11); a changed selection starts at the top.
     */
    private fun goToMonth(target: YearMonth, selectionChanged: Boolean = false) {
        val diff = (target.year * 12 + target.monthValue) -
            (displayedMonth.year * 12 + displayedMonth.monthValue)
        when {
            diff == 0 -> return
            (diff == 1 || diff == -1) && pagerTrack != null && pagerSize > 0 -> {
                settleScrollRestore = if (selectionChanged) null
                    else selectedDate to (homeScrollView?.scrollY ?: 0)
                startPagerSpringTo(-pagerSize - diff * pagerSize.toFloat())
            }
            else -> {
                if (!selectionChanged) {
                    pendingSheetScroll = selectedDate to (homeScrollView?.scrollY ?: 0)
                }
                displayedMonth = target
                showHome(ScreenAnim.FADE)
            }
        }
    }

    private fun startPagerSpringTo(targetTranslation: Float) {
        val track = pagerTrack ?: return
        pagerSpring.value = track.translationY
        pagerSpring.target = targetTranslation
        if (Motion.reducedMotion(this)) {
            pagerSpring.snap(targetTranslation)
            track.translationY = targetTranslation
            onPagerSpringRest()
            return
        }
        if (!pagerSpringActive) {
            pagerSpringActive = true
            pagerLastFrameNanos = 0L
            Choreographer.getInstance().postFrameCallback(pagerFrameCallback)
        }
    }

    /** Elapsed-time spring driver: values come from the analytic
     * solution, so the motion does not depend on the frame rate. */
    private fun stepPagerFrame(frameTimeNanos: Long) {
        if (!pagerSpringActive) { pagerLastFrameNanos = 0L; return }
        val track = pagerTrack ?: run { pagerSpringActive = false; return }
        val dt = if (pagerLastFrameNanos == 0L) 1f / 60f
            else minOf((frameTimeNanos - pagerLastFrameNanos) / 1e9f, 1f / 20f)
        pagerLastFrameNanos = frameTimeNanos
        val moving = pagerSpring.step(dt)
        track.translationY = pagerSpring.value
        updateTitlePreview(pagerSpring.value + pagerSize)
        if (moving) {
            Choreographer.getInstance().postFrameCallback(pagerFrameCallback)
        } else {
            pagerSpringActive = false
            pagerLastFrameNanos = 0L
            onPagerSpringRest()
        }
    }

    /** The spring has landed: if it landed on a side page, that page's
     * month becomes the displayed month and the home is rebuilt with
     * the pager re-centred — pixel-continuous with the landed frame. */
    private fun onPagerSpringRest() {
        if (pagerSize <= 0) return
        val shift = Math.round((pagerSpring.target + pagerSize) / pagerSize.toFloat()).toInt()
        if (shift != 0) {
            // The rebuild restores the sheet scroll captured when
            // this settle began (TRANS-11).
            pendingSheetScroll = settleScrollRestore
            settleScrollRestore = null
            displayedMonth = displayedMonth.minusMonths(shift.toLong())
            showHome()
        } else {
            // Settled back home: the title preview returns too.
            updateTitlePreview(0f)
        }
    }

    /**
     * While the pager is away from centre (drag or settle flight),
     * the header title previews the month being approached once the
     * drag passes half a page (TRANS-10); coming back inside half a
     * page restores the current month. Settle confirms it.
     */
    private fun updateTitlePreview(offset: Float) {
        if (pagerSize <= 0) return
        val shift = when {
            offset > pagerSize / 2f -> 1
            offset < -pagerSize / 2f -> -1
            else -> 0
        }
        if (shift == pagerPreviewShift) return
        pagerPreviewShift = shift
        val m = displayedMonth.minusMonths(shift.toLong())
        homeTitleView?.text = "${m.monthValue}月"
        homeYearView?.text = yearChoiceLabel(m.year)
    }

    /** A finger touched the pager: a running settle stops where it is
     * (position and velocity carry over — the grab is never blocked). */
    private fun pagerTouchDown() {
        if (pagerSpringActive) {
            pagerSpringActive = false
            Choreographer.getInstance().removeFrameCallback(pagerFrameCallback)
            pagerLastFrameNanos = 0L
        }
        pagerTrack?.let { pagerSpring.value = it.translationY }
        pagerDragging = true
        // A drag never changes the selection, so the sheet scroll
        // captured now is what a month-changing settle restores
        // (TRANS-11).
        dragScrollCapture = selectedDate to (homeScrollView?.scrollY ?: 0)
    }

    private fun pagerDragTo(translationY: Float) {
        val track = pagerTrack ?: return
        val clamped = translationY.coerceIn(-2f * pagerSize, 0f)
        track.translationY = clamped
        pagerSpring.value = clamped
        updateTitlePreview(clamped + pagerSize)
    }

    private fun pagerRelease(velocityY: Float) {
        pagerDragging = false
        val track = pagerTrack ?: return
        settleScrollRestore = dragScrollCapture
        val offset = track.translationY + pagerSize
        val shift = PagerLogic.settleShift(offset, velocityY, pagerSize)
        pagerSpring.velocity = velocityY
        startPagerSpringTo(-pagerSize + shift * pagerSize.toFloat())
    }

    /**
     * The clipping frame around the three pager pages. It takes the
     * gesture over only when the drag is clearly vertical, so day
     * taps keep working; once taken, the track follows the finger 1:1
     * and the release settles by position + velocity (PagerLogic).
     * Horizontal swipes never switch months (v0.11.0). The grid area
     * has no scrollable ancestor and the sheet's own scroller is a
     * separate subtree below, so vertical drags that start on the
     * grid belong to the pager alone.
     */
    private inner class MonthPagerClip : FrameLayout(this) {
        private var downX = 0f
        private var downY = 0f
        private var startTranslation = 0f
        private var intercepting = false
        private var velocityTracker: VelocityTracker? = null

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            val h = b - t
            if (h > 0 && h != pagerSize) {
                pagerSize = h
                pagerPages.forEach { page ->
                    page.layoutParams = LinearLayout.LayoutParams(-1, h)
                }
                pagerTrack?.let { track ->
                    track.layoutParams = FrameLayout.LayoutParams(-1, h * 3)
                }
                if (!pagerDragging && !pagerSpringActive) {
                    pagerTrack?.translationY = -h.toFloat()
                    pagerSpring.snap(-h.toFloat())
                }
            }
        }

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y
                    intercepting = false
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    velocityTracker?.addMovement(ev)
                    pagerTouchDown()
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    if (!intercepting) {
                        val dx = ev.x - downX
                        val dy = ev.y - downY
                        val slop = ViewConfiguration.get(context).scaledTouchSlop
                        if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.2f) {
                            intercepting = true
                            startTranslation = pagerTrack?.translationY ?: -pagerSize.toFloat()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    if (!intercepting) {
                        // A plain tap: if it grabbed the pager
                        // mid-flight, settle back to the nearest page.
                        val off = (pagerTrack?.translationY ?: -pagerSize.toFloat()) + pagerSize
                        if (kotlin.math.abs(off) > 1f) pagerRelease(0f) else pagerDragging = false
                    }
                }
            }
            return false
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y
                    startTranslation = pagerTrack?.translationY ?: -pagerSize.toFloat()
                    velocityTracker?.recycle()
                    velocityTracker = VelocityTracker.obtain()
                    velocityTracker?.addMovement(ev)
                    pagerTouchDown()
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(ev)
                    pagerDragTo(startTranslation + (ev.y - downY))
                }
                MotionEvent.ACTION_UP -> {
                    velocityTracker?.addMovement(ev)
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vy = velocityTracker?.yVelocity ?: 0f
                    velocityTracker?.recycle()
                    velocityTracker = null
                    intercepting = false
                    pagerRelease(vy)
                }
                MotionEvent.ACTION_CANCEL -> {
                    velocityTracker?.recycle()
                    velocityTracker = null
                    intercepting = false
                    pagerRelease(0f)
                }
            }
            return true
        }
    }

    // ---------- Screen 2: add / edit ----------

    /**
     * Opens the editor. A draft stashed by an external landing
     * (USE-06) is consumed here — only by a plain "add event" open
     * (no existing event, no explicit draft, no occurrence detach) —
     * so interrupted input comes back exactly once.
     */
    fun showEditor(
        existing: CalEvent?,
        initialDate: LocalDate,
        anim: ScreenAnim = ScreenAnim.NONE,
        draft: EditorDraft? = null,
        detachSeriesId: String? = null,
        detachDate: LocalDate? = null
    ) {
        val useDraft = draft ?: if (existing == null && detachSeriesId == null) {
            val s = stashedDraft
            if (s != null) { stashedDraft = null; s } else null
        } else null
        showEditorImpl(existing, initialDate, anim, useDraft, detachSeriesId, detachDate)
    }

    private fun showEditorImpl(
        existing: CalEvent?,
        initialDate: LocalDate,
        anim: ScreenAnim = ScreenAnim.NONE,
        draft: EditorDraft? = null,
        detachSeriesId: String? = null,
        detachDate: LocalDate? = null
    ) {
        if (existing != null && existing.isReadOnly) { showDetail(existing.id); return }
        onHome = false
        enterScreen(ScreenState.Editor(existing?.id, initialDate, detachDate))
        val root = rootFrame(groupedBg, anim)
        val screen = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(screen, FrameLayout.LayoutParams(-1, -1))
        screen.addView(topBar(
            when {
                detachSeriesId != null -> "この回だけ直す"
                existing == null -> "予定を入れる"
                else -> "予定を直す"
            }, anim, LineIcon.Shape.CLOSE, "やめる"
        ))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(24))
        }
        screen.addView(ScrollView(this).apply { addView(column) }, LinearLayout.LayoutParams(-1, 0, 1f))

        // Form fields follow the recipe (YOHAKU-08): no box, no
        // background — the field sits on the ground with one
        // control-border line under it (see underlinedField below).
        fun fieldInput(hintText: String): EditText = EditText(this).apply {
            hint = hintText
            textSize = 16f
            setTextColor(dark)
            setHintTextColor(grayText)
            background = null
            setPadding(0, dp(12), 0, dp(12))
        }
        /** An input plus its control-border underline, as one block. */
        fun underlinedField(input: EditText): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input, LinearLayout.LayoutParams(-1, -2))
            addView(View(this@MainActivity).apply { setBackgroundColor(controlBorder) },
                LinearLayout.LayoutParams(-1, dp(1)))
        }

        // Borderless title (yohaku editor style) with a hairline under it.
        // A restored draft (TRANS-03) wins over the stored event.
        val titleInput = fieldInput("予定の名前").apply {
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(8), 0, dp(12))
            if (draft != null) setText(draft.title)
            else if (existing != null) setText(existing.title)
        }
        column.addView(titleInput, LinearLayout.LayoutParams(-1, -2))
        column.addView(View(this).apply { setBackgroundColor(dark) }, LinearLayout.LayoutParams(-1, dp(2)))

        var date = draft?.date ?: existing?.date ?: initialDate
        // The monthly-ordinal label (GAP-19) follows the picked date;
        // the hook is wired once that section exists.
        var onFormDateChanged: () -> Unit = {}
        fun dateText(d: LocalDate): String = dayLabel(d)
        var endDate = draft?.endDate ?: existing?.endDate ?: initialDate
        // Repaints every row that shows a date or a time.
        var paintTimes: () -> Unit = {}
        /** Moving the day moves the whole event: its length stays. */
        fun moveTo(day: LocalDate) {
            val span = (endDate.toEpochDay() - date.toEpochDay()).coerceAtLeast(0)
            date = day
            endDate = day.plusDays(span)
            onFormDateChanged()
            paintTimes()
        }
        lateinit var dateRow: ValueRow
        dateRow = valueRow("日付", dateText(date)) {
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                moveTo(LocalDate.of(y, m + 1, d))
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        column.addView(dateRow.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })

        lateinit var endDateRow: ValueRow
        endDateRow = valueRow("終わる日", "") {
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                val picked = LocalDate.of(y, m + 1, d)
                endDate = if (picked.isBefore(date)) date else picked
                paintTimes()
            }, endDate.year, endDate.monthValue - 1, endDate.dayOfMonth).show()
        }
        // End date lives with the optional fields, not on the short form.

        // BASIC2-23: a new event for today starts at the next full hour;
        // other days keep the 9:00 default.
        val defaultStart: Int = if (existing == null && initialDate == LocalDate.now(wallClock)) {
            val nextHour = LocalTime.now(wallClock).hour + 1
            if (nextHour > 23) 23 * 60 else nextHour * 60
        } else 9 * 60
        var start: Int? = when {
            draft != null -> draft.startMinutes
            existing != null -> existing.startMinutes
            else -> defaultStart
        }
        var end: Int? = when {
            draft != null -> draft.endMinutes
            existing != null -> existing.endMinutes
            else -> (defaultStart + defaultDuration).coerceAtMost(23 * 60 + 59)
        }
        // Turning 終日 off brings back the time it replaced.
        var timedStart = start ?: defaultStart
        var timedEnd = end
        fun setStart(s: Int) {
            start = s
            end = (s + defaultDuration).coerceAtMost(23 * 60 + 59)
            paintTimes()
        }
        fun setAllDay(on: Boolean) {
            if (on) {
                start?.let { timedStart = it; timedEnd = end }
                start = null; end = null
            } else {
                start = timedStart
                end = timedEnd ?: (timedStart + defaultDuration).coerceAtMost(23 * 60 + 59)
            }
            paintTimes()
        }
        val allDayRow = SwitchRow("終日", start == null, null) { setAllDay(it) }
        column.addView(allDayRow.view)
        val startRow = valueRow("開始", "") {
            val base = start ?: timedStart
            TimePickerDialog(this@MainActivity, { _, h, m -> setStart(h * 60 + m) }, base / 60, base % 60, true).show()
        }
        column.addView(startRow.view)
        val chipStarts = listOf(9 * 60, 12 * 60, 15 * 60, 18 * 60)
        val timeChips = chipStarts.map { s -> crowdChip(formatMinutes(s)) { setStart(s) } }
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(4))
        }
        addCrowdRow(chips, timeChips)
        column.addView(chips)
        // End time is changeable too (UX2-07).
        val endRow = valueRow("終了", "") {
            val base = end ?: ((start ?: 9 * 60) + defaultDuration)
            TimePickerDialog(this@MainActivity, { _, h, m ->
                val e = h * 60 + m
                end = e
                // An end at or before the start means "past midnight":
                // the end date rolls to the next day (BASIC-03/12).
                if (start != null && e <= start!! && endDate == date) endDate = date.plusDays(1)
                paintTimes()
            }, (base / 60) % 24, base % 60, true).show()
        }
        column.addView(endRow.view)
        paintTimes = {
            val timed = if (start == null) View.GONE else View.VISIBLE
            for (v in listOf(startRow.view, chips, endRow.view)) v.visibility = timed
            allDayRow.set(start == null)
            start?.let { s ->
                val until = end ?: (s + defaultDuration)
                startRow.value.text = formatMinutes(s)
                endRow.value.text = (if (endDate.isAfter(date)) "${endDate.monthValue}月${endDate.dayOfMonth}日 " else "") +
                    formatMinutes(until % 1440)
            }
            dateRow.value.text = dateText(date)
            endDateRow.value.text = if (endDate.isAfter(date)) dateText(endDate) else "同じ日"
            timeChips.forEachIndexed { i, b -> paintChoice(b, chipStarts[i] == start) }
        }
        paintTimes()

        // Short form: name, day, time, save. Repeat, reminders, place
        // and the rest stay behind one control until asked for.
        val advanced = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "editor_advanced"
            visibility = View.GONE
        }
        lateinit var advancedToggle: Button
        advancedToggle = plainButton("くわしく（繰り返し・通知・場所）", 15f, dark) {
            advanced.visibility = View.VISIBLE
            advancedToggle.visibility = View.GONE
        }
        advancedToggle.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            typeface = Typeface.DEFAULT
            minimumHeight = dp(52)
            setPadding(0, dp(6), 0, dp(6))
            isSingleLine = false
            maxLines = 2
            setCompoundDrawablesWithIntrinsicBounds(null, null, LineIcon(LineIcon.Shape.DOWN, grayText, dp(20)), null)
        }
        column.addView(advancedToggle, LinearLayout.LayoutParams(-1, -2))
        advanced.addView(endDateRow.view)
        column.addView(advanced, LinearLayout.LayoutParams(-1, -2))

        // Natural-language quick add (GAP-17) sits with the optional
        // fields. The title input stays the form's first field.
        if (existing == null && detachSeriesId == null) {
            val quickRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val quickInput = fieldInput("例: 明日 15時 会議").apply { textSize = 14f }
            quickRow.addView(quickInput, LinearLayout.LayoutParams(0, -2, 1f))
            val quickBtn = plainButton("読み取る", 14f, dark) {
                val parsed = QuickParse.parse(quickInput.text.toString(), LocalDate.now(wallClock))
                if (parsed.hasDate) {
                    moveTo(parsed.date)
                }
                if (parsed.startMinutes != null) {
                    start = parsed.startMinutes
                    end = parsed.endMinutes
                        ?: (parsed.startMinutes + defaultDuration).coerceAtMost(23 * 60 + 59)
                } else if (quickInput.text.toString().contains("終日")) {
                    setAllDay(true)
                }
                if (parsed.title.isNotEmpty()) titleInput.setText(parsed.title)
                paintTimes()
            }
            quickRow.addView(quickBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) })
            advanced.addView(quickRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, 0) })
        }

        var owner = draft?.owner ?: existing?.owner ?: Owner.SELF
        advanced.addView(sectionLabel("だれの予定").apply { setPadding(0, dp(24), 0, dp(6)) })
        advanced.addView(text("色の目印です。「2人」は、ふたりの予定です。", 12f, grayText).apply { setPadding(0, 0, 0, dp(8)) })
        val ownerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ownerButtons = mutableListOf<Button>()
        fun paintOwners() {
            ownerButtons.forEachIndexed { i, b ->
                val o = listOf(Owner.SELF, Owner.COUPLE, Owner.OTHER)[i]
                val selected = o == owner
                // Selected is the accent fill for every owner (YOHAKU-07);
                // the owner colour survives only as a small dot inside
                // the chip (a scaled-down ● glyph in the owner colour).
                paintChoice(b, selected)
                val label = listOf("自分", "2人", "その他")[i]
                val dotColor = when (o) {
                    Owner.SELF -> purple; Owner.COUPLE -> pink; Owner.OTHER -> dotOther
                }
                val span = android.text.SpannableString("● $label")
                span.setSpan(android.text.style.ForegroundColorSpan(dotColor), 0, 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                span.setSpan(android.text.style.RelativeSizeSpan(0.6f), 0, 1,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                b.text = span
            }
        }
        listOf(Owner.SELF to "自分", Owner.COUPLE to "2人", Owner.OTHER to "その他").forEach { (o, label) ->
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                addPressFeedback(this)
                setOnClickListener { owner = o; paintOwners() }
            }
            ownerButtons.add(b)
            ownerRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        }
        paintOwners()
        advanced.addView(ownerRow)

        // Calendar (GAP-11) and colour (GAP-04): which named calendar
        // the event belongs to, and an optional colour of its own.
        // Both are quiet rows — the colour shows up later only as the
        // event's dot/bar colour, never as a filled area.
        var selectedCalendarId: String? = draft?.calendarId ?: existing?.calendarId
            ?: defaultCalendarId?.takeIf { calendarBook.byId(it) != null }
        var selectedColorKey: String? = draft?.colorKey ?: existing?.colorKey
        advanced.addView(sectionLabel("カレンダー").apply { setPadding(0, dp(24), 0, dp(6)) })
        val calendarRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val calendarButtons = mutableListOf<Pair<Button, String?>>()
        fun paintCalendars() {
            calendarButtons.forEach { (b, id) ->
                val selected = id == selectedCalendarId
                paintChoice(b, selected)
            }
        }
        fun rebuildCalendarRow() {
            calendarRow.removeAllViews()
            calendarButtons.clear()
            val entries: List<Pair<String, String?>> =
                listOf("標準" to null) + calendarBook.all().map { it.name to it.id }
            entries.forEach { (label, id) ->
                val b = Button(this).apply {
                    text = label
                    isAllCaps = false
                    stateListAnimator = null
                    elevation = 0f
                    addPressFeedback(this)
                    setOnClickListener { selectedCalendarId = id; paintCalendars() }
                }
                calendarButtons.add(b to id)
                calendarRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) })
            }
            val addBtn = Button(this).apply {
                text = "＋追加"
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                background = flat(chipBg, 999)
                setTextColor(dark)
                addPressFeedback(this)
                setOnClickListener {
                    showCalendarEditDialog(null) { created ->
                        selectedCalendarId = created.id
                        rebuildCalendarRow()
                    }
                }
            }
            calendarRow.addView(addBtn, LinearLayout.LayoutParams(-2, -2))
            paintCalendars()
        }
        rebuildCalendarRow()
        val calendarScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(calendarRow)
        }
        advanced.addView(calendarScroll)

        advanced.addView(sectionLabel("色").apply { setPadding(0, dp(24), 0, dp(6)) })
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val colorViews = mutableListOf<Pair<View, String>>()
        lateinit var autoColorBtn: Button
        fun paintColors() {
            val autoSelected = selectedColorKey == null
            paintChoice(autoColorBtn, autoSelected)
            colorViews.forEach { (v, key) ->
                val selected = key == selectedColorKey
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(EventPalette.argb(key, night) ?: chipBg)
                    if (selected) setStroke(dp(2), dark)
                }
            }
        }
        run {
            autoColorBtn = Button(this).apply {
                text = "自動"
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                addPressFeedback(this)
                setOnClickListener { selectedColorKey = null; paintColors() }
            }
            colorRow.addView(autoColorBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
            EventPalette.swatches.forEach { sw ->
                val key = sw.key
                val swatch = View(this).apply {
                    isClickable = true
                    contentDescription = "色: ${sw.label}"
                    addPressFeedback(this)
                    setOnClickListener { selectedColorKey = key; paintColors() }
                }
                colorViews.add(swatch to key)
                colorRow.addView(swatch, LinearLayout.LayoutParams(dp(40), dp(40)).apply { setMargins(0, 0, dp(4), 0) })
            }
        }
        paintColors()
        val colorScroll = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(colorRow)
        }
        advanced.addView(colorScroll)

        // Recurrence (BASIC-02; v0.7.0 BASIC2-01/04): frequency chips,
        // an interval stepper, weekday chips for weekly rules, and a
        // three-way end condition (never / by date / by count).
        var repeat = existing?.repeat ?: Repeat.NONE
        var repeatInterval = existing?.repeatInterval ?: 1
        var repeatDays: MutableSet<Int> = (existing?.repeatDays ?: emptySet()).toMutableSet()
        if (repeatDays.isEmpty()) repeatDays.add((existing?.date ?: initialDate).dayOfWeek.value)
        var endMode = when {
            existing?.repeatCount != null -> 2
            existing?.repeatUntil != null -> 1
            else -> 0
        }
        var repeatUntil: LocalDate? = existing?.repeatUntil
        var repeatCount: Int = existing?.repeatCount ?: 4
        val repeatFirstIdx = advanced.childCount
        advanced.addView(sectionLabel("繰り返し").apply { setPadding(0, dp(24), 0, dp(6)) })
        val repeatRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val repeatButtons = mutableListOf<Pair<Button, Repeat>>()
        lateinit var untilRow: ValueRow
        lateinit var intervalRow: LinearLayout
        lateinit var intervalLabel: TextView
        lateinit var weekdayRow: LinearLayout
        val weekdayButtons = mutableListOf<Pair<Button, Int>>()
        // Monthly ordinal-weekday mode (GAP-19): "第2月曜日" instead
        // of "毎月15日". The ordinal derives from the picked date.
        lateinit var ordinalRow: LinearLayout
        lateinit var ordinalLabel: TextView
        val ordinalButtons = mutableListOf<Pair<Button, Boolean>>()
        var ordinalMode: Boolean = existing?.repeatWeekOfMonth != null
        fun ordinalOf(d: LocalDate): Int {
            val n = (d.dayOfMonth - 1) / 7 + 1
            return if (d.plusDays(7).monthValue != d.monthValue) -1 else n
        }
        fun ordinalName(d: LocalDate): String {
            val n = ordinalOf(d)
            val nth = if (n == -1) "最終" else "第$n"
            return "$nth${"月火水木金土日"[d.dayOfWeek.value - 1]}曜日"
        }
        lateinit var endModeRow: LinearLayout
        val endModeButtons = mutableListOf<Pair<Button, Int>>()
        lateinit var countRow: LinearLayout
        lateinit var countLabel: TextView
        fun paintRepeat() {
            repeatButtons.forEach { (b, r) ->
                val selected = r == repeat
                paintChoice(b, selected)
            }
            val active = repeat != Repeat.NONE
            intervalRow.visibility = if (active) View.VISIBLE else View.GONE
            weekdayRow.visibility = if (repeat == Repeat.WEEKLY) View.VISIBLE else View.GONE
            ordinalRow.visibility = if (repeat == Repeat.MONTHLY) View.VISIBLE else View.GONE
            ordinalButtons.forEach { (b, m) ->
                val selected = m == ordinalMode
                paintChoice(b, selected)
            }
            ordinalLabel.text = if (ordinalMode) "${ordinalName(date)}"
                else "毎月 ${date.dayOfMonth}日"
            endModeRow.visibility = if (active) View.VISIBLE else View.GONE
            val unit = when (repeat) {
                Repeat.DAILY -> "日"; Repeat.WEEKLY -> "週"
                Repeat.MONTHLY -> "か月"; Repeat.YEARLY -> "年"; Repeat.NONE -> ""
            }
            intervalLabel.text = if (repeatInterval == 1) "毎$unit" else "$repeatInterval${unit}ごと"
            weekdayButtons.forEach { (b, d) ->
                val selected = d in repeatDays
                paintChoice(b, selected)
            }
            endModeButtons.forEach { (b, m) ->
                val selected = m == endMode
                paintChoice(b, selected)
            }
            untilRow.view.visibility = if (active && endMode == 1) View.VISIBLE else View.GONE
            untilRow.value.text = repeatUntil?.let { dateText(it) } ?: "選ぶ"
            countRow.visibility = if (active && endMode == 2) View.VISIBLE else View.GONE
            countLabel.text = "${repeatCount}回"
        }
        fun repeatChip(r: Repeat, label: String): Button = crowdChip(label) {
            repeat = r; paintRepeat()
        }
        val repeatTop = listOf(Repeat.NONE to "なし", Repeat.DAILY to "毎日", Repeat.WEEKLY to "毎週")
        val repeatBottom = listOf(Repeat.MONTHLY to "毎月", Repeat.YEARLY to "毎年")
        val repeatRowA = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val repeatRowB = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addCrowdRow(repeatRowA, repeatTop.map { (r, label) ->
            repeatChip(r, label).also { repeatButtons.add(it to r) }
        })
        addCrowdRow(repeatRowB, repeatBottom.map { (r, label) ->
            repeatChip(r, label).also { repeatButtons.add(it to r) }
        })
        repeatRow.addView(repeatRowA, LinearLayout.LayoutParams(-1, -2))
        repeatRow.addView(repeatRowB, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        advanced.addView(repeatRow, LinearLayout.LayoutParams(-1, -2))
        // Interval stepper (1..12).
        intervalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        intervalLabel = text("", 15f, dark, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        intervalRow.addView(intervalLabel)
        intervalRow.addView(flatButton("−", chipBg, dark, 999) {
            if (repeatInterval > 1) { repeatInterval--; paintRepeat() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { setMargins(0, 0, dp(6), 0) })
        intervalRow.addView(flatButton("＋", chipBg, dark, 999) {
            if (repeatInterval < 12) { repeatInterval++; paintRepeat() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        advanced.addView(intervalRow)
        // Weekday chips for weekly rules (multi-select, never empty).
        weekdayRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        listOf(1 to "月", 2 to "火", 3 to "水", 4 to "木", 5 to "金", 6 to "土", 7 to "日").forEach { (d, label) ->
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                minWidth = 0
                minimumWidth = 0
                isSingleLine = true
                setPadding(0, 0, 0, 0)
                addPressFeedback(this)
                setOnClickListener {
                    if (d in repeatDays) { if (repeatDays.size > 1) repeatDays.remove(d) }
                    else repeatDays.add(d)
                    paintRepeat()
                }
            }
            weekdayButtons.add(b to d)
            weekdayRow.addView(b, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4) })
        }
        advanced.addView(weekdayRow, LinearLayout.LayoutParams(-1, -2))
        // Monthly ordinal toggle (GAP-19), visible for MONTHLY only.
        ordinalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        ordinalLabel = text("", 15f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        ordinalRow.addView(ordinalLabel)
        listOf(false to "日付で", true to "第n曜日").forEach { (m, label) ->
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                addPressFeedback(this)
                setOnClickListener { ordinalMode = m; paintRepeat() }
            }
            ordinalButtons.add(b to m)
            ordinalRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) })
        }
        advanced.addView(ordinalRow)
        onFormDateChanged = { paintRepeat() }
        // End condition: never / by date / by count (BASIC2-04).
        endModeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        addCrowdRow(endModeRow, listOf(0 to "終わらない", 1 to "日付で終わる", 2 to "回数で終わる").map { (m, label) ->
            crowdChip(label) { endMode = m; paintRepeat() }.also { endModeButtons.add(it to m) }
        })
        advanced.addView(endModeRow, LinearLayout.LayoutParams(-1, -2))
        untilRow = valueRow("最後の日", "") {
            val base = repeatUntil ?: date.plusMonths(1)
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                repeatUntil = LocalDate.of(y, m + 1, d)
                paintRepeat()
            }, base.year, base.monthValue - 1, base.dayOfMonth).show()
        }
        advanced.addView(untilRow.view)
        // Count stepper (1..100).
        countRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        countLabel = text("", 15f, dark, true).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
        countRow.addView(countLabel)
        countRow.addView(flatButton("−", chipBg, dark, 999) {
            if (repeatCount > 1) { repeatCount--; paintRepeat() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)).apply { setMargins(0, 0, dp(6), 0) })
        countRow.addView(flatButton("＋", chipBg, dark, 999) {
            if (repeatCount < 100) { repeatCount++; paintRepeat() }
        }, LinearLayout.LayoutParams(dp(44), dp(44)))
        advanced.addView(countRow)
        paintRepeat()

        // Reminders (BASIC-01; v0.7.0 BASIC2-05): a list, not a single
        // value — rows can be added (presets or a custom offset) and
        // removed. New events start from the default setting (BASIC2-09).
        val reminders: MutableList<Int> = (
            if (existing != null) existing.reminders
            else defaultRemind?.let { listOf(it) } ?: emptyList()
            ).toMutableList()
        // H3: "この回だけ直す" detaches one occurrence as a single event, which
        // drops the series repeat settings. Hide the section rather than show
        // controls whose changes would silently disappear.
        if (detachSeriesId != null) {
            for (i in repeatFirstIdx until advanced.childCount) advanced.getChildAt(i).visibility = View.GONE
        }
        advanced.addView(sectionLabel("通知").apply { setPadding(0, dp(24), 0, dp(6)) })
        val remindList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun paintReminders() {
            remindList.removeAllViews()
            if (reminders.isEmpty()) {
                remindList.addView(text("通知なし", 14f, grayText).apply { setPadding(0, dp(2), 0, dp(2)) })
            }
            for (v in reminders.sortedDescending()) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(text(remindLabelOf(v), 15f, dark).apply {
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                })
                row.addView(plainButton("削除", 13f, danger) {
                    reminders.remove(v)
                    paintReminders()
                })
                remindList.addView(row, LinearLayout.LayoutParams(-1, dp(48)))
            }
        }
        advanced.addView(remindList)
        fun remindChip(minutes: Int, label: String): Button = crowdChip(label) {
            if (minutes !in reminders) { reminders.add(minutes); paintReminders() }
        }
        val remindTop = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val remindBottom = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        addCrowdRow(remindTop, listOf(0 to "開始時", 10 to "10分前", 30 to "30分前", 60 to "1時間前").map { (v, label) ->
            remindChip(v, label)
        })
        val customRemindBtn = crowdChip("カスタム") {
            showCustomRemindDialog { v ->
                if (v !in reminders) { reminders.add(v); paintReminders() }
            }
        }
        addCrowdRow(remindBottom, listOf(120 to "2時間前", 1440 to "前日", 4320 to "3日前").map { (v, label) ->
            remindChip(v, label)
        } + customRemindBtn)
        advanced.addView(remindTop, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        advanced.addView(remindBottom, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        paintReminders()

        // Location / memo live in the edit form (folded away on first add
        // per the mock; shown here when editing, or expandable when adding).
        val locationInput = fieldInput("場所（任意）").apply {
            if (draft != null) setText(draft.location)
            else if (existing != null) setText(existing.location)
        }
        val memoInput = fieldInput("メモ（任意）").apply {
            if (draft != null) setText(draft.memo)
            else if (existing != null) setText(existing.memo)
        }
        // URL / meeting link (GAP-05/06): one field carries both —
        // a meeting link is a URL.
        val urlInput = fieldInput("URL・会議リンク（任意）").apply {
            if (draft != null) setText(draft.url)
            else if (existing != null) setText(existing.url)
        }
        val locationField = underlinedField(locationInput)
        val memoField = underlinedField(memoInput)
        val urlField = underlinedField(urlInput)
        // Lets the template picker unfold the folded fields.
        var expandMore: () -> Unit = {}
        // A restored draft that already carries a place/memo/url opens
        // with the fields shown, like an existing event does.
        val draftHasPlace = draft != null &&
            (draft.location.isNotBlank() || draft.memo.isNotBlank() || draft.url.isNotBlank())
        if (existing != null || draftHasPlace) {
            advanced.addView(locationField, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })
            advanced.addView(memoField, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
            advanced.addView(urlField, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
        } else {
            lateinit var moreRow: LinearLayout
            moreRow = actionRow("場所・メモも入れる") {
                val idx = advanced.indexOfChild(moreRow)
                listOf(locationField, memoField, urlField).forEachIndexed { i, field ->
                    if (field.parent == null) advanced.addView(field, idx + i)
                }
                moreRow.visibility = View.GONE
            }
            expandMore = { moreRow.getChildAt(0).performClick() }
            advanced.addView(moreRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }

        // Apply a saved template (GAP-12): fills the form's shape —
        // title, time, owner, place, memo, URL, colour, calendar,
        // reminders — but never the date, which stays the picked day.
        if (existing == null && detachSeriesId == null && templateStore.all().isNotEmpty()) {
            val templateRow = actionRow("テンプレートから入れる") {
                val templates = templateStore.all()
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("テンプレート")
                        .setItems(templates.map { it.title }.toTypedArray()) { _, which ->
                            val t = templates[which]
                            titleInput.setText(t.title)
                            start = t.startMinutes
                            end = t.endMinutes
                            owner = t.owner
                            locationInput.setText(t.location)
                            memoInput.setText(t.memo)
                            urlInput.setText(t.url)
                            if (t.location.isNotBlank() || t.memo.isNotBlank() || t.url.isNotBlank()) expandMore()
                            selectedColorKey = t.colorKey
                            selectedCalendarId = t.calendarId?.takeIf { calendarBook.byId(it) != null }
                            reminders.clear()
                            reminders.addAll(t.reminders)
                            paintTimes()
                            paintOwners()
                            paintColors()
                            paintCalendars()
                            paintReminders()
                        }
                        .setNegativeButton("やめる", null)
                )
            }
            advanced.addView(templateRow)
        }

        val needsAdvanced = endDate != date || owner != Owner.SELF ||
            selectedCalendarId != null || selectedColorKey != null ||
            repeat != Repeat.NONE || reminders.isNotEmpty() ||
            locationInput.text.isNotBlank() || memoInput.text.isNotBlank() ||
            urlInput.text.isNotBlank()
        if (needsAdvanced) {
            advanced.visibility = View.VISIBLE
            advancedToggle.visibility = View.GONE
        }

        // Save is fixed to the bottom of the screen (UX2-05), always one
        // tap away regardless of how much the form grows.
        val saveBtn = flatButton("保存する", dark, onAccent, 999) {
            run {
                val title = titleInput.text.toString().trim()
                if (title.isEmpty()) { Toast.makeText(this@MainActivity, "名前を入力してください", Toast.LENGTH_SHORT).show(); return@run }
                var saveEndDate = if (endDate.isBefore(date)) date else endDate
                var saveEnd = end
                if (start != null && saveEnd != null && saveEnd > 1439) {
                    saveEnd -= 1440
                    if (saveEndDate == date) saveEndDate = date.plusDays(1)
                }
                val saveUntil = if (repeat != Repeat.NONE && endMode == 1) repeatUntil else null
                val saveCount = if (repeat != Repeat.NONE && endMode == 2) repeatCount else null
                // Monthly ordinal rules (GAP-19) pin the weekday set too.
                val saveWeekOfMonth: Int? =
                    if (repeat == Repeat.MONTHLY && ordinalMode) ordinalOf(date) else null
                val saveDays: Set<Int> = when {
                    repeat == Repeat.WEEKLY -> repeatDays.toSet()
                    saveWeekOfMonth != null -> setOf(date.dayOfWeek.value)
                    else -> emptySet()
                }
                val saveUrl = urlInput.text.toString().trim()
                if (detachSeriesId != null && detachDate != null && existing != null) {
                    // "This occurrence only" (GAP-09): the form's
                    // values become a standalone event; the series
                    // gains an exception for that day.
                    val standalone = existing.copy(
                        title = title, date = date, startMinutes = start, endMinutes = saveEnd,
                        owner = owner, location = locationInput.text.toString().trim(),
                        memo = memoInput.text.toString().trim(), url = saveUrl,
                        endDate = saveEndDate, reminders = reminders.toList(),
                        colorKey = selectedColorKey, calendarId = selectedCalendarId)
                    val saved = core.detachOccurrence(detachSeriesId, detachDate, standalone)
                    if (saved != null) {
                        selectedDate = saved.date; displayedMonth = YearMonth.from(saved.date)
                    }
                } else if (existing == null) {
                    val created = core.create(title, date, start, saveEnd, owner,
                        locationInput.text.toString(), memoInput.text.toString(),
                        idempotencyKey = "ui-${System.currentTimeMillis()}",
                        endDate = saveEndDate, repeat = repeat,
                        repeatInterval = repeatInterval,
                        repeatUntil = saveUntil,
                        repeatCount = saveCount,
                        reminders = reminders.toList(),
                        repeatDays = saveDays,
                        repeatWeekOfMonth = saveWeekOfMonth,
                        colorKey = selectedColorKey,
                        url = saveUrl,
                        calendarId = selectedCalendarId)
                    selectedDate = created.date; displayedMonth = YearMonth.from(created.date)
                } else {
                    core.update(existing.copy(title = title, date = date, startMinutes = start, endMinutes = saveEnd,
                        owner = owner, location = locationInput.text.toString().trim(), memo = memoInput.text.toString().trim(),
                        endDate = saveEndDate, repeat = repeat,
                        repeatInterval = repeatInterval,
                        repeatUntil = saveUntil,
                        repeatCount = saveCount,
                        reminders = reminders.toList(),
                        repeatDays = saveDays,
                        repeatWeekOfMonth = saveWeekOfMonth,
                        colorKey = selectedColorKey,
                        url = saveUrl,
                        calendarId = selectedCalendarId))
                    selectedDate = date; displayedMonth = YearMonth.from(date)
                }
                notifyIfSaveFailed()
                explainNotificationsIfNeeded(reminders.isNotEmpty())
                refreshWidgets()
                ReminderScheduler.reschedule(this@MainActivity, core)
                showHome(ScreenAnim.ENTER)
                if (existing == null && !core.lastPersistFailed) celebrateFirstEvent()
            }
        }
        screen.addView(bottomBar(saveBtn))
        // Discarding typed input asks once (UX2-16). The dirty check
        // and the draft snapshot are shared with the Back key and
        // with recreation restore (TRANS-01/03): × and Back
        // now walk the exact same path (goBack), including the
        // confirmation and the landing screen.
        // H2: every editable field takes part, so editing only the place,
        // memo, reminders or repeat still asks before discarding.
        fun formState(): List<Any?> = listOf(
            titleInput.text.toString().trim(), date, endDate, start, end, owner,
            locationInput.text.toString().trim(), memoInput.text.toString().trim(),
            urlInput.text.toString().trim(), selectedColorKey, selectedCalendarId,
            repeat, repeatInterval, repeatUntil, repeatCount, endMode,
            repeatDays.toSet(), ordinalMode, reminders.toList()
        )
        val initialFormState = formState()
        fun isDirty(): Boolean = formState() != initialFormState
        editorDirtyCheck = { isDirty() }
        editorSnapshot = {
            EditorDraft(
                titleInput.text.toString(), date, endDate, start, end, owner,
                locationInput.text.toString(), memoInput.text.toString(),
                urlInput.text.toString(), selectedColorKey, selectedCalendarId
            )
        }
        titleInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        titleInput.post { imm.showSoftInput(titleInput, InputMethodManager.SHOW_IMPLICIT) }
    }



    /** "10分前" / "2時間前" / "前日" style label for a reminder offset. */
    private fun remindLabelOf(minutes: Int): String = when {
        minutes == 0 -> "開始時"
        minutes == 1440 -> "前日"
        minutes < 60 -> "${minutes}分前"
        minutes < 1440 -> if (minutes % 60 == 0) "${minutes / 60}時間前"
            else "${minutes / 60}時間${minutes % 60}分前"
        minutes % 1440 == 0 -> "${minutes / 1440}日前"
        else -> "${minutes}分前"
    }

    /** Custom reminder offset: a number plus a unit (分/時間/日). */
    private fun showCustomRemindDialog(onAdd: (Int) -> Unit) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val input = EditText(this).apply {
            hint = "数字"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            textSize = 17f
            setTextColor(dark)
            setHintTextColor(grayText)
        }
        box.addView(input)
        var unitMul = 1
        val unitRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val unitButtons = mutableListOf<Pair<Button, Int>>()
        fun paintUnits() {
            unitButtons.forEach { (b, m) ->
                val selected = m == unitMul
                paintChoice(b, selected)
            }
        }
        listOf(1 to "分前", 60 to "時間前", 1440 to "日前").forEach { (m, label) ->
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                stateListAnimator = null
                elevation = 0f
                addPressFeedback(this)
                setOnClickListener { unitMul = m; paintUnits() }
            }
            unitButtons.add(b to m)
            unitRow.addView(b, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(6), 0) })
        }
        paintUnits()
        box.addView(unitRow)
        showStyledDialog(
            android.app.AlertDialog.Builder(this)
                .setTitle("通知のタイミング")
                .setView(box)
                .setPositiveButton("追加") { _, _ ->
                    val n = input.text.toString().toIntOrNull()
                    if (n != null && n >= 0) onAdd(n * unitMul)
                }
                .setNegativeButton("やめる", null)
        )
    }

    /**
     * Create or rename a named calendar (GAP-11), then pick its
     * colour from the palette. [onDone] receives the saved calendar.
     * Shared by the editor's "＋追加" and the settings list.
     */
    fun showCalendarEditDialog(existing: CalDef?, onDone: (CalDef) -> Unit) {
        val input = EditText(this).apply {
            hint = "カレンダーの名前"
            textSize = 17f
            setTextColor(dark)
            setHintTextColor(grayText)
            if (existing != null) setText(existing.name)
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        showStyledDialog(
            android.app.AlertDialog.Builder(this)
                .setTitle(if (existing == null) "カレンダーを追加" else "名前を変える")
                .setView(input)
                .setPositiveButton("色を選ぶ") { _, _ ->
                    val name = input.text.toString().trim()
                    if (name.isEmpty()) return@setPositiveButton
                    val labels = listOf("色なし") + EventPalette.swatches.map { it.label }
                    showStyledDialog(
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setTitle("「$name」の色")
                            .setItems(labels.toTypedArray()) { _, which ->
                                val colorKey = if (which == 0) null
                                    else EventPalette.swatches[which - 1].key
                                val def = CalDef(
                                    id = existing?.id ?: java.util.UUID.randomUUID().toString(),
                                    name = name,
                                    colorKey = colorKey
                                )
                                calendarBook.upsert(def)
                                onDone(def)
                            }
                            .setNegativeButton("やめる", null)
                    )
                }
                .setNegativeButton("やめる", null)
        )
    }

    // ---------- Screen 3: detail ----------

    fun showDetail(eventId: String, focusDate: LocalDate? = null, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        val e = core.get(eventId) ?: run { showHome(); return }
        enterScreen(ScreenState.Detail(eventId, focusDate))
        // BASIC2-18: the detail shows the occurrence that was tapped
        // (converted to the device zone), not always the series' first
        // day. [shown] carries that occurrence's date/times.
        val shown: CalEvent = if (focusDate != null) {
            val occ = Recurrence.occurrences(e, focusDate, focusDate).firstOrNull()
            if (occ != null) TzConvert.convert(occ, java.time.ZoneId.systemDefault()) else e
        } else e
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val timeLabel = if (shown.isAllDay) "終日" else
            "${formatMinutes(shown.startMinutes!!)}–${formatMinutes(shown.endMinutes ?: (shown.startMinutes + 60))}"

        fun share() {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "${shown.date.monthValue}月${shown.date.dayOfMonth}日 $timeLabel ${e.title}")
            }
            startActivity(Intent.createChooser(share, "予定を共有"))
        }
        fun duplicate() {
            // GAP-12: duplicating from one occurrence's detail makes
            // a single event on that day; from the series it copies
            // the series. Either way the copy opens in the editor.
            val copy = if (shown.date != e.date) {
                core.create(shown.title, shown.date, shown.startMinutes, shown.endMinutes, shown.owner,
                    shown.location, shown.memo,
                    endDate = shown.endDate, reminders = shown.reminders,
                    colorKey = shown.colorKey, url = shown.url, calendarId = shown.calendarId)
            } else {
                core.create(e.title, e.date, e.startMinutes, e.endMinutes, e.owner, e.location, e.memo,
                    endDate = e.endDate, repeat = e.repeat, repeatInterval = e.repeatInterval,
                    repeatUntil = e.repeatUntil, repeatCount = e.repeatCount, reminders = e.reminders,
                    repeatDays = e.repeatDays, repeatWeekOfMonth = e.repeatWeekOfMonth, zoneId = e.zoneId,
                    colorKey = e.colorKey, url = e.url, calendarId = e.calendarId)
            }
            refreshWidgets()
            ReminderScheduler.reschedule(this@MainActivity, core)
            showEditor(copy, copy.date, ScreenAnim.ENTER)
        }
        // What is needed now and then waits behind "…" (v0.15.0).
        val more = iconButton(LineIcon.Shape.MORE, "共有・複製など") {
            val actions = mutableListOf<Pair<String, () -> Unit>>("共有する" to ::share, "複製する" to ::duplicate)
            // Save this event's shape as a template (GAP-12).
            if (!e.isReadOnly) actions.add("テンプレートに保存" to {
                templateStore.add(e)
                Toast.makeText(this@MainActivity, "テンプレートに保存しました", Toast.LENGTH_SHORT).show()
            })
            showStyledDialog(
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            )
        }
        column.addView(topBar("", anim, action = more))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(24))
        }
        column.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(-1, 0, 1f))

        // The name leads, beside the same colour bar as in the rows.
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        head.addView(View(this).apply { background = flat(eventColor(e), 2) },
            LinearLayout.LayoutParams(dp(4), -1).apply { marginEnd = dp(12) })
        val headTexts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val detailTitle = text(e.title, 24f, dark, true).apply { tag = "detail_title" }
        headTexts.addView(detailTitle)
        val whenLabel = if (shown.isMultiDay) {
            if (shown.isAllDay) "${dayLabel(shown.date)}–${dayLabel(shown.endDate)}"
            else "${dayLabel(shown.date)}${formatMinutes(shown.startMinutes!!)}–" +
                "${dayLabel(shown.endDate)}${formatMinutes(shown.endMinutes ?: 0)}"
        } else dayLabel(shown.date) + timeLabel
        headTexts.addView(text(whenLabel, 17f, dark).apply { setPadding(0, dp(4), 0, 0) })
        head.addView(headTexts, LinearLayout.LayoutParams(0, -2, 1f))
        body.addView(head)
        body.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(detailTitle)

        /** One fact per line: what it is at the left, the fact beside it.
         * [open] marks a fact that leads somewhere (map, link). */
        fun fact(label: String, value: String, openLabel: String = "", open: (() -> Unit)? = null) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                minimumHeight = dp(48)
                setPadding(0, dp(13), 0, dp(13))
            }
            val scale = resources.configuration.fontScale.coerceIn(1f, 1.6f)
            row.addView(text(label, 14f, grayText), LinearLayout.LayoutParams((dp(76) * scale).toInt(), -2))
            row.addView(text(value, 15f, dark).apply {
                if (open != null) paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (open != null) {
                row.isClickable = true
                row.contentDescription = "$label、$value（$openLabel）"
                addPressFeedback(row)
                row.setOnClickListener { open() }
            }
            body.addView(row)
            body.addView(rowLine(), LinearLayout.LayoutParams(-1, dp(1)))
        }
        fun openUri(uri: String, failure: String) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(uri)))
            } catch (ex: Exception) {
                Toast.makeText(this@MainActivity, failure, Toast.LENGTH_SHORT).show()
            }
        }
        fact("だれの", when (e.owner) { Owner.SELF -> "自分"; Owner.COUPLE -> "2人"; Owner.OTHER -> "その他" })
        // Named calendar (GAP-11), when the event belongs to one.
        e.calendarId?.let { calendarBook.byId(it) }?.let { fact("カレンダー", it.name) }
        if (e.repeat != Repeat.NONE) {
            val baseLabel = when (e.repeat) {
                Repeat.DAILY -> "毎日"; Repeat.WEEKLY -> "毎週"; Repeat.MONTHLY -> "毎月"; Repeat.YEARLY -> "毎年"; Repeat.NONE -> ""
            }
            val intervalPart = if (e.repeatInterval > 1) {
                val unit = when (e.repeat) {
                    Repeat.DAILY -> "日"; Repeat.WEEKLY -> "週"
                    Repeat.MONTHLY -> "か月"; Repeat.YEARLY -> "年"; Repeat.NONE -> ""
                }
                "（${e.repeatInterval}${unit}ごと）"
            } else ""
            val daysPart = if (e.repeat == Repeat.WEEKLY && e.repeatDays.isNotEmpty()) {
                "（" + e.repeatDays.sorted().joinToString("・") { "月火水木金土日"[it - 1].toString() } + "）"
            } else ""
            val endPart = when {
                e.repeatCount != null -> "・全${e.repeatCount}回"
                e.repeatUntil != null -> "・${e.repeatUntil.monthValue}月${e.repeatUntil.dayOfMonth}日まで"
                else -> ""
            }
            fact("繰り返し", "$baseLabel$intervalPart$daysPart$endPart")
        }
        if (e.reminders.isNotEmpty()) {
            fact("通知", e.reminders.sortedDescending().joinToString("・") { remindLabelOf(it) })
        }
        if (e.location.isNotEmpty()) fact("場所", e.location, "タップで地図を開く") {
            openUri("geo:0,0?q=" + Uri.encode(e.location), "地図アプリが開けませんでした")
        }
        // URL / meeting link (GAP-05/06): a missing scheme gains https://.
        if (e.url.isNotEmpty()) fact("リンク", e.url, "タップで開く") {
            openUri(
                if (e.url.startsWith("http://") || e.url.startsWith("https://")) e.url else "https://" + e.url,
                "リンクを開けませんでした"
            )
        }
        if (e.memo.isNotEmpty()) fact("メモ", e.memo)
        // Attendees / organizer kept from imports (BASIC2-12).
        e.organizer?.let { fact("主催", it) }
        if (e.attendees.isNotEmpty()) fact("参加者", e.attendees.joinToString("、"))
        fun note(s: String) = body.addView(text(s, 13f, grayText).apply { setPadding(0, dp(12), 0, 0) })
        e.importNote?.let { note(it) }
        if (e.isReadOnly) {
            note(
                if (e.origin == DummyData.ORIGIN) "サンプルの予定は編集できません。設定からまとめて消せます。"
                else "取り込んだ予定は、このアプリでは編集できません。"
            )
            return
        }

        // "This occurrence only" (GAP-09): offered when the detail was
        // opened on one day of a recurring series. The date used is
        // the raw occurrence's, in the series' own zone — the same
        // frame the core's exception set lives in.
        val occRaw: CalEvent? = if (focusDate != null && e.repeat != Repeat.NONE) {
            Recurrence.occurrences(e, focusDate, focusDate).firstOrNull()
        } else null
        if (occRaw != null) {
            val occDate = occRaw.date
            body.addView(sectionLabel("${occDate.monthValue}月${occDate.dayOfMonth}日の回だけ"))
            body.addView(actionRow("この回だけ編集") {
                showEditor(occRaw, occRaw.date, ScreenAnim.ENTER, null, e.id, occDate)
            })
            body.addView(actionRow("この回だけ削除", danger) {
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("「${e.title}」の${occDate.monthValue}月${occDate.dayOfMonth}日の回だけを削除しますか？（ほかの回は残ります。30秒以内なら元に戻せます）")
                        .setPositiveButton("この回だけ削除") { _, _ ->
                            // H1: keep the series as it was, so the undo bar can put it back.
                            val before = core.get(e.id)
                            core.deleteOccurrence(e.id, occDate)
                            if (before != null) undoStack.addLast(UndoEntry(before, System.currentTimeMillis(), isOccurrence = true))
                            notifyIfSaveFailed()
                            refreshWidgets()
                            ReminderScheduler.reschedule(this@MainActivity, core)
                            showHome(ScreenAnim.ENTER)
                        }
                        .setNegativeButton("やめる", null),
                    destructivePositive = true
                )
            })
        }
        val deleteMsg = if (e.repeat != Repeat.NONE)
            "「${e.title}」の繰り返し予定（全体）を削除しますか？" else "「${e.title}」を削除しますか？"
        val deleteBtn = plainButton("削除", 15f, danger) {
            showStyledDialog(
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setMessage(deleteMsg)
                    .setPositiveButton("削除") { _, _ ->
                        val removed = core.delete(e.id)
                        if (removed != null) {
                            undoStack.addLast(UndoEntry(removed, System.currentTimeMillis()))
                            trashBin.add(removed) // durable layer (BASIC2-14)
                        }
                        notifyIfSaveFailed()
                        refreshWidgets()
                        ReminderScheduler.reschedule(this@MainActivity, core)
                        showHome(ScreenAnim.ENTER)
                    }
                    .setNegativeButton("やめる", null),
                destructivePositive = true
            )
        }
        val editBtn = flatButton("編集する", dark, onAccent, 999) { showEditor(e, e.date, ScreenAnim.ENTER) }
        column.addView(bottomBar(editBtn, deleteBtn))
    }

    // ---------- Settings (folded) ----------

    private fun showSettings(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        // A changed setting rebuilds the screen where it stands.
        val keepScroll = if (nav.current == ScreenState.Settings) settingsScroll?.scrollY ?: 0 else 0
        enterScreen(ScreenState.Settings)
        val (column, scroll) = plainScreen("設定", anim)
        settingsScroll = scroll
        if (keepScroll > 0) scroll.post { scroll.scrollTo(0, keepScroll) }
        fun settingsRow(label: String, value: String = "", swatch: Int? = null, onClick: (() -> Unit)?) {
            column.addView(valueRow(label, value, swatch, onClick).view)
        }
        fun settingsSwitch(label: String, on: Boolean, swatch: Int? = null, onChange: (Boolean) -> Unit) {
            column.addView(SwitchRow(label, on, swatch, onChange).view)
        }
        column.addView(sectionLabel("ふだん").apply { setPadding(0, dp(4), 0, 0) })
        val exportRow = actionRow("予定をファイルに書き出す") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/calendar"
                putExtra(Intent.EXTRA_TITLE, "yotei.ics")
            }
            startActivityForResult(intent, REQ_EXPORT)
        }
        val importRow = actionRow("予定のファイルを読み込む") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_IMPORT)
        }
        // Week start (BASIC-16). The file buttons are added later, under backup.
        settingsRow("週の始まり", if (weekStartMonday) "月曜" else "日曜") {
            showStyledDialog(
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("週の始まり")
                    .setItems(arrayOf("日曜", "月曜")) { _, which ->
                        weekStartMonday = which == 1
                        refreshWidgets()
                        showSettings()
                    }
            )
        }
        // Default reminder for new events (BASIC2-09).
        settingsRow("新しい予定の通知", defaultRemind?.let { remindLabelOf(it) } ?: "なし") {
            val options = listOf(null to "なし", 0 to "開始時", 10 to "10分前", 30 to "30分前",
                60 to "1時間前", 1440 to "前日")
            showStyledDialog(
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("新しい予定の通知")
                    .setItems(options.map { it.second }.toTypedArray()) { _, which ->
                        defaultRemind = options[which].first
                        showSettings()
                    }
            )
        }
        // Notification permission (USE-05): reminders are scheduled
        // regardless, but without the grant they never appear — the
        // state and the way to fix it live here, next to the exact-
        // alarm grant below.
        if (notificationsEnabled()) {
            settingsRow("通知", "オン", onClick = null)
        } else {
            settingsRow("通知", "オフ・許可する") {
                try {
                    val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }
        // Exact alarms (BASIC2-06): without the grant, reminders use the
        // inexact path; offer the system settings route here.
        if (ReminderScheduler.canScheduleExact(this)) {
            settingsRow("時刻どおりに通知", "オン", onClick = null)
        } else {
            settingsRow("時刻どおりに通知", "オフ・許可する") {
                try {
                    val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                        .setData(Uri.parse("package:$packageName"))
                    startActivity(intent)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "設定画面を開けませんでした", Toast.LENGTH_SHORT).show()
                }
            }
        }
        // Week numbers (BASIC2-20).
        settingsSwitch("週の番号", showWeekNumbers) { showWeekNumbers = it }
        // Holiday names can be hidden (GAP-14); the bundled Japanese
        // holiday rules themselves stay.
        settingsSwitch("祝日", showHolidays) { showHolidays = it; refreshWidgets() }
        // Default length of a new timed event (GAP-15).
        settingsRow("新しい予定の長さ", "${defaultDuration}分") {
            val options = listOf(30, 45, 60, 90, 120)
            showStyledDialog(
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("新しい予定の長さ")
                    .setItems(options.map { "${it}分" }.toTypedArray()) { _, which ->
                        defaultDuration = options[which]
                        showSettings()
                    }
            )
        }
        // Calendar visibility (BASIC2-11): owner buckets + imports are
        // this app's calendars (see docs/CONCEPT.md).
        column.addView(sectionLabel("表示するカレンダー"))
        listOf(
            Triple(CalendarBuckets.SELF, "自分", purple),
            Triple(CalendarBuckets.COUPLE, "2人", pink),
            Triple(CalendarBuckets.OTHER, "その他", dotOther),
            Triple(CalendarBuckets.IMPORTED, "取り込んだ予定", null),
        ).forEach { (bucket, label, swatch) ->
            settingsSwitch(label, bucketVisible(bucket), swatch) {
                prefs.edit().putBoolean(CalendarBuckets.prefKey(bucket), it).apply()
                refreshWidgets()
            }
        }
        // Named local calendars (GAP-11): visibility, rename/colour,
        // the default for new events, and deletion live behind one
        // row per calendar. Deleting a calendar never deletes its
        // events — they fall back to the standard calendar.
        column.addView(sectionLabel("名前つきカレンダー"))
        for (def in calendarBook.all()) {
            val stateParts = mutableListOf(if (calendarVisible(def.id)) "表示中" else "非表示")
            if (defaultCalendarId == def.id) stateParts.add("新規の既定")
            settingsRow(def.name, stateParts.joinToString("・"), EventPalette.argb(def.colorKey, night) ?: dotOther) {
                val actions = listOf(
                    if (calendarVisible(def.id)) "隠す" else "表示する",
                    "名前・色を変える",
                    if (defaultCalendarId == def.id) "新規の既定をやめる" else "新規の既定にする",
                    "削除する"
                )
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle(def.name)
                        .setItems(actions.toTypedArray()) { _, which ->
                            when (which) {
                                0 -> {
                                    prefs.edit().putBoolean("show_cald_${def.id}", !calendarVisible(def.id)).apply()
                                    refreshWidgets()
                                    showSettings()
                                }
                                1 -> showCalendarEditDialog(def) { showSettings() }
                                2 -> {
                                    defaultCalendarId = if (defaultCalendarId == def.id) null else def.id
                                    showSettings()
                                }
                                3 -> {
                                    calendarBook.remove(def.id)
                                    if (defaultCalendarId == def.id) defaultCalendarId = null
                                    refreshWidgets()
                                    showSettings()
                                }
                            }
                        }
                )
            }
        }
        column.addView(actionRow("カレンダーを追加") {
            showCalendarEditDialog(null) { showSettings() }
        })
        // Full backup / restore (GAP-08): one JSON file carries
        // events, trash, calendars, templates and settings. The
        // secret iCal URL is NOT part of it (see BackupCodec).
        column.addView(sectionLabel("ファイルとバックアップ"))
        column.addView(text(
            "ほかのカレンダーアプリとやりとりするファイルです。",
            13f, grayText).apply { setPadding(0, dp(4), 0, 0) })
        column.addView(exportRow)
        column.addView(importRow)
        column.addView(actionRow("バックアップを書き出す") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "yotei-backup.json")
            }
            startActivityForResult(intent, REQ_BACKUP_EXPORT)
        })
        column.addView(actionRow("バックアップから復元する") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_BACKUP_IMPORT)
        })
        // Automatic backups (USE-01): a daily snapshot inside the
        // app's own storage, restorable from here. It guards against
        // app-level accidents, not against losing the phone — the
        // note says so honestly (USE-11).
        val autoGens = AutoBackup.generations(AutoBackup.dir(filesDir))
        val autoLabel = if (autoGens.isEmpty()) {
            "まだありません"
        } else {
            val dt = java.time.Instant.ofEpochMilli(autoGens.first().first)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
            "${dt.monthValue}月${dt.dayOfMonth}日 " +
                "%d:%02d".format(dt.hour, dt.minute)
        }
        settingsRow("自動バックアップ", autoLabel,
            onClick = if (autoGens.isEmpty()) null else { -> showAutoBackupPicker(autoGens) })
        column.addView(text(
            "アプリを消したり機種変更をしたりすると、予定もいっしょに消えます。自動バックアップはこの端末の中に1日1回残りますが、端末そのものの故障や紛失には効きません。ときどき「バックアップを書き出す」で外に残しておくと安心です。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        // Trash (BASIC2-14).
        settingsRow("ゴミ箱", "${trashBin.entries().size}件") { showTrash(ScreenAnim.ENTER) }

        // Look-check dummy data (v0.5.1): one-tap toggle. Dummies live
        // under their own origin, so real events are never touched.
        // USE-09: the check reads the stored events directly — it used
        // to expand ±6 months of occurrences just to answer this.
        val hasDummy = core.all().any { it.origin == DummyData.ORIGIN }
        column.addView(sectionLabel("はじめての方へ"))
        settingsRow("使い方を見る") { showOnboarding(OnboardingState(), ScreenAnim.ENTER) }
        column.addView(sectionLabel("サンプル"))
        val dummyRow = if (hasDummy) {
            actionRow("サンプルの予定を消す", danger) {
                core.removeOrigin(DummyData.ORIGIN)
                notifyIfSaveFailed()
                refreshWidgets(); ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "サンプルの予定を消しました", Toast.LENGTH_SHORT).show()
                showHome(ScreenAnim.ENTER)
            }
        } else {
            actionRow("サンプルの予定を入れて見る") {
                // One batched write for the whole set (USE-02).
                core.upsertAll(DummyData.events(LocalDate.now(wallClock)))
                notifyIfSaveFailed()
                refreshWidgets()
                Toast.makeText(this@MainActivity, "サンプルの予定を入れました", Toast.LENGTH_SHORT).show()
                showHome(ScreenAnim.ENTER)
            }
        }
        column.addView(dummyRow)
        column.addView(text(
            "見た目を確認するための仮の予定です。本物の予定は消えません。通知も鳴りません。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })

        // Google Calendar via its secret iCal address (phase 1 of the
        // integration): paste the URL once, the app keeps importing it.
        column.addView(sectionLabel("Googleの予定を表示する"))
        column.addView(text(
            "Googleカレンダーの予定を、ここで見るだけ取り込めます。直すのはGoogle側です。パソコンのGoogleカレンダーで、左のカレンダー名を開き、「カレンダーの統合」にある「iCal形式の非公開アドレス」をコピーして、下に貼ってください。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        val urlInput = EditText(this).apply {
            hint = "https://calendar.google.com/calendar/ical/…"
            textSize = 13f
            setText(icalUrl)
            setTextColor(dark)
            setHintTextColor(tok.TextSecondaryOnChip)
            background = flat(chipBg, 12)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        column.addView(urlInput, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
        val fetchBtn = flatButton("URLから取り込む / 更新する", dark, onAccent, 999) {
            val url = urlInput.text.toString().trim()
            if (url.isEmpty()) {
                Toast.makeText(this@MainActivity, "URLを貼り付けてください", Toast.LENGTH_SHORT).show()
            } else {
                icalUrl = url
                fetchIcal(url, silent = false)
            }
        }
        column.addView(fetchBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        val icalCount = core.all().count { it.origin == ORIGIN_ICAL }
        if (icalUrl.isNotEmpty()) {
            val lastText = if (icalLastFetch > 0) {
                val d = java.time.Instant.ofEpochMilli(icalLastFetch).atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
                "前回: ${d.monthValue}月${d.dayOfMonth}日 ${"%02d:%02d".format(d.hour, d.minute)}"
            } else "まだ取り込んでいません"
            column.addView(text("取り込み中: ${icalCount}件（$lastText）", 13f, grayText).apply { setPadding(0, dp(8), 0, 0) })
            val stopRow = actionRow("URL取り込みをやめる", danger) {
                core.removeOrigin(ORIGIN_ICAL)
                icalUrl = ""
                icalLastFetch = 0L
                refreshWidgets()
                ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "取り込んだ予定を消しました", Toast.LENGTH_SHORT).show()
                showSettings()
            }
            column.addView(stopRow)
        }
        column.addView(text(
            "このアプリで作った予定をGoogleへ送ることは、まだできません。",
            13f, grayText).apply { setPadding(0, dp(14), 0, 0) })
    }

    // ---------- Week view (BASIC2-16) ----------

    /** Seven days as day agendas, reachable from the month home. */
    fun showWeek(anchor: LocalDate, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Week(anchor), selfReplace = true)
        val lead = if (weekStartMonday) anchor.dayOfWeek.value - 1 else anchor.dayOfWeek.value % 7
        val firstDay = anchor.minusDays(lead.toLong())
        val lastDay = firstDay.plusDays(6)
        val range = "${firstDay.dayOfMonth}–" +
            (if (lastDay.monthValue != firstDay.monthValue) "${lastDay.monthValue}月" else "") + "${lastDay.dayOfMonth}日"
        val list = calendarListScreen(
            CalendarView.WEEK, "${firstDay.monthValue}月", yearPrefix(firstDay) + range, anchor, anim, "週",
            onToday = { showWeek(LocalDate.now(wallClock)) },
            onStep = { showWeek(anchor.plusDays(it * 7L)) }
        )
        addDays(list, firstDay, lastDay)
    }

    /** "2027年 " in front of a range outside this year, else nothing. */
    private fun yearPrefix(d: LocalDate): String =
        if (d.year != LocalDate.now(wallClock).year) "${d.year}年 " else ""

    /** The shared frame of the week and the list: the calendar header
     * and one scrolling column of day headings and event rows. */
    private fun calendarListScreen(
        view: CalendarView, title: String, small: String, anchor: LocalDate, anim: ScreenAnim,
        stepLabel: String, onToday: () -> Unit, onStep: (Int) -> Unit
    ): LinearLayout {
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        addCalendarHeader(column, view, title, small, anchor, anim, stepLabel, onToday, onStep)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(24))
        }
        column.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        return list
    }

    /** Every day of the span, empty ones included, so the flow of time
     * (and the free days) stays visible. */
    private fun addDays(list: LinearLayout, from: LocalDate, to: LocalDate) {
        val occurrences = core.eventsBetween(from, to).filter { eventVisible(it) }
        AgendaLogic.group(occurrences, from, to).forEachIndexed { idx, (day, dayEvents) ->
            addDayHeading(list, day, first = idx == 0)
            if (dayEvents.isEmpty()) {
                list.addView(text("予定なし", 13f, grayText).apply { setPadding(0, dp(2), 0, dp(2)) })
            }
            for (e in dayEvents) list.addView(eventRow(e, day))
        }
    }

    // ---------- Agenda / list view (GAP-01) ----------

    /** A continuous day-by-day list, 62 days per page. */
    fun showAgenda(anchor: LocalDate, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Agenda(anchor), selfReplace = true)
        val list = calendarListScreen(
            CalendarView.AGENDA, "${anchor.monthValue}月",
            "${yearPrefix(anchor)}${anchor.dayOfMonth}日から", anchor, anim, "62日",
            onToday = { showAgenda(LocalDate.now(wallClock)) },
            onStep = { showAgenda(anchor.plusDays(it * 62L)) }
        )
        addDays(list, anchor, anchor.plusDays(61))
    }

    // ---------- Year view (GAP-02) ----------

    /**
     * Twelve mini months on one scrolling page. A mini month is a
     * map, not a reading surface: day numbers, today in ink, days
     * with events on a pale strip. Tapping a month label opens that
     * month; tapping a day selects it on the month home.
     */
    fun showYear(year: Int, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Year(year), selfReplace = true)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        // The other views open on the same day of the shown year.
        addCalendarHeader(
            column, CalendarView.YEAR, "${year}年", "", selectedDate.withYear(year), anim, "年",
            onToday = { showYear(LocalDate.now(wallClock).year) },
            onStep = { showYear(year + it) }
        )
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val today = LocalDate.now(wallClock)
        val yearStart = LocalDate.of(year, 1, 1)
        val yearEnd = LocalDate.of(year, 12, 31)
        val yearEvents = core.eventsBetween(yearStart, yearEnd)
            .filter { eventVisible(it) }
        val busyDays = HashSet<LocalDate>()
        for (occ in yearEvents) {
            var d = maxOf(occ.date, yearStart)
            val last = minOf(occ.endDate, yearEnd)
            while (!d.isAfter(last)) { busyDays.add(d); d = d.plusDays(1) }
        }
        val busyStrip = BandColor.of(dotOther, night)
        // Two digits must fit a 1/21 column, so growth stops at 1.2x.
        val miniScale = resources.configuration.fontScale.coerceIn(1f, 1.2f)
        val lineHeight = (dp(17) * miniScale).toInt()
        for (rowIdx in 0 until 4) {
            val rowLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (colIdx in 0 until 3) {
                val month = rowIdx * 3 + colIdx + 1
                val ym = YearMonth.of(year, month)
                val mini = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(8), dp(4), dp(8), dp(6))
                }
                mini.addView(text("${month}月", 14f, dark, true).apply {
                    isClickable = true
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(32)
                    contentDescription = "${month}月を開く"
                    setOnClickListener {
                        // Not goToMonth: that drives the home pager,
                        // which does not exist on this screen.
                        displayedMonth = ym
                        showHome(ScreenAnim.ENTER)
                    }
                }, LinearLayout.LayoutParams(-1, -2))
                var cellDay = gridStartDate(ym)
                while (!cellDay.isAfter(ym.atEndOfMonth())) {
                    val weekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    repeat(7) {
                        val d = cellDay
                        val lp = LinearLayout.LayoutParams(0, lineHeight, 1f)
                        if (YearMonth.from(d) != ym) weekRow.addView(View(this), lp)
                        else weekRow.addView(cellText(d.dayOfMonth.toString(), 9f * miniScale, when {
                            d == today -> onAccent
                            d.dayOfWeek.value == 7 || holidayName(d) != null -> sundayText
                            else -> dark
                        }, bold = d == today).apply {
                            gravity = Gravity.CENTER
                            maxLines = 1
                            if (d == today) background = flat(dark, 8)
                            else if (d in busyDays) background =
                                android.graphics.drawable.InsetDrawable(flat(busyStrip, 0), 0, dp(1), 0, dp(1))
                            isClickable = true
                            contentDescription = "${d.monthValue}月${d.dayOfMonth}日" +
                                (if (d == today) "、今日" else "") + (if (d in busyDays) "、予定あり" else "")
                            setOnClickListener {
                                selectedDate = d
                                displayedMonth = YearMonth.from(d)
                                showHome(ScreenAnim.ENTER)
                            }
                        }, lp)
                        cellDay = cellDay.plusDays(1)
                    }
                    mini.addView(weekRow)
                }
                rowLayout.addView(mini, LinearLayout.LayoutParams(0, -2, 1f))
            }
            body.addView(rowLayout)
        }
    }

    // ---------- Trash (BASIC2-14) ----------

    /** A screen below the top bar: one scrolling column on the ground. */
    private fun plainScreen(title: String, anim: ScreenAnim): Pair<LinearLayout, ScrollView> {
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        column.addView(topBar(title, anim))
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(24))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        return body to scroll
    }

    /** Deleted events kept for 30 days; restore or empty from here. */
    fun showTrash(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Trash)
        val (column, _) = plainScreen("ゴミ箱", anim)
        column.addView(text("削除した予定は30日後に自動で消えます。", 13f, grayText).apply {
            setPadding(0, dp(4), 0, dp(8))
        })
        val entries = trashBin.entries()
        if (entries.isEmpty()) {
            column.addView(text("ゴミ箱は空です", 15f, grayText).apply { setPadding(0, dp(12), 0, 0) })
        }
        for (entry in entries) {
            val e = entry.event
            val deletedDate = java.time.Instant.ofEpochMilli(entry.deletedAtMillis)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, dp(8))
            }
            row.addView(View(this).apply { background = flat(eventColor(e), 2) },
                LinearLayout.LayoutParams(dp(4), -1).apply { marginEnd = dp(12) })
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(text(e.title, 15f, dark).apply { typeface = mediumType })
            names.addView(text(
                "${dayLabel(e.date)}・${deletedDate.monthValue}/${deletedDate.dayOfMonth}に削除", 12f, grayText
            ))
            row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            fun side(label: String, color: Int, onClick: () -> Unit) {
                row.addView(plainButton(label, 14f, color, onClick).apply {
                    minWidth = 0
                    minimumWidth = 0
                    setPadding(dp(8), 0, dp(8), 0)
                    contentDescription = "「${e.title}」を$label"
                }, LinearLayout.LayoutParams(-2, dp(48)))
            }
            side("復元", dark) {
                core.restore(e)
                trashBin.remove(e.id)
                notifyIfSaveFailed()
                refreshWidgets()
                ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "復元しました", Toast.LENGTH_SHORT).show()
                showTrash()
            }
            side("完全に消す", danger) {
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("「${e.title}」を完全に消しますか？（元に戻せません）")
                        .setPositiveButton("完全に消す") { _, _ ->
                            trashBin.remove(e.id)
                            showTrash()
                        }
                        .setNegativeButton("やめる", null),
                    destructivePositive = true
                )
            }
            column.addView(row)
            column.addView(rowLine(), LinearLayout.LayoutParams(-1, dp(1)))
        }
        if (entries.isNotEmpty()) {
            column.addView(actionRow("ゴミ箱を空にする", danger) {
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("ゴミ箱の予定をすべて消しますか？（元に戻せません）")
                        .setPositiveButton("空にする") { _, _ ->
                            trashBin.clear()
                            showTrash()
                        }
                        .setNegativeButton("やめる", null),
                    destructivePositive = true
                )
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        }
    }

    // ---------- Search (BASIC-08) ----------

    private fun showSearch(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Search)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val input = EditText(this).apply {
            hint = "名前・場所・メモで探す"
            textSize = 16f
            setTextColor(dark)
            setHintTextColor(tok.TextSecondaryOnChip)
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            background = flat(chipBg, 12)
            setPadding(dp(14), 0, dp(14), 0)
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(20), dp(4))
        }
        top.addView(iconButton(LineIcon.Shape.BACK, "戻る") { goBack() }, iconSize())
        top.addView(input, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(4) })
        column.addView(top)
        // Filters (GAP-16): whose events, and which direction in
        // time. Chips only — the text field stays the main actor.
        var ownerFilter: Set<Owner>? = null
        var periodMode = 0 // 0 = ±6 months, 1 = future only, 2 = past only
        val resultsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), dp(24))
        }
        fun runSearch() {
            resultsBox.removeAllViews()
            fun note(s: String) {
                resultsBox.addView(text(s, 14f, grayText).apply { setPadding(0, dp(12), 0, 0) })
            }
            val q = input.text.toString()
            if (q.isBlank()) { note("探す言葉を入れてください"); return }
            // Occurrence-level search (BASIC2-18): a recurring event is
            // found by its occurrences inside the window, and tapping
            // a result opens the detail on that occurrence's date.
            val today = LocalDate.now(wallClock)
            val (from, to) = when (periodMode) {
                1 -> today to today.plusMonths(12)
                2 -> today.minusMonths(12) to today
                3 -> today.minusYears(5) to today.plusYears(5)
                else -> today.minusMonths(6) to today.plusMonths(6)
            }
            val results = core.searchOccurrences(q, from, to, ownerFilter)
            if (results.isEmpty()) {
                val scopeLabel = when (periodMode) { 1 -> "今後12か月"; 2 -> "過去12か月"; 3 -> "前後5年"; else -> "前後半年" }
                note("$scopeLabel には見つかりません")
                if (periodMode != 3) resultsBox.addView(actionRow("前後5年で探す") {
                    periodMode = 3; runSearch()
                })
                return
            }
            var lastDay: LocalDate? = null
            for (e in results) {
                if (e.date != lastDay) addDayHeading(resultsBox, e.date, first = lastDay == null)
                lastDay = e.date
                resultsBox.addView(eventRow(e, e.date))
            }
        }
        /** One row of exclusive choices; picking one searches again. */
        fun <T> filterRow(options: List<Pair<String, T>>, current: () -> T, pick: (T) -> Unit) {
            val buttons = mutableListOf<Pair<Button, T>>()
            fun paint() = buttons.forEach { (b, v) -> paintChoice(b, v == current()) }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(20), dp(8), dp(20), 0)
            }
            addCrowdRow(row, options.map { (label, v) ->
                crowdChip(label) { pick(v); paint(); runSearch() }.also { buttons.add(it to v) }
            })
            paint()
            column.addView(row)
        }
        filterRow(listOf<Pair<String, Set<Owner>?>>(
            "すべて" to null, "自分" to setOf(Owner.SELF), "2人" to setOf(Owner.COUPLE), "その他" to setOf(Owner.OTHER)
        ), { ownerFilter }) { ownerFilter = it }
        filterRow(listOf("前後半年" to 0, "今後だけ" to 1, "過去だけ" to 2), { periodMode }) { periodMode = it }
        column.addView(ScrollView(this).apply { addView(resultsBox) }, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(8)
        })
        // Results follow the typing; the short wait keeps a fast typist
        // from paying for every keystroke.
        val searchSoon = Runnable { if (input.isAttachedToWindow) runSearch() }
        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                handler.removeCallbacks(searchSoon)
                handler.postDelayed(searchSoon, SEARCH_WAIT_MS)
            }
        })
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        input.setOnEditorActionListener { _, _, _ ->
            handler.removeCallbacks(searchSoon)
            runSearch()
            imm.hideSoftInputFromWindow(input.windowToken, 0)
            true
        }
        runSearch()
        // Keyboard up front, same as the editor (TRANS-09).
        input.requestFocus()
        input.post { imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
    }

    // ---------- Month jump (BASIC-15) ----------

    private fun showMonthJump() {
        var year = displayedMonth.year
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        val yearRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val yearLabel = text("${year}年", 20f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            gravity = Gravity.CENTER
        }
        val monthsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: android.app.AlertDialog
        fun paintMonths() {
            yearLabel.text = "${year}年"
            monthsBox.removeAllViews()
            for (r in 0 until 3) {
                val rowLayout = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.HORIZONTAL }
                for (c in 1..4) {
                    val m = r * 4 + c
                    val isCurrent = year == displayedMonth.year && m == displayedMonth.monthValue
                    val b = flatButton("${m}月", if (isCurrent) dark else chipBg, if (isCurrent) onAccent else dark, 999) {
                        val target = YearMonth.of(year, m)
                        dialog.dismiss()
                        goToMonth(target)
                    }
                    rowLayout.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) })
                }
                monthsBox.addView(rowLayout)
            }
        }
        yearRow.addView(iconButton(LineIcon.Shape.BACK, "前の年", grayText) { year--; paintMonths() }, iconSize())
        yearRow.addView(yearLabel)
        yearRow.addView(iconButton(LineIcon.Shape.NEXT, "次の年", grayText) { year++; paintMonths() }, iconSize())
        box.addView(yearRow)
        box.addView(monthsBox)
        paintMonths()
        dialog = android.app.AlertDialog.Builder(this)
            .setTitle("年月を選ぶ")
            .setView(box)
            .setNegativeButton("やめる", null)
            .create()
        dialog.show()
        dialog.window?.setBackgroundDrawable(flat(surface, 20))
        dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE)?.setTextColor(grayText)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT -> {
                contentResolver.openOutputStream(uri)?.use { out ->
                    // Named calendars ride along by name (GAP-11).
                    val names = calendarBook.all().associate { it.id to it.name }
                    out.write(IcsCodec.export(core.all(), names).toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "書き出しました", Toast.LENGTH_SHORT).show()
            }
            REQ_IMPORT -> importIcsFromUri(uri, askFirst = true)
            REQ_BACKUP_EXPORT -> {
                contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(BackupCodec.export(collectBackup()).toByteArray(Charsets.UTF_8))
                }
                Toast.makeText(this, "バックアップを書き出しました", Toast.LENGTH_SHORT).show()
            }
            REQ_BACKUP_IMPORT -> importBackupFromUri(uri)
        }
    }

    /** Everything a full backup carries (GAP-08). */
    private fun collectBackup(): BackupData {
        val settings = mutableMapOf<String, String>()
        fun flag(key: String, v: Boolean) { settings[key] = if (v) "1" else "0" }
        flag("week_start_monday", weekStartMonday)
        flag("show_week_numbers", showWeekNumbers)
        flag("show_holidays", showHolidays)
        settings["default_remind"] = defaultRemind?.toString() ?: ""
        settings["default_duration"] = defaultDuration.toString()
        settings["default_calendar"] = defaultCalendarId ?: ""
        for (bucket in CalendarBuckets.ALL) {
            flag(CalendarBuckets.prefKey(bucket), bucketVisible(bucket))
        }
        for (def in calendarBook.all()) {
            flag("show_cald_${def.id}", calendarVisible(def.id))
        }
        return BackupData(
            events = core.all(),
            trash = trashBin.entries(),
            calendars = calendarBook.all(),
            templates = templateStore.all(),
            settings = settings
        )
    }

    private fun applyBackupSettings(settings: Map<String, String>) {
        settings["week_start_monday"]?.let { weekStartMonday = it == "1" }
        settings["show_week_numbers"]?.let { showWeekNumbers = it == "1" }
        settings["show_holidays"]?.let { showHolidays = it == "1" }
        settings["default_remind"]?.let { defaultRemind = it.toIntOrNull() }
        settings["default_duration"]?.let { v -> v.toIntOrNull()?.let { defaultDuration = it } }
        settings["default_calendar"]?.let { defaultCalendarId = it.takeIf { s -> s.isNotEmpty() } }
        val ed = prefs.edit()
        for (bucket in CalendarBuckets.ALL) {
            val k = CalendarBuckets.prefKey(bucket)
            settings[k]?.let { ed.putBoolean(k, it == "1") }
        }
        for ((k, v) in settings) {
            if (k.startsWith("show_cald_")) ed.putBoolean(k, v == "1")
        }
        ed.apply()
    }

    /**
     * Apply a parsed backup (a picked file or an auto-backup
     * generation): the current state is snapshotted first (USE-01),
     * so the restore itself can be undone from the auto-backup list.
     */
    private fun applyBackupData(data: BackupData) {
        try {
            AutoBackup.snapshot(AutoBackup.dir(filesDir), System.currentTimeMillis(), collectBackup())
        } catch (e: Exception) { /* best-effort: never blocks the restore */ }
        core.replaceAll(data.events)
        trashBin.replaceAll(data.trash)
        calendarBook.replaceAll(data.calendars)
        templateStore.replaceAll(data.templates)
        applyBackupSettings(data.settings)
        refreshWidgets()
        ReminderScheduler.reschedule(this@MainActivity, core)
        notifyIfSaveFailed()
        Toast.makeText(this@MainActivity, "復元しました", Toast.LENGTH_SHORT).show()
        showHome(ScreenAnim.ENTER)
    }

    /** Pick one auto-backup generation and restore it (USE-01). */
    private fun showAutoBackupPicker(gens: List<Pair<Long, File>>) {
        val labels = gens.map { (ts, _) ->
            val dt = java.time.Instant.ofEpochMilli(ts)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
            "${dt.year}年${dt.monthValue}月${dt.dayOfMonth}日 " + "%02d:%02d".format(dt.hour, dt.minute)
        }
        showStyledDialog(
            android.app.AlertDialog.Builder(this)
                .setTitle("自動バックアップから復元")
                .setItems(labels.toTypedArray()) { _, which ->
                    val data = AutoBackup.read(gens[which].second)
                    if (data == null) {
                        Toast.makeText(this@MainActivity, "そのバックアップは読み込めませんでした", Toast.LENGTH_SHORT).show()
                    } else {
                        showStyledDialog(
                            android.app.AlertDialog.Builder(this@MainActivity)
                                .setMessage("予定${data.events.size}件を含むバックアップで、今のデータをすべて置き換えますか？（今の状態は自動バックアップに残ります）")
                                .setPositiveButton("復元する") { _, _ -> applyBackupData(data) }
                                .setNegativeButton("やめる", null),
                            destructivePositive = true
                        )
                    }
                }
                .setNegativeButton("やめる", null)
        )
    }

    /** Restore replaces everything (GAP-08), so it asks first. */
    private fun importBackupFromUri(uri: Uri) {
        kotlin.concurrent.thread {
            val text = readUriTextCapped(uri)
            runOnUiThread {
                if (text == null) {
                    Toast.makeText(this@MainActivity, "ファイルが大きすぎるか、読み込めませんでした", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val data = BackupCodec.parse(text)
                if (data == null) {
                    Toast.makeText(this@MainActivity, "バックアップファイルではありませんでした", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("予定${data.events.size}件を含むバックアップで、今のデータをすべて置き換えますか？")
                        .setPositiveButton("復元する") { _, _ -> applyBackupData(data) }
                        .setNegativeButton("やめる", null),
                    destructivePositive = true
                )
            }
        }
    }

    /** Shared .ics import path (settings picker + VIEW intent, BASIC2-19).
     * Same UID = update, new UID = insert (BASIC-06). */
    private fun importIcsFromUri(uri: Uri, askFirst: Boolean) {
        kotlin.concurrent.thread {
            val text = readUriTextCapped(uri)
            if (text == null) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "ファイルが大きすぎるか、読み込めませんでした", Toast.LENGTH_LONG).show()
                    showHome()
                }
                return@thread
            }
            // A named calendar in the file maps to the local
            // calendar of the same name (GAP-11); unknown names stay
            // unassigned rather than inventing calendars on import.
            val imported = IcsCodec.import(text, calendarIdForName = { name ->
                calendarBook.byName(name)?.id
            })
            runOnUiThread {
                if (imported.isEmpty()) {
                    Toast.makeText(this@MainActivity, "読み込める予定がありませんでした", Toast.LENGTH_SHORT).show()
                    showHome()
                    return@runOnUiThread
                }
                fun doImport() {
                    var added = 0
                    var updated = 0
                    // One batched write for the whole file (USE-02):
                    // per-event upserts rewrote the entire store for
                    // every event and made big imports crawl.
                    val prepared = imported.map { e ->
                        if (core.get(e.id) != null) updated++ else added++
                        e.copy(origin = "local")
                    }
                    core.upsertAll(prepared)
                    notifyIfSaveFailed()
                    refreshWidgets()
                    ReminderScheduler.reschedule(this@MainActivity, core)
                    Toast.makeText(this@MainActivity, "新規${added}件・更新${updated}件 読み込みました", Toast.LENGTH_SHORT).show()
                    showHome()
                }
                if (askFirst) {
                    showStyledDialog(
                        android.app.AlertDialog.Builder(this@MainActivity)
                            .setMessage("${imported.size}件の予定を取り込みますか？\n同じIDの予定が既にあれば、取り込んだ内容で置き換えます。")
                            .setPositiveButton("取り込む") { _, _ -> doImport() }
                            .setNegativeButton("やめる") { _, _ -> showHome() }
                    )
                } else doImport()
            }
        }
    }

    companion object {
        /** The clock the screens read. Production leaves this on the
         * real clock. Screenshot tests pin a day so a picture taken
         * on the 15th still matches on the 16th, and so a new event
         * does not jump to the next hour while the suite runs. */
        internal var wallClock: Clock = Clock.systemDefaultZone()

        // Month layout, dp. A 360dp screen gives a name four characters
        // per line at the 10dp cell size with these.
        private const val GRID_INSET = 8
        private const val BAND_PAD_START = 4
        private const val BAND_PAD_END = 2
        /** First guess of what the header leaves out of the month's
         * height; the real layout corrects it. */
        private const val HOME_CHROME = 150
        private const val MIN_SHEET = 176
        private const val MAX_MONTH = 432
        private const val SEARCH_WAIT_MS = 150L
        internal const val PREF_ONBOARDING_VERSION = "onboarding_version"
        const val EXTRA_OPEN_ADD = "open_add"
        const val EXTRA_FOCUS_DATE = "focus_date"
        const val ORIGIN_ICAL = "icalurl"
        private const val REQ_EXPORT = 101
        private const val REQ_IMPORT = 102
        private const val REQ_BACKUP_EXPORT = 103
        private const val REQ_BACKUP_IMPORT = 104
    }
}
