package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/**
 * Navigation / undo-window / restore tests (v0.10.0, TRANS-01/02/03).
 * Pure logic: the back-stack transition table, the undo window being
 * anchored to the deletion time, and the save/restore mapping.
 */
class NavTest {

    private val today: LocalDate = LocalDate.of(2026, 12, 7)

    // ----- TRANS-01: the back-stack transition table -----

    @Test fun backWalksHomeDetailEditorInReverse() {
        val s = ScreenStack()
        assertEquals(ScreenState.Home, s.current)
        s.forward(ScreenState.Detail("e1", today))
        s.forward(ScreenState.Editor("e1", today))
        assertEquals(2, s.depth)
        // Editor opened from detail returns to detail, then home.
        assertEquals(ScreenState.Detail("e1", today), s.back())
        assertEquals(ScreenState.Home, s.back())
        // At the root there is nowhere to go: the caller finishes.
        assertNull(s.back())
    }

    @Test fun backFromTrashReturnsToSettings() {
        val s = ScreenStack()
        s.forward(ScreenState.Settings)
        s.forward(ScreenState.Trash)
        assertEquals(ScreenState.Settings, s.back())
        assertEquals(ScreenState.Home, s.back())
        assertNull(s.back())
    }

    @Test fun backFromSearchDetailReturnsToSearch() {
        val s = ScreenStack()
        s.forward(ScreenState.Search)
        s.forward(ScreenState.Detail("e9", today))
        assertEquals(ScreenState.Search, s.back())
    }

    @Test fun replaceDoesNotGrowTheStack() {
        // Week paging and same-screen rebuilds replace in place.
        val s = ScreenStack()
        s.forward(ScreenState.Week(today))
        s.replace(ScreenState.Week(today.plusDays(7)))
        s.replace(ScreenState.Week(today.plusDays(14)))
        assertEquals(1, s.depth)
        assertEquals(ScreenState.Week(today.plusDays(14)), s.current)
        assertEquals(ScreenState.Home, s.back())
    }

    @Test fun forwardToCurrentScreenIsANoOp() {
        val s = ScreenStack()
        s.forward(ScreenState.Settings)
        s.forward(ScreenState.Settings) // settings toggles re-show settings
        assertEquals(1, s.depth)
    }

    @Test fun resetClearsEverything() {
        val s = ScreenStack()
        s.forward(ScreenState.Detail("e1", today))
        s.forward(ScreenState.Editor("e1", today))
        s.reset()
        assertEquals(ScreenState.Home, s.current)
        assertEquals(0, s.depth)
        assertNull(s.back())
    }

    // ----- TRANS-02: the undo window is anchored to the deletion -----

    @Test fun undoWindowIsMeasuredFromDeletionTime() {
        val deletedAt = 1_000_000L
        assertEquals(30_000L, UndoWindow.remainingMillis(deletedAt, deletedAt))
        assertEquals(20_000L, UndoWindow.remainingMillis(deletedAt, deletedAt + 10_000L))
        assertEquals(0L, UndoWindow.remainingMillis(deletedAt, deletedAt + 30_000L))
        assertEquals(0L, UndoWindow.remainingMillis(deletedAt, deletedAt + 45_000L))
        assertTrue(UndoWindow.isExpired(deletedAt, deletedAt + 30_000L))
    }

    @Test fun undoWindowDoesNotExtendWhenRecomputed() {
        // Rebuilding home re-derives the remaining time from the same
        // deletion stamp: the expiry instant never moves.
        val deletedAt = 500_000L
        val expiryFromFirstBuild = deletedAt + 5_000L +
            UndoWindow.remainingMillis(deletedAt, deletedAt + 5_000L)
        val expiryFromSecondBuild = deletedAt + 25_000L +
            UndoWindow.remainingMillis(deletedAt, deletedAt + 25_000L)
        assertEquals(deletedAt + UndoWindow.WINDOW_MS, expiryFromFirstBuild)
        assertEquals(expiryFromFirstBuild, expiryFromSecondBuild)
    }

    // ----- TRANS-03: save/restore mapping round-trips -----

