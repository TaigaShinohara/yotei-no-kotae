package com.taigashinohara.yoteinokotae

import java.time.LocalDate
import java.time.YearMonth

/**
 * Navigation and transient-state logic (v0.10.0, docs/
 * REVIEW_TRANSITIONS_v1.md TRANS-01/02/03). Pure JVM logic — no
 * Android types — so the back-stack transition table, the undo
 * window, and the save/restore mapping are all unit-testable.
 */

/** One screen of the app, with the parameters needed to rebuild it. */
sealed interface ScreenState {
    data object Home : ScreenState
    data class Detail(val eventId: String, val focusDate: LocalDate?) : ScreenState
    /**
     * [occurrenceDate] is set only for the "edit this occurrence
     * only" form (GAP-09): [eventId] is then the series' id and the
     * date is the occurrence being detached, in the series' own zone.
     */
    data class Editor(
        val eventId: String?,
        val initialDate: LocalDate,
        val occurrenceDate: LocalDate? = null,
    ) : ScreenState
    data object Settings : ScreenState
    data object Search : ScreenState
    data class Week(val anchor: LocalDate) : ScreenState
    data class Agenda(val anchor: LocalDate) : ScreenState
    data class Year(val year: Int) : ScreenState
    data object Trash : ScreenState
    /** The first-run flow, with its page and answers so far. */
    data class Onboarding(val state: OnboardingState) : ScreenState
}

/**
 * The back stack (TRANS-01). Home is the root: [reset] lands there
 * and clears everything. [forward] remembers the screen we came
 * from; [replace] swaps the current screen without remembering
 * (same-screen rebuilds, week paging); [back] pops to the previous
 * screen, or returns null at the root (the caller finishes).
 */
class ScreenStack {
    var current: ScreenState = ScreenState.Home
        private set
    private val stack = ArrayDeque<ScreenState>()
    val depth: Int get() = stack.size

    fun forward(to: ScreenState) {
        if (to != current) {
            stack.addLast(current)
            current = to
        }
    }

    fun replace(to: ScreenState) {
        current = to
    }

    fun reset(to: ScreenState = ScreenState.Home) {
        stack.clear()
        current = to
    }

    /** Pop to the previous screen; null when already at the root. */
    fun back(): ScreenState? {
        val prev = stack.removeLastOrNull() ?: return null
        current = prev
        return prev
    }
}

/**
 * The undo bar's window (TRANS-02): measured from the moment of the
 * deletion, never from when a screen happened to be (re)built, so
 * re-entering home cannot extend it. Expiry only finalizes the undo
 * stack — it must never navigate (the Activity's expiry action is
 * bound to the bar's own dismissal only).
 */
object UndoWindow {
    const val WINDOW_MS = 30_000L

    fun remainingMillis(deletedAtMillis: Long, nowMillis: Long, windowMs: Long = WINDOW_MS): Long =
        (deletedAtMillis + windowMs - nowMillis).coerceAtLeast(0L)

    fun isExpired(deletedAtMillis: Long, nowMillis: Long, windowMs: Long = WINDOW_MS): Boolean =
        remainingMillis(deletedAtMillis, nowMillis, windowMs) == 0L
}

/**
 * One undoable deletion: the event plus when it was deleted.
 * [isOccurrence] marks a "この回だけ削除": [event] is then the series as it
 * was before the exception was added, and undo writes it back whole.
 */
data class UndoEntry(
    val event: CalEvent,
    val deletedAtMillis: Long,
    val isOccurrence: Boolean = false,
)

/**
 * The editor's main input fields, snapshotted so a configuration
 * change (dark-mode repaint) or a process-death restore can rebuild
 * the form without losing what was typed (TRANS-03).
 */
data class EditorDraft(
    val title: String,
    val date: LocalDate,
    val endDate: LocalDate,
    val startMinutes: Int?,
    val endMinutes: Int?,
    val owner: Owner,
    val location: String,
    val memo: String,
    /** GAP-04/05/11 fields; defaulted so older saves still decode. */
    val url: String = "",
    val colorKey: String? = null,
    val calendarId: String? = null
)

