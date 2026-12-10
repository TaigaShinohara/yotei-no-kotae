package com.taigashinohara.yoteinokotae

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Data-layer tests for the v0.12.0 gap work (docs/REVIEW_GAP_v1.md):
 * per-event colour / URL / named calendar storage, "this occurrence
 * only" edit and delete, full backup round trips, the agenda
 * grouping, and owner-filtered search.
 */
class GapTest {
    private fun newCore(): CalendarCore = CalendarCore(InMemoryEventStore()).apply { load() }
    private val day: LocalDate = LocalDate.of(2026, 12, 10) // Thursday

    @Test fun colorUrlCalendarSurviveJsonRoundTrip() {
        val core = newCore()
        val e = core.create(
            "会議", day, 10 * 60, 11 * 60,
            colorKey = "teal", url = "https://example.com/meet", calendarId = "cal-1"
        )
        val back = JsonEventStore.eventFromJson(JsonEventStore.eventToJson(e))
        assertEquals("teal", back.colorKey)
        assertEquals("https://example.com/meet", back.url)
        assertEquals("cal-1", back.calendarId)
    }

    @Test fun legacyJsonWithoutNewFieldsReadsDefaults() {
        val core = newCore()
        val e = core.create("会議", day, 10 * 60, 11 * 60)
        val json = JsonEventStore.eventToJson(e)
        json.remove("color"); json.remove("url"); json.remove("cal")
        val back = JsonEventStore.eventFromJson(json)
        assertNull(back.colorKey)
        assertEquals("", back.url)
        assertNull(back.calendarId)
    }

    @Test fun allDayEventStaysAllDayThroughJsonAndBackup() {
        val core = newCore()
        val e = core.create("帰省", day, null, null)
        assertTrue(e.isAllDay)
        val back = JsonEventStore.eventFromJson(JsonEventStore.eventToJson(e))
        assertTrue(back.isAllDay)
        val parsed = BackupCodec.parse(
            BackupCodec.export(BackupData(listOf(e), emptyList(), emptyList(), emptyList(), emptyMap()))
        )
        assertNotNull(parsed)
        assertTrue(parsed!!.events.single().isAllDay)
    }

    @Test fun icsCarriesColorUrlAndCalendarName() {
        val core = newCore()
        val e = core.create(
            "会議", day, 10 * 60, 11 * 60,
            colorKey = "teal", url = "https://example.com/meet", calendarId = "cal-1"
        )
        val text = IcsCodec.export(listOf(e), mapOf("cal-1" to "仕事"))
        assertTrue(text.contains("URL"))
        assertTrue(text.contains("example.com/meet"))
        assertTrue(text.contains("X-YOTEI-CALENDAR"))
        val imported = IcsCodec.import(text, calendarIdForName = { name ->
            if (name == "仕事") "cal-1" else null
        })
        assertEquals(1, imported.size)
        assertEquals("teal", imported[0].colorKey)
        assertEquals("https://example.com/meet", imported[0].url)
        assertEquals("cal-1", imported[0].calendarId)
    }

    @Test fun deleteOccurrenceRemovesOnlyThatDay() {
        val core = newCore()
        val series = core.create("定例", day, 10 * 60, 11 * 60, repeat = Repeat.WEEKLY)
        val second = day.plusDays(7)
        assertTrue(core.deleteOccurrence(series.id, second))
        val dates = core.eventsBetween(day, day.plusDays(21)).map { it.date }
        assertTrue(day in dates)
        assertFalse(second in dates)
        assertTrue(day.plusDays(14) in dates)
        // The series itself is untouched.
        assertNotNull(core.get(series.id))
        // A non-recurring event refuses occurrence deletion.
        val single = core.create("単発", day, 12 * 60, 13 * 60)
        assertFalse(core.deleteOccurrence(single.id, day))
    }

    @Test fun detachOccurrenceSplitsEditedSingleEvent() {
        val core = newCore()
        val series = core.create("定例", day, 10 * 60, 11 * 60, repeat = Repeat.WEEKLY)
        val occDate = day.plusDays(7)
        val occ = Recurrence.occurrences(series, occDate, occDate).single()
        val edited = occ.copy(title = "臨時会議", startMinutes = 15 * 60, endMinutes = 16 * 60)
        val saved = core.detachOccurrence(series.id, occDate, edited)
        assertNotNull(saved)
        assertEquals("臨時会議", saved!!.title)
        assertEquals(Repeat.NONE, saved.repeat)
        assertEquals(occDate, saved.date)
        assertEquals(15 * 60, saved.startMinutes)
        // The series no longer shows that day; the standalone does.
        val onThatDay = core.eventsOn(occDate)
        assertEquals(1, onThatDay.size)
        assertEquals("臨時会議", onThatDay[0].title)
        // Neighbouring occurrences are intact.
        assertEquals("定例", core.eventsOn(day)[0].title)
        assertEquals("定例", core.eventsOn(day.plusDays(14))[0].title)
    }

