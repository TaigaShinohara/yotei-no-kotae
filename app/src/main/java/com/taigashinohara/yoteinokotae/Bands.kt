package com.taigashinohara.yoteinokotae

import java.time.LocalDate

/**
 * Name bands (v0.15.0, docs/DESIGN_YOHAKU.md): an event in a month
 * cell is its name on a pale strip of its colour, and an event that
 * runs over several days is one strip across those days instead of
 * the same name repeated in every cell.
 */
object BandLogic {
    /** Names shown per day; the rest is "+N" (concept v4 cell rule). */
    const val MAX_PER_DAY = 2

    /**
     * One multi-day strip inside one week. Columns are 0..6 from the
     * week's first day. [opens] / [closes] say whether the event really
     * starts / ends inside this week, so a strip that carries on into
     * the next week is not drawn with a rounded end.
     */
    data class Band(
        val event: CalEvent,
        val startCol: Int,
        val endCol: Int,
        val lane: Int,
        val opens: Boolean,
        val closes: Boolean,
    )

    /**
     * Lays the week's multi-day events into at most [maxLanes] lanes,
     * earliest (then longest) first. An event that finds no free lane
     * is left out; its days count it in their "+N".
     */
    fun weekBands(
        weekStart: LocalDate,
        byDay: Map<LocalDate, List<CalEvent>>,
        maxLanes: Int = MAX_PER_DAY,
    ): List<Band> {
        val weekEnd = weekStart.plusDays(6)
        val events = (0L..6L).flatMap { byDay[weekStart.plusDays(it)].orEmpty() }
            .filter { it.isMultiDay }
            .distinctBy { it.id to it.date }
            .sortedWith(
                compareBy<CalEvent> { maxOf(it.date, weekStart) }
                    .thenByDescending { minOf(it.endDate, weekEnd) }
                    .thenBy { it.title }
            )
        val lastColInLane = IntArray(maxLanes) { -1 }
        val out = mutableListOf<Band>()
        for (e in events) {
            val from = (maxOf(e.date, weekStart).toEpochDay() - weekStart.toEpochDay()).toInt()
            val to = (minOf(e.endDate, weekEnd).toEpochDay() - weekStart.toEpochDay()).toInt()
            val lane = lastColInLane.indexOfFirst { it < from }
            if (lane < 0) continue
            lastColInLane[lane] = to
            out.add(Band(e, from, to, lane, !e.date.isBefore(weekStart), !e.endDate.isAfter(weekEnd)))
        }
        return out
    }
}

/** The pale strip colour behind a name, derived from the event's own
 * colour so custom colours follow the same rule in both themes. */
object BandColor {
    private const val LIGHT_MIX = 0.20f
    private const val DARK_MIX = 0.30f

    fun of(eventColor: Int, night: Boolean): Int {
        val base = if (night) YohakuDark.Ground else YohakuLight.Surface
        val mix = if (night) DARK_MIX else LIGHT_MIX
        fun channel(shift: Int): Int {
            val c = (eventColor shr shift) and 0xFF
            val b = (base shr shift) and 0xFF
            return Math.round(c * mix + b * (1 - mix))
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
