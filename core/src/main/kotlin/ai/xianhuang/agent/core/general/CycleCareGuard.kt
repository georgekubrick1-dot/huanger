package ai.xianhuang.agent.core.general

import java.text.Normalizer
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * cycle_care 写入的来源核对(0.7.2.4,交接-主迭代-0723 §7-6,pld-ohealth-2 两例):
 * - `set_next` 写的是 source=user 的预测窗口,优先级最高:只在用户本人这次说了那一天时才写。
 *   用户的话里要有这一天(「12月5日」「12-05」「5号」),或能算到这一天的相对说法(「明天」「3天后」「下周三」)。
 * - `sync_external` 只写屏上读到的值:预计开始 / 结束日、周期和经期天数要在最近读到的屏上文字里找得到,
 *   模型自己按几个月记录推算的值(19 天、12-05)找不到,就丢掉不写。
 *
 * 纯判定,单测见 CycleCareGuardTest。
 */
internal object CycleCareGuard {
    /** 只读题里也能用的操作:读状态,和把屏上读到的值同步进来(同步的值再按 [dateOnScreen]/[daysOnScreen] 筛)。 */
    val READ_ONLY_OPS = setOf("status", "sync_external")

    /** 用户要把经期记进闲晃的说法:同步、记下、写进、导入、更新、录入、提醒我、开启经期关怀。 */
    private val RECORD_WORDS = Regex("同步|导入|录入|记(?:下|上|一下|到|进|录)|帮我记|写(?:进|入|到)|存(?:进|到|下)|更新|提醒我|开启|打开经期|经期关怀")

    /** [words](用户本人的话)里要求把经期记进闲晃(只读题里 sync_external 只在这时写)。 */
    fun askedToRecord(words: List<String>): Boolean = words.any { RECORD_WORDS.containsMatchIn(norm(it)) }

    /** 往前看几次读屏的文字。 */
    const val RECENT_READS = 8

    /** [words](用户本人的话)里说到了 [date] 这一天;[today] 用来算相对说法。 */
    fun userSaid(words: List<String>, date: LocalDate, today: LocalDate): Boolean =
        words.any { w -> mentions(norm(w), date, today, dayOnly = true) }

    /**
     * 读屏文字里有 [date] 这一天(写全的日期、月日,或「还有 N 天」这类相对说法)。
     * 只写「N 号 / N 日」的不算:日历格子里每一天都有。
     */
    fun dateOnScreen(screens: List<String>, date: LocalDate, today: LocalDate): Boolean =
        screens.any { s -> mentions(norm(s), date, today, dayOnly = false) }

    /** 读屏文字里有「[days] 天」(含「28-30 天」这样的范围的两端)。 */
    fun daysOnScreen(screens: List<String>, days: Int): Boolean = screens.any { s ->
        val t = norm(s)
        DAYS.findAll(t).any { it.groupValues[1].toIntOrNull() == days } ||
            DAY_RANGE.findAll(t).any { m -> m.groupValues[1].toIntOrNull() == days || m.groupValues[2].toIntOrNull() == days }
    }

    private fun mentions(t: String, date: LocalDate, today: LocalDate, dayOnly: Boolean): Boolean {
        if (FULL.findAll(t).any { m -> ymd(m.groupValues[1], m.groupValues[2], m.groupValues[3]) == date }) return true
        if (MONTH_DAY.findAll(t).any { m -> m.groupValues[1].toIntOrNull() == date.monthValue && m.groupValues[2].toIntOrNull() == date.dayOfMonth }) return true
        if (dayOnly && DAY_ONLY.findAll(t).any { it.groupValues[1].toIntOrNull() == date.dayOfMonth }) return true
        RELATIVE_WORDS.forEach { (w, n) -> if (w in t && today.plusDays(n) == date) return true }
        if (DAYS_LATER.findAll(t).any { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toLongOrNull()?.let { today.plusDays(it) } == date }) return true
        WEEKDAY.findAll(t).forEach { m ->
            val dow = WEEKDAY_NUM[m.groupValues[2]] ?: return@forEach
            val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val base = if (m.groupValues[1] == "下") monday.plusWeeks(1) else monday
            if (base.plusDays((dow - 1).toLong()) == date) return true
        }
        return false
    }

    private fun ymd(y: String, m: String, d: String): LocalDate? =
        runCatching { LocalDate.of(y.toInt(), m.toInt(), d.toInt()) }.getOrNull()

    /** 全角转半角、去空白,中文数字(后面跟着月 / 日 / 号 / 天)换成阿拉伯数字。 */
    internal fun norm(s: String): String {
        val t = Normalizer.normalize(s, Normalizer.Form.NFKC).filterNot(Char::isWhitespace)
        return CN_NUM.replace(t) { m -> cnToInt(m.groupValues[1])?.toString() ?: m.groupValues[1] }
    }

    /** 0–99 的中文数字;认不出为 null。 */
    internal fun cnToInt(s: String): Int? {
        if (s.isEmpty()) return null
        val digit = mapOf('零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)
        val i = s.indexOf('十')
        if (i < 0) return if (s.length == 1) digit[s[0]] else null
        if (s.count { it == '十' } > 1 || s.length > 3) return null
        val tens = if (i == 0) 1 else digit[s[0]]?.takeIf { i == 1 } ?: return null
        val ones = if (i == s.length - 1) 0 else digit[s[s.length - 1]]?.takeIf { s.length - 1 == i + 1 } ?: return null
        return tens * 10 + ones
    }

    private val CN_NUM = Regex("([零〇一二两三四五六七八九十]{1,3})(?=[月日号天个])")
    private val FULL = Regex("(20\\d{2})[-/.年](\\d{1,2})[-/.月](\\d{1,2})")
    private val MONTH_DAY = Regex("(?<![\\d.])(\\d{1,2})(?:月|[-/.])(\\d{1,2})(?![\\d.])")
    private val DAY_ONLY = Regex("(?<![\\d月/.-])(\\d{1,2})[日号](?!楼|单元|室)")
    private val DAYS = Regex("(?<![\\d.\\-~～至到])(\\d{1,2})(?:个)?天")
    private val DAY_RANGE = Regex("(\\d{1,2})[-~～至到](\\d{1,2})(?:个)?天")
    /** 「3天后」「还有7天」「距下次经期7天」。 */
    private val DAYS_LATER = Regex("(\\d{1,3})天(?:后|之后|以后)|(?:还有|还剩|再过|距.{0,8}?)(\\d{1,3})天")
    private val RELATIVE_WORDS = listOf("大后天" to 3L, "后天" to 2L, "明天" to 1L, "今天" to 0L)
    private val WEEKDAY = Regex("(下|这|本)?(?:个)?(?:周|星期|礼拜)([一二三四五六日天1-7])")
    private val WEEKDAY_NUM = mapOf("一" to 1, "二" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "日" to 7, "天" to 7,
        "1" to 1, "2" to 2, "3" to 3, "4" to 4, "5" to 5, "6" to 6, "7" to 7)
}
