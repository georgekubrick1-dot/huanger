package ai.xianhuang.agent.core.agent

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * 日期对星期(0.7.3.7 T3,R1-17):任务规格的快模型只拿到一行「Local time」,「下周一」心算错过 2/32 次,
 * 其中一次把日程建错了日子还被判办成。这里给它一张日期对星期的表,并把原话里「这周 / 下周 / 下下周 / 上周 + 星期几」
 * 换成日期一起给;写出来的日期和原话的星期对不上就按算出的日期改回来。看图判分([RunJudge])的材料也带上这几个换算。
 * 一周从周一算到周日。没带前缀的「周三」不换算(可能是这周也可能是下周,留给模型按语境判断)。
 */
internal object WeekdayDates {
    private val NAMES = "一二三四五六日"
    /** 带前缀的星期说法:下下周一、下个星期三、这周日、本周六、上礼拜五。 */
    private val SAID = Regex("(下下个?|下个?|这个?|本|上个?)(?:周|星期|礼拜)([一二三四五六日天])")
    /** 原话里写了具体日期(12月15日、12-15、2026-12-15):以用户给的为准,不去改规格。 */
    private val EXPLICIT = Regex("\\d{1,2}\\s*月\\s*\\d{1,2}\\s*[日号]|\\d{4}-\\d{1,2}-\\d{1,2}|(?<![\\d:])\\d{1,2}[-/.]\\d{1,2}(?![\\d:])")
    private val NOW_DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    /** 规格里的日期:2026-12-15、2026年12月15日、12月15日/号;后面可跟(周一)/ 星期一。 */
    private val SPEC_DATE = Regex("(?:(\\d{4})\\s*[-年]\\s*)?(\\d{1,2})\\s*[-月]\\s*(\\d{1,2})(?:\\s*[日号])?(\\s*[（(]?\\s*(?:周|星期|礼拜)([一二三四五六日天])\\s*[)）]?)?")

    data class Said(val phrase: String, val date: LocalDate)

    fun weekdayName(d: LocalDate) = "周" + NAMES[d.dayOfWeek.value - 1]

    fun format(d: LocalDate) = "%04d-%02d-%02d (%s)".format(d.year, d.monthValue, d.dayOfMonth, weekdayName(d))

    private fun dow(c: Char): DayOfWeek = DayOfWeek.of(if (c == '天') 7 else NAMES.indexOf(c) + 1)

