package com.taigashinohara.yoteinokotae

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

enum class Owner { SELF, COUPLE, OTHER }

enum class Repeat { NONE, DAILY, WEEKLY, MONTHLY, YEARLY }

data class CalEvent(
    val id: String,
    val title: String,
    val date: LocalDate,
    /** Minutes from midnight; null = all-day. */
    val startMinutes: Int?,
    val endMinutes: Int?,
    val owner: Owner = Owner.SELF,
    val location: String = "",
    val memo: String = "",
    val idempotencyKey: String? = null,
    /** Last day of the event (same as [date] for single-day events). */
    val endDate: LocalDate = date,
    val repeat: Repeat = Repeat.NONE,
    val repeatInterval: Int = 1,
    val repeatUntil: LocalDate? = null,
    val repeatCount: Int? = null,
    /**
     * Minutes before the start to notify (v0.7.0: a list — an event may
     * carry several reminders, audit BASIC2-05). Empty = no reminders.
     */
    val reminders: List<Int> = emptyList(),
    /** "local" for hand-entered events; anything else marks a read-only import source. */
    val origin: String = "local",
    /**
     * Weekdays (DayOfWeek values, 1=Mon..7=Sun) a WEEKLY recurrence
     * fires on (RRULE BYDAY, BASIC2-01/02). Empty = the start weekday.
     */
    val repeatDays: Set<Int> = emptySet(),
    /**
     * MONTHLY ordinal rule (BYDAY=2MO / -1FR): 1..4, or -1 = last such
     * weekday of the month. Null = repeat on the start day-of-month.
     */
    val repeatWeekOfMonth: Int? = null,
    /**
     * Original time zone of an imported timed event (BASIC2-07). The
     * stored date/times are wall clock in this zone; display surfaces
     * convert through [TzConvert]. Null = floating local wall clock.
     */
    val zoneId: String? = null,
    /**
     * Occurrence start dates (in the event's own zone) suppressed by
     * EXDATE or moved away by a RECURRENCE-ID override (BASIC2-03).
     */
    val excludedDates: Set<LocalDate> = emptySet(),
    /** Attendee display strings from ATTENDEE properties (BASIC2-12). */
    val attendees: List<String> = emptyList(),
    /** Organizer display string from ORGANIZER (BASIC2-12). */
    val organizer: String? = null,
    /**
     * Honest note when an import had to degrade something (e.g. an
     * RRULE this app cannot express was imported as a single event,
     * BASIC2-02). Shown on the detail screen.
     */
    val importNote: String? = null,
    /**
     * Per-event colour palette key (GAP-04, docs/REVIEW_GAP_v1.md);
     * null = fall back to the calendar's colour, then the owner colour.
     */
    val colorKey: String? = null,
    /** URL / meeting link (GAP-05/06). */
    val url: String = "",
    /**
     * Named local calendar this event belongs to (GAP-11); null = the
     * unnamed standard calendar. A dangling id (calendar deleted) is
     * treated as the standard calendar by every surface.
     */
    val calendarId: String? = null,
) {
    val isAllDay: Boolean get() = startMinutes == null
    val isMultiDay: Boolean get() = endDate.isAfter(date)
    val isReadOnly: Boolean get() = origin != "local"
    /** The earliest reminder, kept for display convenience. */
    val remindBefore: Int? get() = reminders.minOrNull()
}

/**
 * Validation/normalisation applied at the core boundary so no path
 * (UI, .ics import, URL import, future API) can store a broken event
 * (audit BASIC-12).
 */
object EventRules {
    fun normalize(e: CalEvent): CalEvent {
        var ev = e
        val start = ev.startMinutes?.coerceIn(0, 1439)
        val end = ev.endMinutes?.coerceIn(0, 1439)
        ev = ev.copy(startMinutes = start, endMinutes = if (start == null) null else end)
        if (ev.endDate.isBefore(ev.date)) ev = ev.copy(endDate = ev.date)
        // End at or before start on the same day means the event runs
        // past midnight: the end belongs to the following day.
        if (start != null && end != null && ev.endDate == ev.date && end <= start) {
            ev = ev.copy(endDate = ev.date.plusDays(1))
        }
        if (ev.repeatUntil != null && ev.repeatUntil.isBefore(ev.date)) ev = ev.copy(repeatUntil = null)
        if (ev.repeatInterval < 1) ev = ev.copy(repeatInterval = 1)
        ev = ev.copy(
            reminders = ev.reminders.filter { it >= 0 }.distinct().sortedDescending(),
            repeatDays = ev.repeatDays.filter { it in 1..7 }.toSet(),
            repeatWeekOfMonth = ev.repeatWeekOfMonth?.takeIf { it == -1 || it in 1..5 },
        )
        return ev
    }
}

/**
 * The single time-zone conversion layer (BASIC2-07): an imported event
 * keeps its original zone and its wall-clock times in that zone; every
 * display surface (grid, timeline, week view, widget, reminders) works
 * with occurrences converted to the device zone through here.
 * All-day events never shift (dates are dates in every zone).
 */
object TzConvert {
    fun convert(e: CalEvent, target: ZoneId): CalEvent {
        val zid = e.zoneId ?: return e
        if (e.isAllDay) return e
        val src = try { ZoneId.of(zid) } catch (ex: Exception) { return e }
        if (src == target) return e
        fun at(d: LocalDate, minutes: Int?): ZonedDateTime {
            val m = (minutes ?: 0).coerceIn(0, 1439)
            return ZonedDateTime.of(d, LocalTime.of(m / 60, m % 60), src)
        }
        val s = at(e.date, e.startMinutes).withZoneSameInstant(target)
        val endBase = e.endMinutes ?: ((e.startMinutes ?: 0) + 60)
        val en = at(e.endDate, endBase).withZoneSameInstant(target)
        return e.copy(
            date = s.toLocalDate(), startMinutes = s.hour * 60 + s.minute,
            endDate = en.toLocalDate(), endMinutes = en.hour * 60 + en.minute,
            zoneId = target.id,
        )
    }
}

/**
 * Recurrence expansion: occurrence copies share the base id (the UI
 * edits/deletes the series as a whole and says so).
 *
 * v0.7.0: expansion is computed from the series start every time
 * (BASIC2-08 — a monthly series anchored on the 31st yields Feb 28/29
 * and then Mar 31 again, never drifting), supports weekday sets for
 * WEEKLY (BYDAY) and ordinal weekdays for MONTHLY (BASIC2-01/02), and
 * honours [CalEvent.excludedDates] (BASIC2-03). repeatCount counts
 * generated occurrences before exclusions, as RFC 5545 defines.
 */
object Recurrence {
    fun occurrences(e: CalEvent, from: LocalDate, to: LocalDate): List<CalEvent> {
        if (e.repeat == Repeat.NONE) {
            return if (!e.endDate.isBefore(from) && !e.date.isAfter(to) && e.date !in e.excludedDates)
                listOf(e) else emptyList()
        }
        val limit = if (e.repeatUntil != null && e.repeatUntil.isBefore(to)) e.repeatUntil else to
        if (e.date.isAfter(limit)) return emptyList()
        val spanDays = java.time.temporal.ChronoUnit.DAYS.between(e.date, e.endDate)
        val result = mutableListOf<CalEvent>()
        var generated = 0L
        var k = 0L
        // Skip-ahead (USE-03): periods that cannot reach the window
        // used to be walked one by one from the series start, so every
        // surface paid a cost proportional to the series' age. For
        // DAILY/WEEKLY the jump and the number of occurrences before
        // it (which COUNT still needs) are computed arithmetically;
        // MONTHLY/YEARLY have at most a handful of periods per year
        // and keep walking from 0.
        skipAhead(e, from, spanDays)?.let { (k0, gen0) -> k = k0; generated = gen0 }
        val monday0 = if (e.repeat == Repeat.WEEKLY) mondayOf(e.date) else null
        val weeklyDaysSorted = if (e.repeat == Repeat.WEEKLY) {
            if (e.repeatDays.isEmpty()) intArrayOf(e.date.dayOfWeek.value)
            else e.repeatDays.sorted().toIntArray()
        } else null
        var stop = false
        while (!stop && k < 20000L) {
            val periodStart = periodStart(e, k) ?: break
            if (periodStart.isAfter(limit)) break
            val cands = if (e.repeat == Repeat.WEEKLY && monday0 != null && weeklyDaysSorted != null) {
                val monday = monday0.plusWeeks(k * e.repeatInterval)
                if (k == 0L) {
                    val list = ArrayList<LocalDate>(weeklyDaysSorted.size + 1)
                    var hasStart = false
                    for (dow in weeklyDaysSorted) {
                        val d = monday.plusDays((dow - 1).toLong())
                        if (d == e.date) hasStart = true
                        list.add(d)
                    }
                    if (!hasStart) { list.add(e.date); list.sort() }
                    list
                } else {
                    val list = ArrayList<LocalDate>(weeklyDaysSorted.size)
                    for (dow in weeklyDaysSorted) list.add(monday.plusDays((dow - 1).toLong()))
                    list
                }
            } else {
                periodDates(e, k)
            }
            for (cand in cands) {
                if (cand.isBefore(e.date)) continue
                if (cand.isAfter(limit)) { stop = true; break }
                if (e.repeatCount != null && generated >= e.repeatCount) { stop = true; break }
                generated++
                if (cand in e.excludedDates) continue
                val occEnd = cand.plusDays(spanDays)
                if (!occEnd.isBefore(from)) {
                    result.add(e.copy(date = cand, endDate = occEnd))
                }
            }
            k++
        }
        return result
    }

    /**
     * The (period index, occurrences generated before it) pair to
     * start from so periods that cannot reach [from] are never
     * walked (USE-03); null = start from the beginning. A period can
     * only contribute when its latest candidate, extended by the
     * event's span, reaches [from]. The generated count reproduces
     * exactly what the walk from 0 would have counted — every
     * candidate before the window counts toward COUNT, as RFC 5545
     * defines — so results are unchanged (pinned by tests that
     * compare against a walk-from-0 reference).
     */
    private fun skipAhead(e: CalEvent, from: LocalDate, spanDays: Long): Pair<Long, Long>? {
        return when (e.repeat) {
            Repeat.DAILY -> {
                val interval = e.repeatInterval.toLong()
                val earliest = from.minusDays(spanDays)
                val diff = earliest.toEpochDay() - e.date.toEpochDay()
                if (diff <= 0) null
                else {
                    val k0 = (diff + interval - 1) / interval
                    k0 to k0 // one candidate per period
                }
            }
            Repeat.WEEKLY -> {
                val monday0 = mondayOf(e.date)
                // A week's candidates reach at most 6 days past its
                // Monday, plus the event's own span.
                val earliestMonday = from.minusDays(spanDays + 6)
                val diff = earliestMonday.toEpochDay() - monday0.toEpochDay()
                if (diff <= 0) null
                else {
                    val stepDays = 7L * e.repeatInterval
                    val k0 = (diff + stepDays - 1) / stepDays
                    val days = if (e.repeatDays.isEmpty()) setOf(e.date.dayOfWeek.value) else e.repeatDays
                    // Period 0 also carries DTSTART itself, and its
                    // weekday candidates before the start date are
                    // never generated; later periods generate |days|.
                    val firstCount = (days.map { monday0.plusDays((it - 1).toLong()) }.toSet() + e.date)
                        .count { !it.isBefore(e.date) }
                    val generatedBefore = firstCount.toLong() + (k0 - 1) * days.size
                    k0 to generatedBefore
                }
            }
            else -> null
        }
    }