    private fun roundTrip(
        screen: ScreenState,
        draft: EditorDraft? = null
    ): RestoredUiState {
        val month = YearMonth.of(2026, 12)
        val encoded = ScreenStateCodec.encode(screen, month, today, draft)
        val restored = ScreenStateCodec.decode(encoded)
        assertTrue("decode must succeed for $screen", restored != null)
        assertEquals(month, restored!!.month)
        assertEquals(today, restored.selectedDate)
        return restored
    }

    @Test fun codecRoundTripsEveryScreen() {
        assertEquals(ScreenState.Home, roundTrip(ScreenState.Home).screen)
        assertEquals(
            ScreenState.Detail("ev-42", today.minusDays(2)),
            roundTrip(ScreenState.Detail("ev-42", today.minusDays(2))).screen
        )
        assertEquals(
            ScreenState.Detail("ev-42", null),
            roundTrip(ScreenState.Detail("ev-42", null)).screen
        )
        assertEquals(
            ScreenState.Editor("ev-42", today),
            roundTrip(ScreenState.Editor("ev-42", today)).screen
        )
        assertEquals(
            ScreenState.Editor(null, today),
            roundTrip(ScreenState.Editor(null, today)).screen
        )
        assertEquals(ScreenState.Settings, roundTrip(ScreenState.Settings).screen)
        assertEquals(ScreenState.Search, roundTrip(ScreenState.Search).screen)
        assertEquals(
            ScreenState.Week(today.minusDays(3)),
            roundTrip(ScreenState.Week(today.minusDays(3))).screen
        )
        assertEquals(ScreenState.Trash, roundTrip(ScreenState.Trash).screen)
    }

    @Test fun codecRoundTripsEditorDraft() {
        val draft = EditorDraft(
            title = "書きかけの予定",
            date = today.plusDays(1),
            endDate = today.plusDays(2),
            startMinutes = 13 * 60 + 30,
            endMinutes = 14 * 60,
            owner = Owner.COUPLE,
            location = "駅前",
            memo = "メモ下書き"
        )
        val restored = roundTrip(ScreenState.Editor(null, today), draft)
        assertEquals(draft, restored.draft)
    }

    @Test fun codecRoundTripsAllDayDraft() {
        // Null start/end (all day) must survive as null, not as 0.
        val draft = EditorDraft("終日の下書き", today, today, null, null, Owner.SELF, "", "")
        val restored = roundTrip(ScreenState.Editor("ev-1", today), draft)
        assertEquals(draft, restored.draft)
        assertNull(restored.draft!!.startMinutes)
        assertNull(restored.draft!!.endMinutes)
    }

    // ----- v0.12.0: agenda / year / occurrence-editor states -----

    @Test fun codecRoundTripsAgendaAndYear() {
        assertEquals(
            ScreenState.Agenda(today.plusDays(3)),
            roundTrip(ScreenState.Agenda(today.plusDays(3))).screen
        )
        assertEquals(
            ScreenState.Year(2027),
            roundTrip(ScreenState.Year(2027)).screen
        )
    }

    @Test fun codecRoundTripsOccurrenceEditor() {
        // The "this occurrence only" editor restores with its
        // detachment date intact (GAP-09).
        val state = ScreenState.Editor("ev-7", today, today.plusDays(7))
        assertEquals(state, roundTrip(state).screen)
    }

    @Test fun codecRoundTripsDraftWithUrlColorAndCalendar() {
        val draft = EditorDraft(
            title = "下書き",
            date = today,
            endDate = today,
            startMinutes = 9 * 60,
            endMinutes = 10 * 60,
            owner = Owner.SELF,
            location = "",
            memo = "",
            url = "https://example.com",
            colorKey = "teal",
            calendarId = "cal-1"
        )
        val restored = roundTrip(ScreenState.Editor(null, today), draft)
        assertEquals(draft, restored.draft)
    }

    @Test fun codecRejectsMissingOrCorruptState() {
        assertNull(ScreenStateCodec.decode(emptyMap()))
        assertNull(
            ScreenStateCodec.decode(
                mapOf("nav_screen" to "detail", "nav_month" to "2026-12", "nav_selected" to "20700")
            )
        ) // detail without an id
        assertNull(
            ScreenStateCodec.decode(
                mapOf("nav_screen" to "home", "nav_month" to "not-a-month", "nav_selected" to "20700")
            )
        )
    }
}
