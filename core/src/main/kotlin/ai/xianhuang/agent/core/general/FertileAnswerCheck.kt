package ai.xianhuang.agent.core.general

import java.time.LocalDate
import java.time.YearMonth

/**
 * 易孕期回答交出前的确定性核对(0727 gap7 s4-meiyou-4,不调模型,退回一次)。这次 cycle_care 已按美柚规则给出
 * fertileStart / fertileEnd / ovulationDay,回答却和它对不上:
 * - 起始日不对(PLD g7.4 r40a2:工具给 11-22~12-01,回答照日历颜色答 11-19~27);
 * - 排卵日不对(同一次答 25 日;PLD g7.7 r40a1 答 26 日);
 * - 区间截短(PLD g7.7 r40a1:「这个月的易孕期是 11 月 22 日到 24 日」,本月应到 30 日)。
 */
object FertileAnswerCheck {
    private val ASKS = Regex("易孕|排卵")
    private val FIELD = Regex("\"fertileStart\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"")
    private val END = Regex("\"fertileEnd\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"")
    private val OV = Regex("\"ovulationDay\"\\s*:\\s*\"(\\d{4}-\\d{2}-\\d{2})\"")
    /** 「易孕期/排卵期」后 40 字内的第一个「M月D日」或「M-D」。 */
    private val FIRST_DATE = Regex("(易孕期|排卵期)[^\\d]{0,40}?(\\d{1,2})\\s*[月\\-/.]\\s*(\\d{1,2})")
    /** 紧跟起始日的区间终点:「日到 24 日」「—27日」「到 12 月 1 日」。 */
    private val RANGE_END = Regex("^\\s*[日号]?\\s*(?:到|至|—|–|~|～|-)\\s*(?:(\\d{1,2})\\s*月\\s*)?(\\d{1,2})")
    /** 「排卵日 11 月 26 日」「排卵日（…）是 27 号」 */
    private val OV_AFTER = Regex("排卵日[^\\d。；;\\n]{0,12}?(?:\\d{1,2}\\s*月\\s*)?(\\d{1,2})\\s*[日号]")
    /** 「26 日有紫色花朵标记，是排卵日」「11月25日（今天）是排卵日」 */
    private val OV_BEFORE = Regex("(\\d{1,2})\\s*[日号][^\\d。；;\\n]{0,14}?是排卵日")

    data class Window(val from: LocalDate, val to: LocalDate, val ovulation: LocalDate?)

    /** 工具结果里最后一次给出的易孕期。 */
    fun window(toolResults: List<String>): Window? {
        for (r in toolResults.asReversed()) {
            val f = FIELD.find(r) ?: continue
            val t = END.find(r) ?: continue
            return Window(LocalDate.parse(f.groupValues[1]), LocalDate.parse(t.groupValues[1]),
                OV.find(r)?.let { LocalDate.parse(it.groupValues[1]) })
        }
        return null
    }

    /** 回答和工具算的对不上就返回 (回答里说错的那处, 工具的窗口);对得上或没法判断为 null。 */
    fun mismatch(task: String, answer: String, toolResults: List<String>): Pair<String, Window>? {
        if (!ASKS.containsMatchIn(task)) return null
        val w = window(toolResults) ?: return null
        FIRST_DATE.find(answer)?.let { m ->
            val month = m.groupValues[2].toInt(); val day = m.groupValues[3].toInt()
            if (month != w.from.monthValue || day != w.from.dayOfMonth) return "$month-$day" to w
            RANGE_END.find(answer.substring(m.range.last + 1))?.let { e ->
                val endMonth = e.groupValues[1].takeIf { it.isNotEmpty() }?.toInt() ?: month
                val endDay = e.groupValues[2].toInt()
                val monthEnd = YearMonth.from(w.from).atEndOfMonth()
                val okEnds = setOf(w.to.monthValue to w.to.dayOfMonth, monthEnd.monthValue to monthEnd.dayOfMonth)
                if ((endMonth to endDay) !in okEnds) return "$month-$day 到 $endMonth-$endDay" to w
            }
        }
        val ov = w.ovulation ?: return null
        for (re in listOf(OV_AFTER, OV_BEFORE)) for (m in re.findAll(answer)) {
            val d = m.groupValues[1].toInt()
            if (d != ov.dayOfMonth) return "排卵日 $d 日" to w
        }
        return null
    }
}