    /** First day of the k-th recurrence period (monotonic in k). */
    private fun periodStart(e: CalEvent, k: Long): LocalDate? = try {
        when (e.repeat) {
            Repeat.DAILY -> e.date.plusDays(k * e.repeatInterval)
            Repeat.WEEKLY -> mondayOf(e.date).plusWeeks(k * e.repeatInterval)
            Repeat.MONTHLY -> YearMonth.from(e.date).plusMonths(k * e.repeatInterval).atDay(1)
            Repeat.YEARLY -> LocalDate.of(e.date.year + (k * e.repeatInterval).toInt(), 1, 1)
            Repeat.NONE -> e.date
        }
    } catch (ex: Exception) { null }

    /** Candidate occurrence dates inside the k-th period, ascending. */
    private fun periodDates(e: CalEvent, k: Long): List<LocalDate> = try {
        when (e.repeat) {
            Repeat.DAILY -> listOf(e.date.plusDays(k * e.repeatInterval))
            Repeat.WEEKLY -> {
                val monday = mondayOf(e.date).plusWeeks(k * e.repeatInterval)
                val days = if (e.repeatDays.isEmpty()) setOf(e.date.dayOfWeek.value) else e.repeatDays
                val dates = days.map { monday.plusDays((it - 1).toLong()) }.toMutableSet()
                if (k == 0L) dates.add(e.date) // DTSTART is always an instance
                dates.sorted()
            }
            Repeat.MONTHLY -> {
                val ym = YearMonth.from(e.date).plusMonths(k * e.repeatInterval)
                val ordinal = e.repeatWeekOfMonth
                if (ordinal != null) {
                    val dow = e.repeatDays.firstOrNull() ?: e.date.dayOfWeek.value
                    listOfNotNull(nthWeekday(ym, dow, ordinal))
                } else {
                    listOf(ym.atDay(minOf(e.date.dayOfMonth, ym.lengthOfMonth())))
                }
            }
            // plusYears clamps Feb 29 to Feb 28 in non-leap years and,
            // being computed from the base date, returns to Feb 29 in
            // leap years (BASIC2-08).
            Repeat.YEARLY -> listOf(e.date.plusYears(k * e.repeatInterval))
            Repeat.NONE -> listOf(e.date)
        }
    } catch (ex: Exception) { emptyList() }

    private fun mondayOf(d: LocalDate): LocalDate = d.minusDays((d.dayOfWeek.value - 1).toLong())

    /** The [ordinal]-th [dow] (1=Mon..7=Sun) of [ym]; ordinal -1 = last. */
    fun nthWeekday(ym: YearMonth, dow: Int, ordinal: Int): LocalDate? {
        return if (ordinal == -1) {
            val last = ym.atEndOfMonth()
            last.minusDays(((last.dayOfWeek.value - dow + 7) % 7).toLong())
        } else {
            val first = ym.atDay(1)
            val day = 1 + ((dow - first.dayOfWeek.value + 7) % 7) + (ordinal - 1) * 7
            if (day > ym.lengthOfMonth()) null else ym.atDay(day)
        }
    }
}

/** Pure cell logic for the month grid (v4: names only, no times in cells). */
object CellLogic {
    data class CellContent(val names: List<String>, val overflow: Int, val total: Int)

    /** Order of the events of [day]: those filling the whole day first,
     * then by the time they take on that day, so one carried over from
     * the day before starts at 0:00. */
    fun sortedForCell(dayEvents: List<CalEvent>, day: LocalDate): List<CalEvent> =
        if (dayEvents.size <= 1) dayEvents
        else dayEvents.sortedWith(
            compareBy<CalEvent> { if (it.isAllDay || (it.date.isBefore(day) && it.endDate.isAfter(day))) 0 else 1 }
                .thenBy { if (it.date.isBefore(day)) 0 else it.startMinutes ?: 0 }
                .thenBy { it.title }
        )

    /** In the order of [sortedForCell]; at most [max] names, rest as overflow. */
    fun contentFor(dayEvents: List<CalEvent>, day: LocalDate, max: Int = 2): CellContent {
        val sorted = sortedForCell(dayEvents, day)
        return CellContent(
            names = sorted.take(max).map { it.title },
            overflow = (sorted.size - max).coerceAtLeast(0),
            total = sorted.size,
        )
    }

    /** Busy weight 0..3 used to make busy days visually heavier. */
    fun busyWeight(count: Int): Int = when {
        count <= 0 -> 0
        count == 1 -> 1
        count == 2 -> 2
        else -> 3
    }
}

/** Which hours of one day an event fills on the 24h bar. */
object DayBarLogic {
    /** True when [e] takes some of the hour from [hour] on [day]. An
     * event past midnight fills its first day to the end and its last
     * day from the start. All-day events have no hours to fill. */
    fun fills(e: CalEvent, day: LocalDate, hour: Int): Boolean {
        if (e.isAllDay || day.isBefore(e.date) || day.isAfter(e.endDate)) return false
        val start = e.startMinutes!!
        val from = if (e.date.isBefore(day)) 0 else start
        val to = if (e.endDate.isAfter(day)) 24 * 60 else e.endMinutes ?: (start + 60)
        return from < (hour + 1) * 60 && hour * 60 < to
    }
}

/** What the glance widget says about an event on one day. */
object GlanceLogic {
    /** The time part, true for [day] even when the event began earlier. */
    fun timeOn(e: CalEvent, day: LocalDate): String {
        val began = e.date.isBefore(day)
        return when {
            e.isAllDay || (began && e.endDate.isAfter(day)) -> "終日"
            began -> "${formatMinutes(endOn(e))}まで"
            else -> formatMinutes(e.startMinutes!!)
        }
    }

    /** Today's events other than [next] that are still ahead or, when
     * carried over from an earlier day, still going on. */
    fun remaining(dayEvents: List<CalEvent>, next: CalEvent, today: LocalDate, nowMinutes: Int): List<CalEvent> =
        dayEvents.filter { it.id != next.id || it.date != next.date }
            .filter { e ->
                when {
                    e.isAllDay -> true
                    e.date.isBefore(today) -> e.endDate.isAfter(today) || endOn(e) >= nowMinutes
                    else -> e.startMinutes!! >= nowMinutes
                }
            }
            .sortedBy { if (it.date.isBefore(today)) 0 else it.startMinutes ?: 0 }

    private fun endOn(e: CalEvent): Int = e.endMinutes ?: ((e.startMinutes ?: 0) + 60)
}

fun formatMinutes(m: Int): String = "%d:%02d".format(m / 60, m % 60)

/**
 * The single core ("芯") every surface goes through: GUI, widget, .ics
 * import/export, iCal URL import and (later) MCP/API. Stable IDs and
 * idempotency keys are part of the contract from v1 (concept: L3 target).
 *
 * Occurrence-returning reads (eventsOn / eventsBetween / nextEvent /
 * searchOccurrences) return occurrences converted to the device zone
 * via [TzConvert] (BASIC2-07); stored events keep their own zone.
 */
class CalendarCore(private val store: EventStore) {
    private val events = mutableListOf<CalEvent>()
    private var loaded = false

    fun load() {
        events.clear()
        events.addAll(store.readAll())
        loaded = true
    }

    private fun ensureLoaded() { if (!loaded) load() }

    /** Whether the most recent persist failed (USE-04): the store
     * never crashes the app on a failed save, but the failure is no
     * longer silent — the UI reads this after a mutation and tells
     * the user their change could not be written. */
    var lastPersistFailed: Boolean = false
        private set

    private fun persist() { lastPersistFailed = !store.writeAll(events) }

    fun all(): List<CalEvent> { ensureLoaded(); return events.toList() }

    /** Occurrences (recurrences expanded, multi-day included) on [date]. */
    fun eventsOn(date: LocalDate): List<CalEvent> = eventsBetween(date, date)

    /** Occurrences whose span intersects [from, to], in the device zone. */
    fun eventsBetween(from: LocalDate, to: LocalDate): List<CalEvent> =
        eventsBetweenFiltered(from, to) { true }

    /**
     * Pre-filtered occurrence expansion: skips non-matching series before
     * running recurrence expansion or time-zone conversion.
     */
    private fun eventsBetweenFiltered(
        from: LocalDate,
        to: LocalDate,
        preFilter: (CalEvent) -> Boolean,
    ): List<CalEvent> {
        ensureLoaded()
        if (events.isEmpty()) return emptyList()
        val deviceZone = ZoneId.systemDefault()
        val deviceZoneId = deviceZone.id
        val out = ArrayList<CalEvent>()
        var widenedFrom: LocalDate? = null
        var widenedTo: LocalDate? = null
        for (e in events) {
            if (!preFilter(e)) continue
            val needsConvert = e.zoneId != null && e.zoneId != deviceZoneId && !e.isAllDay
            if (!needsConvert) {
                if (e.repeat == Repeat.NONE) {
                    if (!e.endDate.isBefore(from) && !e.date.isAfter(to) && e.date !in e.excludedDates) {
                        out.add(e)
                    }
                } else {
                    val occs = Recurrence.occurrences(e, from, to)
                    for (occ in occs) {
                        if (!occ.endDate.isBefore(from) && !occ.date.isAfter(to)) out.add(occ)
                    }
                }
            } else {
                // A zone conversion can shift an occurrence by a day, so the
                // expansion window widens before converting and re-filtering.
                val wFrom = widenedFrom ?: from.minusDays(2).also { widenedFrom = it }
                val wTo = widenedTo ?: to.plusDays(2).also { widenedTo = it }
                val occs = Recurrence.occurrences(e, wFrom, wTo)
                for (raw in occs) {
                    val converted = TzConvert.convert(raw, deviceZone)
                    if (!converted.endDate.isBefore(from) && !converted.date.isAfter(to)) {
                        out.add(converted)
                    }
                }
            }
        }
        return out
    }

    fun eventsIn(month: YearMonth): List<CalEvent> =
        eventsBetween(month.atDay(1), month.atEndOfMonth())

    fun get(id: String): CalEvent? { ensureLoaded(); return events.firstOrNull { it.id == id } }

