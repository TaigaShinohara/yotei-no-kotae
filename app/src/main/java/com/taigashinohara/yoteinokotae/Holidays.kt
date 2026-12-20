package com.taigashinohara.yoteinokotae

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/**
 * Japanese national holidays, computed from the rules of the
 * 国民の祝日に関する法律 (fixed dates, Happy Mondays, equinox formula,
 * 振替休日 and 国民の休日). Valid for the modern rule set (2022 onwards;
 * the equinox approximation holds 1980–2099). Audit BASIC-10.
 */
object JapaneseHolidays {
    private val cache = ConcurrentHashMap<Int, Map<LocalDate, String>>()

    fun nameOn(date: LocalDate): String? = forYear(date.year)[date]

    fun forYear(year: Int): Map<LocalDate, String> = cache.computeIfAbsent(year) { compute(it) }

    private fun nthMonday(year: Int, month: Int, n: Int): LocalDate {
        val first = LocalDate.of(year, month, 1)
        val offset = (DayOfWeek.MONDAY.value - first.dayOfWeek.value + 7) % 7
        return first.plusDays(offset.toLong() + (n - 1) * 7L)
    }

    private fun compute(year: Int): Map<LocalDate, String> {
        val base = HashMap<LocalDate, String>(24)
        fun add(month: Int, day: Int, name: String) { base[LocalDate.of(year, month, day)] = name }
        add(1, 1, "元日")
        base[nthMonday(year, 1, 2)] = "成人の日"
        add(2, 11, "建国記念の日")
        if (year >= 2020) add(2, 23, "天皇誕生日")
        val spring = (20.8431 + 0.242194 * (year - 1980)).toInt() - (year - 1980) / 4
        add(3, spring, "春分の日")
        add(4, 29, "昭和の日")
        add(5, 3, "憲法記念日")
        add(5, 4, "みどりの日")
        add(5, 5, "こどもの日")
        base[nthMonday(year, 7, 3)] = "海の日"
        add(8, 11, "山の日")
        base[nthMonday(year, 9, 3)] = "敬老の日"
        val autumn = (23.2488 + 0.242194 * (year - 1980)).toInt() - (year - 1980) / 4
        add(9, autumn, "秋分の日")
        base[nthMonday(year, 10, 2)] = "スポーツの日"
        add(11, 3, "文化の日")
        add(11, 23, "勤労感謝の日")

        val result = HashMap<LocalDate, String>(base.size + 8)
        result.putAll(base)
        val sortedBase = base.keys.sorted()
        // 国民の休日: a weekday sandwiched between two holidays.
        for (d in sortedBase) {
            val mid = d.plusDays(1)
            val after = d.plusDays(2)
            if (base.containsKey(after) && !result.containsKey(mid) &&
                mid.dayOfWeek != DayOfWeek.SUNDAY && mid.year == year) {
                result[mid] = "国民の休日"
            }
        }
        // 振替休日: a holiday on Sunday moves to the next free weekday.
        for (d in sortedBase) {
            if (d.dayOfWeek == DayOfWeek.SUNDAY) {
                var sub = d.plusDays(1)
                while (result.containsKey(sub)) sub = sub.plusDays(1)
                if (sub.year == year) result[sub] = "振替休日"
            }
        }
        return result
    }
}