/** What a process-death restore needs to rebuild the UI (TRANS-03). */
data class RestoredUiState(
    val screen: ScreenState,
    val month: YearMonth,
    val selectedDate: LocalDate,
    val draft: EditorDraft?
)

/**
 * Screen/month/selection/draft ⇄ a flat string map (TRANS-03). The
 * Activity converts its Bundle through this codec, which keeps the
 * mapping itself pure and testable. All keys carry the "nav_" prefix
 * so they can share a Bundle with other state safely.
 */
object ScreenStateCodec {
    private const val K_SCREEN = "nav_screen"
    private const val K_DETAIL_ID = "nav_detail_id"
    private const val K_DETAIL_FOCUS = "nav_detail_focus"
    private const val K_EDITOR_ID = "nav_editor_id"
    private const val K_EDITOR_INITIAL = "nav_editor_initial"
    private const val K_EDITOR_OCC = "nav_editor_occ"
    private const val K_WEEK_ANCHOR = "nav_week_anchor"
    private const val K_AGENDA_ANCHOR = "nav_agenda_anchor"
    private const val K_YEAR = "nav_year"
    private const val K_ONB_PAGE = "nav_onb_page"
    private const val K_ONB_CHOICE = "nav_onb_choice"
    private const val K_ONB_DAY = "nav_onb_day"
    private const val K_MONTH = "nav_month"
    private const val K_SELECTED = "nav_selected"
    private const val K_DRAFT_TITLE = "nav_draft_title"
    private const val K_DRAFT_DATE = "nav_draft_date"
    private const val K_DRAFT_END_DATE = "nav_draft_end_date"
    private const val K_DRAFT_START = "nav_draft_start"
    private const val K_DRAFT_END = "nav_draft_end"
    private const val K_DRAFT_OWNER = "nav_draft_owner"
    private const val K_DRAFT_LOCATION = "nav_draft_location"
    private const val K_DRAFT_MEMO = "nav_draft_memo"
    private const val K_DRAFT_URL = "nav_draft_url"
    private const val K_DRAFT_COLOR = "nav_draft_color"
    private const val K_DRAFT_CAL = "nav_draft_cal"

    fun encode(
        screen: ScreenState,
        month: YearMonth,
        selectedDate: LocalDate,
        draft: EditorDraft?
    ): Map<String, String> {
        val m = mutableMapOf<String, String>()
        m[K_MONTH] = month.toString()
        m[K_SELECTED] = selectedDate.toEpochDay().toString()
        when (screen) {
            ScreenState.Home -> m[K_SCREEN] = "home"
            is ScreenState.Detail -> {
                m[K_SCREEN] = "detail"
                m[K_DETAIL_ID] = screen.eventId
                m[K_DETAIL_FOCUS] = screen.focusDate?.toEpochDay()?.toString() ?: ""
            }
            is ScreenState.Editor -> {
                m[K_SCREEN] = "editor"
                m[K_EDITOR_ID] = screen.eventId ?: ""
                m[K_EDITOR_INITIAL] = screen.initialDate.toEpochDay().toString()
                m[K_EDITOR_OCC] = screen.occurrenceDate?.toEpochDay()?.toString() ?: ""
            }
            ScreenState.Settings -> m[K_SCREEN] = "settings"
            ScreenState.Search -> m[K_SCREEN] = "search"
            is ScreenState.Week -> {
                m[K_SCREEN] = "week"
                m[K_WEEK_ANCHOR] = screen.anchor.toEpochDay().toString()
            }
            is ScreenState.Agenda -> {
                m[K_SCREEN] = "agenda"
                m[K_AGENDA_ANCHOR] = screen.anchor.toEpochDay().toString()
            }
            is ScreenState.Year -> {
                m[K_SCREEN] = "year"
                m[K_YEAR] = screen.year.toString()
            }
            ScreenState.Trash -> m[K_SCREEN] = "trash"
            is ScreenState.Onboarding -> {
                m[K_SCREEN] = "onboarding"
                m[K_ONB_PAGE] = screen.state.page.name
                m[K_ONB_CHOICE] = screen.state.choice?.name ?: ""
                m[K_ONB_DAY] = screen.state.pickedDay?.toEpochDay()?.toString() ?: ""
            }
        }
        if (draft != null) {
            m[K_DRAFT_TITLE] = draft.title
            m[K_DRAFT_DATE] = draft.date.toEpochDay().toString()
            m[K_DRAFT_END_DATE] = draft.endDate.toEpochDay().toString()
            m[K_DRAFT_START] = draft.startMinutes?.toString() ?: ""
            m[K_DRAFT_END] = draft.endMinutes?.toString() ?: ""
            m[K_DRAFT_OWNER] = draft.owner.name
            m[K_DRAFT_LOCATION] = draft.location
            m[K_DRAFT_MEMO] = draft.memo
            m[K_DRAFT_URL] = draft.url
            m[K_DRAFT_COLOR] = draft.colorKey ?: ""
            m[K_DRAFT_CAL] = draft.calendarId ?: ""
        }
        return m
    }