    /** Idempotent create: the same idempotencyKey returns the existing event. */
    fun create(
        title: String,
        date: LocalDate,
        startMinutes: Int?,
        endMinutes: Int?,
        owner: Owner = Owner.SELF,
        location: String = "",
        memo: String = "",
        idempotencyKey: String? = null,
        id: String? = null,
        endDate: LocalDate = date,
        repeat: Repeat = Repeat.NONE,
        repeatInterval: Int = 1,
        repeatUntil: LocalDate? = null,
        repeatCount: Int? = null,
        reminders: List<Int> = emptyList(),
        origin: String = "local",
        repeatDays: Set<Int> = emptySet(),
        repeatWeekOfMonth: Int? = null,
        zoneId: String? = null,
        excludedDates: Set<LocalDate> = emptySet(),
        attendees: List<String> = emptyList(),
        organizer: String? = null,
        importNote: String? = null,
        colorKey: String? = null,
        url: String = "",
        calendarId: String? = null,
    ): CalEvent {
        ensureLoaded()
        if (idempotencyKey != null) {
            events.firstOrNull { it.idempotencyKey == idempotencyKey }?.let { return it }
        }
        if (id != null) events.firstOrNull { it.id == id }?.let { return it }
        val e = EventRules.normalize(CalEvent(
            id = id ?: UUID.randomUUID().toString(),
            title = title.trim(),
            date = date,
            startMinutes = startMinutes,
            endMinutes = endMinutes,
            owner = owner,
            location = location.trim(),
            memo = memo.trim(),
            idempotencyKey = idempotencyKey,
            endDate = endDate,
            repeat = repeat,
            repeatInterval = repeatInterval,
            repeatUntil = repeatUntil,
            repeatCount = repeatCount,
            reminders = reminders,
            origin = origin,
            repeatDays = repeatDays,
            repeatWeekOfMonth = repeatWeekOfMonth,
            zoneId = zoneId,
            excludedDates = excludedDates,
            attendees = attendees,
            organizer = organizer,
            importNote = importNote,
            colorKey = colorKey,
            url = url.trim(),
            calendarId = calendarId,
        ))
        events.add(e)
        persist()
        return e
    }

    fun update(event: CalEvent): Boolean {
        ensureLoaded()
        val idx = events.indexOfFirst { it.id == event.id }
        if (idx < 0) return false
        events[idx] = EventRules.normalize(event)
        persist()
        return true
    }

    /** Insert or replace by id (imports use this so re-importing applies updates). */
    fun upsert(event: CalEvent): CalEvent {
        ensureLoaded()
        val e = EventRules.normalize(event)
        val idx = events.indexOfFirst { it.id == e.id }
        if (idx >= 0) events[idx] = e else events.add(e)
        persist()
        return e
    }

    /**
     * Batch upsert with a single persist (USE-02): importing a file
     * used to rewrite the whole store once per event — quadratic in
     * the file size — so bulk paths (file import, dummy data) go
     * through here instead.
     */
    fun upsertAll(newEvents: List<CalEvent>): Int {
        ensureLoaded()
        if (newEvents.isEmpty()) return 0
        val indexById = HashMap<String, Int>(events.size * 2)
        events.forEachIndexed { i, e -> indexById[e.id] = i }
        for (raw in newEvents) {
            val e = EventRules.normalize(raw)
            val idx = indexById[e.id]
            if (idx != null) events[idx] = e
            else {
                indexById[e.id] = events.size
                events.add(e)
            }
        }
        persist()
        return newEvents.size
    }

    /** Replace the whole event set (full-backup restore, GAP-08). */
    fun replaceAll(newEvents: List<CalEvent>) {
        ensureLoaded()
        events.clear()
        events.addAll(newEvents.map { EventRules.normalize(it) })
        persist()
    }

    /**
     * Delete only one occurrence of a recurring series (GAP-09): the
     * date joins the series' excluded dates. [occurrenceDate] is in
     * the series' own zone — the same terms [Recurrence] expands in —
     * which is what the detail screen derives from the raw occurrence.
     */
    fun deleteOccurrence(seriesId: String, occurrenceDate: LocalDate): Boolean {
        ensureLoaded()
        val series = events.firstOrNull { it.id == seriesId } ?: return false
        if (series.repeat == Repeat.NONE) return false
        if (occurrenceDate in series.excludedDates) return true
        return update(series.copy(excludedDates = series.excludedDates + occurrenceDate))
    }

    /**
     * Detach one occurrence of a recurring series into a standalone
     * event (GAP-09, "edit this occurrence only"): the series excludes
     * the date and [standalone] — the caller's edited copy of that
     * occurrence — is stored as a new single event with a fresh id.
     * Returns the stored copy, or null when the series is gone or is
     * not recurring.
     */
    fun detachOccurrence(seriesId: String, occurrenceDate: LocalDate, standalone: CalEvent): CalEvent? {
        ensureLoaded()
        val series = events.firstOrNull { it.id == seriesId } ?: return null
        if (series.repeat == Repeat.NONE) return null
        update(series.copy(excludedDates = series.excludedDates + occurrenceDate))
        val copy = EventRules.normalize(standalone.copy(
            id = UUID.randomUUID().toString(),
            repeat = Repeat.NONE,
            repeatInterval = 1,
            repeatUntil = null,
            repeatCount = null,
            repeatDays = emptySet(),
            repeatWeekOfMonth = null,
            excludedDates = emptySet(),
            idempotencyKey = null,
        ))
        events.add(copy)
        persist()
        return copy
    }

    /** Replace every event of one import source (URL subscription refresh). */
    fun replaceOrigin(origin: String, newEvents: List<CalEvent>): Int {
        ensureLoaded()
        events.removeAll { it.origin == origin }
        val cleaned = newEvents.map { EventRules.normalize(it.copy(origin = origin)) }
        events.addAll(cleaned)
        persist()
        return cleaned.size
    }

    fun removeOrigin(origin: String) {
        ensureLoaded()
        if (events.removeAll { it.origin == origin }) persist()
    }

    fun delete(id: String): CalEvent? {
        ensureLoaded()
        val idx = events.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val removed = events.removeAt(idx)
        persist()
        return removed
    }

    /** Undo of a delete: puts the event back unless its id already exists. */
    fun restore(event: CalEvent) {
        ensureLoaded()
        if (events.none { it.id == event.id }) {
            events.add(event)
            persist()
        }
    }

    fun search(query: String): List<CalEvent> {
        ensureLoaded()
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return events.filter { it.title.contains(q) || it.location.contains(q) || it.memo.contains(q) }
            .sortedWith(compareBy<CalEvent> { it.date }.thenBy { it.startMinutes ?: -1 })
    }

    /**
     * Occurrence-level search (BASIC2-18): recurrences are found by the
     * occurrence that falls inside [from, to], not only by the series'
     * first date. Results are device-zone occurrences, date ascending.
     */
    fun searchOccurrences(
        query: String, from: LocalDate, to: LocalDate,
        owners: Set<Owner>? = null,
    ): List<CalEvent> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        return eventsBetweenFiltered(from, to) { e ->
            (owners == null || e.owner in owners) &&
                (e.title.contains(q) || e.location.contains(q) || e.memo.contains(q))
        }.sortedWith(compareBy<CalEvent> { it.date }.thenBy { it.startMinutes ?: -1 })
    }

    /** Events overlapping [from, to] on a day (all-day counts as busy). */
    fun busyOn(date: LocalDate, fromMinutes: Int, toMinutes: Int): List<CalEvent> {
        ensureLoaded()
        return eventsOn(date).filter { e ->
            if (e.isAllDay || e.date != date) true
            else {
                val s = e.startMinutes!!
                val en = if (e.endDate == date) (e.endMinutes ?: (s + 60)) else 1439
                s < toMinutes && fromMinutes < en
            }
        }
    }

    /**
     * The next event to glance at (audit BASIC-13): in-progress and upcoming
     * timed events first (an all-day event counts as starting at the end of
     * its day, so it never hides a timed event on the same day). An event
     * carried over from an earlier day, such as a trip, counts as all-day
     * today: it yields to today's own events until they are over.
     * [include] lets display surfaces hide whole calendars (BASIC2-11).
     */
    fun nextEvent(today: LocalDate, nowMinutes: Int, include: (CalEvent) -> Boolean = { true }): CalEvent? {
        ensureLoaded()
        val horizon = today.plusDays(370)
        val occurrences = eventsBetweenFiltered(today.minusDays(1), horizon, include)
        fun startKey(e: CalEvent): Long {
            val dayEpoch = maxOf(e.date, today).toEpochDay()
            return if (e.isAllDay || e.date.isBefore(today)) dayEpoch * 1440L + 1439
            else dayEpoch * 1440L + (e.startMinutes ?: 0)
        }
        fun endKey(e: CalEvent): Long {
            val dayEpoch = e.endDate.toEpochDay()
            return if (e.isAllDay) dayEpoch * 1440L + 1439
            else dayEpoch * 1440L + (e.endMinutes ?: ((e.startMinutes ?: 0) + 60))
        }
        val nowKey = today.toEpochDay() * 1440L + nowMinutes
        var best: CalEvent? = null
        var bestStart = Long.MAX_VALUE
        for (occ in occurrences) {
            if (endKey(occ) < nowKey) continue
            val s = startKey(occ)
            if (best == null || s < bestStart) {
                best = occ
                bestStart = s
            }
        }
        return best
    }
}

interface EventStore {
    fun readAll(): List<CalEvent>
    /** True when the events were written durably (USE-04). */
    fun writeAll(events: List<CalEvent>): Boolean
}

class InMemoryEventStore(initial: List<CalEvent> = emptyList()) : EventStore {
    private var data = initial.toList()
    override fun readAll(): List<CalEvent> = data
    override fun writeAll(events: List<CalEvent>): Boolean { data = events.toList(); return true }
}

/**
 * JSON persistence (filesDir/events.json on device).
 * v0.4.0: JSON Lines (one event per line) so one broken record cannot
 * take the whole store down, atomic replace via tmp+rename, and the
 * previous file kept as events.json.bak for recovery (audit BASIC-07).
 * The legacy single-array format is still read and migrated on write.
 * v0.7.0: the v0.6 single "remind" field migrates into the reminders
 * list on read; new fields (repeatDays, zoneId, …) default cleanly.
 */
class JsonEventStore(private val file: File) : EventStore {
    private val tmpFile = File(file.path + ".tmp")
    private val bakFile = File(file.path + ".bak")

    override fun readAll(): List<CalEvent> {
        val main = readFrom(file)
        if (main != null) {
            // USE-08: a non-blank main file that parses to zero events
            // is damage, not an empty calendar — a legitimately emptied
            // store is written as a zero-byte file. When the previous
            // generation in .bak still holds events, it is the truth.
            if (main.isEmpty() && file.length() > 0) {
                val bak = readFrom(bakFile)
                if (!bak.isNullOrEmpty()) return bak
            }
            return main
        }
        val bak = readFrom(bakFile)
        if (bak != null) return bak
        return emptyList()
    }

    /** Returns null when the file exists but cannot be read at all. */
    private fun readFrom(f: File): List<CalEvent>? {
        if (!f.exists()) return null
        val text = try { f.readText() } catch (e: Exception) { return null }
        if (text.isBlank()) return emptyList()
        val trimmed = text.trimStart()
        return if (trimmed.startsWith("[")) {
            // Legacy array format: tolerate broken entries one by one.
            try {
                val arr = JSONArray(trimmed)
                val out = mutableListOf<CalEvent>()
                for (i in 0 until arr.length()) {
                    try { out.add(eventFromJson(arr.getJSONObject(i))) } catch (e: Exception) { /* skip one */ }
                }
                out
            } catch (e: Exception) { null }
        } else {
            val out = mutableListOf<CalEvent>()
            for (line in text.lines()) {
                val t = line.trim()
                if (t.isEmpty()) continue
                try { out.add(eventFromJson(JSONObject(t))) } catch (e: Exception) { /* skip one */ }
            }
            out
        }
    }

