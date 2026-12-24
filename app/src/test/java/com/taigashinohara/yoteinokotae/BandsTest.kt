package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Placement and colour of the month's name strips (v0.15.0). */
class BandsTest {
    private val sunday: LocalDate = LocalDate.of(2026, 12, 13)

    private fun trip(id: String, from: Int, to: Int) =
        CalEvent(id, id, sunday.plusDays(from.toLong()), null, null, endDate = sunday.plusDays(to.toLong()))

    private fun map(vararg events: CalEvent): Map<LocalDate, List<CalEvent>> =
        (-7L..13L).map { sunday.plusDays(it) }
            .associateWith { d -> events.filter { !d.isBefore(it.date) && !d.isAfter(it.endDate) } }

    @Test fun oneTripIsOneStrip() {
        val band = BandLogic.weekBands(sunday, map(trip("旅行", 2, 4))).single()
        assertEquals(2 to 4, band.startCol to band.endCol)
        assertTrue(band.opens && band.closes)
    }

    @Test fun aTripOverTheWeekendContinuesInTheNextRow() {
        val byDay = map(trip("旅行", 5, 8))
        val first = BandLogic.weekBands(sunday, byDay).single()
        assertEquals(5 to 6, first.startCol to first.endCol)
        assertTrue(first.opens)
        assertFalse(first.closes)
        val second = BandLogic.weekBands(sunday.plusDays(7), byDay).single()
        assertEquals(0 to 1, second.startCol to second.endCol)
        assertFalse(second.opens)
        assertTrue(second.closes)
    }

    @Test fun overlappingTripsTakeLanesAndTheThirdIsLeftToTheCount() {
        val bands = BandLogic.weekBands(sunday, map(trip("A", 0, 4), trip("B", 1, 2), trip("C", 2, 3), trip("D", 3, 5)))
        assertEquals(listOf("A" to 0, "B" to 1, "D" to 1), bands.map { it.event.id to it.lane })
    }

    @Test fun noLaneMeansNoStrip() {
        assertTrue(BandLogic.weekBands(sunday, map(trip("A", 0, 1)), maxLanes = 0).isEmpty())
    }

    @Test fun oneLineForEachEventWithoutAName() {
        assertEquals(0, RestLines.fit(space = 40, rest = 0, line = 4, gap = 2))
        assertEquals(1, RestLines.fit(space = 40, rest = 1, line = 4, gap = 2))
        assertEquals(5, RestLines.fit(space = 40, rest = 5, line = 4, gap = 2))
        // Only whole lines, and never outside the day.
        assertEquals(3, RestLines.fit(space = 16, rest = 9, line = 4, gap = 2))
        assertEquals(2, RestLines.fit(space = 15, rest = 9, line = 4, gap = 2))
        assertEquals(0, RestLines.fit(space = -5, rest = 9, line = 4, gap = 2))
    }

    @Test fun namesStayReadableOnEveryStrip() {
        for (night in listOf(false, true)) {
            val ink = if (night) YohakuDark.Ink else YohakuLight.Ink
            val owners = if (night) listOf(YohakuDark.DotSelf, YohakuDark.DotPair, YohakuDark.DotOther)
                else listOf(YohakuLight.DotSelf, YohakuLight.DotPair, YohakuLight.DotOther)
            val palette = EventPalette.swatches.map { if (night) it.dark else it.light }
            assertTrue(palette.isNotEmpty())
            for (c in owners + palette) {
                val ratio = contrast(ink, BandColor.of(c, night))
                assertTrue("%08X night=$night: %.2f".format(c, ratio), ratio >= 4.5)
            }
        }
    }

    private fun luminance(c: Int): Double {
        fun ch(shift: Int): Double {
            val v = ((c shr shift) and 0xFF) / 255.0
            return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }
}
