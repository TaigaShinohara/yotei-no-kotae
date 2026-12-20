package com.taigashinohara.yoteinokotae

import java.time.LocalDate

/** What a quick-add line understood (GAP-17). */
data class QuickParsed(
    val date: LocalDate,
    /** Null = all-day (or no time mentioned). */
    val startMinutes: Int?,
    /** Null when only a start was given; the editor applies its default length. */
    val endMinutes: Int?,
    val title: String,
    /** True only when the text named a date; otherwise [date] is today and must not override the form. */
    val hasDate: Boolean = false,
)

/**
 * Natural-language quick add (GAP-17, docs/REVIEW_GAP_v1.md): one
 * line like 「明日 15時 会議」「12/25 18:30 飲み会」「来週月曜 10時から
 * 11時 打ち合わせ」「終日 実家に帰省」 is read into a date, a time
 * range, and a title. Pure logic over java.time so it is unit-testable.
 *
 * The reader is deliberately modest: it understands the date words
 * 今日/明日/明後日， weekday names (optionally 来週）, M/D and M月D日
 * dates, 午前/午後， H時・H時半・H時MM分・H:MM times, ranges joined by
 * から/〜/-/-, durations (N時間 / N分 / N時間半） after a start time,
 * and 終日. Everything left over is the title. A month/day date that
 * has already passed this year rolls to next year (a quick-add line
 * almost always means the next one).
 */
object QuickParse {

    private val dowKanji = listOf("月", "火", "水", "木", "金", "土", "日")
    private val mdKanjiRe = Regex("""(\d{1,2})月(\d{1,2})日""")
    private val mdSlashRe = Regex("""(\d{1,2})/(\d{1,2})""")
    private val dowRe = Regex("""(来週)?\s*([月火水木金土日])曜(日)?""")
    private val timeRe = Regex("""(午前|午後)?\s*(\d{1,2})(?:時半|時(\d{1,2})分?|時|:(\d{2}))?""")
    private val durRe = Regex("""(\d{1,3})\s*時間\s*(半)?|(\d{1,3})\s*分""")
    private val spacesRe = Regex("""\s+""")

    fun parse(input: String, today: LocalDate): QuickParsed {
        var rest = input.trim()
        var allDay = false
        if (rest.contains("終日")) {
            allDay = true
            rest = rest.replace("終日", " ")
        }

        // ---- date ----
        var date: LocalDate? = null
        val md = mdKanjiRe.find(rest) ?: mdSlashRe.find(rest)
        if (md != null) {
            val month = md.groupValues[1].toInt()
            val day = md.groupValues[2].toInt()
            val candidate = runCatching { LocalDate.of(today.year, month, day) }.getOrNull()
            if (candidate != null) {
                date = if (candidate.isBefore(today)) candidate.plusYears(1) else candidate
                rest = rest.removeRange(md.range)
            }
        }
        if (date == null) {
            when {
                rest.contains("明後日") -> { date = today.plusDays(2); rest = rest.replaceFirst("明後日", " ") }
                rest.contains("明日") -> { date = today.plusDays(1); rest = rest.replaceFirst("明日", " ") }
                rest.contains("今日") -> { date = today; rest = rest.replaceFirst("今日", " ") }
                else -> {
                    val dowMatch = dowRe.find(rest)
                    if (dowMatch != null) {
                        val targetDow = dowKanji.indexOf(dowMatch.groupValues[2]) + 1 // 1=Mon..7=Sun
                        val d = if (dowMatch.groupValues[1] == "来週") {
                            // Next week's that weekday.
                            today.plusDays((7 - today.dayOfWeek.value).toLong() + targetDow)
                        } else {
                            val delta = (targetDow - today.dayOfWeek.value + 7) % 7
                            today.plusDays(delta.toLong())
                        }
                        date = d
                        rest = rest.removeRange(dowMatch.range)
                    }
                }
            }
        }

        // ---- time ----
        var start: Int? = null
        var end: Int? = null
        if (!allDay) {
            val matches = timeRe.findAll(rest).toList()
            // A match only counts as a time when it carries a unit
            // (時 or :) — bare numbers belong to the title. A number
            // directly followed by 間 is a duration (「2時間」), never
            // a time of day.
            fun isTime(s: String, m: MatchResult): Boolean =
                (m.value.contains("時") || m.value.contains(":")) &&
                    s.getOrNull(m.range.last + 1) != '間'
            val times = matches.filter { m -> isTime(rest, m) }
            fun toMinutes(m: MatchResult): Int {
                var h = m.groupValues[2].toInt()
                val min = when {
                    m.value.contains("時半") -> 30
                    m.groupValues[3].isNotEmpty() -> m.groupValues[3].toInt()
                    m.groupValues[4].isNotEmpty() -> m.groupValues[4].toInt()
                    else -> 0
                }
                when (m.groupValues[1]) {
                    "午後" -> if (h < 12) h += 12
                    "午前" -> if (h == 12) h = 0
                }
                return (h * 60 + min).coerceIn(0, 1439)
            }
            if (times.isNotEmpty()) {
                start = toMinutes(times[0])
                rest = rest.removeRange(times[0].range)
                if (times.size >= 2) {
                    // The second match's range shifted by the first
                    // removal only when it came after it; recompute on
                    // the shortened string instead of trusting indices.
                    val second = timeRe.find(rest)
                    if (second != null && isTime(rest, second)) {
                        end = toMinutes(second)
                        rest = rest.removeRange(second.range)
                    }
                }
                if (end == null && start != null) {
                    // Duration right after the start: 「2時間」「30分」「1時間半」.
                    val dur = durRe.find(rest)
                    if (dur != null) {
                        val durMin = when {
                            dur.groupValues[1].isNotEmpty() ->
                                dur.groupValues[1].toInt() * 60 + if (dur.groupValues[2] == "半") 30 else 0
                            else -> dur.groupValues[3].toInt()
                        }
                        if (durMin > 0) {
                            end = (start + durMin).coerceAtMost(1439)
                            rest = rest.removeRange(dur.range)
                        }
                    }
                }
            }
        }

        // Leftover range glue ("から" / "まで" orphaned between the
        // two removed times) is stripped at the edges only — the same
        // characters inside the title itself are left alone.
        var title = rest.replace(spacesRe, " ").trim(' ', '、', '。', '・', '：', ':', '〜', '~', '-', '－')
        if (title.startsWith("から")) title = title.removePrefix("から").trim()
        if (title.startsWith("まで")) title = title.removePrefix("まで").trim()
        if (title.endsWith("から")) title = title.removeSuffix("から").trim()
        return QuickParsed(date ?: today, start, end, title, hasDate = date != null)
    }
}