    override fun writeAll(events: List<CalEvent>): Boolean {
        return try {
            file.parentFile?.mkdirs()
            val sb = StringBuilder()
            events.forEach { sb.append(eventToJson(it).toString()).append("\n") }
            tmpFile.writeText(sb.toString())
            if (file.exists()) {
                try { file.copyTo(bakFile, overwrite = true) } catch (e: Exception) { /* backup is best-effort */ }
            }
            if (!tmpFile.renameTo(file)) {
                file.writeText(sb.toString())
                tmpFile.delete()
            }
            true
        } catch (e: Exception) {
            // Never let a failed save crash the app; the in-memory
            // state stays, and the failure is reported to the caller
            // (USE-04) instead of vanishing.
            false
        }
    }

    companion object {
        fun eventToJson(e: CalEvent): JSONObject = JSONObject().apply {
            put("id", e.id)
            put("title", e.title)
            put("date", e.date.toString())
            if (e.startMinutes == null) put("start", JSONObject.NULL) else put("start", e.startMinutes)
            if (e.endMinutes == null) put("end", JSONObject.NULL) else put("end", e.endMinutes)
            put("owner", e.owner.name)
            put("location", e.location)
            put("memo", e.memo)
            if (e.idempotencyKey == null) put("idem", JSONObject.NULL) else put("idem", e.idempotencyKey)
            put("endDate", e.endDate.toString())
            put("repeat", e.repeat.name)
            put("repeatInterval", e.repeatInterval)
            if (e.repeatUntil == null) put("repeatUntil", JSONObject.NULL) else put("repeatUntil", e.repeatUntil.toString())
            if (e.repeatCount == null) put("repeatCount", JSONObject.NULL) else put("repeatCount", e.repeatCount)
            put("reminders", JSONArray(e.reminders))
            put("origin", e.origin)
            put("repeatDays", JSONArray(e.repeatDays.sorted()))
            if (e.repeatWeekOfMonth == null) put("repeatWeekOfMonth", JSONObject.NULL) else put("repeatWeekOfMonth", e.repeatWeekOfMonth)
            if (e.zoneId == null) put("zoneId", JSONObject.NULL) else put("zoneId", e.zoneId)
            put("excludedDates", JSONArray(e.excludedDates.map { it.toString() }.sorted()))
            put("attendees", JSONArray(e.attendees))
            if (e.organizer == null) put("organizer", JSONObject.NULL) else put("organizer", e.organizer)
            if (e.importNote == null) put("importNote", JSONObject.NULL) else put("importNote", e.importNote)
            if (e.colorKey == null) put("color", JSONObject.NULL) else put("color", e.colorKey)
            put("url", e.url)
            if (e.calendarId == null) put("cal", JSONObject.NULL) else put("cal", e.calendarId)
        }

        fun eventFromJson(o: JSONObject): CalEvent {
            val date = LocalDate.parse(o.getString("date"))
            // v0.7.0 migration: the old single "remind" field becomes a
            // one-element reminders list.
            val reminders: List<Int> = when {
                o.has("reminders") && !o.isNull("reminders") -> {
                    val arr = o.getJSONArray("reminders")
                    (0 until arr.length()).map { arr.getInt(it) }
                }
                o.has("remind") && !o.isNull("remind") -> listOf(o.getInt("remind"))
                else -> emptyList()
            }
            fun intSet(key: String): Set<Int> {
                if (!o.has(key) || o.isNull(key)) return emptySet()
                val arr = o.getJSONArray(key)
                return (0 until arr.length()).map { arr.getInt(it) }.toSet()
            }
            fun stringList(key: String): List<String> {
                if (!o.has(key) || o.isNull(key)) return emptyList()
                val arr = o.getJSONArray(key)
                return (0 until arr.length()).map { arr.getString(it) }
            }
            return CalEvent(
                id = o.getString("id"),
                title = o.getString("title"),
                date = date,
                startMinutes = if (o.isNull("start")) null else o.getInt("start"),
                endMinutes = if (o.isNull("end")) null else o.getInt("end"),
                owner = try { Owner.valueOf(o.optString("owner", "SELF")) } catch (e: Exception) { Owner.SELF },
                location = o.optString("location", ""),
                memo = o.optString("memo", ""),
                idempotencyKey = if (o.isNull("idem")) null else o.optString("idem"),
                endDate = try { LocalDate.parse(o.optString("endDate", date.toString())) } catch (e: Exception) { date },
                repeat = try { Repeat.valueOf(o.optString("repeat", "NONE")) } catch (e: Exception) { Repeat.NONE },
                repeatInterval = o.optInt("repeatInterval", 1),
                repeatUntil = if (o.isNull("repeatUntil")) null else try { LocalDate.parse(o.getString("repeatUntil")) } catch (e: Exception) { null },
                repeatCount = if (o.isNull("repeatCount")) null else o.optInt("repeatCount"),
                reminders = reminders,
                origin = o.optString("origin", "local"),
                repeatDays = intSet("repeatDays"),
                repeatWeekOfMonth = if (!o.has("repeatWeekOfMonth") || o.isNull("repeatWeekOfMonth")) null else o.optInt("repeatWeekOfMonth"),
                zoneId = if (!o.has("zoneId") || o.isNull("zoneId")) null else o.optString("zoneId").ifEmpty { null },
                excludedDates = stringList("excludedDates").mapNotNull {
                    try { LocalDate.parse(it) } catch (e: Exception) { null }
                }.toSet(),
                attendees = stringList("attendees"),
                organizer = if (!o.has("organizer") || o.isNull("organizer")) null else o.optString("organizer").ifEmpty { null },
                importNote = if (!o.has("importNote") || o.isNull("importNote")) null else o.optString("importNote").ifEmpty { null },
                colorKey = if (!o.has("color") || o.isNull("color")) null else o.optString("color").ifEmpty { null },
                url = o.optString("url", ""),
                calendarId = if (!o.has("cal") || o.isNull("cal")) null else o.optString("cal").ifEmpty { null },
            )
        }
    }
}

/**
 * Trash bin (BASIC2-14): deleted events are kept for 30 days in a
 * separate file (filesDir/trash.json) so a delete can be undone long
 * after the 30-second undo bar is gone. Entries older than 30 days are
 * pruned whenever the bin is read. The in-app undo bar still uses the
 * in-memory stack; the bin is the durable layer underneath both.
 */
data class TrashEntry(val event: CalEvent, val deletedAtMillis: Long)

class TrashBin(private val file: File?) {
    private val entries = mutableListOf<TrashEntry>()
    private var loaded = false

    /** Whether the most recent persist failed (USE-04). */
    var lastPersistFailed: Boolean = false
        private set

    fun load() {
        entries.clear()
        val f = file
        if (f != null && f.exists()) {
            try {
                for (line in f.readText().lines()) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    try {
                        val o = JSONObject(t)
                        entries.add(TrashEntry(
                            JsonEventStore.eventFromJson(o.getJSONObject("event")),
                            o.getLong("deletedAt"),
                        ))
                    } catch (e: Exception) { /* skip one */ }
                }
            } catch (e: Exception) { /* a broken bin never blocks the app */ }
        }
        loaded = true
        prune()
    }

    private fun ensureLoaded() { if (!loaded) load() }

    fun entries(): List<TrashEntry> {
        ensureLoaded()
        prune()
        return entries.sortedByDescending { it.deletedAtMillis }
    }

    fun add(event: CalEvent, nowMillis: Long = System.currentTimeMillis()) {
        ensureLoaded()
        entries.removeAll { it.event.id == event.id }
        entries.add(TrashEntry(event, nowMillis))
        persist()
    }

    fun remove(id: String): TrashEntry? {
        ensureLoaded()
        val idx = entries.indexOfFirst { it.event.id == id }
        if (idx < 0) return null
        val removed = entries.removeAt(idx)
        persist()
        return removed
    }

    fun clear() {
        ensureLoaded()
        entries.clear()
        persist()
    }

    /** Replace the whole bin (full-backup restore, GAP-08). */
    fun replaceAll(newEntries: List<TrashEntry>) {
        entries.clear()
        entries.addAll(newEntries)
        loaded = true
        persist()
    }

    fun prune(nowMillis: Long = System.currentTimeMillis()) {
        val cutoff = nowMillis - RETENTION_MILLIS
        if (entries.removeAll { it.deletedAtMillis < cutoff }) persist()
    }

    private fun persist() {
        val f = file ?: return
        lastPersistFailed = try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            val sb = StringBuilder()
            for (entry in entries) {
                val o = JSONObject()
                o.put("deletedAt", entry.deletedAtMillis)
                o.put("event", JsonEventStore.eventToJson(entry.event))
                sb.append(o.toString()).append("\n")
            }
            tmp.writeText(sb.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(sb.toString())
                tmp.delete()
            }
            false
        } catch (e: Exception) { true /* best-effort, but not silent (USE-04) */ }
    }

    companion object {
        const val RETENTION_MILLIS: Long = 30L * 24 * 60 * 60 * 1000
    }
}

/**
 * .ics (RFC 5545) export/import, rebuilt in v0.4.0 (audit BASIC-04/05/06):
 * DTSTAMP, 75-octet line folding, TZID/UTC conversion, RRULE in both
 * directions, VALARM reminders, all-day DTEND (exclusive), multi-day
 * spans, full UIDs, and an X-YOTEI-OWNER property so the app's own
 * round-trip keeps the owner.
 *
 * v0.7.0: BYDAY (weekly weekday sets, monthly ordinal weekdays) is
 * interpreted instead of silently dropped (BASIC2-02); EXDATE and
 * RECURRENCE-ID overrides are honoured (BASIC2-03); the source time
 * zone is kept on the event instead of being flattened at import
 * (BASIC2-07 — display surfaces convert via [TzConvert]); reminders
 * round-trip as multiple VALARMs (BASIC2-05); ATTENDEE/ORGANIZER are
 * kept (BASIC2-12); DURATION, week-unit TRIGGERs and UTC-datetime
 * UNTIL are handled (BASIC2-21). An RRULE this app cannot express is
 * NOT mangled into a wrong pattern: the event imports as a single
 * occurrence with [CalEvent.importNote] saying so (BASIC2-02).
 */
object IcsCodec {
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val utcFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
    private val localFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val byDayRe = Regex("^(-?\\d+)?([A-Z]{2})$")
    private val unsupportedRruleKeys = setOf("BYMONTH", "BYWEEKNO", "BYYEARDAY", "BYHOUR", "BYMINUTE", "BYSECOND")
    private val durWRe = Regex("(\\d+)W")
    private val durDRe = Regex("(\\d+)D")
    private val durHRe = Regex("(\\d+)H")
    private val durMRe = Regex("(\\d+)M")
    private val durSRe = Regex("(\\d+)S")

    const val NOTE_UNSUPPORTED_RRULE =
        "繰り返しのルールが複雑なため、最初の1回だけ取り込みました（元のカレンダーで確認してね）"

