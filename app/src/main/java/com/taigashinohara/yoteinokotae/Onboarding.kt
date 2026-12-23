package com.taigashinohara.yoteinokotae

import java.time.LocalDate

/**
 * The first-run flow (v0.16.0, docs/ONBOARDING.md): which pages, in
 * which order, saying what. Pure logic — no Android types — so the
 * page map can be tested line by line against the document.
 */

/** What troubles this person about calendars. The answer reorders the
 * value pages and rewrites the match, the outlook and the empty home. */
enum class OnboardingChoice(val label: String) {
    READ("開かないと、\n何の予定かわからない"),
    FREE("空いている日が、\nすぐ見つからない"),
    UNSURE("まだわからない");

    companion object {
        fun of(name: String?): OnboardingChoice? = entries.firstOrNull { it.name == name }
    }
}

enum class OnboardingPage {
    HOOK, CHOICE, MATCH, IDENTITY, VALUE_READ, VALUE_FREE,
    STEP_ADD, STEP_NAME, STEP_READ, TRY_DAY, OUTLOOK, START;

    /** 1..3 on the three how-to pages, else null. */
    val step: Int?
        get() = when (this) {
            STEP_ADD -> 1
            STEP_NAME -> 2
            STEP_READ -> 3
            else -> null
        }
}

/** Where the person is and what they have answered so far. */
data class OnboardingState(
    val page: OnboardingPage = OnboardingPage.HOOK,
    val choice: OnboardingChoice? = null,
    val pickedDay: LocalDate? = null,
)

data class OnboardingCopy(val heading: String, val note: String? = null)

object OnboardingFlow {
    /** Raise this only when the flow should be shown again to everyone. */
    const val VERSION = 1

    /** From the tap to the next page: long enough to read one line. */
    const val LINGER_MS = 1_100L
    /** With a screen reader the line has to be spoken to its end. */
    const val LINGER_SPOKEN_MS = 4_000L

    /** Days offered on the try page: four weeks from this one. */
    const val TRY_WEEKS = 4

    fun pages(choice: OnboardingChoice?): List<OnboardingPage> {
        val p = OnboardingPage.entries.toMutableList()
        if (choice == OnboardingChoice.FREE) {
            val at = p.indexOf(OnboardingPage.VALUE_READ)
            p[at] = OnboardingPage.VALUE_FREE
            p[at + 1] = OnboardingPage.VALUE_READ
        }
        return p
    }

    fun indexOf(s: OnboardingState): Int = pages(s.choice).indexOf(s.page)

    /** A question can only be left forwards by answering it. */
    fun canAdvance(s: OnboardingState): Boolean = when (s.page) {
        OnboardingPage.CHOICE -> s.choice != null
        OnboardingPage.TRY_DAY -> s.pickedDay != null
        OnboardingPage.START -> false
        else -> true
    }

    fun next(s: OnboardingState): OnboardingState? =
        if (!canAdvance(s)) null else pages(s.choice).getOrNull(indexOf(s) + 1)?.let { s.copy(page = it) }

    fun previous(s: OnboardingState): OnboardingState? =
        pages(s.choice).getOrNull(indexOf(s) - 1)?.let { s.copy(page = it) }