    /** Null when the map carries no (or a corrupt) saved screen. */
    fun decode(map: Map<String, String>): RestoredUiState? {
        val kind = map[K_SCREEN] ?: return null
        val month = runCatching { YearMonth.parse(map[K_MONTH]) }.getOrNull() ?: return null
        val selected = map[K_SELECTED]?.toLongOrNull()?.let { LocalDate.ofEpochDay(it) }
            ?: return null
        fun epoch(key: String): LocalDate? =
            map[key]?.takeIf { it.isNotEmpty() }?.toLongOrNull()?.let { LocalDate.ofEpochDay(it) }
        val screen: ScreenState = when (kind) {
            "home" -> ScreenState.Home
            "detail" -> {
                val id = map[K_DETAIL_ID]?.takeIf { it.isNotEmpty() } ?: return null
                ScreenState.Detail(id, epoch(K_DETAIL_FOCUS))
            }
            "editor" -> ScreenState.Editor(
                map[K_EDITOR_ID]?.takeIf { it.isNotEmpty() },
                epoch(K_EDITOR_INITIAL) ?: return null,
                epoch(K_EDITOR_OCC)
            )
            "settings" -> ScreenState.Settings
            "search" -> ScreenState.Search
            "week" -> ScreenState.Week(epoch(K_WEEK_ANCHOR) ?: return null)
            "agenda" -> ScreenState.Agenda(epoch(K_AGENDA_ANCHOR) ?: return null)
            "year" -> ScreenState.Year(map[K_YEAR]?.toIntOrNull() ?: return null)
            "trash" -> ScreenState.Trash
            "onboarding" -> ScreenState.Onboarding(
                OnboardingState(
                    OnboardingPage.entries.firstOrNull { it.name == map[K_ONB_PAGE] } ?: return null,
                    OnboardingChoice.of(map[K_ONB_CHOICE]),
                    epoch(K_ONB_DAY)
                )
            )
            else -> return null
        }
        val draft = if (screen is ScreenState.Editor && map.containsKey(K_DRAFT_DATE)) {
            val dDate = epoch(K_DRAFT_DATE)
            val dEnd = epoch(K_DRAFT_END_DATE)
            val dOwner = runCatching { Owner.valueOf(map[K_DRAFT_OWNER] ?: "") }.getOrNull()
            if (dDate == null || dEnd == null || dOwner == null) null
            else EditorDraft(
                title = map[K_DRAFT_TITLE] ?: "",
                date = dDate,
                endDate = dEnd,
                startMinutes = map[K_DRAFT_START]?.takeIf { it.isNotEmpty() }?.toIntOrNull(),
                endMinutes = map[K_DRAFT_END]?.takeIf { it.isNotEmpty() }?.toIntOrNull(),
                owner = dOwner,
                location = map[K_DRAFT_LOCATION] ?: "",
                memo = map[K_DRAFT_MEMO] ?: "",
                url = map[K_DRAFT_URL] ?: "",
                colorKey = map[K_DRAFT_COLOR]?.takeIf { it.isNotEmpty() },
                calendarId = map[K_DRAFT_CAL]?.takeIf { it.isNotEmpty() }
            )
        } else null
        return RestoredUiState(screen, month, selected, draft)
    }
}