    /**
     * [calendarNames] maps a named calendar's id to its display name
     * so an export can carry X-YOTEI-CALENDAR (GAP-11); other readers
     * simply ignore the X- property.
     */
    fun export(events: List<CalEvent>, calendarNames: Map<String, String> = emptyMap()): String {
        val sb = StringBuilder()
        fun line(s: String) { sb.append(fold(s)).append("\r\n") }
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//YoteiNoKotae//JP")
        val stamp = utcFmt.withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.now())
        for (e in events) {
            line("BEGIN:VEVENT")
            line("UID:${e.id}@yoteinokotae")
            line("DTSTAMP:$stamp")
            val exportZone = e.zoneId ?: zone.id
            if (e.isAllDay) {
                line("DTSTART;VALUE=DATE:${basicDate(e.date)}")
                line("DTEND;VALUE=DATE:${basicDate(e.endDate.plusDays(1))}")
            } else {
                line("DTSTART;TZID=$exportZone:${basicDate(e.date)}T${basicTime(e.startMinutes!!)}")
                line("DTEND;TZID=$exportZone:${basicDate(e.endDate)}T${basicTime(e.endMinutes ?: (e.startMinutes + 60))}")
            }
            rruleOf(e)?.let { line("RRULE:$it") }
            if (e.repeat != Repeat.NONE && e.excludedDates.isNotEmpty()) {
                val sorted = e.excludedDates.sorted()
                if (e.isAllDay) {
                    line("EXDATE;VALUE=DATE:${sorted.joinToString(",") { basicDate(it) }}")
                } else {
                    line("EXDATE;TZID=$exportZone:${sorted.joinToString(",") { "${basicDate(it)}T${basicTime(e.startMinutes!!)}" }}")
                }
            }
            line("SUMMARY:${escape(e.title)}")
            if (e.location.isNotEmpty()) line("LOCATION:${escape(e.location)}")
            if (e.memo.isNotEmpty()) line("DESCRIPTION:${escape(e.memo)}")
            // Colour (GAP-04): COLOR for interop (the palette's light
            // value as a CSS hex) plus the exact key for our own
            // round-trip.
            e.colorKey?.let { key ->
                EventPalette.hexOf(key)?.let { hex -> line("COLOR:$hex") }
                line("X-YOTEI-COLOR:$key")
            }
            if (e.url.isNotEmpty()) line("URL:${e.url}")
            e.calendarId?.let { cid ->
                calendarNames[cid]?.let { name -> line("X-YOTEI-CALENDAR:${escape(name)}") }
            }
            line("X-YOTEI-OWNER:${e.owner.name}")
            e.organizer?.let { line("ORGANIZER${attendeeValue(it)}") }
            for (a in e.attendees) line("ATTENDEE${attendeeValue(a)}")
            for (remind in e.reminders) {
                line("BEGIN:VALARM")
                line("ACTION:DISPLAY")
                line("TRIGGER:${triggerText(remind)}")
                line("END:VALARM")
            }
            line("END:VEVENT")
        }
        line("END:VCALENDAR")
        return sb.toString()
    }

    /** "Name <a@b.c>" → ";CN=Name:mailto:a@b.c"; a bare address → ":mailto:a@b.c". */
    private fun attendeeValue(display: String): String {
        val lt = display.indexOf('<')
        val gt = display.indexOf('>')
        return if (lt >= 0 && gt > lt) {
            val name = display.substring(0, lt).trim()
            val email = display.substring(lt + 1, gt).trim()
            if (name.isEmpty()) ":mailto:$email"
            else ";CN=${name.replace(",", "\\,").replace(";", "\\;").replace(":", "\\:")}:mailto:$email"
        } else ":mailto:$display"
    }

    /** RFC 5545 duration for a reminder offset: 0 → PT0M, else -P… form. */
    fun triggerText(minutes: Int): String {
        if (minutes <= 0) return "PT0M"
        val d = minutes / 1440
        val h = (minutes % 1440) / 60
        val m = minutes % 60
        val sb = StringBuilder("-P")
        if (d > 0) sb.append("${d}D")
        if (h > 0 || m > 0) {
            sb.append("T")
            if (h > 0) sb.append("${h}H")
            if (m > 0) sb.append("${m}M")
        }
        return sb.toString()
    }

    private val dayCodes = listOf("MO", "TU", "WE", "TH", "FR", "SA", "SU")

    fun rruleOf(e: CalEvent): String? {
        if (e.repeat == Repeat.NONE) return null
        val sb = StringBuilder("FREQ=${e.repeat.name}")
        if (e.repeatInterval != 1) sb.append(";INTERVAL=${e.repeatInterval}")
        when (e.repeat) {
            Repeat.WEEKLY -> if (e.repeatDays.isNotEmpty()) {
                sb.append(";BYDAY=").append(e.repeatDays.sorted().joinToString(",") { dayCodes[it - 1] })
            }
            Repeat.MONTHLY -> if (e.repeatWeekOfMonth != null) {
                val dow = e.repeatDays.firstOrNull() ?: e.date.dayOfWeek.value
                sb.append(";BYDAY=").append(e.repeatWeekOfMonth).append(dayCodes[dow - 1])
            }
            else -> {}
        }
        if (e.repeatUntil != null) {
            if (e.isAllDay) {
                sb.append(";UNTIL=${basicDate(e.repeatUntil)}")
            } else {
                // RFC 5545: with a zoned DTSTART, UNTIL must be a UTC
                // date-time (BASIC2-21).
                val z = try { ZoneId.of(e.zoneId ?: zone.id) } catch (ex: Exception) { zone }
                val instant = ZonedDateTime.of(e.repeatUntil, LocalTime.of(23, 59, 59), z).toInstant()
                sb.append(";UNTIL=").append(utcFmt.withZone(java.time.ZoneOffset.UTC).format(instant))
            }
        } else if (e.repeatCount != null) {
            sb.append(";COUNT=${e.repeatCount}")
        }
        return sb.toString()
    }

    data class RruleParts(
        val repeat: Repeat,
        val interval: Int,
        val until: LocalDate?,
        val count: Int?,
        val days: Set<Int> = emptySet(),
        val weekOfMonth: Int? = null,
        val unsupported: Boolean = false,
    )

    /**
     * Parses an RRULE value. Anything the model cannot express (BYMONTH,
     * multiple BYMONTHDAYs, ordinal sets, HOURLY/MINUTELY, …) comes back
     * as [RruleParts.unsupported] so the importer can degrade honestly
     * instead of mangling the pattern (BASIC2-02).
     * [startDayOfMonth] lets a redundant BYMONTHDAY pass; [untilZone] is
     * the zone a UTC UNTIL is resolved in (the event's own zone).
     */
    fun parseRrule(value: String, startDayOfMonth: Int? = null, untilZone: ZoneId? = null): RruleParts {
        var repeat = Repeat.NONE
        var interval = 1
        var until: LocalDate? = null
        var count: Int? = null
        var unsupported = false
        val parts = mutableMapOf<String, String>()
        for (part in value.split(";")) {
            val kv = part.split("=", limit = 2)
            if (kv.size == 2) parts[kv[0].trim().uppercase()] = kv[1].trim()
        }
        when (val f = parts["FREQ"]?.uppercase()) {
            null -> unsupported = true
            else -> repeat = try { Repeat.valueOf(f) } catch (e: Exception) {
                unsupported = true; Repeat.NONE
            }
        }
        interval = parts["INTERVAL"]?.toIntOrNull() ?: 1
        count = parts["COUNT"]?.toIntOrNull()
        parts["UNTIL"]?.let { u ->
            until = try {
                if (u.contains("T")) {
                    val ldt = LocalDateTime.parse(u.removeSuffix("Z"), localFmt)
                    if (u.endsWith("Z")) {
                        ldt.atZone(java.time.ZoneOffset.UTC)
                            .withZoneSameInstant(untilZone ?: zone).toLocalDate()
                    } else ldt.toLocalDate()
                } else parseBasicDate(u.substring(0, 8))
            } catch (e: Exception) { null }
        }
        // BYDAY tokens: optional ordinal prefix + two-letter day code.
        data class ByDay(val ordinal: Int?, val dow: Int)
        var byDays: List<ByDay>? = null
        parts["BYDAY"]?.let { raw ->
            val parsed = mutableListOf<ByDay>()
            for (token in raw.split(",")) {
                val m = byDayRe.matchEntire(token.trim().uppercase())
                val idx = m?.let { dayCodes.indexOf(it.groupValues[2]) } ?: -1
                if (m == null || idx < 0) { unsupported = true; break }
                parsed.add(ByDay(m.groupValues[1].toIntOrNull(), idx + 1))
            }
            byDays = parsed
        }
        val bySetPos = parts["BYSETPOS"]?.let {
            val v = it.split(",")
            if (v.size == 1) v[0].toIntOrNull() else { unsupported = true; null }
        }
        val byMonthDay = parts["BYMONTHDAY"]?.let { raw ->
            raw.split(",").map { it.trim().toIntOrNull() ?: Int.MIN_VALUE }
        }
        if (parts.keys.any { it in unsupportedRruleKeys }) {
            unsupported = true
        }
        var days: Set<Int> = emptySet()
        var weekOfMonth: Int? = null
        when (repeat) {
            Repeat.WEEKLY -> {
                if (byMonthDay != null || bySetPos != null) unsupported = true
                byDays?.let { list ->
                    if (list.any { it.ordinal != null }) unsupported = true
                    else days = list.map { it.dow }.toSet()
                }
            }
            Repeat.MONTHLY -> {
                byDays?.let { list ->
                    when {
                        list.size == 1 && list[0].ordinal != null -> {
                            weekOfMonth = list[0].ordinal; days = setOf(list[0].dow)
                        }
                        list.size == 1 && bySetPos != null -> {
                            weekOfMonth = bySetPos; days = setOf(list[0].dow)
                        }
                        else -> unsupported = true
                    }
                }
                if (bySetPos != null && byDays == null) unsupported = true
                byMonthDay?.let { values ->
                    val ok = startDayOfMonth != null && values.toSet() == setOf(startDayOfMonth)
                    if (!ok) unsupported = true
                }
            }
            Repeat.YEARLY, Repeat.DAILY -> {
                if (byDays != null || byMonthDay != null || bySetPos != null) unsupported = true
            }
            Repeat.NONE -> {}
        }
        if (unsupported) {
            return RruleParts(Repeat.NONE, 1, null, null, unsupported = true)
        }
        return RruleParts(repeat, interval, until, count, days, weekOfMonth)
    }

    private class RawEvent {
        var uid: String? = null
        var summary = ""
        var location = ""
        var description = ""
        var owner = Owner.SELF
        var startRaw: Pair<String, Map<String, String>>? = null
        var endRaw: Pair<String, Map<String, String>>? = null
        var durationRaw: String? = null
        var rrule: String? = null
        val exdates = mutableListOf<Pair<String, Map<String, String>>>()
        var recurrenceId: Pair<String, Map<String, String>>? = null
        var status = ""
        val reminders = mutableListOf<Int>()
        val attendees = mutableListOf<String>()
        var organizer: String? = null
        var url = ""
        var colorKey: String? = null
        var calendarName: String? = null
    }

    /**
     * [calendarIdForName] resolves an X-YOTEI-CALENDAR name to a local
     * named calendar's id (GAP-11); unknown names stay unfiled.
     */
    fun import(
        text: String, origin: String = "ics",
        calendarIdForName: (String) -> String? = { null },
    ): List<CalEvent> {
        val unfolded = text.replace("\r\n ", "").replace("\n ", "")
            .replace("\r\n\t", "").replace("\n\t", "")
        val raws = mutableListOf<RawEvent>()
        var cur: RawEvent? = null
        var inAlarm = false
        for (rawLine in unfolded.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line == "BEGIN:VEVENT" -> { cur = RawEvent(); inAlarm = false }
                line == "END:VEVENT" -> { cur?.let { raws.add(it) }; cur = null }
                line == "BEGIN:VALARM" -> inAlarm = true
                line == "END:VALARM" -> inAlarm = false
                cur != null && inAlarm && line.startsWith("TRIGGER") -> {
                    if (!line.contains("RELATED=END")) {
                        parseTrigger(line.substringAfter(":", ""))?.let { cur!!.reminders.add(it) }
                    }
                }
                cur != null && !inAlarm -> {
                    val (name, params, value) = splitProperty(line)
                    val c = cur!!
                    when (name) {
                        "UID" -> c.uid = value.trim()
                        "SUMMARY" -> c.summary = unescape(value)
                        "LOCATION" -> c.location = unescape(value)
                        "DESCRIPTION" -> c.description = unescape(value)
                        "DTSTART" -> c.startRaw = value.trim() to params
                        "DTEND" -> c.endRaw = value.trim() to params
                        "DURATION" -> c.durationRaw = value.trim()
                        "RRULE" -> c.rrule = value.trim()
                        "EXDATE" -> c.exdates.add(value.trim() to params)
                        "RECURRENCE-ID" -> c.recurrenceId = value.trim() to params
                        "STATUS" -> c.status = value.trim().uppercase()
                        "ATTENDEE" -> attendeeDisplay(params, value)?.let { c.attendees.add(it) }
                        "ORGANIZER" -> c.organizer = attendeeDisplay(params, value)
                        "X-YOTEI-OWNER" -> c.owner = try { Owner.valueOf(value.trim()) } catch (e: Exception) { Owner.SELF }
                        "URL" -> c.url = value.trim()
                        "COLOR" -> c.colorKey = EventPalette.keyForHex(value.trim()) ?: c.colorKey
                        "X-YOTEI-COLOR" -> c.colorKey =
                            if (EventPalette.swatch(value.trim()) != null) value.trim() else c.colorKey
                        "X-YOTEI-CALENDAR" -> c.calendarName = unescape(value).trim().ifEmpty { null }
                    }
                }
            }
        }

        val result = mutableListOf<CalEvent>()
        val seriesIndexByUid = mutableMapOf<String, Int>()
        val overrides = mutableListOf<RawEvent>()
        for (raw in raws) {
            if (raw.recurrenceId != null) { overrides.add(raw); continue }
            val ev = buildEvent(raw, origin, calendarIdForName) ?: continue
            val key = raw.uid?.let { stripOwnSuffix(it) }
            if (key != null) seriesIndexByUid[key] = result.size
            result.add(ev)
        }
        // RECURRENCE-ID overrides (BASIC2-03): the moved instance becomes
        // a standalone event, and its original date is excluded from the
        // series so the occurrence does not appear twice.
        for (raw in overrides) {
            val key = raw.uid?.let { stripOwnSuffix(it) } ?: continue
            val seriesIdx = seriesIndexByUid[key]
            val series = seriesIdx?.let { result[it] }
            val rid = raw.recurrenceId ?: continue
            val origDate = recurrenceIdDate(rid, series)
            if (series != null && origDate != null) {
                result[seriesIdx!!] = series.copy(excludedDates = series.excludedDates + origDate)
            }
            if (raw.status != "CANCELLED") {
                val standalone = buildEvent(raw, origin, calendarIdForName) ?: continue
                result.add(standalone.copy(id = "$key#${rid.first}"))
            }
        }
        return result
    }

    /** Our own export appends "@yoteinokotae" to the UID; strip it so a
     * round-trip keeps the original id instead of duplicating events. */
    private fun stripOwnSuffix(uid: String): String =
        if (uid.endsWith("@yoteinokotae")) uid.removeSuffix("@yoteinokotae") else uid

    /**
     * Deterministic id for a UID-less event (USE-07): a hash of the
     * fields that identify the event as written (summary, start,
     * end/duration, rule). Two indistinguishable entries in one file
     * collapse into one — they were duplicates in every way a reader
     * could tell apart.
     */
    private fun fallbackId(raw: RawEvent): String {
        val basis = listOf(
            raw.summary, raw.location,
            raw.startRaw?.first ?: "", raw.startRaw?.second?.get("TZID") ?: "",
            raw.endRaw?.first ?: "", raw.durationRaw ?: "", raw.rrule ?: "",
        ).joinToString("")
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(basis.toByteArray(Charsets.UTF_8))
        return "ics-" + digest.joinToString("") { "%02x".format(it) }.substring(0, 24)
    }

    /** The date a RECURRENCE-ID points at, expressed in the series' zone. */
    private fun recurrenceIdDate(rid: Pair<String, Map<String, String>>, series: CalEvent?): LocalDate? {
        val p = try { parseDateTimeValue(rid.first, rid.second) } catch (e: Exception) { return null }
        if (p.isDateOnly) return p.date
        val seriesZone = series?.zoneId?.let { try { ZoneId.of(it) } catch (e: Exception) { null } }
        val ownZone = p.zoneId?.let { try { ZoneId.of(it) } catch (e: Exception) { null } }
        if (seriesZone == null || ownZone == null || seriesZone == ownZone) return p.date
        val minutes = p.minutes ?: 0
        return ZonedDateTime.of(p.date, LocalTime.of(minutes / 60, minutes % 60), ownZone)
            .withZoneSameInstant(seriesZone).toLocalDate()
    }

    private fun attendeeDisplay(params: Map<String, String>, value: String): String? {
        val email = value.trim().removePrefix("mailto:").removePrefix("MAILTO:")
        if (email.isEmpty()) return null
        val cn = params["CN"]?.replace("\\,", ",")?.replace("\\;", ";")
        return if (!cn.isNullOrEmpty() && cn != email) "$cn <$email>" else email
    }

    private fun buildEvent(
        raw: RawEvent, origin: String,
        calendarIdForName: (String) -> String? = { null },
    ): CalEvent? {
        val (sVal, sParams) = raw.startRaw ?: return null
        return try {
            val start = parseDateTimeValue(sVal, sParams)
            val eventZone: ZoneId? = start.zoneId?.let { try { ZoneId.of(it) } catch (e: Exception) { null } }
            val duration = raw.durationRaw?.let { parseDuration(it) }
            val endParsed = raw.endRaw?.let { parseDateTimeValue(it.first, it.second) }

            val dateOnly = start.isDateOnly
            val endDate: LocalDate
            val endMinutes: Int?
            if (dateOnly) {
                endDate = when {
                    endParsed != null -> {
                        // All-day DTEND is exclusive in RFC 5545.
                        val d = endParsed.date.minusDays(1)
                        if (d.isBefore(start.date)) start.date else d
                    }
                    duration != null -> {
                        val d = start.date.plusDays(duration.days).minusDays(1)
                        if (d.isBefore(start.date)) start.date else d
                    }
                    else -> start.date
                }
                endMinutes = null
            } else {
                when {
                    endParsed != null && !endParsed.isDateOnly -> {
                        val endInZone = endInEventZone(endParsed, start, eventZone)
                        endDate = endInZone.first; endMinutes = endInZone.second
                    }
                    duration != null -> {
                        val startLdt = LocalDateTime.of(start.date, LocalTime.of(
                            (start.minutes ?: 0) / 60, (start.minutes ?: 0) % 60))
                        val endLdt = startLdt.plusDays(duration.days).plusMinutes(duration.timeMinutes)
                        endDate = endLdt.toLocalDate(); endMinutes = endLdt.hour * 60 + endLdt.minute
                    }
                    else -> {
                        val startLdt = LocalDateTime.of(start.date, LocalTime.of(
                            (start.minutes ?: 0) / 60, (start.minutes ?: 0) % 60)).plusMinutes(60)
                        endDate = startLdt.toLocalDate(); endMinutes = startLdt.hour * 60 + startLdt.minute
                    }
                }
            }

            val parts = raw.rrule?.let {
                parseRrule(it, startDayOfMonth = start.date.dayOfMonth, untilZone = eventZone ?: zone)
            }
            // EXDATE → excluded occurrence dates in the event's own zone.
            val excluded = mutableSetOf<LocalDate>()
            for ((exVal, exParams) in raw.exdates) {
                for (piece in exVal.split(",")) {
                    val p = try { parseDateTimeValue(piece.trim(), exParams) } catch (e: Exception) { null } ?: continue
                    excluded.add(when {
                        p.isDateOnly -> p.date
                        p.zoneId == null || eventZone == null || p.zoneId == start.zoneId -> p.date
                        else -> {
                            val m = p.minutes ?: 0
                            val src = try { ZoneId.of(p.zoneId!!) } catch (e: Exception) { null }
                            if (src == null) p.date else ZonedDateTime.of(
                                p.date, LocalTime.of(m / 60, m % 60), src
                            ).withZoneSameInstant(eventZone).toLocalDate()
                        }
                    })
                }
            }

            // USE-07: an event without a UID gets a deterministic id
            // derived from its content, so importing the same file
            // again updates it instead of duplicating it every time
            // (imports match on id, BASIC-06).
            val id = raw.uid?.let { stripOwnSuffix(it) } ?: fallbackId(raw)
            EventRules.normalize(CalEvent(
                id = id,
                title = raw.summary.ifEmpty { "（無題）" },
                date = start.date,
                startMinutes = if (dateOnly) null else start.minutes,
                endMinutes = if (dateOnly) null else endMinutes,
                owner = raw.owner,
                location = raw.location,
                memo = raw.description,
                endDate = endDate,
                repeat = parts?.repeat ?: Repeat.NONE,
                repeatInterval = parts?.interval ?: 1,
                repeatUntil = parts?.until,
                repeatCount = parts?.count,
                reminders = raw.reminders.distinct(),
                origin = origin,
                repeatDays = parts?.days ?: emptySet(),
                repeatWeekOfMonth = parts?.weekOfMonth,
                zoneId = if (dateOnly) null else start.zoneId,
                excludedDates = excluded,
                attendees = raw.attendees,
                organizer = raw.organizer,
                importNote = if (parts?.unsupported == true) NOTE_UNSUPPORTED_RRULE else null,
                colorKey = raw.colorKey,
                url = raw.url,
                calendarId = raw.calendarName?.let { calendarIdForName(it) },
            ))
        } catch (e: Exception) { null }
    }

    /** An end value expressed in the event's own zone (BASIC2-07). */
    private fun endInEventZone(end: ParsedDt, start: ParsedDt, eventZone: ZoneId?): Pair<LocalDate, Int?> {
        if (end.zoneId == start.zoneId) return end.date to end.minutes
        val endZone = end.zoneId?.let { try { ZoneId.of(it) } catch (e: Exception) { null } }
        val target = eventZone ?: zone
        val src = endZone ?: target
        val m = end.minutes ?: 0
        val converted = ZonedDateTime.of(end.date, LocalTime.of(m / 60, m % 60), src)
            .withZoneSameInstant(target)
        return converted.toLocalDate() to (converted.hour * 60 + converted.minute)
    }

    private data class ParsedDt(val date: LocalDate, val minutes: Int?, val isDateOnly: Boolean, val zoneId: String?)

    /**
     * Parses an iCalendar date/time value AS WRITTEN: the date/minutes
     * stay in the value's own zone and the zone is reported, so the
     * event can keep it (BASIC2-07). Floating values report zoneId=null.
     */
    private fun parseDateTimeValue(v: String, params: Map<String, String>): ParsedDt {
        val value = v.trim()
        if (value.length == 8) return ParsedDt(parseBasicDate(value), null, true, null)
        val isUtc = value.endsWith("Z")
        val clean = value.removeSuffix("Z")
        val ldt = LocalDateTime.parse(clean, localFmt)
        val zid = when {
            isUtc -> "UTC"
            params.containsKey("TZID") -> params["TZID"]
            else -> null
        }
        return ParsedDt(ldt.toLocalDate(), ldt.hour * 60 + ldt.minute, false, zid)
    }

    data class DurationParts(val days: Long, val timeMinutes: Long)

    /** ISO 8601 durations used by DURATION / TRIGGER: P1W, P2D, PT2H30M… */
    fun parseDuration(v: String): DurationParts? {
        var s = v.trim()
        if (s.startsWith("-") || s.startsWith("+")) s = s.substring(1)
        if (!s.startsWith("P")) return null
        s = s.removePrefix("P")
        var days = 0L
        var minutes = 0L
        durWRe.find(s)?.let { days += it.groupValues[1].toLong() * 7 }
        durDRe.find(s)?.let { days += it.groupValues[1].toLong() }
        durHRe.find(s)?.let { minutes += it.groupValues[1].toLong() * 60 }
        // Minutes: the M after T (or the only M in a time part).
        val timePart = s.substringAfter("T", "")
        durMRe.find(timePart)?.let { minutes += it.groupValues[1].toLong() }
        durSRe.find(timePart)?.let { minutes += it.groupValues[1].toLong() / 60 }
        return DurationParts(days, minutes)
    }

    private fun parseTrigger(v: String): Int? {
        // Forms: -PT30M, -PT1H, -P1D, -P1W, -P1DT2H30M, PT0M (BASIC2-21:
        // the week unit used to fall through to 0 = "at start").
        val s = v.trim()
        val negative = s.startsWith("-")
        val parts = parseDuration(s) ?: return null
        val total = parts.days * 1440 + parts.timeMinutes
        return if (negative) total.toInt() else 0
    }

    private fun splitProperty(line: String): Triple<String, Map<String, String>, String> {
        val colon = line.indexOf(':')
        val head = if (colon >= 0) line.substring(0, colon) else line
        val value = if (colon >= 0) line.substring(colon + 1) else ""
        val parts = head.split(";")
        val params = mutableMapOf<String, String>()
        for (p in parts.drop(1)) {
            val kv = p.split("=", limit = 2)
            if (kv.size == 2) params[kv[0].uppercase()] = kv[1]
        }
        return Triple(parts[0].uppercase(), params, value)
    }

    /** RFC 5545 folding: no line over 75 octets (UTF-8), continuation lines start with a space. */
    private fun fold(line: String): String {
        // Fast ASCII/short-line check before folding.
        if (line.length <= 25) return line
        val sb = StringBuilder(line.length + 16)
        var lineBytes = 0
        var limit = 75
        var i = 0
        val len = line.length
        while (i < len) {
            val ch = line[i]
            val isSurrogatePair = Character.isHighSurrogate(ch) && i + 1 < len && Character.isLowSurrogate(line[i + 1])
            val b = when {
                isSurrogatePair -> 4
                ch.code <= 0x7F -> 1
                ch.code <= 0x7FF -> 2
                else -> 3
            }
            if (lineBytes + b > limit && lineBytes > 0) {
                sb.append("\r\n ")
                lineBytes = 0
                limit = 74
            }
            sb.append(ch)
            if (isSurrogatePair) {
                sb.append(line[i + 1])
                i += 2
            } else {
                i += 1
            }
            lineBytes += b
        }
        return if (limit == 75) line else sb.toString()
    }

    private fun basicDate(d: LocalDate): String = "%04d%02d%02d".format(d.year, d.monthValue, d.dayOfMonth)
    private fun basicTime(m: Int): String = "%02d%02d00".format((m / 60) % 24, m % 60)
    private fun parseBasicDate(s: String): LocalDate =
        LocalDate.of(s.substring(0, 4).toInt(), s.substring(4, 6).toInt(), s.substring(6, 8).toInt())
    private fun escape(s: String): String =
        s.replace("\\", "\\\\").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")
    private fun unescape(s: String): String =
        s.replace("\\n", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")
}

