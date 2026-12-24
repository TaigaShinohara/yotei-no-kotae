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

/**
 * The events that find no room for a name: one thin line each, stacked
 * under the names in the event's own colour, so a day with seven events
 * looks heavier than a day with three before anything is read.
 */
object RestLines {
    const val LINE_DP = 2
    const val GAP_DP = 1
    /** Fewer than this and three events look like seven: a long name
     * then keeps to one line to make room. */
    const val ENOUGH = 3

    /** How many of [rest] lines fit in [space] pixels. */
    fun fit(space: Int, rest: Int, line: Int, gap: Int): Int =
        ((space + gap) / (line + gap)).coerceIn(0, maxOf(rest, 0))
}

/** The pale strip colour behind a name, derived from the event's own
 * colour so custom colours follow the same rule in both themes. */
object BandColor {
    private const val LIGHT_MIX = 0.20f
    private const val DARK_MIX = 0.30f
    private const val LINE_MIX = 0.60f

    fun of(eventColor: Int, night: Boolean): Int = blend(eventColor, night, if (night) DARK_MIX else LIGHT_MIX)

    /** A [RestLines] line: clear enough to count, quieter than a name. */
    fun line(eventColor: Int, night: Boolean): Int = blend(eventColor, night, LINE_MIX)

    private fun blend(eventColor: Int, night: Boolean, mix: Float): Int {
        val base = if (night) YohakuDark.Ground else YohakuLight.Surface
        fun channel(shift: Int): Int {
            val c = (eventColor shr shift) and 0xFF
            val b = (base shr shift) and 0xFF
            return Math.round(c * mix + b * (1 - mix))
        }
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
}