    fun copy(s: OnboardingState): OnboardingCopy = when (s.page) {
        OnboardingPage.HOOK -> OnboardingCopy("この点、何の予定だっけ？")
        OnboardingPage.CHOICE -> OnboardingCopy("カレンダーで、困るのは？")
        OnboardingPage.MATCH -> when (s.choice) {
            OnboardingChoice.READ -> OnboardingCopy(
                "「開かないとわからない」\nあなたに、ぴったりです",
                "月の画面に、予定の名前がそのまま出ます。"
            )
            OnboardingChoice.FREE -> OnboardingCopy(
                "「空きが見つからない」\nあなたに、ぴったりです",
                "予定のある日とない日が、\n月の形で見分けられます。"
            )
            else -> OnboardingCopy(
                "決まっていなくて、大丈夫です",
                "まずは1件、いっしょに入れてみましょう。"
            )
        }
        OnboardingPage.IDENTITY -> OnboardingCopy(
            "1か月を、1画面で読む", "開くとすぐ読める。それが予定のこたえです。"
        )
        OnboardingPage.VALUE_READ -> OnboardingCopy(
            "点ではなく、名前で並ぶ", "押さなくても、何の日かわかります。"
        )
        OnboardingPage.VALUE_FREE -> OnboardingCopy(
            "空いている日が、目に入る", "名前のない日が、そのまま空いている日です。"
        )
        OnboardingPage.STEP_ADD -> OnboardingCopy("＋を押す", "日付の右にあります。")
        OnboardingPage.STEP_NAME -> OnboardingCopy("名前を書く", "日付と時刻も、ここで決めて保存します。")
        OnboardingPage.STEP_READ -> OnboardingCopy("月で読む", "入れた日に、名前が出ます。")
        OnboardingPage.TRY_DAY -> OnboardingCopy("予定を入れたい日を、\n押してみて")
        OnboardingPage.OUTLOOK ->
            if (s.choice == OnboardingChoice.FREE) OnboardingCopy("次に空いている日も、\nすぐ選べる")
            else OnboardingCopy("この月が、\nあなたの予定になる", "開くたびに、名前で読めます。")
        OnboardingPage.START -> OnboardingCopy(
            (s.pickedDay?.let { "${dayText(it)}に、\n" } ?: "") + "最初の1件を",
            "準備はできました。\nあとは名前を書いて、保存するだけです。"
        )
    }

    fun dayText(d: LocalDate): String = "${d.monthValue}月${d.dayOfMonth}日"

    /** One line back for an answer; never the line shown last. */
    fun praiseForChoice(choice: OnboardingChoice, last: String?): String = pick(
        when (choice) {
            OnboardingChoice.READ -> listOf(
                "教えてくれてありがとう。そこがいちばん得意です。",
                "点だけでは読めませんよね。よくわかります。",
                "受け取りました。名前で読める形をお見せします。",
            )
            OnboardingChoice.FREE -> listOf(
                "教えてくれてありがとう。空きから見ていきましょう。",
                "空きを探すのは手間ですよね。よくわかります。",
                "受け取りました。空いた日の見え方からお見せします。",
            )
            OnboardingChoice.UNSURE -> listOf(
                "そのままで大丈夫です。見ながら決めましょう。",
                "正直に選んでくれて、ありがとう。",
                "受け取りました。順番にお見せします。",
            )
        }, last
    )

    fun praiseForDay(day: LocalDate, last: String?): String = pick(
        listOf(
            "${dayText(day)}ですね。本番も同じ押し方です。",
            "${dayText(day)}、選べました。その日から始めましょう。",
            "その押し方で合っています。${dayText(day)}にしますね。",
        ), last
    )

    private fun pick(lines: List<String>, last: String?): String = lines.first { it != last }

    /** The empty home's hint, in the words of the answer. */
    fun emptyHint(choice: OnboardingChoice?): String = when (choice) {
        OnboardingChoice.READ -> "＋ボタンから最初の予定を追加できます。名前がそのまま月に出ます"
        OnboardingChoice.FREE -> "＋ボタンから最初の予定を追加できます。残りが空いている日です"
        else -> "＋ボタンから最初の予定を追加できます"
    }
}

/** The progress dots: at most five are ever visible, so the length of
 * the flow is never on show, and every page moves the lit dot by one. */
object DotWindow {
    const val MAX = 5

    fun size(total: Int): Int = minOf(MAX, total)

    /** First visible dot. [page] may be between two pages mid-move. */
    fun start(page: Float, total: Int): Float =
        (page - 2f).coerceIn(0f, (total - size(total)).toFloat())
}