/**
 * Look-check dummy data (v0.5.1): a realistic spread of events relative
 * to "today" so the month grid and timeline can be eyeballed with data
 * in them. Everything carries origin "dummy" (read-only, removed in one
 * go via removeOrigin) and no reminders, so it never notifies and never
 * touches the user's real events.
 */
object DummyData {
    const val ORIGIN = "dummy"

    fun events(today: LocalDate): List<CalEvent> {
        fun timed(id: String, day: LocalDate, sh: Int, sm: Int, eh: Int, em: Int,
                  title: String, owner: Owner, location: String = "") = CalEvent(
            id = id, title = title, date = day,
            startMinutes = sh * 60 + sm, endMinutes = eh * 60 + em,
            owner = owner, location = location, origin = ORIGIN)
        fun allDay(id: String, day: LocalDate, title: String, owner: Owner,
                   endDay: LocalDate = day) = CalEvent(
            id = id, title = title, date = day, startMinutes = null, endMinutes = null,
            owner = owner, endDate = endDay, origin = ORIGIN)
        val t = today
        return listOf(
            timed("dummy-01", t, 8, 0, 8, 20, "れい送り", Owner.COUPLE),
            timed("dummy-02", t, 12, 0, 13, 0, "クリニック", Owner.SELF, "大阪の病院")
                .copy(memo = "保険証を持つ"),
            timed("dummy-03", t, 17, 30, 18, 15, "買い物", Owner.OTHER, "近所のスーパー"),
            allDay("dummy-04", t, "振込の期限", Owner.SELF),
            allDay("dummy-05", t.plusDays(1), "実家に帰省", Owner.COUPLE, t.plusDays(3)),
            timed("dummy-06", t.plusDays(2), 10, 0, 11, 30, "打ち合わせ", Owner.SELF, "オンライン"),
            timed("dummy-07", t.plusDays(2), 12, 30, 13, 30, "ランチ", Owner.COUPLE),
            timed("dummy-08", t.plusDays(4), 9, 0, 10, 0, "市役所", Owner.SELF),
            timed("dummy-09", t.plusDays(4), 10, 30, 11, 30, "歯医者", Owner.SELF, "駅前の歯科"),
            timed("dummy-10", t.plusDays(4), 13, 0, 14, 0, "散髪", Owner.OTHER),
            timed("dummy-11", t.plusDays(4), 15, 0, 16, 30, "書類整理", Owner.SELF),
            timed("dummy-12", t.plusDays(4), 19, 0, 21, 30, "飲み会", Owner.OTHER, "梅田"),
            CalEvent(id = "dummy-13", title = "乗馬レッスン", date = t.plusDays(5),
                startMinutes = 10 * 60, endMinutes = 11 * 60 + 30, owner = Owner.COUPLE,
                location = "クレイン大阪", repeat = Repeat.WEEKLY, repeatCount = 4, origin = ORIGIN),
            timed("dummy-14", t.minusDays(2), 10, 0, 11, 0, "銀行", Owner.SELF),
            timed("dummy-15", t.minusDays(1), 19, 0, 20, 0, "ジム", Owner.SELF),
            timed("dummy-16", t.plusDays(7), 14, 0, 15, 0, "カフェで作業", Owner.SELF),
            timed("dummy-17", t.plusDays(6), 20, 0, 23, 30, "映画", Owner.COUPLE, "シネコン"),
            allDay("dummy-18", t.plusDays(13), "友人の結婚式", Owner.COUPLE),
            CalEvent(id = "dummy-19", title = "家賃の振込", date = t.plusDays(3),
                startMinutes = null, endMinutes = null, owner = Owner.SELF,
                repeat = Repeat.MONTHLY, repeatCount = 3, origin = ORIGIN),
        )
    }
}

