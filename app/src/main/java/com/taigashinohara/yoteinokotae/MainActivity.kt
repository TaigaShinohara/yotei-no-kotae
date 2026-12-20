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
    private val todayCircle: Int get() = tok.Today    // disc behind today's number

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
        } else {
            showHome()
        }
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
            selfReplace && nav.current::class == state::class -> nav.replace(state)
            else -> nav.forward(state)
        }
        if (state !is ScreenState.Editor) {
            editorDirtyCheck = null
            editorSnapshot = null
        }
    }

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

    /**
     * One cell event name (v0.11.0). The owner dot is a small coloured
     * "●" span inside the text instead of its own view in a horizontal
     * row, so only the first line pays the dot's width — a wrapped
     * second line (and the second event's line) runs the cell's full
     * width, which is what lets more characters show at the unchanged
     * 10dp size. Font padding is off and the line spacing slightly
     * compressed so the two name lines fit under the date numeral.
     */
    private fun cellNameText(ev: CalEvent, color: Int, bold: Boolean, sizeDp: Float): TextView {
        // The dot carries the event's resolved colour (GAP-04/11):
        // its own choice, its calendar's, or the owner's.
        val dotColor = eventColor(ev)
        val spanned = android.text.SpannableStringBuilder().apply {
            append("●")
            setSpan(
                android.text.style.ForegroundColorSpan(dotColor),
                0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            setSpan(
                android.text.style.AbsoluteSizeSpan(CELL_DOT_DP.toInt(), true),
                0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            append("\u200A")
            append(ev.title)
        }
        return TextView(this).apply {
            text = spanned
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, sizeDp)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
            setLineSpacing(0f, 0.95f)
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

    /** White circle button with a hairline border (yohaku header style). */
    private fun circleBtn(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            setTextColor(dark)
            isAllCaps = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(surface)
                setStroke(dp(1), separator)
            }
            stateListAnimator = null
            elevation = 0f
            setPadding(0, 0, 0, 0)
            addPressFeedback(this)
            setOnClickListener { onClick() }
        }

    /** Single-colour magnifier glyph drawn in ink (YOHAKU-19: the
     * search button must not use the multicolour emoji). */
    private inner class MagnifierDrawable(private val color: Int) : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            paint.color = color
            paint.strokeWidth = b.height() * 0.10f
            val cx = b.exactCenterX() - b.width() * 0.07f
            val cy = b.exactCenterY() - b.height() * 0.07f
            val r = b.width() * 0.27f
            canvas.drawCircle(cx, cy, r, paint)
            val d = r * 0.72f
            canvas.drawLine(cx + d, cy + d, cx + r * 1.6f, cy + r * 1.6f, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
        @Suppress("DEPRECATION")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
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
        val labels = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("00", "06", "12", "18", "24").forEachIndexed { i, s ->
            labels.addView(text(s, 11f, grayText).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                gravity = when (i) { 0 -> Gravity.START; 4 -> Gravity.END; else -> Gravity.CENTER }
            })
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

        // Header (yohaku style): a small quiet greeting line, a big month
        // title, and white circle buttons with hairline borders. Month
        // moves by swipe; the number button jumps back to today.
        val todayNow = LocalDate.now(wallClock)
        val todayDow = listOf("月", "火", "水", "木", "金", "土", "日")[todayNow.dayOfWeek.value - 1]
        val greeting = text(
            "${todayNow.monthValue}月${todayNow.dayOfMonth}日（$todayDow）" +
                (holidayName(todayNow)?.let { " ・ $it" } ?: ""),
            12f, grayText
        ).apply { setPadding(dp(20), dp(14), dp(20), 0) }
        // H5: week / list / year used to hide behind the month-jump dialog.
        // They now sit on the greeting line as quiet text buttons.
        val greetingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        greetingRow.addView(greeting, LinearLayout.LayoutParams(0, -2, 1f))
        greetingRow.addView(plainButton("週", 13f, grayText) { showWeek(selectedDate, ScreenAnim.ENTER) }
            .apply { setPadding(dp(8), 0, dp(8), 0) })
        greetingRow.addView(plainButton("リスト", 13f, grayText) { showAgenda(selectedDate, ScreenAnim.ENTER) }
            .apply { setPadding(dp(8), 0, dp(8), 0) })
        greetingRow.addView(plainButton("年", 13f, grayText) { showYear(displayedMonth.year, ScreenAnim.ENTER) }
            .apply { setPadding(dp(8), 0, dp(20), 0) })
        column.addView(greetingRow)
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(2), dp(16), dp(2))
        }
        val title = text("${displayedMonth.monthValue}月", 32f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f); maxLines = 1
            isClickable = true
            contentDescription = "年月を選ぶ"
            setOnClickListener { showMonthJump() }
        }
        homeTitleView = title
        header.addView(title)
        val yearLabel = text(yearChoiceLabel(displayedMonth.year), 13f, grayText).apply {
            setPadding(0, 0, dp(10), 0)
            isClickable = true
            setOnClickListener { showMonthJump() }
        }
        homeYearView = yearLabel
        header.addView(yearLabel)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(title)
        val todayBtn = circleBtn("今日") {
            val prevDate = selectedDate
            selectedDate = LocalDate.now(wallClock)
            if (YearMonth.now(wallClock) == displayedMonth) refreshHomeSelection(prevDate)
            else goToMonth(YearMonth.now(wallClock), selectionChanged = prevDate != selectedDate)
        }
        todayBtn.contentDescription = "今日へ戻る"
        header.addView(todayBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, 0, dp(8), 0) })
        // Search icon is a drawn single-colour glyph, not an emoji
        // (YOHAKU-19). The header holds at most three circle buttons
        // (YOHAKU-06): the week view moved into the month-jump dialog.
        val searchBtn = Button(this).apply {
            isAllCaps = false
            val oval = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(surface)
                setStroke(dp(1), separator)
            }
            background = android.graphics.drawable.LayerDrawable(
                arrayOf(oval, MagnifierDrawable(dark))
            ).apply { setLayerInset(1, dp(11), dp(11), dp(11), dp(11)) }
            stateListAnimator = null
            elevation = 0f
            setPadding(0, 0, 0, 0)
            contentDescription = "予定を検索"
            addPressFeedback(this)
            setOnClickListener { showSearch(ScreenAnim.ENTER) }
        }
        header.addView(searchBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, 0, dp(8), 0) })
        val settingsBtn = circleBtn("≡") { showSettings(ScreenAnim.ENTER) }
        settingsBtn.contentDescription = "設定"
        header.addView(settingsBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header)
        // Only while the calendar is still empty: one sentence for the
        // gesture that has no button. It sits above the weekday row so
        // the month itself stays one piece. Once an event exists, the
        // year mark is enough.
        if (core.all().isEmpty()) {
            column.addView(text(
                "別の月は「${displayedMonth.monthValue}月」を押すか、上下に指を滑らせます",
                12f, grayText
            ).apply { setPadding(dp(20), dp(2), dp(16), dp(2)) })
        }

        // Month grid sits directly on the ground (no card, no cell fills).
        val gridArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // v0.11.0: the horizontal inset shrank from 10dp to 6dp —
            // the reclaimed width goes to the cell event names.
            setPadding(dp(6), dp(6), dp(6), dp(2))
        }
        val baseWeekdays = listOf("日", "月", "火", "水", "木", "金", "土")
        val weekdays = if (weekStartMonday) baseWeekdays.drop(1) + baseWeekdays.first() else baseWeekdays
        val weekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        weekdays.forEach { w ->
            weekRow.addView(text(w, 11f, grayText, false).apply {
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f); gravity = Gravity.CENTER
            })
        }
        gridArea.addView(weekRow)
        // Month pager (v0.9.0, vertical since v0.11.0): three month
        // grids stacked vertically inside a clipping frame; the track
        // rests with the centre page showing. At rest the centre page
        // occupies exactly the place the single grid used to, so the
        // resting visuals are unchanged.
        val pageHeight = dp(384)
        pagerSize = pageHeight
        val clip = MonthPagerClip()
        val track = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pages = mutableListOf<FrameLayout>()
        // Expand all 3 visible pager months in a single core pass.
        val firstMonth = displayedMonth.minusMonths(1)
        val lastMonth = displayedMonth.plusMonths(1)
        val rangeStart = gridStartDate(firstMonth)
        val rangeEnd = gridStartDate(lastMonth).plusDays(41)
        val sharedByDay = buildDayEventMap(rangeStart, rangeEnd)
        for (i in -1..1) {
            val page = FrameLayout(this)
            page.addView(
                buildGrid(displayedMonth.plusMonths(i.toLong()), sharedByDay),
                FrameLayout.LayoutParams(-1, -1)
            )
            track.addView(page, LinearLayout.LayoutParams(-1, pageHeight))
            pages.add(page)
        }
        track.translationY = -pageHeight.toFloat()
        // The track gets an explicit 3-page height: as a wrap-content
        // child it would be measured AT_MOST the clip's height and then
        // clip the two side pages away (its own bounds are the clip
        // region for its children).
        clip.addView(track, FrameLayout.LayoutParams(-1, pageHeight * 3))
        pagerClipView = clip
        // M1: a swipe is the only gesture for moving months, so TalkBack
        // users get the same step as scroll actions on the pager.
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
        gridArea.addView(clip, LinearLayout.LayoutParams(-1, pageHeight).apply { setMargins(0, dp(4), 0, 0) })
        column.addView(gridArea)

        // Selected-day sheet: a white floating card with the day's header,
        // a 24h mini bar, and the timeline rows inside it.
        val timelineScroll = ScrollView(this)
        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // One shadow spec (YOHAKU-12): light = the floating surface
            // alone carries a small elevation approximating the token
            // shadow (y2 / blur12 / α0.08 — Android elevation cannot set
            // blur or alpha, so 2dp is the closest standard step); dark =
            // no shadow, a hairline carries the outline instead (§4).
            background = flat(surface, 20, if (night) separator else null)
            elevation = if (night) 0f else dp(2).toFloat()
            setPadding(dp(16), dp(14), dp(16), dp(16) + (if (undoStack.isNotEmpty()) dp(72) else 0))
        }
        val sheetHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sheetTitle = text(timelineTitleText(), 15f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            tag = "timeline_title"
        }
        sheetTitleView = sheetTitle
        sheetHeader.addView(sheetTitle)
        val addBtn = circleBtn("+") { showEditor(null, selectedDate, ScreenAnim.ENTER) }
        addBtn.contentDescription = "予定を追加"
        sheetHeader.addView(addBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        sheet.addView(sheetHeader)
        // The sheet body (day bar + timeline) is one replaceable block
        // so a day selection can swap it with a short fade (MOTION.md).
        val sheetBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sheetBody.addView(buildDayBar(), LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, dp(4)) })
        sheetBody.addView(buildTimeline())
        sheetBodyView = sheetBody
        sheet.addView(sheetBody)
        timelineScroll.addView(sheet, FrameLayout.LayoutParams(-1, -2).apply { setMargins(dp(12), dp(8), dp(12), dp(16)) })
        val fixedUsed = dp(120 + 420 + 40 + 8)
        val timelineHeight = (resources.displayMetrics.heightPixels - fixedUsed).coerceAtLeast(dp(140))
        column.addView(timelineScroll, LinearLayout.LayoutParams(-1, timelineHeight))
        homeScrollView = timelineScroll
        // Size changes (rotation) recompute the sheet's height from
        // the space actually left under the grid, instead of the
        // build-time display height (TRANS-04). The first layout is
        // skipped: the build-time formula already fits it, and the
        // resting visuals must stay exactly as built. When even the
        // minimum sheet does not fit (landscape), the grid gives up
        // height first so the sheet is never pushed off screen.
        column.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (column.height <= 0 || clip.height <= 0) return@addOnLayoutChangeListener
            val sheetLp = timelineScroll.layoutParams as? LinearLayout.LayoutParams
                ?: return@addOnLayoutChangeListener
            val gridLp = clip.layoutParams as? LinearLayout.LayoutParams
                ?: return@addOnLayoutChangeListener
            // Chrome is everything that is not the month grid and not the
            // day sheet. Measured, so a larger font and the empty-month
            // hint are included.
            var chrome = 0
            for (i in 0 until column.childCount) {
                val child = column.getChildAt(i)
                chrome += when (child) {
                    gridArea -> gridArea.height - clip.height
                    timelineScroll -> 0
                    else -> child.height
                }
            }
            if (chrome <= 0) return@addOnLayoutChangeListener
            val minSheet = dp(176)
            val maxGrid = dp(384)
            val minGrid = dp(200)
            val total = chrome + clip.height + timelineScroll.height
            if (total <= column.height + 2 && timelineScroll.height >= minSheet) return@addOnLayoutChangeListener
            var gridH = maxGrid.coerceAtMost(column.height - chrome - minSheet)
            if (gridH < minGrid) gridH = minGrid.coerceAtMost(column.height - chrome - dp(120))
            var sheetH = column.height - chrome - gridH
            if (sheetH < dp(120)) sheetH = dp(120)
            if (kotlin.math.abs(gridLp.height - gridH) <= 2 &&
                kotlin.math.abs(sheetLp.height - sheetH) <= 2
            ) return@addOnLayoutChangeListener
            gridLp.height = gridH
            sheetLp.height = sheetH
            clip.layoutParams = gridLp
            timelineScroll.layoutParams = sheetLp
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

    /** The year next to the big month name. The mark says it can be tapped. */
    private fun yearChoiceLabel(year: Int): String = "$year ▾"

    private fun timelineTitleText(): String {
        val d = selectedDate
        val dow = listOf("月", "火", "水", "木", "金", "土", "日")[d.dayOfWeek.value - 1]
        val todayMark = if (d == LocalDate.now(wallClock)) "（今日）" else ""
        val yearPart = if (d.year != LocalDate.now(wallClock).year) "${d.year}年" else ""
        val holiday = holidayName(d)?.let { "・$it" } ?: ""
        return "$yearPart${d.monthValue}月${d.dayOfMonth}日（$dow）$todayMark$holiday"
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

    private fun buildGrid(
        month: YearMonth,
        precomputedByDay: Map<LocalDate, List<CalEvent>>? = null,
    ): LinearLayout {
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "month_grid" }
        // H6: cell names scale with the system font size, capped at 1.3x so
        // the fixed-height grid cells still hold their two lines.
        val density = resources.displayMetrics.density
        val cellDp = 10f * minOf(resources.configuration.fontScale, 1.3f)
        val startDate = gridStartDate(month)
        val today = LocalDate.now(wallClock)
        // Events for every visible cell, spill-over days included (BASIC-11),
        // multi-day events spread over each covered day.
        val byDay = precomputedByDay ?: buildDayEventMap(startDate, startDate.plusDays(41))
        // Precompute text measurement paints and cell width once per grid
        // instead of per cell (42x fewer Paint allocations per month).
        val namePaint = Paint().apply {
            textSize = cellDp * density
            typeface = Typeface.DEFAULT_BOLD
        }
        val dotPaint = Paint().apply {
            textSize = CELL_DOT_DP * density
        }
        val showWeekNum = showWeekNumbers
        val cellInnerPx = (resources.displayMetrics.widthPixels - dp(12)) / 7f -
            (if (showWeekNum) dp(16) / 7f else 0f) - dp(2)
        val dotAdvancePx = dotPaint.measureText("●") + namePaint.measureText("\u200A")
        val firstLinePx = cellInnerPx - dotAdvancePx
        val targetYear = month.year
        val targetMonth = month.monthValue
        val dp1 = dp(1)
        val dp2 = dp(2)
        val dp3 = dp(3)
        val dp5 = dp(5)
        val dp14 = dp(14)
        val dp16 = dp(16)
        val dp22 = dp(22)
        var date = startDate
        repeat(6) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            // Week numbers (BASIC2-20, opt-in setting): a small quiet
            // label at the row's left edge, ISO week of the row's first day.
            if (showWeekNum) {
                val weekNo = date.get(java.time.temporal.WeekFields.ISO.weekOfWeekBasedYear())
                row.addView(cellText("$weekNo", 11f, grayText).apply {
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp16, -1))
            }
            repeat(7) {
                val cellDate = date
                val inMonth = cellDate.year == targetYear && cellDate.monthValue == targetMonth
                val dayEvents = byDay[cellDate].orEmpty()
                val sortedNames = CellLogic.sortedForCell(dayEvents)
                val totalCount = sortedNames.size
                val contentOverflow = (totalCount - 2).coerceAtLeast(0)
                val holiday = holidayName(cellDate)
                val isToday = cellDate == today
                val isSelected = cellDate == selectedDate && !isToday
                val isPast = cellDate.isBefore(today)
                // Strength order (UX2-02): today (solid fill) > selected
                // (tint + purple outline + bold purple date) > busy tints.
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    // v0.11.0: the cell's own padding is squeezed so
                    // the event names get the width (device feedback:
                    // too few characters of each name were readable).
                    setPadding(dp1, dp2, dp1, dp1)
                    isClickable = true
                    tag = "cell_$cellDate"
                    // No cell fills in the yohaku style: busy-ness reads from
                    // the number of labels, today from a light disc, the
                    // selected day from a pink underline.
                    contentDescription = buildString {
                        append("${cellDate.monthValue}月${cellDate.dayOfMonth}日")
                        holiday?.let { append("、$it") }
                        if (isToday) append("、今日")
                        if (totalCount > 0) {
                            append("、予定${totalCount}件")
                            for (i in 0 until minOf(2, totalCount)) append("、${sortedNames[i].title}")
                            if (contentOverflow > 0) append("、ほか${contentOverflow}件")
                        }
                    }
                    setOnClickListener {
                        // A tap that lands while the pager is moving was
                        // a grab, not a day selection (MOTION.md).
                        if (!pagerIsAtRest()) return@setOnClickListener
                        val prevDate = selectedDate
                        selectedDate = cellDate
                        val tappedMonth = YearMonth.from(cellDate)
                        if (tappedMonth != displayedMonth) goToMonth(tappedMonth, selectionChanged = true)
                        else refreshHomeSelection(prevDate)
                    }
                }
                val dateColor = when {
                    // H4: today is the strongest mark: ink disc, white numeral.
                    isToday && inMonth -> onAccent
                    !inMonth -> grayText
                    // Sunday / holiday numerals use their own token,
                    // separated from the pair dot colour (YOHAKU-04).
                    cellDate.dayOfWeek.value == 7 || holiday != null -> sundayText
                    // Past days read in text-secondary (YOHAKU-03); the
                    // "past" weakness comes from weight, not a paler ink.
                    isPast && !isToday -> grayText
                    else -> dark
                }
                val dateView = cellText(cellDate.dayOfMonth.toString(), 13f, dateColor, isToday || isSelected).apply {
                    gravity = Gravity.CENTER
                    if (isToday) background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setColor(dark)
                    }
                }
                cell.addView(dateView, LinearLayout.LayoutParams(dp22, dp22))
                if (isSelected) {
                    val underline = View(this).apply {
                        background = flat(dark, 2)
                        tag = "selection_underline"
                    }
                    cell.addView(underline, LinearLayout.LayoutParams(dp14, dp3).apply { setMargins(dp5, dp1, 0, 0) })
                }
                // M6: a holiday's name used to show only through its colour.
                if (inMonth && holiday != null) {
                    cell.addView(cellText(holiday, cellDp, sundayText).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        includeFontPadding = false
                    }, LinearLayout.LayoutParams(-1, -2))
                }
                // Names with a small owner dot (UX2-03, kept in yohaku style).
                val nameColor = when {
                    !inMonth -> grayText
                    isPast -> grayText
                    else -> dark
                }
                // Past (and out-of-month) names drop the bold so the
                // hierarchy, not a paler colour, carries the weakness
                // (YOHAKU-03).
                val nameBold = inMonth && !isPast
                // v0.6.0 案1: names were truncating at 3-4 characters, which
                // broke the concept ("readable names are the glance"). The
                // first name may now wrap to 2 lines; the second name shows
                // only when the first fits on one line, and the overflow
                // count rides as a suffix on the last name row instead of
                // its own line (its own line was clipped off the cell).
                // v0.11.0: the owner dot rides inside the name text as a
                // small coloured span (see cellNameText), so only the
                // first line pays for the dot — a wrapped second line
                // and the second event's line run the cell's full width,
                // which is what lets more characters show at the same
                // 10dp size under the same two-line rule.
                val firstEvent = sortedNames.firstOrNull()
                val shownNames = when {
                    firstEvent == null -> emptyList()
                    namePaint.measureText(firstEvent.title) > firstLinePx -> listOf(firstEvent)
                    else -> sortedNames.take(2)
                }
                val overflowCount = totalCount - shownNames.size
                shownNames.forEachIndexed { idx, ev ->
                    val nameView = cellNameText(ev, nameColor, nameBold, cellDp).apply {
                        maxLines = if (idx == 0) 2 else 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }
                    if (overflowCount > 0 && idx == shownNames.lastIndex) {
                        // The overflow count stays its own view at the
                        // end of the last name row, so it is never the
                        // part that gets ellipsized away.
                        val nameRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                        }
                        nameRow.addView(nameView, LinearLayout.LayoutParams(0, -2, 1f))
                        nameRow.addView(cellText(" +$overflowCount", 10f, grayText, true))
                        cell.addView(nameRow, LinearLayout.LayoutParams(-1, -2))
                    } else {
                        cell.addView(nameView, LinearLayout.LayoutParams(-1, -2))
                    }
                }
                row.addView(cell, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(0, dp1, 0, dp1) })
                date = date.plusDays(1)
            }
            grid.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        return grid
    }

    private fun buildTimeline(): LinearLayout {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, 0)
            tag = "timeline"
        }
        val dayEvents = core.eventsOn(selectedDate).filter { eventVisible(it) }
        if (dayEvents.isEmpty()) {
            val empty = text("この日は予定なし", 14f, grayText).apply {
                setPadding(dp(2), dp(14), dp(2), dp(10))
            }
            list.addView(empty, LinearLayout.LayoutParams(-1, -2))
            // USE-11: with a completely empty calendar, say how the
            // first event gets in — the only guidance a first launch
            // needs, in the sheet's own quiet voice.
            if (core.all().isEmpty()) {
                list.addView(text("＋ボタンから最初の予定を追加できます", 12f, grayText).apply {
                    setPadding(dp(2), 0, dp(2), dp(10))
                }, LinearLayout.LayoutParams(-1, -2))
            }
            return list
        }
        for (row in TimelineLogic.rowsFor(dayEvents, selectedDate)) {
            when (row) {
                is TimelineRow.FreeRow -> list.addView(
                    text("空き ${formatMinutes(row.fromMinutes)}–${formatMinutes(row.toMinutes)}", 11f, grayText)
                        .apply { setPadding(dp(58), dp(2), 0, dp(2)) }
                )
                is TimelineRow.EventRow -> {
                    val e = row.event
                    // Yohaku row: time column (start bold / end gray), a thin
                    // owner-colour bar, then title + a quiet sub-line.
                    val item = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        setPadding(dp(2), dp(9), dp(2), dp(9))
                        isClickable = true
                        tag = "timeline_${e.id}"
                        setOnClickListener { showDetail(e.id, selectedDate, ScreenAnim.ENTER) }
                    }
                    val timeCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    if (e.isAllDay) {
                        timeCol.addView(text("終日", 12f, dark, true))
                    } else {
                        val startOnDay = if (e.date.isBefore(selectedDate)) 0 else (e.startMinutes ?: 0)
                        val endOnDay = if (e.endDate.isAfter(selectedDate)) 1439 else (e.endMinutes ?: ((e.startMinutes ?: 0) + 60))
                        timeCol.addView(text(formatMinutes(startOnDay), 13f, dark, true))
                        timeCol.addView(text(formatMinutes(endOnDay), 11f, grayText))
                    }
                    item.addView(timeCol, LinearLayout.LayoutParams(dp(44), -2))
                    val bar = View(this).apply {
                        background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(eventColor(e)) }
                    }
                    item.addView(bar, LinearLayout.LayoutParams(dp(3), dp(38)).apply { setMargins(0, dp(2), dp(12), 0) })
                    val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    texts.addView(text(e.title, 15f, dark, true))
                    val subParts = mutableListOf<String>()
                    if (e.isAllDay && e.isMultiDay) subParts.add("${e.date.monthValue}/${e.date.dayOfMonth}–${e.endDate.monthValue}/${e.endDate.dayOfMonth}")
                    if (!e.isAllDay && e.date == selectedDate && e.endDate == selectedDate) {
                        val dur = (e.endMinutes ?: ((e.startMinutes ?: 0) + 60)) - (e.startMinutes ?: 0)
                        if (dur > 0) subParts.add(
                            if (dur >= 60) "${dur / 60}時間" + if (dur % 60 > 0) "${dur % 60}分" else ""
                            else "${dur}分"
                        )
                    }
                    if (e.repeat != Repeat.NONE) subParts.add("繰り返し")
                    if (e.location.isNotEmpty()) subParts.add(e.location)
                    if (subParts.isNotEmpty()) {
                        texts.addView(text(subParts.joinToString(" ・ "), 12f, grayText).apply { setPadding(0, dp(2), 0, 0) })
                    }
                    item.addView(texts)
                    list.addView(item, LinearLayout.LayoutParams(-1, -2))
                }
            }
        }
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

    /** Set or clear one cell's selection mark in place, mirroring
     * exactly what buildGrid draws for the same state. */
    private fun updateCellMark(page: FrameLayout, date: LocalDate, selected: Boolean) {
        val cell = page.findViewWithTag<View>("cell_$date") as? LinearLayout ?: return
        val dateView = cell.getChildAt(0) as? TextView ?: return
        val isToday = date == LocalDate.now(wallClock)
        // buildGrid shows the underline only for a selected non-today
        // cell, and bolds the numeral for today or the selection.
        val marked = selected && !isToday
        dateView.setTypeface(
            Typeface.DEFAULT,
            if (isToday || selected) Typeface.BOLD else Typeface.NORMAL
        )
        val underline = cell.findViewWithTag<View>("selection_underline")
        if (marked && underline == null) {
            val u = View(this).apply {
                background = flat(dark, 2)
                tag = "selection_underline"
            }
            cell.addView(u, 1, LinearLayout.LayoutParams(dp(14), dp(3)).apply {
                setMargins(dp(5), dp(1), 0, 0)
            })
        } else if (!marked && underline != null) {
            cell.removeView(underline)
        }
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
        val scroll = ScrollView(this)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(140))
        }
        scroll.addView(column)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))

        // Form fields follow the recipe (YOHAKU-08): no box, no
        // background — the field sits on the ground with one
        // control-border line under it (see underlinedField below).
        fun fieldInput(hintText: String): EditText = EditText(this).apply {
            hint = hintText
            textSize = 16f
            setTextColor(dark)
            setHintTextColor(grayText)
            background = null
            setPadding(dp(2), dp(10), dp(2), dp(10))
        }
        /** An input plus its control-border underline, as one block. */
        fun underlinedField(input: EditText): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input, LinearLayout.LayoutParams(-1, -2))
            addView(View(this@MainActivity).apply { setBackgroundColor(controlBorder) },
                LinearLayout.LayoutParams(-1, dp(1)))
        }

        val editorHeading = text(
            when {
                detachSeriesId != null -> "この回だけ直す"
                existing == null -> "予定を入れる"
                else -> "予定を直す"
            }, 13f, grayText, true)
        column.addView(editorHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(editorHeading)
        // Borderless title (yohaku editor style) with a hairline under it.
        // A restored draft (TRANS-03) wins over the stored event.
        val titleInput = fieldInput("予定の名前").apply {
            textSize = 19f
            background = null
            setPadding(dp(2), dp(10), dp(2), dp(10))
            if (draft != null) setText(draft.title)
            else if (existing != null) setText(existing.title)
        }
        column.addView(titleInput, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        column.addView(View(this).apply { setBackgroundColor(controlBorder) }, LinearLayout.LayoutParams(-1, dp(1)))

        var date = draft?.date ?: existing?.date ?: initialDate
        // The monthly-ordinal label (GAP-19) follows the picked date;
        // the hook is wired once that section exists.
        var onFormDateChanged: () -> Unit = {}
        lateinit var dateBtn: Button
        dateBtn = flatButton("日付: ${date.monthValue}月${date.dayOfMonth}日", chipBg, dark, 999) {
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                date = LocalDate.of(y, m + 1, d)
                dateBtn.text = "日付: ${date.monthValue}月${date.dayOfMonth}日"
                onFormDateChanged()
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        dateBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        dateBtn.setPadding(dp(12), 0, 0, 0)
        column.addView(dateBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(10), 0, 0) })

        var endDate = draft?.endDate ?: existing?.endDate ?: initialDate
        lateinit var endDateBtn: Button
        fun endDateLabel(): String =
            if (endDate == date) "終了日: 同じ日" else "終了日: ${endDate.monthValue}月${endDate.dayOfMonth}日"
        endDateBtn = flatButton(endDateLabel(), chipBg, dark, 999) {
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                val picked = LocalDate.of(y, m + 1, d)
                endDate = if (picked.isBefore(date)) date else picked
                endDateBtn.text = endDateLabel()
            }, endDate.year, endDate.monthValue - 1, endDate.dayOfMonth).show()
        }
        endDateBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        endDateBtn.setPadding(dp(12), 0, 0, 0)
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
        var customStart = (existing != null || draft != null) && start != null &&
            start !in listOf(9 * 60, 12 * 60, 15 * 60, 18 * 60)
        val timeLabel = text(timeLabelText(start, end), 15f, dark, true).apply { setPadding(0, dp(14), 0, dp(6)) }
        column.addView(timeLabel)
        lateinit var endBtn: Button
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        // M2: 終日 and 自分で選ぶ get their own row, so neither hides off-screen.
        val chips2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipStarts = listOf(9 * 60, 12 * 60, 15 * 60, 18 * 60)
        // Chip selection state is visible (UX2-07).
        val chipViews = mutableListOf<Pair<Button, Int?>>()
        lateinit var customChip: Button
        fun paintChips() {
            chipViews.forEach { (b, v) ->
                val selected = if (v == null) start == null else (start == v && !customStart)
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
            val customSelected = start != null && customStart
            customChip.background = flat(if (customSelected) dark else chipBg, 999)
            customChip.setTextColor(if (customSelected) onAccent else dark)
            endBtn.visibility = if (start == null) View.GONE else View.VISIBLE
            if (start != null) endBtn.text = "終了: ${formatMinutes(end ?: (start!! + defaultDuration))} を選ぶ"
        }
        val timeChips = mutableListOf<Button>()
        chipStarts.forEach { s ->
            val chip = crowdChip(formatMinutes(s)) {
                start = s; end = s + defaultDuration; customStart = false
                timeLabel.text = timeLabelText(start, end); paintChips()
            }
            chipViews.add(chip to s)
            timeChips.add(chip)
        }
        addCrowdRow(chips, timeChips)
        val secondChips = mutableListOf<Button>()
        val allDayChip = crowdChip("終日") {
            start = null; end = null; customStart = false
            timeLabel.text = timeLabelText(start, end); paintChips()
        }
        chipViews.add(allDayChip to null)
        secondChips.add(allDayChip)
        customChip = crowdChip("自分で選ぶ") {
            val now = LocalTime.now(wallClock)
            TimePickerDialog(this@MainActivity, { _, h, m ->
                start = h * 60 + m; end = (start!! + defaultDuration).coerceAtMost(23 * 60 + 59)
                customStart = true
                timeLabel.text = timeLabelText(start, end); paintChips()
            }, start?.div(60) ?: now.hour, start?.rem(60) ?: 0, true).show()
        }
        secondChips.add(customChip)
        addCrowdRow(chips2, secondChips)
        column.addView(chips, LinearLayout.LayoutParams(-1, -2))
        column.addView(chips2, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(6), 0, 0) })
        // End time is changeable too (UX2-07).
        endBtn = flatButton("", chipBg, dark, 999) {
            val base = end ?: ((start ?: 9 * 60) + defaultDuration)
            TimePickerDialog(this@MainActivity, { _, h, m ->
                val e = h * 60 + m
                end = e
                // An end at or before the start means "past midnight":
                // the end date rolls to the next day (BASIC-03/12).
                if (start != null && e <= start!! && endDate == date) {
                    endDate = date.plusDays(1)
                    endDateBtn.text = endDateLabel()
                }
                timeLabel.text = timeLabelText(start, end); paintChips()
            }, (base / 60) % 24, base % 60, true).show()
        }
        endBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        endBtn.setPadding(dp(12), 0, 0, 0)
        column.addView(endBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(0, dp(8), 0, 0) })
        paintChips()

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
        advancedToggle.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        advancedToggle.isSingleLine = false
        advancedToggle.maxLines = 2
        column.addView(advancedToggle, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
        advanced.addView(endDateBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(0, dp(8), 0, 0) })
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
            val quickBtn = flatButton("読み取る", chipBg, dark, 999) {
                val parsed = QuickParse.parse(quickInput.text.toString(), LocalDate.now(wallClock))
                if (parsed.hasDate) {
                    date = parsed.date
                    dateBtn.text = "日付: ${date.monthValue}月${date.dayOfMonth}日"
                    if (endDate.isBefore(date)) {
                        endDate = date
                        endDateBtn.text = endDateLabel()
                    }
                }
                if (parsed.startMinutes != null) {
                    start = parsed.startMinutes
                    end = parsed.endMinutes
                        ?: (parsed.startMinutes + defaultDuration).coerceAtMost(23 * 60 + 59)
                    customStart = start !in chipStarts
                } else if (quickInput.text.toString().contains("終日")) {
                    start = null; end = null; customStart = false
                }
                if (parsed.title.isNotEmpty()) titleInput.setText(parsed.title)
                timeLabel.text = timeLabelText(start, end)
                paintChips()
            }
            quickRow.addView(quickBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(8), 0, 0, 0) })
            advanced.addView(quickRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, 0) })
        }

        var owner = draft?.owner ?: existing?.owner ?: Owner.SELF
        advanced.addView(text("誰の予定か", 13f, grayText, true).apply { setPadding(0, dp(14), 0, dp(6)) })
        advanced.addView(text("色の目印です。「2人」は、ふたりの予定です。", 12f, grayText))
        val ownerRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ownerButtons = mutableListOf<Button>()
        fun paintOwners() {
            ownerButtons.forEachIndexed { i, b ->
                val o = listOf(Owner.SELF, Owner.COUPLE, Owner.OTHER)[i]
                val selected = o == owner
                // Selected is the accent fill for every owner (YOHAKU-07);
                // the owner colour survives only as a small dot inside
                // the chip (a scaled-down ● glyph in the owner colour).
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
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
        advanced.addView(text("カレンダー", 13f, grayText, true).apply { setPadding(0, dp(14), 0, dp(6)) })
        val calendarRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val calendarButtons = mutableListOf<Pair<Button, String?>>()
        fun paintCalendars() {
            calendarButtons.forEach { (b, id) ->
                val selected = id == selectedCalendarId
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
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

        advanced.addView(text("色", 13f, grayText, true).apply { setPadding(0, dp(14), 0, dp(6)) })
        val colorRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val colorViews = mutableListOf<Pair<View, String>>()
        lateinit var autoColorBtn: Button
        fun paintColors() {
            val autoSelected = selectedColorKey == null
            autoColorBtn.background = flat(if (autoSelected) dark else chipBg, 999)
            autoColorBtn.setTextColor(if (autoSelected) onAccent else dark)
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
        advanced.addView(text("繰り返し", 13f, grayText, true).apply { setPadding(0, dp(14), 0, dp(6)) })
        val repeatRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val repeatButtons = mutableListOf<Pair<Button, Repeat>>()
        lateinit var untilBtn: Button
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
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
            val active = repeat != Repeat.NONE
            intervalRow.visibility = if (active) View.VISIBLE else View.GONE
            weekdayRow.visibility = if (repeat == Repeat.WEEKLY) View.VISIBLE else View.GONE
            ordinalRow.visibility = if (repeat == Repeat.MONTHLY) View.VISIBLE else View.GONE
            ordinalButtons.forEach { (b, m) ->
                val selected = m == ordinalMode
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
            ordinalLabel.text = if (ordinalMode) "繰り返す日: ${ordinalName(date)}"
                else "繰り返す日: 毎月 ${date.dayOfMonth}日"
            endModeRow.visibility = if (active) View.VISIBLE else View.GONE
            val unit = when (repeat) {
                Repeat.DAILY -> "日"; Repeat.WEEKLY -> "週"
                Repeat.MONTHLY -> "か月"; Repeat.YEARLY -> "年"; Repeat.NONE -> ""
            }
            intervalLabel.text = if (repeatInterval == 1) "間隔: 毎$unit" else "間隔: $repeatInterval${unit}ごと"
            weekdayButtons.forEach { (b, d) ->
                val selected = d in repeatDays
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
            endModeButtons.forEach { (b, m) ->
                val selected = m == endMode
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
            untilBtn.visibility = if (active && endMode == 1) View.VISIBLE else View.GONE
            untilBtn.text = if (repeatUntil == null) "終わりの日: 選ぶ"
                else "終わりの日: ${repeatUntil!!.monthValue}月${repeatUntil!!.dayOfMonth}日"
            countRow.visibility = if (active && endMode == 2) View.VISIBLE else View.GONE
            countLabel.text = "回数: ${repeatCount}回で終わる"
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
        untilBtn = flatButton("", chipBg, dark, 999) {
            val base = repeatUntil ?: date.plusMonths(1)
            DatePickerDialog(this@MainActivity, { _, y, m, d ->
                repeatUntil = LocalDate.of(y, m + 1, d)
                paintRepeat()
            }, base.year, base.monthValue - 1, base.dayOfMonth).show()
        }
        untilBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        untilBtn.setPadding(dp(12), 0, 0, 0)
        advanced.addView(untilBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(0, dp(8), 0, 0) })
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
        advanced.addView(text("通知", 13f, grayText, true).apply { setPadding(0, dp(14), 0, dp(6)) })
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
            lateinit var moreBtn: Button
            moreBtn = flatButton("場所・メモも入れる", chipBg, dark, 999) {
                val idx = advanced.indexOfChild(moreBtn)
                advanced.addView(locationField, idx)
                advanced.addView(memoField, idx + 1)
                advanced.addView(urlField, idx + 2)
                (locationField.layoutParams as LinearLayout.LayoutParams).setMargins(0, dp(12), 0, 0)
                (memoField.layoutParams as LinearLayout.LayoutParams).setMargins(0, dp(8), 0, 0)
                (urlField.layoutParams as LinearLayout.LayoutParams).setMargins(0, dp(8), 0, 0)
                moreBtn.visibility = View.GONE
            }
            expandMore = { moreBtn.performClick() }
            advanced.addView(moreBtn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })
        }

        // Apply a saved template (GAP-12): fills the form's shape —
        // title, time, owner, place, memo, URL, colour, calendar,
        // reminders — but never the date, which stays the picked day.
        if (existing == null && detachSeriesId == null && templateStore.all().isNotEmpty()) {
            val templateBtn = plainButton("テンプレートから入れる", 14f, dark) {
                val templates = templateStore.all()
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("テンプレート")
                        .setItems(templates.map { it.title }.toTypedArray()) { _, which ->
                            val t = templates[which]
                            titleInput.setText(t.title)
                            start = t.startMinutes
                            end = t.endMinutes
                            customStart = start != null && start !in chipStarts
                            owner = t.owner
                            locationInput.setText(t.location)
                            memoInput.setText(t.memo)
                            urlInput.setText(t.url)
                            if (t.location.isNotBlank() || t.memo.isNotBlank() || t.url.isNotBlank()) expandMore()
                            selectedColorKey = t.colorKey
                            selectedCalendarId = t.calendarId?.takeIf { calendarBook.byId(it) != null }
                            reminders.clear()
                            reminders.addAll(t.reminders)
                            timeLabel.text = timeLabelText(start, end)
                            paintChips()
                            paintOwners()
                            paintColors()
                            paintCalendars()
                            paintReminders()
                        }
                        .setNegativeButton("やめる", null)
                )
            }
            templateBtn.gravity = Gravity.CENTER
            advanced.addView(templateBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { setMargins(0, dp(10), 0, 0) })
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
        val bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surface)
        }
        bottomBar.addView(View(this).apply { setBackgroundColor(separator) }, LinearLayout.LayoutParams(-1, dp(1)))
        val bottomInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        bottomBar.addView(bottomInner)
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
            }
        }
        saveBtn.textSize = 17f
        saveBtn.background = flat(dark, 999)
        bottomInner.addView(saveBtn, LinearLayout.LayoutParams(-1, dp(52)))
        // Discarding typed input asks once (UX2-16). The dirty check
        // and the draft snapshot are shared with the Back key and
        // with recreation restore (TRANS-01/03): "やめる" and Back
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
        val cancelBtn = plainButton("やめる", 15f, grayText) { goBack() }
        cancelBtn.gravity = Gravity.CENTER
        bottomInner.addView(cancelBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { setMargins(0, dp(4), 0, 0) })
        root.addView(bottomBar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))

        titleInput.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        titleInput.post { imm.showSoftInput(titleInput, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun timeLabelText(start: Int?, end: Int?): String =
        if (start == null) "時刻: 終日" else "時刻: ${formatMinutes(start)}–${formatMinutes(end ?: (start + defaultDuration))}"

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
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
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
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(16), dp(12), dp(16))
        }
        val detailScroll = ScrollView(this).apply { addView(outer) }
        root.addView(detailScroll, FrameLayout.LayoutParams(-1, -1))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Same single shadow spec as the home sheet (YOHAKU-12).
            background = flat(surface, 20, if (night) separator else null)
            elevation = if (night) 0f else dp(2).toFloat()
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        outer.addView(card)
        val detailTitle = text(e.title, 24f, dark, true).apply { tag = "detail_title" }
        card.addView(detailTitle)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(detailTitle)
        val timeLabel = if (shown.isAllDay) "終日" else "${formatMinutes(shown.startMinutes!!)}–${formatMinutes(shown.endMinutes ?: (shown.startMinutes + 60))}"
        val dowLabel = listOf("月", "火", "水", "木", "金", "土", "日")[shown.date.dayOfWeek.value - 1]
        val yearPart = if (shown.date.year != LocalDate.now(wallClock).year) "${shown.date.year}年" else ""
        card.addView(text("$yearPart${shown.date.monthValue}月${shown.date.dayOfMonth}日（$dowLabel） $timeLabel", 17f, dark).apply { setPadding(0, dp(8), 0, 0) })
        if (shown.isMultiDay) {
            val dowEnd = listOf("月", "火", "水", "木", "金", "土", "日")[shown.endDate.dayOfWeek.value - 1]
            card.addView(text("〜 ${shown.endDate.monthValue}月${shown.endDate.dayOfMonth}日（$dowEnd）まで", 15f, dark).apply { setPadding(0, dp(2), 0, 0) })
        }
        val ownerLabel = when (e.owner) { Owner.SELF -> "自分の予定"; Owner.COUPLE -> "2人の予定"; Owner.OTHER -> "その他の予定" }
        // The owner line leads with the event's resolved colour dot
        // (GAP-04/11), so the colour's owner is visible at a glance.
        val ownerView = text(ownerLabel, 14f, grayText).apply { setPadding(0, dp(4), 0, 0) }
        ownerView.text = android.text.SpannableStringBuilder().apply {
            append("●")
            setSpan(android.text.style.ForegroundColorSpan(eventColor(e)), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.AbsoluteSizeSpan(7, true), 0, 1,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(" ")
            append(ownerLabel)
        }
        card.addView(ownerView)
        // Named calendar (GAP-11), when the event belongs to one.
        e.calendarId?.let { calendarBook.byId(it) }?.let { def ->
            card.addView(text("カレンダー: ${def.name}", 14f, grayText).apply { setPadding(0, dp(2), 0, 0) })
        }
        if (e.repeat != Repeat.NONE) {
            card.addView(text(
                "繰り返しの予定（${shown.date.monthValue}月${shown.date.dayOfMonth}日の回）",
                14f, grayText).apply { setPadding(0, dp(2), 0, 0) })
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
                "（" + e.repeatDays.sorted().joinToString("・") {
                    listOf("月", "火", "水", "木", "金", "土", "日")[it - 1]
                } + "）"
            } else ""
            val endPart = when {
                e.repeatCount != null -> "・全${e.repeatCount}回"
                e.repeatUntil != null -> "・${e.repeatUntil.monthValue}月${e.repeatUntil.dayOfMonth}日まで"
                else -> ""
            }
            card.addView(text("繰り返し: $baseLabel$intervalPart$daysPart$endPart", 14f, grayText).apply { setPadding(0, dp(2), 0, 0) })
        }
        if (e.reminders.isNotEmpty()) {
            val remindLabel = e.reminders.sortedDescending().joinToString("・") { remindLabelOf(it) }
            card.addView(text("通知: $remindLabel", 14f, grayText).apply { setPadding(0, dp(2), 0, 0) })
        }
        if (e.location.isNotEmpty()) {
            // BASIC2-19: tapping the place opens a map app. The
            // tappability is shown by the underline, not by a colour
            // (YOHAKU-01: no blue anywhere; accents are achromatic).
            val locView = text("場所: ${e.location}", 15f, dark).apply {
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                setPadding(0, dp(10), 0, 0)
                isClickable = true
                contentDescription = "場所: ${e.location}（タップで地図を開く）"
                setOnClickListener {
                    try {
                        val geo = Intent(Intent.ACTION_VIEW,
                            Uri.parse("geo:0,0?q=" + Uri.encode(e.location)))
                        startActivity(geo)
                    } catch (ex: Exception) {
                        Toast.makeText(this@MainActivity, "地図アプリが開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            card.addView(locView)
        }
        if (e.memo.isNotEmpty()) card.addView(text("メモ: ${e.memo}", 15f, dark).apply { setPadding(0, dp(6), 0, 0) })
        // URL / meeting link (GAP-05/06): underlined and tappable,
        // like the location row; a missing scheme gains https://.
        if (e.url.isNotEmpty()) {
            val urlView = text("URL: ${e.url}", 15f, dark).apply {
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                setPadding(0, dp(6), 0, 0)
                isClickable = true
                contentDescription = "URL: ${e.url}（タップで開く）"
                setOnClickListener {
                    try {
                        val target = if (e.url.startsWith("http://") || e.url.startsWith("https://")) e.url
                            else "https://" + e.url
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
                    } catch (ex: Exception) {
                        Toast.makeText(this@MainActivity, "リンクを開けませんでした", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            card.addView(urlView)
        }
        // Attendees / organizer kept from imports (BASIC2-12).
        if (e.organizer != null) {
            card.addView(text("主催: ${e.organizer}", 14f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        }
        if (e.attendees.isNotEmpty()) {
            card.addView(text("参加者: ${e.attendees.joinToString("、")}", 14f, grayText).apply { setPadding(0, dp(2), 0, 0) })
        }
        if (e.importNote != null) {
            card.addView(text("※ ${e.importNote}", 13f, dark).apply { setPadding(0, dp(8), 0, 0) })
        }
        if (e.isReadOnly) {
            card.addView(text(
                if (e.origin == DummyData.ORIGIN) "ダミーデータのため、編集できません（設定からまとめて消せます）"
                else "取り込んだ予定のため、このアプリでは編集できません",
                13f, grayText).apply { setPadding(0, dp(8), 0, 0) })
        }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(20), 0, 0) }
        if (!e.isReadOnly) {
            val editBtn = flatButton("編集", chipBg, dark, 999) { showEditor(e, e.date, ScreenAnim.ENTER) }
            row.addView(editBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        }
        val shareBtn = flatButton("共有", chipBg, dark, 999) {
            val share = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "${shown.date.monthValue}月${shown.date.dayOfMonth}日 $timeLabel ${e.title}")
            }
            startActivity(Intent.createChooser(share, "予定を共有"))
        }
        row.addView(shareBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        val dupBtn = flatButton("複製", chipBg, dark, 999) {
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
        row.addView(dupBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
        card.addView(row)
        // "This occurrence only" (GAP-09): offered when the detail was
        // opened on one day of a recurring series. The date used is
        // the raw occurrence's, in the series' own zone — the same
        // frame the core's exception set lives in.
        val occRaw: CalEvent? = if (focusDate != null && e.repeat != Repeat.NONE) {
            Recurrence.occurrences(e, focusDate, focusDate).firstOrNull()
        } else null
        if (!e.isReadOnly && occRaw != null) {
            val occDate = occRaw.date
            val occRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(10), 0, 0)
            }
            val occEditBtn = flatButton("この回だけ編集", chipBg, dark, 999) {
                showEditor(occRaw, occRaw.date, ScreenAnim.ENTER, null, e.id, occDate)
            }
            occRow.addView(occEditBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, 0, dp(8), 0) })
            val occDeleteBtn = flatButton("この回だけ削除", chipBg, danger, 999) {
                showStyledDialog(
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setMessage("「${e.title}」の${occDate.monthValue}月${occDate.dayOfMonth}日の回だけを削除しますか？（シリーズは残ります。30秒以内なら元に戻せます）")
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
            }
            occRow.addView(occDeleteBtn, LinearLayout.LayoutParams(-2, -2))
            card.addView(occRow)
        }
        // Save this event's shape as a template (GAP-12).
        if (!e.isReadOnly) {
            val tplBtn = plainButton("テンプレートに保存", 14f, dark) {
                templateStore.add(e)
                Toast.makeText(this@MainActivity, "テンプレートに保存しました", Toast.LENGTH_SHORT).show()
            }
            tplBtn.gravity = Gravity.START
            card.addView(tplBtn, LinearLayout.LayoutParams(-2, dp(48)).apply { setMargins(0, dp(6), 0, 0) })
        }
        if (!e.isReadOnly) {
            val deleteMsg = if (e.repeat != Repeat.NONE)
                "「${e.title}」の繰り返し予定（全体）を削除しますか？" else "「${e.title}」を削除しますか？"
            val deleteBtn = flatButton("削除", surface, danger, 12) {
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
            deleteBtn.background = flat(surface, 12, controlBorder)
            card.addView(deleteBtn, LinearLayout.LayoutParams(-2, -2).apply { setMargins(0, dp(10), 0, 0) })
        }
        // Back is a bare text button on the ground (YOHAKU-10): the
        // detail card is this screen's one floating surface, so the
        // back row must not become a second surface. It walks the
        // back stack (TRANS-01), like the system Back key.
        val backBtn = plainButton("戻る", 15f, grayText) { goBack() }
        backBtn.gravity = Gravity.CENTER
        outer.addView(backBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(12), 0, 0) })
    }

    // ---------- Settings (folded) ----------

    private fun showSettings(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Settings)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val settingsScroll = ScrollView(this).apply { addView(column) }
        root.addView(settingsScroll, FrameLayout.LayoutParams(-1, -1))
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val settingsHeading = text("設定", 24f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titleRow.addView(settingsHeading)
        val topBack = plainButton("戻る", 15f, grayText) { goBack() }
        titleRow.addView(topBack)
        column.addView(titleRow)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(settingsHeading)
        column.addView(text("ふだん", 17f, dark, true).apply { setPadding(0, dp(16), 0, 0) })
        val exportBtn = flatButton("予定をファイルに書き出す", surface, dark, 12) {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/calendar"
                putExtra(Intent.EXTRA_TITLE, "yotei.ics")
            }
            startActivityForResult(intent, REQ_EXPORT)
        }
        exportBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        exportBtn.setPadding(dp(14), 0, 0, 0)
        val importBtn = flatButton("予定のファイルを読み込む", surface, dark, 12) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_IMPORT)
        }
        importBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        importBtn.setPadding(dp(14), 0, 0, 0)
        // Week start (BASIC-16). The file buttons are added later, under backup.
        val weekBtn = flatButton("週の始まり: ${if (weekStartMonday) "月曜" else "日曜"}", surface, dark, 12) {
            weekStartMonday = !weekStartMonday
            showSettings()
        }
        weekBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        weekBtn.setPadding(dp(14), 0, 0, 0)
        column.addView(weekBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })

        fun settingsRow(label: String, onClick: () -> Unit) {
            val b = flatButton(label, surface, dark, 12) { onClick() }
            b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            b.setPadding(dp(14), 0, 0, 0)
            column.addView(b, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        }
        // Default reminder for new events (BASIC2-09).
        settingsRow("新しい予定の通知: ${defaultRemind?.let { remindLabelOf(it) } ?: "なし"}") {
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
            column.addView(text("通知: オン", 13f, grayText).apply { setPadding(dp(2), dp(10), 0, 0) })
        } else {
            settingsRow("通知: オフ（タップすると許可の画面）") {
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
            column.addView(text("通知を時刻どおりに出す: オン", 13f, grayText).apply { setPadding(dp(2), dp(2), 0, 0) })
        } else {
            settingsRow("通知を時刻どおりに出す: 許可する") {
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
        settingsRow("週の番号: ${if (showWeekNumbers) "表示する" else "表示しない"}") {
            showWeekNumbers = !showWeekNumbers
            showSettings()
        }
        // Holiday names can be hidden (GAP-14); the bundled Japanese
        // holiday rules themselves stay.
        settingsRow("祝日: ${if (showHolidays) "表示する" else "表示しない"}") {
            showHolidays = !showHolidays
            showSettings()
        }
        // Default length of a new timed event (GAP-15).
        settingsRow("新しい予定の長さ: ${defaultDuration}分") {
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
        column.addView(text("表示するカレンダー", 17f, dark, true).apply { setPadding(0, dp(20), 0, 0) })
        listOf(
            CalendarBuckets.SELF to "自分",
            CalendarBuckets.COUPLE to "2人",
            CalendarBuckets.OTHER to "その他",
            CalendarBuckets.IMPORTED to "取り込み（Google・ファイル）",
        ).forEach { (bucket, label) ->
            settingsRow("$label: ${if (bucketVisible(bucket)) "表示中" else "非表示"}") {
                prefs.edit().putBoolean(CalendarBuckets.prefKey(bucket), !bucketVisible(bucket)).apply()
                refreshWidgets()
                showSettings()
            }
        }
        // Named local calendars (GAP-11): visibility, rename/colour,
        // the default for new events, and deletion live behind one
        // row per calendar. Deleting a calendar never deletes its
        // events — they fall back to the standard calendar.
        column.addView(text("名前つきカレンダー", 17f, dark, true).apply { setPadding(0, dp(20), 0, 0) })
        for (def in calendarBook.all()) {
            val stateParts = mutableListOf(if (calendarVisible(def.id)) "表示中" else "非表示")
            if (defaultCalendarId == def.id) stateParts.add("新規の既定")
            def.colorKey?.let { key ->
                EventPalette.swatch(key)?.label?.let { stateParts.add("色: $it") }
            }
            settingsRow("${def.name}: ${stateParts.joinToString("・")}") {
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
        settingsRow("カレンダーを追加") {
            showCalendarEditDialog(null) { showSettings() }
        }
        // Full backup / restore (GAP-08): one JSON file carries
        // events, trash, calendars, templates and settings. The
        // secret iCal URL is NOT part of it (see BackupCodec).
        column.addView(text("ファイルとバックアップ", 17f, dark, true).apply { setPadding(0, dp(20), 0, 0) })
        column.addView(text(
            "ほかのカレンダーアプリとやりとりするファイルです。",
            13f, grayText).apply { setPadding(0, dp(4), 0, 0) })
        column.addView(exportBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        column.addView(importBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        settingsRow("バックアップを書き出す") {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "yotei-backup.json")
            }
            startActivityForResult(intent, REQ_BACKUP_EXPORT)
        }
        settingsRow("バックアップから復元する") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_BACKUP_IMPORT)
        }
        // Automatic backups (USE-01): a daily snapshot inside the
        // app's own storage, restorable from here. It guards against
        // app-level accidents, not against losing the phone — the
        // note says so honestly (USE-11).
        val autoGens = AutoBackup.generations(AutoBackup.dir(filesDir))
        val autoLabel = if (autoGens.isEmpty()) {
            "自動バックアップ: まだありません"
        } else {
            val dt = java.time.Instant.ofEpochMilli(autoGens.first().first)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime()
            "自動バックアップ: ${dt.monthValue}月${dt.dayOfMonth}日 " +
                "%02d:%02d".format(dt.hour, dt.minute) + "（タップで復元）"
        }
        settingsRow(autoLabel) {
            if (autoGens.isNotEmpty()) showAutoBackupPicker(autoGens)
        }
        column.addView(text(
            "アプリを消したり機種変更をしたりすると、予定もいっしょに消えます。自動バックアップはこの端末の中に1日1回残りますが、端末そのものの故障や紛失には効きません。ときどき「バックアップを書き出す」で外に残しておくと安心です。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        // Trash (BASIC2-14).
        settingsRow("ゴミ箱（${trashBin.entries().size}件）") { showTrash(ScreenAnim.ENTER) }

        // Look-check dummy data (v0.5.1): one-tap toggle. Dummies live
        // under their own origin, so real events are never touched.
        // USE-09: the check reads the stored events directly — it used
        // to expand ±6 months of occurrences just to answer this.
        val hasDummy = core.all().any { it.origin == DummyData.ORIGIN }
        column.addView(text("サンプル", 17f, dark, true).apply { setPadding(0, dp(20), 0, 0) })
        val dummyBtn = if (hasDummy) {
            flatButton("サンプルの予定を消す", surface, danger, 12) {
                core.removeOrigin(DummyData.ORIGIN)
                notifyIfSaveFailed()
                refreshWidgets(); ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "サンプルの予定を消しました", Toast.LENGTH_SHORT).show()
                showHome(ScreenAnim.ENTER)
            }
        } else {
            flatButton("サンプルの予定を入れて見る", surface, dark, 12) {
                // One batched write for the whole set (USE-02).
                core.upsertAll(DummyData.events(LocalDate.now(wallClock)))
                notifyIfSaveFailed()
                refreshWidgets()
                Toast.makeText(this@MainActivity, "サンプルの予定を入れました", Toast.LENGTH_SHORT).show()
                showHome(ScreenAnim.ENTER)
            }
        }
        dummyBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        dummyBtn.setPadding(dp(14), 0, 0, 0)
        column.addView(dummyBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        column.addView(text(
            "見た目を確認するための仮の予定です。本物の予定は消えません。通知も鳴りません。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })

        // Google Calendar via its secret iCal address (phase 1 of the
        // integration): paste the URL once, the app keeps importing it.
        column.addView(text("Googleの予定を表示する", 17f, dark, true).apply { setPadding(0, dp(20), 0, 0) })
        column.addView(text(
            "Googleカレンダーの予定を、ここで見るだけ取り込めます。直すのはGoogle側です。パソコンのGoogleカレンダーで、左のカレンダー名を開き、「カレンダーの統合」にある「iCal形式の非公開アドレス」をコピーして、下に貼ってください。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        val urlInput = EditText(this).apply {
            hint = "https://calendar.google.com/calendar/ical/…"
            textSize = 13f
            setText(icalUrl)
            setTextColor(dark)
            setHintTextColor(grayText)
            background = flat(surface, 12)
            setPadding(dp(12), dp(10), dp(12), dp(10))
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
            val stopBtn = flatButton("URL取り込みをやめる", surface, danger, 12) {
                core.removeOrigin(ORIGIN_ICAL)
                icalUrl = ""
                icalLastFetch = 0L
                refreshWidgets()
                ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "取り込んだ予定を消しました", Toast.LENGTH_SHORT).show()
                showSettings()
            }
            stopBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            stopBtn.setPadding(dp(14), 0, 0, 0)
            column.addView(stopBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(8), 0, 0) })
        }
        column.addView(text(
            "このアプリで作った予定をGoogleへ送ることは、まだできません。",
            13f, grayText).apply { setPadding(0, dp(14), 0, 0) })
        val backBtn = flatButton("戻る", surface, dark, 12) { goBack() }
        column.addView(backBtn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })
    }

    // ---------- Week view (BASIC2-16) ----------

    /** Seven days as day agendas, reachable from the month home. */
    fun showWeek(anchor: LocalDate, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Week(anchor), selfReplace = true)
        val firstDay = if (weekStartMonday) {
            anchor.minusDays((anchor.dayOfWeek.value - 1).toLong())
        } else {
            anchor.minusDays((anchor.dayOfWeek.value % 7).toLong())
        }
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(6))
        }
        val weekHeading = text("${firstDay.monthValue}月${firstDay.dayOfMonth}日からの週", 20f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        header.addView(weekHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(weekHeading)
        val prevBtn = circleBtn("‹") { showWeek(firstDay.minusDays(7)) }
        prevBtn.contentDescription = "前の週"
        header.addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, 0, dp(8), 0) })
        val nextBtn = circleBtn("›") { showWeek(firstDay.plusDays(7)) }
        nextBtn.contentDescription = "次の週"
        header.addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header)
        // The week is a list directly on the ground (YOHAKU-09): no
        // day cards — a quiet 13sp secondary heading per day, then the
        // day's rows; days are separated by whitespace alone.
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(list) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        for (i in 0 until 7) {
            val day = firstDay.plusDays(i.toLong())
            val dow = listOf("月", "火", "水", "木", "金", "土", "日")[day.dayOfWeek.value - 1]
            val holiday = holidayName(day)
            val titleParts = StringBuilder("${day.monthValue}月${day.dayOfMonth}日（$dow）")
            if (day == LocalDate.now(wallClock)) titleParts.append("・今日")
            if (holiday != null) titleParts.append("・$holiday")
            val headingColor = if (day.dayOfWeek.value == 7 || holiday != null) sundayText else grayText
            list.addView(text(titleParts.toString(), 13f, headingColor).apply {
                setPadding(0, if (i == 0) dp(2) else dp(20), 0, dp(2))
            })
            val dayEvents = core.eventsOn(day).filter { eventVisible(it) }
            if (dayEvents.isEmpty()) {
                list.addView(text("予定なし", 13f, grayText).apply { setPadding(dp(13), dp(3), 0, dp(3)) })
            } else {
                for (e in CellLogic.sortedForCell(dayEvents)) {
                    val label = if (e.isAllDay) "終日 ${e.title}"
                        else "${formatMinutes(e.startMinutes ?: 0)} ${e.title}"
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                        isClickable = true
                        contentDescription = label
                        setOnClickListener { showDetail(e.id, day, ScreenAnim.ENTER) }
                    }
                    val dot = View(this).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(eventColor(e)) }
                    }
                    row.addView(dot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { setMargins(0, 0, dp(8), 0) })
                    row.addView(text(label, 15f, dark))
                    list.addView(row)
                }
            }
        }
        val backBtn = plainButton("戻る", 15f, grayText) { goBack() }
        backBtn.gravity = Gravity.CENTER
        column.addView(backBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(4), dp(16), dp(12)) })
    }

    // ---------- Agenda / list view (GAP-01) ----------

    /**
     * A continuous day-by-day list, 62 days per page: the mainstream
     * "agenda" the week view could not substitute. Same quiet rows
     * as the week view (dot + time + title), grouped by day; days
     * without events still appear, so the flow of time stays visible.
     */
    fun showAgenda(anchor: LocalDate, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Agenda(anchor), selfReplace = true)
        val from = anchor
        val to = anchor.plusDays(61)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(6))
        }
        val agendaHeading = text("${from.monthValue}月${from.dayOfMonth}日からの予定", 20f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        header.addView(agendaHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(agendaHeading)
        val prevBtn = circleBtn("‹") { showAgenda(from.minusDays(62)) }
        prevBtn.contentDescription = "前の62日"
        header.addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, 0, dp(8), 0) })
        val nextBtn = circleBtn("›") { showAgenda(from.plusDays(62)) }
        nextBtn.contentDescription = "次の62日"
        header.addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header)
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(4), dp(20), dp(16))
        }
        val scroll = ScrollView(this).apply { addView(list) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val occurrences = core.eventsBetween(from, to).filter { eventVisible(it) }
        AgendaLogic.group(occurrences, from, to).forEachIndexed { idx, (day, dayEvents) ->
            val dow = listOf("月", "火", "水", "木", "金", "土", "日")[day.dayOfWeek.value - 1]
            val holiday = holidayName(day)
            val titleParts = StringBuilder("${day.monthValue}月${day.dayOfMonth}日（$dow）")
            if (day == LocalDate.now(wallClock)) titleParts.append("・今日")
            if (holiday != null) titleParts.append("・$holiday")
            val headingColor = if (day.dayOfWeek.value == 7 || holiday != null) sundayText else grayText
            list.addView(text(titleParts.toString(), 13f, headingColor).apply {
                setPadding(0, if (idx == 0) dp(2) else dp(20), 0, dp(2))
            })
            if (dayEvents.isEmpty()) {
                list.addView(text("予定なし", 13f, grayText).apply { setPadding(dp(13), dp(3), 0, dp(3)) })
            } else {
                for (e in dayEvents) {
                    val label = if (e.isAllDay) "終日 ${e.title}"
                        else "${formatMinutes(e.startMinutes ?: 0)} ${e.title}"
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(5), 0, dp(5))
                        isClickable = true
                        contentDescription = label
                        setOnClickListener { showDetail(e.id, day, ScreenAnim.ENTER) }
                    }
                    val dot = View(this).apply {
                        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(eventColor(e)) }
                    }
                    row.addView(dot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { setMargins(0, 0, dp(8), 0) })
                    row.addView(text(label, 15f, dark))
                    list.addView(row)
                }
            }
        }
        val backBtn = plainButton("戻る", 15f, grayText) { goBack() }
        backBtn.gravity = Gravity.CENTER
        column.addView(backBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(4), dp(16), dp(12)) })
    }

    // ---------- Year view (GAP-02) ----------

    /**
     * Twelve mini months on one scrolling page. A mini month is a
     * map, not a reading surface: day numbers, today circled, days
     * with events in bold. Tapping a month label opens that month;
     * tapping a day selects it on the month home.
     */
    fun showYear(year: Int, anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Year(year), selfReplace = true)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(6))
        }
        val yearHeading = text("${year}年", 20f, dark, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        header.addView(yearHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(yearHeading)
        val prevBtn = circleBtn("‹") { showYear(year - 1) }
        prevBtn.contentDescription = "前の年"
        header.addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { setMargins(0, 0, dp(8), 0) })
        val nextBtn = circleBtn("›") { showYear(year + 1) }
        nextBtn.contentDescription = "次の年"
        header.addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        column.addView(header)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(12), dp(16))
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
        val dowLabels = listOf("月", "火", "水", "木", "金", "土", "日")
        val orderedDows = if (weekStartMonday) (1..7).toList() else listOf(7, 1, 2, 3, 4, 5, 6)
        for (rowIdx in 0 until 4) {
            val rowLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (colIdx in 0 until 3) {
                val month = rowIdx * 3 + colIdx + 1
                val ym = YearMonth.of(year, month)
                val mini = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(6), dp(8), dp(6), dp(8))
                }
                val monthLabel = text("${month}月", 14f, dark, true).apply {
                    isClickable = true
                    contentDescription = "${month}月を開く"
                    setOnClickListener {
                        // Not goToMonth: that drives the home pager,
                        // which does not exist on this screen.
                        displayedMonth = ym
                        showHome(ScreenAnim.ENTER)
                    }
                }
                mini.addView(monthLabel)
                val dowRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                orderedDows.forEach { dv ->
                    dowRow.addView(text(dowLabels[dv - 1], 8f, grayText).apply {
                        gravity = Gravity.CENTER
                        layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    })
                }
                mini.addView(dowRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(2), 0, 0) })
                val first = ym.atDay(1)
                val lead = if (weekStartMonday) first.dayOfWeek.value - 1
                    else first.dayOfWeek.value % 7
                var cellDay = first.minusDays(lead.toLong())
                repeat(6) {
                    val weekRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    repeat(7) {
                        val d = cellDay
                        val inMonth = YearMonth.from(d) == ym
                        val cell = text(if (inMonth) d.dayOfMonth.toString() else "", 9f,
                            when {
                                !inMonth -> grayText
                                d.dayOfWeek.value == 7 || holidayName(d) != null -> sundayText
                                else -> dark
                            }).apply {
                            gravity = Gravity.CENTER
                            if (inMonth && d in busyDays) setTypeface(typeface, Typeface.BOLD)
                            if (inMonth && d == today) background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL; setColor(todayCircle)
                            }
                            if (inMonth) {
                                isClickable = true
                                contentDescription = "${d.monthValue}月${d.dayOfMonth}日"
                                setOnClickListener {
                                    selectedDate = d
                                    displayedMonth = YearMonth.from(d)
                                    showHome(ScreenAnim.ENTER)
                                }
                            }
                        }
                        weekRow.addView(cell, LinearLayout.LayoutParams(0, dp(15), 1f))
                        cellDay = cellDay.plusDays(1)
                    }
                    mini.addView(weekRow)
                }
                rowLayout.addView(mini, LinearLayout.LayoutParams(0, -2, 1f))
            }
            body.addView(rowLayout)
        }
        val backBtn = plainButton("戻る", 15f, grayText) { goBack() }
        backBtn.gravity = Gravity.CENTER
        column.addView(backBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(dp(16), dp(4), dp(16), dp(12)) })
    }

    // ---------- Trash (BASIC2-14) ----------

    /** Deleted events kept for 30 days; restore or empty from here. */
    fun showTrash(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Trash)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val trashScroll = ScrollView(this).apply { addView(column) }
        root.addView(trashScroll, FrameLayout.LayoutParams(-1, -1))
        val trashHeading = text("ゴミ箱", 24f, dark, true)
        column.addView(trashHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(trashHeading)
        column.addView(text("削除した予定を30日間ためておく場所です。過ぎたものは自動で消えます。",
            13f, grayText).apply { setPadding(0, dp(6), 0, 0) })
        val entries = trashBin.entries()
        if (entries.isEmpty()) {
            column.addView(text("ゴミ箱は空です", 15f, grayText).apply { setPadding(0, dp(16), 0, 0) })
        }
        for (entry in entries) {
            val e = entry.event
            val deletedDate = java.time.Instant.ofEpochMilli(entry.deletedAtMillis)
                .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = flat(surface, 12)
                setPadding(dp(14), dp(10), dp(8), dp(10))
            }
            val label = text(
                "${e.title}（${e.date.monthValue}/${e.date.dayOfMonth}）\n${deletedDate.monthValue}/${deletedDate.dayOfMonth}に削除",
                14f, dark
            ).apply { layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            card.addView(label)
            card.addView(plainButton("完全に消す", 13f, danger) {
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
            })
            card.addView(flatButton("復元", chipBg, dark, 999) {
                core.restore(e)
                trashBin.remove(e.id)
                notifyIfSaveFailed()
                refreshWidgets()
                ReminderScheduler.reschedule(this@MainActivity, core)
                Toast.makeText(this@MainActivity, "復元しました", Toast.LENGTH_SHORT).show()
                showTrash()
            })
            column.addView(card, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, 0) })
        }
        if (entries.isNotEmpty()) {
            val clearBtn = flatButton("ゴミ箱を空にする", surface, danger, 12) {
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
            }
            clearBtn.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            clearBtn.setPadding(dp(14), 0, 0, 0)
            column.addView(clearBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(14), 0, 0) })
        }
        val backBtn = flatButton("戻る", surface, dark, 12) { goBack() }
        column.addView(backBtn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })
    }

    // ---------- Search (BASIC-08) ----------

    private fun showSearch(anim: ScreenAnim = ScreenAnim.NONE) {
        onHome = false
        enterScreen(ScreenState.Search)
        val root = rootFrame(groupedBg, anim)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.addView(column, FrameLayout.LayoutParams(-1, -1))
        val searchHeading = text("予定を検索", 24f, dark, true)
        column.addView(searchHeading)
        if (anim == ScreenAnim.ENTER || anim == ScreenAnim.BACK) focusForScreenReader(searchHeading)
        val input = EditText(this).apply {
            hint = "名前・場所・メモで探す"
            textSize = 16f
            setTextColor(dark)
            setHintTextColor(grayText)
            background = flat(surface, 999)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        column.addView(input, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(12), 0, 0) })
        // Filters (GAP-16): whose events, and which direction in
        // time. Chips only — the text field stays the main actor.
        var ownerFilter: Set<Owner>? = null
        var periodMode = 0 // 0 = ±6 months, 1 = future only, 2 = past only
        val ownerFilterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val ownerFilterButtons = mutableListOf<Pair<Button, Set<Owner>?>>()
        fun paintOwnerFilter() {
            ownerFilterButtons.forEach { (b, v) ->
                val selected = v == ownerFilter
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
        }
        addCrowdRow(ownerFilterRow, listOf<Pair<String, Set<Owner>?>>(
            "すべて" to null,
            "自分" to setOf(Owner.SELF),
            "2人" to setOf(Owner.COUPLE),
            "その他" to setOf(Owner.OTHER)
        ).map { (label, v) ->
            crowdChip(label) { ownerFilter = v; paintOwnerFilter() }.also { ownerFilterButtons.add(it to v) }
        })
        paintOwnerFilter()
        column.addView(ownerFilterRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(10), 0, 0) })
        val periodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val periodButtons = mutableListOf<Pair<Button, Int>>()
        fun paintPeriod() {
            periodButtons.forEach { (b, v) ->
                val selected = v == periodMode
                b.background = flat(if (selected) dark else chipBg, 999)
                b.setTextColor(if (selected) onAccent else dark)
            }
        }
        addCrowdRow(periodRow, listOf(0 to "前後6か月", 1 to "今後だけ", 2 to "過去だけ").map { (v, label) ->
            crowdChip(label) { periodMode = v; paintPeriod() }.also { periodButtons.add(it to v) }
        })
        paintPeriod()
        column.addView(periodRow, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
        val resultsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(resultsBox) }
        column.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { setMargins(0, dp(10), 0, 0) })
        fun runSearch() {
            resultsBox.removeAllViews()
            val q = input.text.toString()
            if (q.isBlank()) {
                resultsBox.addView(text("探す言葉を入れてください", 14f, grayText).apply {
                    setPadding(0, dp(8), 0, 0)
                })
                return
            }
            // Occurrence-level search (BASIC2-18): a recurring event is
            // found by its occurrences inside the window, and tapping
            // a result opens the detail on that occurrence's date.
            // The window and the owner set are the GAP-16 filters.
            val today = LocalDate.now(wallClock)
            val (from, to) = when (periodMode) {
                1 -> today to today.plusMonths(12)
                2 -> today.minusMonths(12) to today
                3 -> today.minusYears(5) to today.plusYears(5)
                else -> today.minusMonths(6) to today.plusMonths(6)
            }
            val results = core.searchOccurrences(q, from, to, ownerFilter)
            if (results.isEmpty()) {
                val scopeLabel = when (periodMode) { 1 -> "今後12か月"; 2 -> "過去12か月"; 3 -> "前後5年"; else -> "前後6か月" }
                resultsBox.addView(text("見つからなかった（$scopeLabel を探しました）", 14f, grayText).apply { setPadding(0, dp(8), 0, 0) })
                if (periodMode != 3) resultsBox.addView(plainButton("前後5年で探す", 14f, dark) {
                    periodMode = 3; paintPeriod(); runSearch()
                }.apply { setPadding(0, dp(8), 0, 0) })
                return
            }
            for (e in results) {
                // Recipe form (YOHAKU-19): owner dot + bold title on
                // top, date/time and place in secondary underneath.
                val dowLabel = listOf("月", "火", "水", "木", "金", "土", "日")[e.date.dayOfWeek.value - 1]
                val timeLabel = if (e.isAllDay) "終日" else formatMinutes(e.startMinutes ?: 0)
                val item = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = flat(surface, 12)
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    isClickable = true
                    contentDescription = "${e.title}、${e.date.monthValue}月${e.date.dayOfMonth}日 $timeLabel"
                    setOnClickListener { showDetail(e.id, e.date, ScreenAnim.ENTER) }
                }
                val dot = View(this@MainActivity).apply {
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(eventColor(e)) }
                }
                item.addView(dot, LinearLayout.LayoutParams(dp(5), dp(5)).apply { setMargins(0, 0, dp(10), 0) })
                val texts = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
                texts.addView(text(e.title, 15f, dark, true))
                val subParts = mutableListOf("${e.date.year}年${e.date.monthValue}月${e.date.dayOfMonth}日（$dowLabel） $timeLabel")
                if (e.location.isNotEmpty()) subParts.add(e.location)
                texts.addView(text(subParts.joinToString(" ・ "), 12f, grayText).apply {
                    setPadding(0, dp(2), 0, 0)
                })
                item.addView(texts)
                resultsBox.addView(item, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, 0, 0, dp(6)) })
            }
        }
        val searchBtn = flatButton("検索する", dark, onAccent, 999) { runSearch() }
        column.addView(searchBtn, LinearLayout.LayoutParams(-1, dp(50)).apply { setMargins(0, dp(10), 0, 0) })
        val backBtn = flatButton("戻る", surface, dark, 12) { goBack() }
        column.addView(backBtn, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, dp(8), 0, 0) })
        // Keyboard up front, same as the editor (TRANS-09).
        input.requestFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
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
        yearRow.addView(plainButton("‹", 24f, dark) { year--; paintMonths() }.apply { contentDescription = "前の年" })
        yearRow.addView(yearLabel)
        yearRow.addView(plainButton("›", 24f, dark) { year++; paintMonths() }.apply { contentDescription = "次の年" })
        box.addView(yearRow)
        box.addView(monthsBox)
        // The week view's doorway lives here now (YOHAKU-06): the
        // header keeps only its three circle buttons.
        val weekJumpBtn = flatButton("週表示", chipBg, dark, 999) {
            dialog.dismiss()
            showWeek(selectedDate, ScreenAnim.ENTER)
        }
        box.addView(weekJumpBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(10), 0, 0) })
        // The agenda (list) and year views join the same doorway
        // (GAP-01/02): display switching stays in one place.
        val agendaJumpBtn = flatButton("リスト表示", chipBg, dark, 999) {
            dialog.dismiss()
            showAgenda(selectedDate, ScreenAnim.ENTER)
        }
        box.addView(agendaJumpBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(8), 0, 0) })
        val yearJumpBtn = flatButton("年表示", chipBg, dark, 999) {
            dialog.dismiss()
            showYear(displayedMonth.year, ScreenAnim.ENTER)
        }
        box.addView(yearJumpBtn, LinearLayout.LayoutParams(-1, dp(48)).apply { setMargins(0, dp(8), 0, 0) })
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

        /** Font size (dp) of the owner dot drawn as a "●" span inside
         * cell event names (v0.11.0); its advance is measured with the
         * same value in buildGrid. */
        const val CELL_DOT_DP = 6f
        const val EXTRA_OPEN_ADD = "open_add"
        const val EXTRA_FOCUS_DATE = "focus_date"
        const val ORIGIN_ICAL = "icalurl"
        private const val REQ_EXPORT = 101
        private const val REQ_IMPORT = 102
        private const val REQ_BACKUP_EXPORT = 103
        private const val REQ_BACKUP_IMPORT = 104
    }
}