    /**
     * 原话里带前缀的星期说法和它对应的日期(按出现顺序,同一说法只给一次)。「这周 / 本周」说的星期几在这周已经过去了的
     * (周日说「这周六」)不换算:多半是说接下来那个,也可能真问昨天,留给模型看语境。
     */
    fun said(text: String, today: LocalDate): List<Said> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return SAID.findAll(text).mapNotNull { m ->
            val weeks = when (m.groupValues[1].removeSuffix("个")) {
                "下下" -> 2L
                "下" -> 1L
                "上" -> -1L
                else -> 0L
            }
            val date = monday.plusWeeks(weeks).plusDays(dow(m.groupValues[2][0]).value - 1L)
            if (weeks == 0L && date < today) null else Said(m.value, date)
        }.distinctBy { it.phrase }.toList()
    }

    /** 本周、下周、下下周各从周一到周日,和从今天起 [DAYS] 天的日期对星期。 */
    fun weeks(today: LocalDate): Triple<String, String, String> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        fun week(n: Long) = monday.plusWeeks(n).let { "${format(it)} … ${format(it.plusDays(6))}" }
        return Triple(week(0), week(1), week(2))
    }

    fun days(today: LocalDate): String = (0L until DAYS).joinToString(", ") { format(today.plusDays(it)) }

    /** 「Local time: 2026-12-12 10:00 Saturday (UTC+08:00)」里的日期;读不出为 null。 */
    fun today(nowLine: String): LocalDate? = NOW_DATE.find(nowLine)?.let { runCatching { LocalDate.parse(it.value) }.getOrNull() }

    /**
     * 规格里写错的日期改回来:原话有「下周一」这类说法时,规格里
     * - 紧跟在同一说法后面的日期(「下周一（12月15日）」「下周一,即12月15号」),和算出的日期不一样、相差两周以内的;
     * - 或标着星期几、而这个星期几和日期本身对不上的(「12月15日(周一)」,12-15 是周二),原话里这个星期几只对应一天的;
     * 换成算出的日期(格式照规格原来的写法),星期标注一并改对。日期和星期本来对得上、又不贴着说法的不动(可能说的是别的日子)。
     */
    fun fix(text: String, said: List<Said>, today: LocalDate): String {
        if (said.isEmpty()) return text
        val dates = said.map { it.date }.toSet()
        val byWeekday = said.groupBy { it.date.dayOfWeek }.filterValues { v -> v.map { it.date }.distinct().size == 1 }.mapValues { it.value.first().date }
        return SPEC_DATE.replace(text) { m ->
            val month = m.groupValues[2].toInt()
            val day = m.groupValues[3].toInt()
            if (month !in 1..12 || day !in 1..31) return@replace m.value
            val year = m.groupValues[1].toIntOrNull() ?: nearestYear(month, today)
            val written = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return@replace m.value
            val before = text.substring(maxOf(0, m.range.first - AFTER_PHRASE), m.range.first)
            // 贴着的说法按它自己的写法换算(规格写「下周一」、原话说「下个星期一」也认),只认原话里也有的那天
            val byPhrase = said(before, today).lastOrNull()?.date?.takeIf { it in dates }
                ?.takeIf { kotlin.math.abs(ChronoUnit.DAYS.between(written, it)) <= 14 }
            val mark = m.groupValues[5].takeIf { it.isNotEmpty() }?.let { dow(it[0]) }
            val byMark = mark?.takeIf { it != written.dayOfWeek }?.let { byWeekday[it] }
                ?.takeIf { kotlin.math.abs(ChronoUnit.DAYS.between(written, it)) <= 7 }
            val target = byPhrase ?: byMark ?: return@replace m.value
            if (target == written) m.value else rewrite(m, target)
        }
    }

    /** 整份规格的文字字段都按 [fix] 改;原话里写了具体日期、或没有带前缀的星期说法时原样返回。 */
    fun fixSpec(spec: TaskSpec, message: String, today: LocalDate): TaskSpec {
        if (explicit(message)) return spec
        val said = said(message, today)
        if (said.isEmpty()) return spec
        fun f(s: String) = fix(s, said, today)
        fun fl(l: List<String>) = l.map(::f)
        val next = spec.copy(goal = f(spec.goal), deliverable = f(spec.deliverable), anchor = f(spec.anchor),
            doneCriteria = fl(spec.doneCriteria), constraints = fl(spec.constraints), missing = fl(spec.missing),
            confirmFirst = fl(spec.confirmFirst), plan = fl(spec.plan))
        return if (next == spec) spec else next
    }

    private fun nearestYear(month: Int, today: LocalDate): Int = when {
        month - today.monthValue > 6 -> today.year - 1
        today.monthValue - month > 6 -> today.year + 1
        else -> today.year
    }

    /** 照原来的写法换日期;原来标了星期的,标注也换成对的。 */
    private fun rewrite(m: MatchResult, d: LocalDate): String {
        val v = m.value
        val mark = m.groups[4]?.value.orEmpty()
        val core = v.removeSuffix(mark)
        val newCore = when {
            m.groupValues[1].isNotEmpty() && core.contains('年') -> "${d.year}年${d.monthValue}月${d.dayOfMonth}" + (if (core.endsWith("号")) "号" else if (core.endsWith("日")) "日" else "")
            m.groupValues[1].isNotEmpty() -> "%04d-%02d-%02d".format(d.year, d.monthValue, d.dayOfMonth)
            core.contains('月') -> "${d.monthValue}月${d.dayOfMonth}" + (if (core.endsWith("号")) "号" else if (core.endsWith("日")) "日" else "")
            else -> "${d.monthValue}-${d.dayOfMonth}"
        }
        val newMark = if (mark.isEmpty()) "" else mark.replace(Regex("[一二三四五六日天](?=\\s*[)）]?\\s*$)"), NAMES[d.dayOfWeek.value - 1].toString())
        return newCore + newMark
    }

    /** 原话里写了具体日期。 */
    fun explicit(text: String): Boolean = EXPLICIT.containsMatchIn(text)

    /** 紧贴在日期前面的不带前缀的星期:「周五（12月12日）」「星期五，12月12日」。 */
    private val MARK_BEFORE = Regex("(?<![下这本上个])(?:周|星期|礼拜)([一二三四五六日天])\\s*[（(,，、]?\\s*$")

    /**
     * 给用户看的卡片文字(追问卡的题干和选项)里日期和标的星期对不上时,星期按日期改对(0.7.3.8,R1 D1 r4:
     * 选项写「只提醒今天（12月12日周五）10点」,12-12 是周六)。用户点了选项,计划按日期建;星期写错会让人以为是另一天。
     * 先按原话里「下周一」这类说法改日期([fix]),剩下的日期不动、只改星期:标在日期后面的(12月12日周五)和紧贴在前面、
     * 不带「下 / 这 / 本 / 上」的(周五 12月12日)。只认写了「月」或四位年份的日期(「10-12 点」这类时段不当日期)。
     */
    fun fixCard(text: String, words: String, today: LocalDate): String {
        val said = if (explicit(words)) emptyList() else said(words, today)
        val byPhrase = fix(text, said, today)
        return SPEC_DATE.replace(byPhrase) { m ->
            val core = m.value.removeSuffix(m.groups[4]?.value.orEmpty())
            if (!core.contains('月') && m.groupValues[1].isEmpty()) return@replace m.value
            val month = m.groupValues[2].toInt()
            val day = m.groupValues[3].toInt()
            val year = m.groupValues[1].toIntOrNull() ?: nearestYear(month, today)
            val date = runCatching { LocalDate.of(year, month, day) }.getOrNull() ?: return@replace m.value
            val right = NAMES[date.dayOfWeek.value - 1]
            val after = m.groups[5]?.value
            if (after != null) return@replace if (dow(after[0]) == date.dayOfWeek) m.value
                else m.value.substring(0, m.groups[5]!!.range.first - m.range.first) + right + m.value.substring(m.groups[5]!!.range.last + 1 - m.range.first)
            m.value
        }.let { fixed -> fixMarkBefore(fixed, today) }
    }

    /** [fixCard] 的第二种:星期紧贴在日期前面。 */
    private fun fixMarkBefore(text: String, today: LocalDate): String {
        val out = StringBuilder(text)
        // 从后往前改,前面的下标不受影响
        for (m in SPEC_DATE.findAll(text).toList().asReversed()) {
            if (m.groups[5] != null || (!m.value.contains('月') && m.groupValues[1].isEmpty())) continue
            val before = MARK_BEFORE.find(text.substring(maxOf(0, m.range.first - 6), m.range.first)) ?: continue
            val month = m.groupValues[2].toInt()
            val year = m.groupValues[1].toIntOrNull() ?: nearestYear(month, today)
            val date = runCatching { LocalDate.of(year, month, m.groupValues[3].toInt()) }.getOrNull() ?: continue
            if (dow(before.groupValues[1][0]) == date.dayOfWeek) continue
            val at = maxOf(0, m.range.first - 6) + before.groups[1]!!.range.first
            out.setCharAt(at, NAMES[date.dayOfWeek.value - 1])
        }
        return out.toString()
    }

    /** 表里列多少天:从今天起三周,够到「下下周日」以外的大多数说法。 */
    const val DAYS = 21L
    /** 日期前面多少个字以内出现同一说法,就算是在说它。 */
    private const val AFTER_PHRASE = 8
}