/**
 * "Calendars" for the visibility toggles (BASIC2-11): this app treats
 * the owner classification plus the import source as its calendars —
 * 自分 / 2人 / その他 / 取り込み — and each can be shown or hidden.
 * The interpretation is recorded in docs/CONCEPT.md.
 */
object CalendarBuckets {
    const val SELF = "self"
    const val COUPLE = "couple"
    const val OTHER = "other"
    const val IMPORTED = "imported"
    val ALL = listOf(SELF, COUPLE, OTHER, IMPORTED)

    fun of(e: CalEvent): String =
        if (e.origin != "local") IMPORTED
        else when (e.owner) {
            Owner.SELF -> SELF
            Owner.COUPLE -> COUPLE
            Owner.OTHER -> OTHER
        }

    fun prefKey(bucket: String): String = "show_cal_$bucket"
}

/**
 * Per-event / per-calendar colours (GAP-04). A small fixed palette of
 * keys; each key carries a light and a dark ARGB value chosen to stay
 * readable as a small dot/bar on both grounds (the only place colour
 * is spent, per the yohaku design). Purple/pink/gray intentionally
 * match the owner tokens so an explicit choice can also say "the same
 * as my usual colour".
 */
object EventPalette {
    data class Swatch(val key: String, val label: String, val light: Int, val dark: Int)

    val swatches: List<Swatch> = listOf(
        Swatch("purple", "紫", 0xFFAF52DE.toInt(), 0xFFBF5AF2.toInt()),
        Swatch("pink", "ピンク", 0xFFFF2D55.toInt(), 0xFFFF375F.toInt()),
        Swatch("red", "赤", 0xFFD92B2B.toInt(), 0xFFFF6961.toInt()),
        Swatch("orange", "オレンジ", 0xFFE8590C.toInt(), 0xFFFFB25E.toInt()),
        Swatch("amber", "山吹", 0xFFC77D0A.toInt(), 0xFFFFD60A.toInt()),
        Swatch("green", "緑", 0xFF248A3D.toInt(), 0xFF30D158.toInt()),
        Swatch("teal", "水色", 0xFF0E7C86.toInt(), 0xFF5AC8FA.toInt()),
        Swatch("blue", "青", 0xFF3A6BC5.toInt(), 0xFF6EA8FF.toInt()),
        Swatch("gray", "グレー", 0xFF8A8A8E.toInt(), 0xFF8E8E93.toInt()),
    )

    private val swatchByKey: Map<String, Swatch> = swatches.associateBy { it.key }
    private val keyByRgb: Map<Int, String> = buildMap(swatches.size * 2) {
        for (s in swatches) {
            putIfAbsent(s.light and 0xFFFFFF, s.key)
            putIfAbsent(s.dark and 0xFFFFFF, s.key)
        }
    }

