package com.taigashinohara.yoteinokotae

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class CoreTest {
    private fun newCore(): CalendarCore = CalendarCore(InMemoryEventStore()).apply { load() }
    private val day: LocalDate = LocalDate.of(2026, 12, 10)

    @Test fun createAndListByMonth() {
        val core = newCore()
        core.create("クリニック", day, 12 * 60, 13 * 60)
        core.create("乗馬", day.plusDays(1), 10 * 60, 11 * 60)
        core.create("先月の予定", day.minusMonths(1), 9 * 60, 10 * 60)
        assertEquals(2, core.eventsIn(YearMonth.of(2026, 12)).size)
        assertEquals(1, core.eventsOn(day).size)
    }

    @Test fun createIsIdempotentByKey() {
        val core = newCore()
        val a = core.create("クリニック", day, 12 * 60, 13 * 60, idempotencyKey = "k1")
        val b = core.create("クリニック", day, 12 * 60, 13 * 60, idempotencyKey = "k1")
        assertEquals(a.id, b.id)
        assertEquals(1, core.all().size)
    }

    @Test fun deleteAndRestore() {
        val core = newCore()
        val e = core.create("クリニック", day, 12 * 60, 13 * 60)
        val removed = core.delete(e.id)
        assertNotNull(removed)
        assertNull(core.get(e.id))
        core.restore(removed!!)
        assertNotNull(core.get(e.id))
    }

    @Test fun searchAndBusy() {
        val core = newCore()
        core.create("クリニック", day, 12 * 60, 13 * 60, location = "大阪")
        assertEquals(1, core.search("クリ").size)
        assertEquals(1, core.busyOn(day, 12 * 60 + 30, 14 * 60).size)
        assertEquals(0, core.busyOn(day, 14 * 60, 15 * 60).size)
    }

    @Test fun nextEventSkipsPast() {
        val core = newCore()
        core.create("終わった予定", day, 8 * 60, 9 * 60)
        val next = core.create("次の予定", day, 15 * 60, 16 * 60)
        assertEquals(next.id, core.nextEvent(day, 10 * 60)?.id)
    }

    @Test fun aTripGivesWayToTodaysEvents() {
        val core = newCore()
        val trip = core.create("温泉旅行", day.minusDays(1), null, null, endDate = day.plusDays(1))
        val dinner = core.create("夕食", day, 18 * 60, 19 * 60)
        core.create("歯医者", day.plusDays(1), 10 * 60, 11 * 60)
        fun next(now: Int) = core.nextEvent(day, now)!!
        assertEquals(dinner.id, next(9 * 60).id)
        val rest = GlanceLogic.remaining(core.eventsOn(day), next(9 * 60), day, 9 * 60)
        assertEquals(listOf("終日 温泉旅行"), rest.map { "${GlanceLogic.timeOn(it, day)} ${it.title}" })
        // With nothing else left today, the trip itself, as today's.
        assertEquals(trip.id, next(20 * 60).id)
        assertEquals("終日", GlanceLogic.timeOn(next(20 * 60), day))
    }

    @Test fun aNightShiftSaysWhenItEnds() {
        val core = newCore()
        val night = core.create("夜勤", day.minusDays(1), 22 * 60, 6 * 60, endDate = day)
        assertEquals(night.id, core.nextEvent(day, 60)?.id)
        assertEquals("6:00まで", GlanceLogic.timeOn(night, day))
        val meeting = core.create("会議", day, 10 * 60, 11 * 60)
        assertEquals(meeting.id, core.nextEvent(day, 60)?.id)
        fun rest(now: Int) = GlanceLogic.remaining(core.eventsOn(day), meeting, day, now).map { it.title }
        assertEquals(listOf("夜勤"), rest(60))
        assertEquals(emptyList<String>(), rest(7 * 60))
    }

    @Test fun anEventPastMidnightIsListedByTheTimeItTakesThatDay() {
        val next = day.plusDays(1)
        val events = listOf(
            CalEvent("1", "夕食", next, 18 * 60, 19 * 60),
            CalEvent("2", "夜勤", day, 22 * 60, 6 * 60, endDate = next),
            CalEvent("3", "朝会", next, 8 * 60, 9 * 60),
            CalEvent("4", "出張", day, 9 * 60, 18 * 60, endDate = day.plusDays(2)),
            CalEvent("5", "記念日", next, null, null),
        )
        fun order(d: LocalDate) =
            CellLogic.sortedForCell(events.filter { !it.date.isAfter(d) && !it.endDate.isBefore(d) }, d).map { it.title }
        assertEquals(listOf("出張", "夜勤"), order(day))
        // A day the trip fills whole reads as all-day, like the all-day event.
        assertEquals(setOf("出張", "記念日"), order(next).take(2).toSet())
        assertEquals(listOf("夜勤", "朝会", "夕食"), order(next).drop(2))
        // The list and the week use the same order.
        assertEquals(order(next), AgendaLogic.group(events, next, next).single().second.map { it.title })
    }

    @Test fun theDayBarFollowsAnEventPastMidnight() {
        fun hours(e: CalEvent, d: LocalDate) = (0..23).filter { DayBarLogic.fills(e, d, it) }
        val night = CalEvent("n", "夜勤", day, 22 * 60, 6 * 60, endDate = day.plusDays(1))
        assertEquals(emptyList<Int>(), hours(night, day.minusDays(1)))
        assertEquals(listOf(22, 23), hours(night, day))
        assertEquals((0..5).toList(), hours(night, day.plusDays(1)))
        assertEquals(emptyList<Int>(), hours(night, day.plusDays(2)))
        // Ending exactly at midnight leaves the next day free.
        val late = CalEvent("l", "映画", day, 22 * 60, 0, endDate = day.plusDays(1))
        assertEquals(emptyList<Int>(), hours(late, day.plusDays(1)))
        val long = CalEvent("t", "出張", day, 9 * 60, 18 * 60, endDate = day.plusDays(2))
        assertEquals((9..23).toList(), hours(long, day))
        assertEquals((0..23).toList(), hours(long, day.plusDays(1)))
        assertEquals((0..17).toList(), hours(long, day.plusDays(2)))
        assertEquals(listOf(10, 11), hours(CalEvent("m", "会議", day, 10 * 60 + 30, 11 * 60 + 30), day))
        assertEquals(emptyList<Int>(), hours(CalEvent("a", "旅行", day, null, null, endDate = day.plusDays(1)), day))
    }

    @Test fun cellContentNamesOnlyMax2WithOverflow() {
        val events = listOf(
            CalEvent("1", "乗馬", day, 10 * 60, 11 * 60),
            CalEvent("2", "クリニック", day, 12 * 60, 13 * 60),
            CalEvent("3", "れい送り", day, 8 * 60, 8 * 60 + 30),
            CalEvent("4", "終日の用事", day, null, null),
        )
        val c = CellLogic.contentFor(events, day)
        assertEquals(listOf("終日の用事", "れい送り"), c.names)
        assertEquals(2, c.overflow)
        assertEquals(4, c.total)
        assertEquals(3, CellLogic.busyWeight(4))
        assertEquals(0, CellLogic.busyWeight(0))
    }

    @Test fun icsRoundTrip() {
        val events = listOf(
            CalEvent("id-1", "クリニック, 本院", day, 12 * 60, 13 * 60, Owner.SELF, "大阪", "メモ"),
            CalEvent("id-2", "終日イベント", day.plusDays(1), null, null),
        )
        val text = IcsCodec.export(events)
        assertTrue(text.contains("BEGIN:VCALENDAR"))
        val back = IcsCodec.import(text)
        assertEquals(2, back.size)
        val first = back.first { it.id == "id-1" }
        assertEquals("クリニック, 本院", first.title)
        assertEquals(12 * 60, first.startMinutes)
        assertEquals("大阪", first.location)
        val second = back.first { it.id == "id-2" }
        assertTrue(second.isAllDay)
    }

    @Test fun weeklyRecurrenceExpands() {
        val core = newCore()
        core.create("乗馬", day, 10 * 60, 11 * 60, repeat = Repeat.WEEKLY, repeatCount = 3)
        assertEquals(1, core.eventsOn(day).size)
        assertEquals(1, core.eventsOn(day.plusWeeks(1)).size)
        assertEquals(1, core.eventsOn(day.plusWeeks(2)).size)
        assertEquals(0, core.eventsOn(day.plusWeeks(3)).size)
        assertEquals(0, core.eventsOn(day.plusDays(1)).size)
    }

    @Test fun crossMidnightNormalizesToNextDay() {
        val core = newCore()
        val e = core.create("夜勤", day, 23 * 60, 7 * 60)
        assertEquals(day.plusDays(1), e.endDate)
        assertEquals(1, core.eventsOn(day).size)
        assertEquals(1, core.eventsOn(day.plusDays(1)).size)
    }

    @Test fun multiDayEventCoversEachDay() {
        val core = newCore()
        core.create("旅行", day, null, null, endDate = day.plusDays(2))
        assertEquals(1, core.eventsOn(day).size)
        assertEquals(1, core.eventsOn(day.plusDays(1)).size)
        assertEquals(1, core.eventsOn(day.plusDays(2)).size)
        assertEquals(0, core.eventsOn(day.plusDays(3)).size)
    }

    @Test fun upsertAppliesUpdates() {
        val core = newCore()
        val e = core.create("クリニック", day, 12 * 60, 13 * 60, id = "uid-1")
        core.upsert(e.copy(title = "クリニック（変更）"))
        assertEquals(1, core.all().size)
        assertEquals("クリニック（変更）", core.get("uid-1")?.title)
    }

    @Test fun googleStyleIcsImport() {
        // The shape Google Calendar actually emits: TZID, RRULE, VALARM,
        // an all-day event with an exclusive DTEND, and a UTC timestamp.
        val zone = java.time.ZoneId.systemDefault()
        val ics = listOf(
            "BEGIN:VCALENDAR",
            "VERSION:2.0",
            "BEGIN:VEVENT",
            "UID:weekly-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261207T100000",
            "DTEND;TZID=Asia/Tokyo:20261207T110000",
            "RRULE:FREQ=WEEKLY;COUNT=4",
            "SUMMARY:週次ミーティング",
            "BEGIN:VALARM",
            "ACTION:DISPLAY",
            "TRIGGER:-PT30M",
            "END:VALARM",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:trip-1@google.com",
            "DTSTART;VALUE=DATE:20261224",
            "DTEND;VALUE=DATE:20261227",
            "SUMMARY:帰省",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:utc-1@google.com",
            "DTSTART:20261210T030000Z",
            "DTEND:20261210T040000Z",
            "SUMMARY:UTC予定",
            "END:VEVENT",
            "END:VCALENDAR",
        ).joinToString("\r\n")
        val imported = IcsCodec.import(ics, origin = "icalurl")
        assertEquals(3, imported.size)
        val weekly = imported.first { it.id == "weekly-1@google.com" }
        assertEquals(Repeat.WEEKLY, weekly.repeat)
        assertEquals(4, weekly.repeatCount)
        assertEquals(30, weekly.remindBefore)
        assertTrue(weekly.isReadOnly)
        // BASIC2-07 (v0.7.0): the source zone is kept on the event and
        // the stored times stay wall clock in that zone; the previously
        // asserted device-zone values now come out of TzConvert.
        assertEquals("Asia/Tokyo", weekly.zoneId)
        assertEquals(10 * 60, weekly.startMinutes)
        val trip = imported.first { it.id == "trip-1@google.com" }
        assertEquals(LocalDate.of(2026, 12, 24), trip.date)
        assertEquals(LocalDate.of(2026, 12, 26), trip.endDate)
        val utc = imported.first { it.id == "utc-1@google.com" }
        assertEquals("UTC", utc.zoneId)
        assertEquals(LocalDate.of(2026, 12, 10), utc.date)
        assertEquals(3 * 60, utc.startMinutes)
        val converted = TzConvert.convert(utc, zone)
        val expected = java.time.ZonedDateTime.of(2026, 12, 10, 3, 0, 0, 0, java.time.ZoneOffset.UTC)
            .withZoneSameInstant(zone)
        assertEquals(expected.toLocalDate(), converted.date)
        assertEquals(expected.hour * 60 + expected.minute, converted.startMinutes)
    }

    @Test fun ownerSurvivesIcsRoundTrip() {
        val events = listOf(
            CalEvent("id-9", "2人の予定", day, 12 * 60, 13 * 60, Owner.COUPLE),
        )
        val back = IcsCodec.import(IcsCodec.export(events))
        assertEquals(Owner.COUPLE, back.first().owner)
        assertTrue(IcsCodec.export(events).contains("DTSTAMP:"))
    }

    @Test fun japaneseHolidaysKnown() {
        assertEquals("元日", JapaneseHolidays.nameOn(LocalDate.of(2027, 1, 1)))
        assertEquals("成人の日", JapaneseHolidays.nameOn(LocalDate.of(2027, 1, 11)))
        // 2027-05-03 (Mon) 憲法記念日, 05-04 みどりの日, 05-05 こどもの日:
        // no Sunday holiday that year in GW, but 2026-05-03 is a Sunday,
        // so 2026-05-06 becomes 振替休日.
        assertEquals("振替休日", JapaneseHolidays.nameOn(LocalDate.of(2026, 5, 6)))
    }

    @Test fun jsonStoreRoundTrip() {
        val store = InMemoryEventStore()
        val core = CalendarCore(store).apply { load() }
        val e = core.create("クリニック", day, 12 * 60, 13 * 60, Owner.COUPLE)
        val json = JsonEventStore.eventToJson(e)
        val back = JsonEventStore.eventFromJson(json)
        assertEquals(e, back)
    }

    @Test fun dummyDataIsTaggedSilentAndRemovable() {
        val store = InMemoryEventStore()
        val core = CalendarCore(store).apply { load() }
        val real = core.create("本物の予定", day, 9 * 60, 10 * 60, Owner.SELF)
        val dummies = DummyData.events(day)
        assertTrue(dummies.size >= 15)
        assertTrue(dummies.all { it.origin == DummyData.ORIGIN && it.isReadOnly })
        assertTrue(dummies.all { it.remindBefore == null }) // never notifies
        assertEquals(dummies.size, dummies.map { it.id }.toSet().size)
        dummies.forEach { core.upsert(it) }
        assertTrue(core.eventsOn(day).size >= 4) // today is well filled
        core.removeOrigin(DummyData.ORIGIN)
        assertEquals(listOf(real), core.eventsOn(day))
    }

    // ---------- v0.7.0: basic-features audit v2 (BASIC2-xx) ----------

    @Test fun bydayWeeklyExpandsToMultipleWeekdays() {
        // BASIC2-01/02: 2026-12-07 is a Monday. Mon/Wed/Fri, 3 times.
        val monday = LocalDate.of(2026, 12, 7)
        val core = newCore()
        core.create("平日ミーティング", monday, 10 * 60, 11 * 60,
            repeat = Repeat.WEEKLY, repeatDays = setOf(1, 3, 5), repeatCount = 3)
        assertEquals(1, core.eventsOn(monday).size)
        assertEquals(1, core.eventsOn(monday.plusDays(2)).size) // Wed
        assertEquals(1, core.eventsOn(monday.plusDays(4)).size) // Fri
        assertEquals(0, core.eventsOn(monday.plusDays(1)).size) // Tue
        assertEquals(0, core.eventsOn(monday.plusWeeks(1)).size) // count exhausted
    }

    @Test fun bydayImportExpandsWeekdays() {
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:byday-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261207T100000",
            "DTEND;TZID=Asia/Tokyo:20261207T110000",
            "RRULE:FREQ=WEEKLY;BYDAY=MO,WE,FR;COUNT=3",
            "SUMMARY:平日っぽい会議",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e = IcsCodec.import(ics).single()
        assertEquals(setOf(1, 3, 5), e.repeatDays)
        val core = newCore()
        core.upsert(e)
        assertEquals(1, core.eventsOn(LocalDate.of(2026, 12, 9)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2026, 12, 8)).size)
    }

    @Test fun monthlyNthWeekdayExpands() {
        // BASIC2-02: 2nd Monday — Dec 2026 is the 14th, Jan 2027 the 11th.
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:nth-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261214T100000",
            "DTEND;TZID=Asia/Tokyo:20261214T110000",
            "RRULE:FREQ=MONTHLY;BYDAY=2MO",
            "SUMMARY:月次会",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e = IcsCodec.import(ics).single()
        assertEquals(2, e.repeatWeekOfMonth)
        assertEquals(setOf(1), e.repeatDays)
        val core = newCore()
        core.upsert(e)
        assertEquals(1, core.eventsOn(LocalDate.of(2026, 12, 14)).size)
        assertEquals(1, core.eventsOn(LocalDate.of(2027, 1, 11)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2027, 1, 14)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2027, 1, 4)).size) // 1st Monday is not it
    }

    @Test fun exdateRemovesOccurrence() {
        // BASIC2-03: the middle of three Mondays is a holiday.
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:ex-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261207T100000",
            "DTEND;TZID=Asia/Tokyo:20261207T110000",
            "RRULE:FREQ=WEEKLY;COUNT=3",
            "EXDATE;TZID=Asia/Tokyo:20261214T100000",
            "SUMMARY:定例",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val core = newCore()
        IcsCodec.import(ics).forEach { core.upsert(it) }
        assertEquals(1, core.eventsOn(LocalDate.of(2026, 12, 7)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2026, 12, 14)).size)
        assertEquals(1, core.eventsOn(LocalDate.of(2026, 12, 21)).size)
    }

    @Test fun recurrenceIdOverrideMovesOccurrence() {
        // BASIC2-03: the Dec 14 instance moved to Dec 15 15:00.
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0",
            "BEGIN:VEVENT",
            "UID:move-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261207T100000",
            "DTEND;TZID=Asia/Tokyo:20261207T110000",
            "RRULE:FREQ=WEEKLY;COUNT=2",
            "SUMMARY:定例",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:move-1@google.com",
            "RECURRENCE-ID;TZID=Asia/Tokyo:20261214T100000",
            "DTSTART;TZID=Asia/Tokyo:20261215T150000",
            "DTEND;TZID=Asia/Tokyo:20261215T160000",
            "SUMMARY:定例（振替）",
            "END:VEVENT",
            "END:VCALENDAR",
        ).joinToString("\r\n")
        val imported = IcsCodec.import(ics)
        assertEquals(2, imported.size)
        val series = imported.first { it.id == "move-1@google.com" }
        assertTrue(series.excludedDates.contains(LocalDate.of(2026, 12, 14)))
        // The stored override keeps its own zone and wall time…
        val standalone = imported.first { it.id != "move-1@google.com" }
        assertEquals("Asia/Tokyo", standalone.zoneId)
        assertEquals(15 * 60, standalone.startMinutes)
        val core = newCore()
        imported.forEach { core.upsert(it) }
        assertEquals(1, core.eventsOn(LocalDate.of(2026, 12, 7)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2026, 12, 14)).size)
        // …while core reads show it converted to the device zone.
        val expectedMoved = TzConvert.convert(standalone, java.time.ZoneId.systemDefault())
        val moved = core.eventsOn(expectedMoved.date)
        assertEquals(1, moved.size)
        assertEquals("定例（振替）", moved[0].title)
        assertEquals(expectedMoved.startMinutes, moved[0].startMinutes)
    }

    @Test fun monthlySeriesDoesNotDriftFromMonthEnd() {
        // BASIC2-08: Jan 31 monthly -> Feb 28 -> Mar 31 (not Mar 28).
        val core = newCore()
        core.create("家賃", LocalDate.of(2027, 1, 31), null, null, repeat = Repeat.MONTHLY)
        assertEquals(1, core.eventsOn(LocalDate.of(2027, 2, 28)).size)
        assertEquals(1, core.eventsOn(LocalDate.of(2027, 3, 31)).size)
        assertEquals(0, core.eventsOn(LocalDate.of(2027, 3, 28)).size)
        // Leap day yearly: Feb 28 in common years, Feb 29 in leap years.
        val core2 = newCore()
        core2.create("記念日", LocalDate.of(2028, 2, 29), 10 * 60, 11 * 60, repeat = Repeat.YEARLY)
        assertEquals(1, core2.eventsOn(LocalDate.of(2029, 2, 28)).size)
        assertEquals(1, core2.eventsOn(LocalDate.of(2032, 2, 29)).size)
    }

    @Test fun intervalWeeklyExpandsEveryOtherWeek() {
        // BASIC2-01: the interval the editor now exposes.
        val core = newCore()
        val monday = LocalDate.of(2026, 12, 7)
        core.create("隔週", monday, 10 * 60, 11 * 60,
            repeat = Repeat.WEEKLY, repeatInterval = 2, repeatCount = 2)
        assertEquals(1, core.eventsOn(monday).size)
        assertEquals(0, core.eventsOn(monday.plusWeeks(1)).size)
        assertEquals(1, core.eventsOn(monday.plusWeeks(2)).size)
    }

    @Test fun multipleRemindersRoundTripThroughIcs() {
        // BASIC2-05: two VALARMs survive the round trip.
        val events = listOf(
            CalEvent("id-m", "二重通知", day, 12 * 60, 13 * 60, reminders = listOf(1440, 10))
        )
        val text = IcsCodec.export(events)
        assertEquals(2, text.split("BEGIN:VALARM").size - 1)
        val back = IcsCodec.import(text).single()
        assertEquals(setOf(1440, 10), back.reminders.toSet())
    }

    @Test fun weekTriggerParses() {
        // BASIC2-21: TRIGGER:-P1W is one week, not "at start".
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:trig-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261210T100000",
            "DTEND;TZID=Asia/Tokyo:20261210T110000",
            "SUMMARY:1週間前に通知",
            "BEGIN:VALARM", "ACTION:DISPLAY", "TRIGGER:-P1W", "END:VALARM",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e = IcsCodec.import(ics).single()
        assertEquals(listOf(7 * 1440), e.reminders)
    }

    @Test fun durationImportComputesEnd() {
        // BASIC2-21: DURATION instead of DTEND.
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0",
            "BEGIN:VEVENT",
            "UID:dur-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261210T100000",
            "DURATION:PT2H",
            "SUMMARY:2時間の予定",
            "END:VEVENT",
            "BEGIN:VEVENT",
            "UID:dur-2@google.com",
            "DTSTART;VALUE=DATE:20261224",
            "DURATION:P3D",
            "SUMMARY:3日間",
            "END:VEVENT",
            "END:VCALENDAR",
        ).joinToString("\r\n")
        val imported = IcsCodec.import(ics)
        val timed = imported.first { it.id == "dur-1@google.com" }
        assertEquals(10 * 60, timed.startMinutes)
        assertEquals(12 * 60, timed.endMinutes)
        val allDay = imported.first { it.id == "dur-2@google.com" }
        assertEquals(LocalDate.of(2026, 12, 24), allDay.date)
        assertEquals(LocalDate.of(2026, 12, 26), allDay.endDate)
    }

    @Test fun untilExportUsesUtcDateTimeForTimedEvents() {
        // BASIC2-21: UNTIL must match DTSTART's type (RFC 5545).
        val e = CalEvent("id-u", "締切つき", day, 12 * 60, 13 * 60,
            repeat = Repeat.WEEKLY, repeatUntil = day.plusWeeks(4))
        val text = IcsCodec.export(listOf(e))
        val rrule = text.lines().first { it.startsWith("RRULE") }
        assertTrue(rrule.contains("UNTIL=") && rrule.contains("T") && rrule.contains("Z"))
        val back = IcsCodec.import(text).single()
        assertEquals(e.repeatUntil, back.repeatUntil)
        // All-day events keep the plain date form.
        val allDay = CalEvent("id-u2", "終日", day, null, null,
            repeat = Repeat.WEEKLY, repeatUntil = day.plusWeeks(4))
        val rrule2 = IcsCodec.export(listOf(allDay)).lines().first { it.startsWith("RRULE") }
        assertEquals(8, rrule2.substringAfter("UNTIL=").trim().length)
    }

    @Test fun tzConversionMovesAcrossZones() {
        // BASIC2-07: 10:00 in Tokyo is 20:00 the previous day in New York.
        val e = CalEvent("id-tz", "東京の予定", LocalDate.of(2026, 12, 10), 10 * 60, 11 * 60,
            zoneId = "Asia/Tokyo")
        val ny = TzConvert.convert(e, java.time.ZoneId.of("America/New_York"))
        assertEquals(LocalDate.of(2026, 12, 9), ny.date)
        assertEquals(20 * 60, ny.startMinutes)
        assertEquals(21 * 60, ny.endMinutes)
        assertEquals(e, TzConvert.convert(e, java.time.ZoneId.of("Asia/Tokyo")))
        // All-day events never shift.
        val allDay = CalEvent("id-tz3", "終日", LocalDate.of(2026, 12, 10), null, null,
            zoneId = "Asia/Tokyo")
        assertEquals(allDay, TzConvert.convert(allDay, java.time.ZoneId.of("America/New_York")))
    }

    @Test fun coreReadsConvertZonedEventsToDeviceZone() {
        // BASIC2-07: core occurrence reads come back in the device zone.
        val device = java.time.ZoneId.systemDefault()
        val e = CalEvent("id-tz2", "TZ予定", LocalDate.of(2026, 12, 10), 10 * 60, 11 * 60,
            zoneId = "Asia/Tokyo")
        val core = newCore()
        core.upsert(e)
        val expected = TzConvert.convert(e, device)
        assertEquals(1, core.eventsOn(expected.date).size)
        if (expected.date != e.date) assertEquals(0, core.eventsOn(e.date).size)
    }

    @Test fun trashKeepsRestoresAndPrunes() {
        // BASIC2-14: the bin persists, restores, and drops 30+ day entries.
        val file = java.io.File.createTempFile("yotei-trash", ".json")
        try {
            val now = System.currentTimeMillis()
            val e = CalEvent("id-trash", "消した予定", day, 9 * 60, 10 * 60)
            val bin = TrashBin(file)
            bin.add(e, now)
            assertEquals(1, bin.entries().size)
            val reread = TrashBin(file)
            assertEquals(1, reread.entries().size)
            assertEquals("id-trash", reread.entries()[0].event.id)
            assertNotNull(reread.remove("id-trash"))
            assertEquals(0, reread.entries().size)
            reread.add(e, now - 31L * 24 * 60 * 60 * 1000)
            assertEquals(0, reread.entries().size)
        } finally {
            file.delete()
        }
    }

    @Test fun legacyJsonRemindMigratesToRemindersList() {
        // BASIC2-05 migration: the v0.6 single "remind" field still reads.
        val legacy = JSONObject()
        legacy.put("id", "old-1")
        legacy.put("title", "昔の予定")
        legacy.put("date", "2026-12-10")
        legacy.put("start", 600)
        legacy.put("end", 660)
        legacy.put("remind", 30)
        val e = JsonEventStore.eventFromJson(legacy)
        assertEquals(listOf(30), e.reminders)
        // And every v0.7.0 field survives the new JSON round trip.
        val full = CalEvent("id-f", "全部入り", day, 10 * 60, 11 * 60, Owner.COUPLE, "場所", "メモ",
            endDate = day.plusDays(1), repeat = Repeat.WEEKLY, repeatInterval = 2,
            repeatCount = 5, reminders = listOf(1440, 10), repeatDays = setOf(1, 4),
            zoneId = "Asia/Tokyo", excludedDates = setOf(day.plusWeeks(1)),
            attendees = listOf("A <a@example.com>"), organizer = "org@example.com",
            importNote = "note")
        val back = JsonEventStore.eventFromJson(JsonEventStore.eventToJson(full))
        assertEquals(full, back)
    }

    @Test fun unsupportedRruleImportsAsSingleWithNote() {
        // BASIC2-02: rules the model cannot express degrade honestly —
        // a single event plus a note — instead of a mangled pattern.
        val monthlyWeekdays = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:unsup-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261207T100000",
            "DTEND;TZID=Asia/Tokyo:20261207T110000",
            "RRULE:FREQ=MONTHLY;BYDAY=MO,TU,WE,TH,FR",
            "SUMMARY:平日ミーティング",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e = IcsCodec.import(monthlyWeekdays).single()
        assertEquals(Repeat.NONE, e.repeat)
        assertNotNull(e.importNote)
        val thanksgiving = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:unsup-2@google.com",
            "DTSTART;TZID=America/New_York:20261126T100000",
            "DTEND;TZID=America/New_York:20261126T110000",
            "RRULE:FREQ=YEARLY;BYMONTH=11;BYDAY=4TH",
            "SUMMARY:Thanksgiving",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e2 = IcsCodec.import(thanksgiving).single()
        assertEquals(Repeat.NONE, e2.repeat)
        assertNotNull(e2.importNote)
    }

    @Test fun attendeesSurviveImportAndExport() {
        // BASIC2-12: ATTENDEE / ORGANIZER are kept and written back.
        val ics = listOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "BEGIN:VEVENT",
            "UID:att-1@google.com",
            "DTSTART;TZID=Asia/Tokyo:20261210T100000",
            "DTEND;TZID=Asia/Tokyo:20261210T110000",
            "SUMMARY:打ち合わせ",
            "ORGANIZER;CN=主催 太郎:mailto:shusai@example.com",
            "ATTENDEE;CN=田中:mailto:tanaka@example.com",
            "ATTENDEE:mailto:other@example.com",
            "END:VEVENT", "END:VCALENDAR",
        ).joinToString("\r\n")
        val e = IcsCodec.import(ics).single()
        assertEquals("主催 太郎 <shusai@example.com>", e.organizer)
        assertEquals(listOf("田中 <tanaka@example.com>", "other@example.com"), e.attendees)
        val out = IcsCodec.export(listOf(e))
        assertTrue(out.contains("ATTENDEE"))
        assertTrue(out.contains("ORGANIZER"))
        val back = IcsCodec.import(out).single()
        assertEquals(e.attendees, back.attendees)
        assertEquals(e.organizer, back.organizer)
    }

    @Test fun searchOccurrencesFindsLaterOccurrence() {
        // BASIC2-18: search finds occurrences, not just the series start.
        val core = newCore()
        core.create("定例会議", day, 10 * 60, 11 * 60, repeat = Repeat.WEEKLY, repeatCount = 4)
        val results = core.searchOccurrences("定例", day, day.plusWeeks(3))
        assertEquals(4, results.size)
        assertEquals(day.plusWeeks(2), results[2].date)
        assertEquals(1, core.search("定例").size) // series-level search unchanged
    }
}