    @Test fun backupRoundTripKeepsEverything() {
        val core = newCore()
        val cal = CalDef("cal-1", "仕事", "teal")
        val e = core.create(
            "会議", day, 10 * 60, 11 * 60,
            colorKey = "pink", url = "https://example.com", calendarId = "cal-1"
        )
        val trashed = core.create("消す予定", day, 12 * 60, 13 * 60)
        val data = BackupData(
            events = listOf(e),
            trash = listOf(TrashEntry(trashed, 123456789L)),
            calendars = listOf(cal),
            templates = listOf(e.copy(id = "tpl-1", title = "会議テンプレ")),
            settings = mapOf("show_holidays" to "0", "default_duration" to "90")
        )
        val parsed = BackupCodec.parse(BackupCodec.export(data))
        assertNotNull(parsed)
        parsed!!
        assertEquals("pink", parsed.events.single().colorKey)
        assertEquals("cal-1", parsed.events.single().calendarId)
        assertEquals("消す予定", parsed.trash.single().event.title)
        assertEquals(123456789L, parsed.trash.single().deletedAtMillis)
        assertEquals("仕事", parsed.calendars.single().name)
        assertEquals("teal", parsed.calendars.single().colorKey)
        assertEquals("会議テンプレ", parsed.templates.single().title)
        assertEquals("0", parsed.settings["show_holidays"])
        assertEquals("90", parsed.settings["default_duration"])
    }

    @Test fun backupParseRejectsForeignText() {
        assertNull(BackupCodec.parse("{\"hello\":1}"))
        assertNull(BackupCodec.parse("not json at all"))
    }

    @Test fun colorlessCalendarSurvivesFileRoundTrip() {
        // Guards the parse rule: a calendar saved without a colour
        // must not come back wearing one.
        val file = File.createTempFile("yotei-calendars", ".json")
        try {
            val book = CalendarBook(file)
            book.upsert(CalDef("a", "色なし", null))
            book.upsert(CalDef("b", "色つき", "green"))
            val reloaded = CalendarBook(file).apply { load() }
            assertNull(reloaded.byId("a")!!.colorKey)
            assertEquals("green", reloaded.byId("b")!!.colorKey)
            assertEquals("色つき", reloaded.byName("色つき")!!.name)
            assertTrue(reloaded.remove("b"))
            assertNull(CalendarBook(file).apply { load() }.byId("b"))
        } finally {
            file.delete()
        }
    }

    @Test fun templateStoreCrud() {
        val store = TemplateStore(null)
        val core = newCore()
        val proto = core.create("週次定例", day, 10 * 60, 11 * 60, location = "会議室")
        store.add(proto)
        assertEquals(1, store.all().size)
        assertEquals("会議室", store.all()[0].location)
        assertTrue(store.remove(proto.id))
        assertEquals(0, store.all().size)
        store.replaceAll(listOf(proto))
        assertEquals(1, store.all().size)
    }

    @Test fun replaceAllSwapsTheWholeCore() {
        val core = newCore()
        core.create("古い予定", day, 9 * 60, 10 * 60)
        val other = newCore()
        val fresh = other.create("新しい予定", day, 10 * 60, 11 * 60)
        core.replaceAll(listOf(fresh))
        assertEquals(1, core.all().size)
        assertEquals("新しい予定", core.all()[0].title)
    }

    @Test fun agendaGroupExpandsMultiDayAndKeepsEmptyDays() {
        val core = newCore()
        val trip = core.create("旅行", day, null, null, endDate = day.plusDays(2))
        val occs = core.eventsBetween(day, day.plusDays(3))
        val grouped = AgendaLogic.group(occs, day, day.plusDays(3))
        assertEquals(4, grouped.size)
        assertEquals(listOf("旅行"), grouped[0].second.map { it.title })
        assertEquals(listOf("旅行"), grouped[1].second.map { it.title })
        assertEquals(listOf("旅行"), grouped[2].second.map { it.title })
        assertTrue(grouped[3].second.isEmpty())
        assertEquals(day, grouped[0].first)
        assertEquals(trip.id, grouped[2].second[0].id)
    }

    @Test fun searchOccurrencesFiltersByOwner() {
        val core = newCore()
        core.create("自分の会議", day, 10 * 60, 11 * 60, owner = Owner.SELF)
        core.create("2人の会議", day, 12 * 60, 13 * 60, owner = Owner.COUPLE)
        val all = core.searchOccurrences("会議", day.minusDays(1), day.plusDays(1))
        assertEquals(2, all.size)
        val mine = core.searchOccurrences("会議", day.minusDays(1), day.plusDays(1), setOf(Owner.SELF))
        assertEquals(1, mine.size)
        assertEquals("自分の会議", mine[0].title)
    }

    @Test fun paletteResolutionPrefersEventThenCalendarThenOwner() {
        val cals = listOf(CalDef("cal-1", "仕事", "teal"), CalDef("cal-2", "無色", null))
        val core = newCore()
        val own = core.create("a", day, 9 * 60, 10 * 60, colorKey = "pink", calendarId = "cal-1")
        assertEquals("pink", EventPalette.resolveKey(own, cals))
        val viaCal = core.create("b", day, 9 * 60, 10 * 60, calendarId = "cal-1")
        assertEquals("teal", EventPalette.resolveKey(viaCal, cals))
        val plain = core.create("c", day, 9 * 60, 10 * 60, calendarId = "cal-2")
        assertNull(EventPalette.resolveKey(plain, cals))
        // Palette hex round trip (the .ics COLOR form).
        assertEquals("teal", EventPalette.keyForHex(EventPalette.hexOf("teal")!!))
    }
}