    fun swatch(key: String?): Swatch? = if (key == null) null else swatchByKey[key]

    /** ARGB for [key] in the given theme; null when the key is unknown. */
    fun argb(key: String?, night: Boolean): Int? =
        swatch(key)?.let { if (night) it.dark else it.light }

    /** "#RRGGBB" of the light value (the .ics COLOR form). Bit math
     * only, so the palette stays usable from plain JVM unit tests. */
    fun hexOf(key: String): String? = swatch(key)?.let {
        "#%02X%02X%02X".format(
            (it.light shr 16) and 0xFF, (it.light shr 8) and 0xFF, it.light and 0xFF,
        )
    }

    /** Reverse of [hexOf]; also accepts a dark value or a missing '#'. */
    fun keyForHex(hex: String): String? {
        val h = hex.trim().removePrefix("#")
        if (h.length != 6) return null
        val rgb = h.toIntOrNull(16) ?: return null
        return keyByRgb[rgb]
    }

    /**
     * The colour key an event displays with: its own choice first,
     * then its named calendar's colour; null = the owner colour.
     */
    fun resolveKey(e: CalEvent, calendars: List<CalDef>): String? {
        if (e.colorKey != null && swatch(e.colorKey) != null) return e.colorKey
        val cid = e.calendarId ?: return null
        return calendars.firstOrNull { it.id == cid }?.colorKey
    }

    /** O(1) overload using [CalendarBook]'s id index. */
    fun resolveKey(e: CalEvent, book: CalendarBook): String? {
        if (e.colorKey != null && swatch(e.colorKey) != null) return e.colorKey
        val cid = e.calendarId ?: return null
        return book.byId(cid)?.colorKey
    }
}

/** A named local calendar (GAP-11): a name, an optional colour
 * (null = colourless, the owner colour shows through), an id. */
data class CalDef(val id: String, val name: String, val colorKey: String?)

/**
 * The named calendars, kept in their own JSON-Lines file
 * (filesDir/calendars.json) with the same one-broken-line tolerance
 * as the event store. A null file makes it an in-memory book (tests).
 */
class CalendarBook(private val file: File?) {
    private val defs = mutableListOf<CalDef>()
    private val byIdMap = HashMap<String, CalDef>()
    private var loaded = false

    /** Whether the most recent persist failed (USE-04). */
    var lastPersistFailed: Boolean = false
        private set

    fun load() {
        defs.clear()
        byIdMap.clear()
        val f = file
        if (f != null && f.exists()) {
            try {
                for (line in f.readText().lines()) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    try {
                        val o = JSONObject(t)
                        // A colourless calendar stores no "color"
                        // key (or a JSON null): both read as null,
                        // never as a colour the user did not pick.
                        val rawColor = if (o.has("color") && !o.isNull("color")) {
                            o.optString("color").takeIf { it.isNotEmpty() }
                        } else null
                        val def = CalDef(
                            o.getString("id"),
                            o.getString("name"),
                            rawColor,
                        )
                        defs.add(def)
                        byIdMap[def.id] = def
                    } catch (e: Exception) { /* skip one */ }
                }
            } catch (e: Exception) { /* a broken book never blocks the app */ }
        }
        loaded = true
    }

    private fun ensureLoaded() { if (!loaded) load() }

    fun all(): List<CalDef> { ensureLoaded(); return defs.toList() }

    fun byId(id: String?): CalDef? {
        ensureLoaded()
        return if (id == null) null else byIdMap[id]
    }

    fun byName(name: String): CalDef? {
        ensureLoaded()
        return defs.firstOrNull { it.name == name }
    }

    fun upsert(def: CalDef): CalDef {
        ensureLoaded()
        val idx = defs.indexOfFirst { it.id == def.id }
        if (idx >= 0) defs[idx] = def else defs.add(def)
        byIdMap[def.id] = def
        persist()
        return def
    }

    fun remove(id: String): Boolean {
        ensureLoaded()
        val removed = defs.removeAll { it.id == id }
        if (removed) {
            byIdMap.remove(id)
            persist()
        }
        return removed
    }

    /** Replace the whole book (full-backup restore, GAP-08). */
    fun replaceAll(newDefs: List<CalDef>) {
        defs.clear()
        byIdMap.clear()
        defs.addAll(newDefs)
        for (d in newDefs) byIdMap[d.id] = d
        loaded = true
        persist()
    }

    private fun persist() {
        val f = file ?: return
        lastPersistFailed = try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            val sb = StringBuilder()
            for (d in defs) {
                sb.append(JSONObject().apply {
                    put("id", d.id); put("name", d.name); put("color", d.colorKey)
                }.toString()).append("\n")
            }
            tmp.writeText(sb.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(sb.toString())
                tmp.delete()
            }
            false
        } catch (e: Exception) { true /* best-effort, but not silent (USE-04) */ }
    }
}

/**
 * Named event templates (GAP-12): prototypes kept in their own file
 * (filesDir/templates.json), stored as ordinary events. Instantiating
 * a template copies its fields into the editor; the stored date is
 * never applied (a template is a shape, not a day).
 */
class TemplateStore(private val file: File?) {
    private val items = mutableListOf<CalEvent>()
    private var loaded = false

    /** Whether the most recent persist failed (USE-04). */
    var lastPersistFailed: Boolean = false
        private set

    fun load() {
        items.clear()
        val f = file
        if (f != null && f.exists()) {
            try {
                for (line in f.readText().lines()) {
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    try { items.add(JsonEventStore.eventFromJson(JSONObject(t))) }
                    catch (e: Exception) { /* skip one */ }
                }
            } catch (e: Exception) { /* best-effort */ }
        }
        loaded = true
    }

    private fun ensureLoaded() { if (!loaded) load() }

    fun all(): List<CalEvent> { ensureLoaded(); return items.toList() }

    fun add(event: CalEvent) {
        ensureLoaded()
        items.removeAll { it.id == event.id }
        items.add(event)
        persist()
    }

    fun remove(id: String): Boolean {
        ensureLoaded()
        val removed = items.removeAll { it.id == id }
        if (removed) persist()
        return removed
    }

    /** Replace everything (full-backup restore, GAP-08). */
    fun replaceAll(newItems: List<CalEvent>) {
        items.clear()
        items.addAll(newItems)
        loaded = true
        persist()
    }

    private fun persist() {
        val f = file ?: return
        lastPersistFailed = try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            val sb = StringBuilder()
            for (e in items) sb.append(JsonEventStore.eventToJson(e).toString()).append("\n")
            tmp.writeText(sb.toString())
            if (!tmp.renameTo(f)) {
                f.writeText(sb.toString())
                tmp.delete()
            }
            false
        } catch (e: Exception) { true /* best-effort, but not silent (USE-04) */ }
    }
}

/**
 * Day grouping for the agenda (list) view (GAP-01): occurrences are
 * spread over every day they cover (clamped to the window), each day
 * in cell order, and days without events are kept with an empty list
 * so an empty day still reads as empty.
 */
object AgendaLogic {
    fun group(
        occurrences: List<CalEvent>, from: LocalDate, to: LocalDate,
    ): List<Pair<LocalDate, List<CalEvent>>> {
        val byDay = mutableMapOf<LocalDate, MutableList<CalEvent>>()
        for (occ in occurrences) {
            var d = maxOf(occ.date, from)
            val last = minOf(occ.endDate, to)
            while (!d.isAfter(last)) {
                byDay.getOrPut(d) { mutableListOf() }.add(occ)
                d = d.plusDays(1)
            }
        }
        val out = mutableListOf<Pair<LocalDate, List<CalEvent>>>()
        var d = from
        while (!d.isAfter(to)) {
            out.add(d to CellLogic.sortedForCell(byDay[d].orEmpty(), d))
            d = d.plusDays(1)
        }
        return out
    }
}

/** Everything a full backup carries (GAP-08). */
data class BackupData(
    val events: List<CalEvent>,
    val trash: List<TrashEntry>,
    val calendars: List<CalDef>,
    val templates: List<CalEvent>,
    val settings: Map<String, String>,
)

/**
 * Full backup / restore (GAP-08): one JSON document holding every
 * event (with the app's own fields intact, unlike .ics), the trash
 * bin, the named calendars, the templates, and a flat map of the
 * settings the caller chose to include. The iCal subscription URL is
 * deliberately NOT part of it — that address is a secret, and a
 * backup file is exactly the kind of file that gets shared around.
 */
object BackupCodec {
    const val FORMAT = "yotei-backup"
    const val VERSION = 1

    fun export(data: BackupData): String {
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", VERSION)
        root.put("events", JSONArray().apply {
            data.events.forEach { put(JsonEventStore.eventToJson(it)) }
        })
        root.put("trash", JSONArray().apply {
            data.trash.forEach { entry ->
                put(JSONObject().apply {
                    put("deletedAt", entry.deletedAtMillis)
                    put("event", JsonEventStore.eventToJson(entry.event))
                })
            }
        })
        root.put("calendars", JSONArray().apply {
            data.calendars.forEach { d ->
                put(JSONObject().apply {
                    put("id", d.id); put("name", d.name); put("color", d.colorKey)
                })
            }
        })
        root.put("templates", JSONArray().apply {
            data.templates.forEach { put(JsonEventStore.eventToJson(it)) }
        })
        root.put("settings", JSONObject(data.settings))
        return root.toString()
    }

    /** Null when the text is not a backup of ours. Broken entries are
     * skipped one by one, like the event store does. */
    fun parse(text: String): BackupData? {
        val root = try { JSONObject(text) } catch (e: Exception) { return null }
        if (root.optString("format") != FORMAT) return null
        fun eventsOf(key: String): List<CalEvent> {
            val arr = root.optJSONArray(key) ?: return emptyList()
            val out = mutableListOf<CalEvent>()
            for (i in 0 until arr.length()) {
                try { out.add(JsonEventStore.eventFromJson(arr.getJSONObject(i))) }
                catch (e: Exception) { /* skip one */ }
            }
            return out
        }
        val trash = mutableListOf<TrashEntry>()
        root.optJSONArray("trash")?.let { arr ->
            for (i in 0 until arr.length()) {
                try {
                    val o = arr.getJSONObject(i)
                    trash.add(TrashEntry(
                        JsonEventStore.eventFromJson(o.getJSONObject("event")),
                        o.getLong("deletedAt"),
                    ))
                } catch (e: Exception) { /* skip one */ }
            }
        }
        val calendars = mutableListOf<CalDef>()
        root.optJSONArray("calendars")?.let { arr ->
            for (i in 0 until arr.length()) {
                try {
                    val o = arr.getJSONObject(i)
                    val rawColor = if (o.has("color") && !o.isNull("color")) {
                        o.optString("color").takeIf { it.isNotEmpty() }
                    } else null
                    calendars.add(CalDef(o.getString("id"), o.getString("name"), rawColor))
                } catch (e: Exception) { /* skip one */ }
            }
        }
        val settings = mutableMapOf<String, String>()
        root.optJSONObject("settings")?.let { obj ->
            for (key in obj.keys()) settings[key] = obj.optString(key)
        }
        return BackupData(eventsOf("events"), trash, calendars, eventsOf("templates"), settings)
    }
}
