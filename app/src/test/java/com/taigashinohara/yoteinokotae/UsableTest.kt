package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Usability audit fixes (docs/REVIEW_USABLE_v1.md, USE-01..13):
 * automatic backups, batched writes, recurrence skip-ahead, save
 * failure surfacing, deterministic UID-less imports, .bak recovery,
 * date edges (DST / new year), and a 2,000-event scale smoke test.
 */
class UsableTest {

    // ---------- USE-03: skip-ahead equivalence ----------

    /** Independent day-by-day reference for the pre-fix walk. */
    private fun isOccurrenceDay(e: CalEvent, d: LocalDate): Boolean {
        if (d.isBefore(e.date)) return false
        return when (e.repeat) {
            Repeat.DAILY -> ChronoUnit.DAYS.between(e.date, d) % e.repeatInterval == 0L
            Repeat.WEEKLY -> {
                val monday0 = e.date.minusDays((e.date.dayOfWeek.value - 1).toLong())
                val monday = d.minusDays((d.dayOfWeek.value - 1).toLong())
                val weeks = ChronoUnit.WEEKS.between(monday0, monday)
                if (weeks % e.repeatInterval != 0L) false
                else {
                    val days = if (e.repeatDays.isEmpty()) setOf(e.date.dayOfWeek.value) else e.repeatDays
                    d.dayOfWeek.value in days || d == e.date
                }
            }
            Repeat.MONTHLY -> {
                val months = ChronoUnit.MONTHS.between(YearMonth.from(e.date), YearMonth.from(d))
                if (months % e.repeatInterval != 0L) false
                else {
                    val ordinal = e.repeatWeekOfMonth
                    if (ordinal != null) {
                        val dow = e.repeatDays.firstOrNull() ?: e.date.dayOfWeek.value
                        d == Recurrence.nthWeekday(YearMonth.from(d), dow, ordinal)
                    } else {
                        d.dayOfMonth == minOf(e.date.dayOfMonth, YearMonth.from(d).lengthOfMonth())
                    }
                }
            }
            Repeat.YEARLY -> {
                val years = (d.year - e.date.year).toLong()
                years % e.repeatInterval == 0L && d.month == e.date.month &&
                    d.dayOfMonth == minOf(e.date.dayOfMonth, YearMonth.from(d).lengthOfMonth())
            }
            Repeat.NONE -> d == e.date
        }
    }

    private fun referenceOccurrences(
        e: CalEvent, from: LocalDate, to: LocalDate,
    ): List<Pair<LocalDate, LocalDate>> {
        if (e.repeat == Repeat.NONE) {
            return if (!e.endDate.isBefore(from) && !e.date.isAfter(to) && e.date !in e.excludedDates) {
                listOf(e.date to e.endDate)
            } else emptyList()
        }
        val span = ChronoUnit.DAYS.between(e.date, e.endDate)
        val out = mutableListOf<Pair<LocalDate, LocalDate>>()
        var generated = 0
        var d = e.date
        val hardEnd = if (e.repeatUntil != null && e.repeatUntil.isBefore(to)) e.repeatUntil else to
        while (!d.isAfter(hardEnd)) {
            if (isOccurrenceDay(e, d)) {
                if (e.repeatCount != null && generated >= e.repeatCount) break
                generated++
                if (d !in e.excludedDates) {
                    val end = d.plusDays(span)
                    if (!end.isBefore(from)) out.add(d to end)
                }
            }
            d = d.plusDays(1)
        }
        return out
    }

