package ai.xianhuang.agent.core.cap.phone.pagerule

/**
 * 读经期(intent read_period)的引擎结论:从规则流一路抄下的读数行(「页名 读到：…」)直接算出「最近一次经期开始」和「周期天数」,
 * 并写明出处,交还时作为结论行给模型(0.7.1.1 S1 OPPO C 组:模型照页面上的「平均周期 0 天」默认文案作答,3/8)。
 *
 * 只认这几种读数:
 * - 本周期起止「11月3日-11月30日」(荣耀统计历史记录):起始日 + 起止含首尾天数;
 * - 「当前周期：开始于11月03日」/「当前周期：11月3日-今天」(OPPO、美柚):起始日;
 * - 「黄体期第 2 天 | 11月30日结束」(OPPO 首页卡):这个日期是卡上写着的那个阶段的结束日,只有黄体期(周期最后一段)的结束日才是本周期结束日,
 *   和起始日算含首尾天数;排卵期、经期的结束日,或没抄到是哪个阶段的,不拿来算周期(0.7.3.20,pld-ohealth-2 把排卵期结束日算成 43 天);
 * - 「平均周期天数 | 21 天」(OPPO 所有记录、日历页):App 自己统计的平均周期。和算出来的相差超过 [MAX_GAP_DAYS] 天,说明记录漏记或口径不一,
 *   不下结论,交模型照屏读;对得上就报屏上写的这个数;
 * - 「周期28天」(美柚经期设置):设置的周期天数,优先于推算。
 * 页面上的「平均周期 0 天」一类默认值从不进结论(不抄、不认 0)。算不出就不给结论,交模型照常读。
 */
object PeriodConclusion {
    data class Result(val start: String, val cycleDays: Int, val startSource: String, val cycleSource: String) {
        fun line(): String = "Engine conclusion (answer source, computed by the engine from the readings above): " +
            "last period start = $start (from $startSource); cycle length = $cycleDays 天 (from $cycleSource). " +
            "For these two, answer with exactly these values. Never report 平均周期 0 天, an empty 周期天数 or the running day count (第N天 / 已进行N天) as the cycle. " +
            "This is a read-only lookup (do not load or call cycle_care, do not record or sync anything). " +
            "If that is all the user asked, the answer is complete: reply to the user now, with no further tool calls. " +
            "Anything else the user asked (how many days the period lasted, when the next period comes, an earlier record) is not in this line: read it from the App."
    }

    private val DATE = "(\\d{1,2})月(\\d{1,2})日"
    private val RANGE = Regex("$DATE\\s*[-–—~至]\\s*$DATE")
    private val CURRENT = Regex("当前周期[：:]\\s*(?:开始于)?\\s*$DATE")
    private val END = Regex("$DATE\\s*结束")
    private val PHASE = Regex("(经期|卵泡期|排卵期|黄体期)\\s*第\\s*\\d+\\s*天")
    private const val LAST_PHASE = "黄体期"
    private val AVERAGE = Regex("平均周期(?:天数)?[\\s|]*(\\d{1,2})\\s*天")
    /** 算出来的周期和 App 写的平均周期最多差这么多天还算一回事(周期前后差一周以内是常见波动)。 */
    private const val MAX_GAP_DAYS = 7
    private val SETTING = Regex("(?<!平均)周期\\s*(\\d{1,2})\\s*天")

    /** [lines] 是交还说明里的读数行(含页名)。[year] 默认取当前系统年份(D-3 移除 2026 硬编码;跨年按下一年)。 */
    fun from(lines: List<String>, clock: java.time.Clock): Result? =
        from(lines, java.time.LocalDate.now(clock).year)

    fun from(lines: List<String>, year: Int = java.time.LocalDate.now().year): Result? {
        val reads = lines.filter { "读到：" in it }
        fun page(l: String) = l.substringBefore(" 读到：").trim()
        fun body(l: String) = l.substringAfter("读到：")
        var start: Pair<Int, Int>? = null; var startSrc = ""
        var end: Pair<Int, Int>? = null; var endSrc = ""
        var setting: Int? = null; var settingSrc = ""
        var average: Int? = null; var averageSrc = ""
        for (l in reads) {
            val b = body(l)
            CURRENT.find(b)?.let { m -> if (start == null) { start = m.md(1); startSrc = "${page(l)}「${m.value}」" } }
            RANGE.find(b)?.let { m ->
                if (start == null) { start = m.md(1); startSrc = "${page(l)}「${m.value}」" }
                if (end == null) { end = m.md(3); endSrc = "${page(l)}「${m.value}」" }
            }
            if (PHASE.find(b)?.groupValues?.get(1) == LAST_PHASE) END.find(b)?.let { m -> if (end == null) { end = m.md(1); endSrc = "${page(l)}「${m.value}」" } }
            SETTING.find(b)?.let { m -> m.groupValues[1].toInt().takeIf { it in 15..60 }?.let { if (setting == null) { setting = it; settingSrc = "${page(l)}「${m.value}」" } } }
            AVERAGE.find(b)?.let { m -> m.groupValues[1].toInt().takeIf { it in 15..60 }?.let { average = it; averageSrc = "${page(l)}「${m.value}」" } }
        }
        val s = start ?: return null
        val label = "${s.first}月${s.second}日"
        setting?.let { return Result(label, it, startSrc, settingSrc) }
        val e = end ?: return null
        val days = inclusiveDays(s, e, year)?.takeIf { it in 15..60 } ?: return null
        average?.let { avg -> return if (kotlin.math.abs(days - avg) > MAX_GAP_DAYS) null else Result(label, avg, startSrc, averageSrc) }
        return Result(label, days, startSrc, "$startSrc → $endSrc, counted inclusive")
    }

    private fun MatchResult.md(i: Int) = groupValues[i].toInt() to groupValues[i + 1].toInt()

    internal fun inclusiveDays(s: Pair<Int, Int>, e: Pair<Int, Int>, year: Int): Int? = runCatching {
        val a = java.time.LocalDate.of(year, s.first, s.second)
        var b = java.time.LocalDate.of(year, e.first, e.second)
        if (b.isBefore(a)) b = b.plusYears(1)
        (java.time.temporal.ChronoUnit.DAYS.between(a, b) + 1).toInt()
    }.getOrNull()
}
