package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Natural-language quick add (GAP-17): the modest reader's rules. */
class QuickAddTest {
    // 2026-12-10 is a Thursday.
    private val today: LocalDate = LocalDate.of(2026, 12, 10)

    @Test fun tomorrowWithTime() {
        val p = QuickParse.parse("明日 15時 会議", today)
        assertEquals(LocalDate.of(2026, 12, 11), p.date)
        assertEquals(15 * 60, p.startMinutes)
        assertNull(p.endMinutes)
        assertEquals("会議", p.title)
    }

    @Test fun slashDateWithColonTime() {
        val p = QuickParse.parse("12/25 18:30 飲み会", today)
        assertEquals(LocalDate.of(2026, 12, 25), p.date)
        assertEquals(18 * 60 + 30, p.startMinutes)
        assertEquals("飲み会", p.title)
    }

    @Test fun monthDayKanjiDate() {
        val p = QuickParse.parse("1月5日 10時 初詣", today)
        // Already past in 2026 terms? No: Jan 5 is before Dec 10, so
        // the reader rolls it to next year.
        assertEquals(LocalDate.of(2027, 1, 5), p.date)
        assertEquals(10 * 60, p.startMinutes)
        assertEquals("初詣", p.title)
    }

    @Test fun nextWeekWeekdayWithRange() {
        val p = QuickParse.parse("来週月曜 10時から11時 打ち合わせ", today)
        assertEquals(LocalDate.of(2026, 12, 14), p.date) // next week's Monday
        assertEquals(10 * 60, p.startMinutes)
        assertEquals(11 * 60, p.endMinutes)
        assertEquals("打ち合わせ", p.title)
    }

    @Test fun plainWeekdayMeansTheComingOne() {
        val p = QuickParse.parse("金曜 19時 飲み会", today)
        assertEquals(LocalDate.of(2026, 12, 11), p.date) // tomorrow, Friday
        assertEquals(19 * 60, p.startMinutes)
        assertEquals("飲み会", p.title)
    }

    @Test fun allDayLine() {
        val p = QuickParse.parse("終日 実家に帰省", today)
        assertEquals(today, p.date)
        assertNull(p.startMinutes)
        assertEquals("実家に帰省", p.title)
    }

    @Test fun halfHourAndDuration() {
        val p = QuickParse.parse("15時半 ランチ", today)
        assertEquals(15 * 60 + 30, p.startMinutes)
        assertEquals("ランチ", p.title)
        val q = QuickParse.parse("明日 9時 2時間 作業", today)
        assertEquals(9 * 60, q.startMinutes)
        assertEquals(11 * 60, q.endMinutes)
        assertEquals("作業", q.title)
    }

    @Test fun afternoonPrefix() {
        val p = QuickParse.parse("午後3時 面談", today)
        assertEquals(15 * 60, p.startMinutes)
        assertEquals("面談", p.title)
    }

    @Test fun bareTitleFallsBackToTodayAllDay() {
        val p = QuickParse.parse("買い物", today)
        assertEquals(today, p.date)
        assertNull(p.startMinutes)
        assertEquals("買い物", p.title)
    }

    @Test fun titleInternalKaraIsPreserved() {
        // 「から」 inside the title is not range glue.
        val p = QuickParse.parse("明日 10時 友達から荷物を受け取る", today)
        assertEquals(10 * 60, p.startMinutes)
        assertEquals("友達から荷物を受け取る", p.title)
    }
}