    @Test fun skipAheadMatchesWalkFromZero() {
        val series = listOf(
            CalEvent("a", "毎日", LocalDate.of(2020, 1, 1), 9 * 60, 10 * 60, repeat = Repeat.DAILY),
            CalEvent("b", "3日ごと", LocalDate.of(2020, 2, 29), 9 * 60, 10 * 60,
                repeat = Repeat.DAILY, repeatInterval = 3, repeatCount = 500),
            CalEvent("c", "毎日・除外あり", LocalDate.of(2023, 5, 10), null, null,
                repeat = Repeat.DAILY,
                excludedDates = setOf(LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 31))),
            CalEvent("d", "複数日・毎日", LocalDate.of(2022, 6, 1), 9 * 60, 10 * 60,
                endDate = LocalDate.of(2022, 6, 6), repeat = Repeat.DAILY),
            CalEvent("e", "月水金", LocalDate.of(2020, 1, 6), 12 * 60, 13 * 60,
                repeat = Repeat.WEEKLY, repeatDays = setOf(1, 3, 5)),
            CalEvent("f", "火曜のみ・開始は水曜", LocalDate.of(2020, 1, 1), 12 * 60, 13 * 60,
                repeat = Repeat.WEEKLY, repeatDays = setOf(2), repeatCount = 300),
            CalEvent("g", "隔週・週末", LocalDate.of(2021, 3, 3), 12 * 60, 13 * 60,
                repeat = Repeat.WEEKLY, repeatInterval = 2, repeatDays = setOf(6, 7),
                repeatUntil = LocalDate.of(2027, 6, 30)),
            CalEvent("h", "毎週・除外あり", LocalDate.of(2024, 4, 1), 12 * 60, 13 * 60,
                repeat = Repeat.WEEKLY,
                excludedDates = setOf(LocalDate.of(2026, 12, 7), LocalDate.of(2027, 1, 4))),
            CalEvent("i", "毎月31日", LocalDate.of(2021, 1, 31), null, null, repeat = Repeat.MONTHLY),
            CalEvent("j", "毎年うるう日", LocalDate.of(2020, 2, 29), null, null, repeat = Repeat.YEARLY),
            CalEvent("k", "毎月第2月曜", LocalDate.of(2021, 1, 11), 9 * 60, 10 * 60,
                repeat = Repeat.MONTHLY, repeatWeekOfMonth = 2, repeatDays = setOf(1)),
        )
        val windows = listOf(
            LocalDate.of(2026, 12, 1) to LocalDate.of(2026, 12, 31),
            LocalDate.of(2026, 12, 20) to LocalDate.of(2027, 2, 28),
            LocalDate.of(2019, 1, 1) to LocalDate.of(2019, 12, 31),
            LocalDate.of(2028, 2, 1) to LocalDate.of(2028, 3, 31),
        )
        for (e in series) {
            for ((from, to) in windows) {
                val expected = referenceOccurrences(e, from, to)
                val actual = Recurrence.occurrences(e, from, to).map { it.date to it.endDate }
                assertEquals("${e.id} @ $from..$to", expected, actual)
            }
        }
    }

    @Test fun skipAheadKeepsCountSemanticsAcrossTheJump() {
        // Mon/Wed/Fri, 7 occurrences from Mon 2026-11-30: the window
        // starts mid-series, after the skip — the remaining count
        // must still be exact.
        val e = CalEvent("x", "月水金・全7回", LocalDate.of(2026, 11, 30), 9 * 60, 10 * 60,
            repeat = Repeat.WEEKLY, repeatDays = setOf(1, 3, 5), repeatCount = 7)
        val dates = Recurrence.occurrences(e, LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 31))
            .map { it.date }
        assertEquals(
            listOf(LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 14)),
            dates,
        )
        // A count exhausted years before the window yields nothing.
        val done = CalEvent("y", "毎日・全10回", LocalDate.of(2020, 1, 1), 9 * 60, 10 * 60,
            repeat = Repeat.DAILY, repeatCount = 10)
        assertTrue(Recurrence.occurrences(done, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)).isEmpty())
    }

    // ---------- USE-02: batched writes ----------

    private class CountingStore : EventStore {
        private var data: List<CalEvent> = emptyList()
        var writes = 0
        override fun readAll(): List<CalEvent> = data
        override fun writeAll(events: List<CalEvent>): Boolean { writes++; data = events.toList(); return true }
    }

    @Test fun upsertAllPersistsOnce() {
        val store = CountingStore()
        val core = CalendarCore(store).apply { load() }
        val batch = (1..50).map { i ->
            CalEvent("b$i", "予定$i", LocalDate.of(2026, 12, 1).plusDays(i.toLong()), 9 * 60, 10 * 60)
        }
        core.upsertAll(batch)
        assertEquals(1, store.writes)
        assertEquals(50, core.all().size)
        // Re-importing the same batch updates in place, still 1 write.
        core.upsertAll(batch.map { it.copy(title = it.title + "・改") })
        assertEquals(2, store.writes)
        assertEquals(50, core.all().size)
        assertEquals("予定1・改", core.get("b1")?.title)
    }

    // ---------- USE-07: deterministic ids for UID-less events ----------

    @Test fun uidLessIcsImportDoesNotDuplicate() {
        val text = """
            BEGIN:VCALENDAR
            VERSION:2.0
            PRODID:-//Someone//Cal//EN
            BEGIN:VEVENT
            DTSTART:20261225T150000
            DTEND:20261225T160000
            SUMMARY:美容室
            END:VEVENT
            BEGIN:VEVENT
            DTSTART;VALUE=DATE:20261231
            DTEND;VALUE=DATE:20270101
            SUMMARY:大掃除
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val first = IcsCodec.import(text)
        val second = IcsCodec.import(text)
        assertEquals(2, first.size)
        assertEquals(first.map { it.id }, second.map { it.id })
        assertTrue(first.all { it.id.startsWith("ics-") })
        // Through the core: importing the same file twice updates.
        val core = CalendarCore(InMemoryEventStore()).apply { load() }
        core.upsertAll(first)
        core.upsertAll(IcsCodec.import(text))
        assertEquals(2, core.all().size)
    }

    // ---------- USE-08: .bak recovery ----------

    @Test fun corruptMainStoreFallsBackToBak() {
        val dir = java.nio.file.Files.createTempDirectory("yotei-store").toFile()
        val file = File(dir, "events.json")
        val store = JsonEventStore(file)
        val a = listOf(CalEvent("a", "前の世代", LocalDate.of(2026, 12, 1), 9 * 60, 10 * 60))
        val b = listOf(CalEvent("b", "今の世代", LocalDate.of(2026, 12, 2), 9 * 60, 10 * 60))
        assertTrue(store.writeAll(a))
        assertTrue(store.writeAll(b)) // a is now in events.json.bak
        assertEquals(listOf("b"), store.readAll().map { it.id })
        // Main file damaged beyond recognition: the backup generation
        // is the truth, not an empty calendar.
        file.writeText("これは壊れたファイルです\n{{{json ではない\n")
        assertEquals(listOf("a"), store.readAll().map { it.id })
        // A legitimately emptied store is a zero-byte file and stays empty.
        assertTrue(store.writeAll(emptyList()))
        assertTrue(store.readAll().isEmpty())
    }

    // ---------- USE-04: save failure surfacing ----------

    @Test fun saveFailureIsReportedNotSwallowed() {
        val dir = java.nio.file.Files.createTempDirectory("yotei-fail").toFile()
        val blocker = File(dir, "blocker").apply { writeText("x") }
        val store = JsonEventStore(File(blocker, "events.json"))
        val core = CalendarCore(store).apply { load() }
        assertFalse(core.lastPersistFailed)
        core.create("保存できない予定", LocalDate.of(2026, 12, 10), 9 * 60, 10 * 60)
        assertTrue(core.lastPersistFailed)
        // A healthy store reports success.
        val okCore = CalendarCore(InMemoryEventStore()).apply { load() }
        okCore.create("保存できる予定", LocalDate.of(2026, 12, 10), 9 * 60, 10 * 60)
        assertFalse(okCore.lastPersistFailed)
    }

    // ---------- USE-01: automatic backups ----------

    private fun sampleBackup(eventCount: Int): BackupData = BackupData(
        events = (1..eventCount).map { i ->
            CalEvent("e$i", "予定$i", LocalDate.of(2026, 12, 1).plusDays(i.toLong()), 9 * 60, 10 * 60)
        },
        trash = listOf(TrashEntry(CalEvent("t1", "消した予定", LocalDate.of(2026, 11, 1), null, null), 123L)),
        calendars = listOf(CalDef("c1", "仕事", "blue")),
        templates = listOf(CalEvent("tpl", "型", LocalDate.of(2026, 1, 1), 9 * 60, 10 * 60)),
        settings = mapOf("show_holidays" to "1"),
    )

    @Test fun autoBackupDailyGatingPruningAndRoundTrip() {
        val dir = File(java.nio.file.Files.createTempDirectory("yotei-autobak").toFile(), "autobackup")
        val t0 = 1_767_000_000_000L
        assertTrue(AutoBackup.maybeDaily(dir, t0) { sampleBackup(3) })
        assertEquals(1, AutoBackup.generations(dir).size)
        // Within a day: no new generation.
        assertFalse(AutoBackup.maybeDaily(dir, t0 + 60_000L) { sampleBackup(3) })
        assertEquals(1, AutoBackup.generations(dir).size)
        // A day later: a new generation.
        assertTrue(AutoBackup.maybeDaily(dir, t0 + AutoBackup.INTERVAL_MILLIS + 1) { sampleBackup(5) })
        assertEquals(2, AutoBackup.generations(dir).size)
        // Snapshots prune to the newest KEEP generations.
        var t = t0 + AutoBackup.INTERVAL_MILLIS + 2
        repeat(10) { AutoBackup.snapshot(dir, t, sampleBackup(1)); t += 1000L }
        val gens = AutoBackup.generations(dir)
        assertEquals(AutoBackup.KEEP, gens.size)
        assertTrue(gens.zipWithNext().all { (a, b) -> a.first > b.first }) // newest first
        // The newest generation parses back with everything inside.
        val restored = AutoBackup.read(gens.first().second)
        assertNotNull(restored)
        assertEquals(1, restored!!.events.size)
        val oldest = AutoBackup.read(gens.last().second)
        assertNotNull(oldest)
        assertEquals(1, oldest!!.calendars.size)
        assertEquals("仕事", oldest.calendars[0].name)
        assertEquals(1, oldest.trash.size)
        assertEquals("1", oldest.settings["show_holidays"])
    }

    // ---------- USE-13: date edges (DST / new year) ----------

    @Test fun dstConversionKeepsWallTimeAcrossSpringForward() {
        val ny = ZoneId.of("America/New_York")
        val tokyo = ZoneId.of("Asia/Tokyo")
        // 2026-03-01 10:00 in New York is EST (UTC-5) → 2026-03-02 00:00 in Tokyo.
        val before = CalEvent("est", "EST側", LocalDate.of(2026, 3, 1), 10 * 60, 11 * 60, zoneId = ny.id)
        val c1 = TzConvert.convert(before, tokyo)
        assertEquals(LocalDate.of(2026, 3, 2), c1.date)
        assertEquals(0, c1.startMinutes)
        // 2026-03-08 10:00 is EDT (UTC-4) after the 02:00 spring-forward → 23:00 in Tokyo.
        val after = CalEvent("edt", "EDT側", LocalDate.of(2026, 3, 8), 10 * 60, 11 * 60, zoneId = ny.id)
        val c2 = TzConvert.convert(after, tokyo)
        assertEquals(LocalDate.of(2026, 3, 8), c2.date)
        assertEquals(23 * 60, c2.startMinutes)
        // A time inside the gap (02:30 does not exist that day) still
        // converts to a sane instant instead of crashing.
        val gap = CalEvent("gap", "存在しない時刻", LocalDate.of(2026, 3, 8), 2 * 60 + 30, 3 * 60 + 30, zoneId = ny.id)
        val c3 = TzConvert.convert(gap, tokyo)
        assertEquals(LocalDate.of(2026, 3, 8), c3.date)
        assertEquals(16 * 60 + 30, c3.startMinutes)
    }

    @Test fun weeklySeriesCrossesNewYear() {
        val e = CalEvent("ny", "年末年始の毎週", LocalDate.of(2026, 12, 28), 10 * 60, 11 * 60,
            repeat = Repeat.WEEKLY)
        val dates = Recurrence.occurrences(e, LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 11))
            .map { it.date }
        assertEquals(
            listOf(LocalDate.of(2026, 12, 28), LocalDate.of(2027, 1, 4), LocalDate.of(2027, 1, 11)),
            dates,
        )
    }

    // ---------- Scale smoke (audit measurements, generous bounds) ----------

    @Test fun twoThousandEventsStayUsable() {
        val base = LocalDate.of(2023, 1, 1)
        val events = mutableListOf<CalEvent>()
        for (i in 0 until 1200) {
            events.add(CalEvent("s$i", "予定$i", base.plusDays((i * 37L) % 1400), 9 * 60, 10 * 60, memo = "メモ$i 会議"))
        }
        for (i in 0 until 300) {
            events.add(CalEvent("d$i", "毎日$i", base.plusDays((i * 11L) % 900), 7 * 60, 8 * 60, repeat = Repeat.DAILY))
        }
        for (i in 0 until 300) {
            events.add(CalEvent("w$i", "毎週$i", base.plusDays((i * 13L) % 900), 12 * 60, 13 * 60, repeat = Repeat.WEEKLY))
        }
        for (i in 0 until 200) {
            events.add(CalEvent("m$i", "毎月$i", base.plusDays((i * 17L) % 900), null, null, repeat = Repeat.MONTHLY))
        }
        assertEquals(2000, events.size)
        val core = CalendarCore(InMemoryEventStore(events)).apply { load() }
        val t0 = System.nanoTime()
        val month = core.eventsIn(YearMonth.of(2026, 12))
        val monthMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("month expansion took ${monthMs}ms", monthMs < 2000)
        assertTrue(month.isNotEmpty())
        val dir = java.nio.file.Files.createTempDirectory("yotei-scale").toFile()
        val store = JsonEventStore(File(dir, "events.json"))
        val t1 = System.nanoTime()
        assertTrue(store.writeAll(events))
        val readBack = store.readAll()
        val storeMs = (System.nanoTime() - t1) / 1_000_000
        assertTrue("store round trip took ${storeMs}ms", storeMs < 5000)
        assertEquals(2000, readBack.size)
    }
}
