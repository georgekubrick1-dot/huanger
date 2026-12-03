package ai.xianhuang.agent.core.cap.phone.pagerule

/**
 * 读经期(intent read_period)的引擎结论:从规则流一路抄下的读数行(「页名 读到：…」)直接算出「最近一次经期开始」和「周期天数」,
 * 并写明出处,交还时作为结论行给模型(0.7.1.1 S1 OPPO C 组:模型照页面上的「平均周期 0 天」默认文案作答,3/8)。
 *
 * 只认这几种读数:
 * - 本周期起止「11月3日-11月30日」(荣耀统计历史记录):起始日 + 起止含首尾天数;
 * - 「当前周期：开始于11月03日」/「当前周期：11月3日-今天」(OPPO、美柚):起始日;
 * - 「11月30日结束」(OPPO 首页卡):本周期结束日,和起始日算含首尾天数;
 * - 「周期28天」(美柚经期设置):设置的周期天数,优先于推算。
 * 页面上的「平均周期 0 天」一类默认值从不进结论(不抄、不认 0)。算不出就不给结论,交模型照常读。
 */
object PeriodConclusion {
    data class Result(val start: String, val cycleDays: Int, val startSource: String, val cycleSource: String) {
        fun line(): String = "Engine conclusion (answer source, computed by the engine from the readings above): " +
            "last period start = $start (from $startSource); cycle length = $cycleDays 天 (from $cycleSource). " +
            "Answer with exactly these two values. Never report 平均周期 0 天, an empty 周期天数 or the running day count (第N天 / 已进行N天) as the cycle. " +
            "This is a read-only lookup and the answer is complete: reply to the user now, with no further tool calls " +
            "(do not load or call cycle_care, do not record or sync anything)."
    }

    private val DATE = "(\\d{1,2})月(\\d{1,2})日"
    private val RANGE = Regex("$DATE\\s*[-–—~至]\\s*$DATE")
    private val CURRENT = Regex("当前周期[：:]\\s*(?:开始于)?\\s*$DATE")
    private val END = Regex("$DATE\\s*结束")
    private val SETTING = Regex("(?<!平均)周期\\s*(\\d{1,2})\\s*天")

    /** [lines] 是交还说明里的读数行(含页名)。[year] 只用来算月份天数(跨年按下一年)。 */
    fun from(lines: List<String>, year: Int = 2026): Result? {
        val reads = lines.filter { "读到：" in it }
        fun page(l: String) = l.substringBefore(" 读到：").trim()
        fun body(l: String) = l.substringAfter("读到：")
        var start: Pair<Int, Int>? = null; var startSrc = ""
        var end: Pair<Int, Int>? = null; var endSrc = ""
        var setting: Int? = null; var settingSrc = ""
        for (l in reads) {
            val b = body(l)
            CURRENT.find(b)?.let { m -> if (start == null) { start = m.md(1); startSrc = "${page(l)}「${m.value}」" } }
            RANGE.find(b)?.let { m ->
                if (start == null) { start = m.md(1); startSrc = "${page(l)}「${m.value}」" }
                if (end == null) { end = m.md(3); endSrc = "${page(l)}「${m.value}」" }
            }
            END.find(b)?.let { m -> if (end == null) { end = m.md(1); endSrc = "${page(l)}「${m.value}」" } }
            SETTING.find(b)?.let { m -> m.groupValues[1].toInt().takeIf { it in 15..60 }?.let { if (setting == null) { setting = it; settingSrc = "${page(l)}「${m.value}」" } } }
        }
        val s = start ?: return null
        val label = "${s.first}月${s.second}日"
        setting?.let { return Result(label, it, startSrc, settingSrc) }
        val e = end ?: return null
        val days = inclusiveDays(s, e, year)?.takeIf { it in 15..60 } ?: return null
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
