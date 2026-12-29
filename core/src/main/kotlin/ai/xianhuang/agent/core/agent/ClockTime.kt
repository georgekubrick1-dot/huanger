package ai.xianhuang.agent.core.agent

/**
 * 屏上写着的时刻和期望时刻的比对(纯函数,不调模型)。写操作账本里只有两处用([EffectLedger.matches]):工具声明了按时刻比的
 * 「出现」([EffectExpect.Present.clock],现在只有 phone_set_alarm),和期望整段是时刻的「消失」(只让确认更难)。
 * 用户打的字、标签、标题正好是一个时刻时不走这里,照旧逐字比。
 *
 * 0.7.3.4 荣耀回归:phone_set_alarm 期望「03:42」,时钟列表写的是「凌晨3:42」,逐字找永远对不上,闹钟建好了也标「没能确认」。
 *
 * 屏上一处时刻怎么读(拿不准的一律不算读准,[shows] 不认,[mayShow] 仍算「可能是」):
 * - 不带上下午标记的(「03:42」「3:42」「3：42」):按 24 小时制读。这一屏别处出现了上下午标记(是 12 小时制的屏)时,
 *   1–12 点不带标记的读不准(标记可能在另一个节点里,或被读屏按行去重去掉了)。
 * - 带标记、标记和时刻在同一行紧挨着(中间只隔空格)的读得准:中文标记在前(「凌晨3:42」「下午 3:42」),AM / PM 在后
 *   (「3:42 PM」「3:42pm」);反过来的(「3:42 下午」「PM 3:42」)在不会认到相邻时刻头上时也认。前后各一个标记、说法不一的读不准;
 *   标记和钟点对不上的(「早上12:00」「晚上12:00」)读不准。
 * - 标记单独占一行(和时刻是两个节点):只说明这是 12 小时制的屏,这一处读不准。
 * - 带秒的(「1:37:41」「03:42.15」:走着的钟、秒表)不是闹钟、日程上的时刻,不算。
 * - 「3点42分」「下午3点半」「中午12点」也读;「3点」后面的分钟读不出(「3点一刻」「3点多」)或光有「3点」没有标记的,读不准。
 */
internal object ClockTime {
    /** 屏上的一处时刻:[hours] 是它可能是几点(24 小时制),[minute] 是几分(读不出为 null);[sure]:只有一种读法。 */
    data class Mention(val hours: Set<Int>, val minute: Int?, val sure: Boolean) {
        fun isExactly(t: Int): Boolean = sure && minute == t % 60 && hours.singleOrNull() == t / 60
        fun mayBe(t: Int): Boolean = (minute == null || minute == t % 60) && t / 60 in hours
    }

    /** 期望文字整段就是一个 24 小时制的时刻(「03:42」「3:42」「15：42」)时,它是一天里的第几分钟;不是时刻为 null。 */
    fun expected(text: String): Int? {
        val m = EXPECTED.matchEntire(ascii(text).trim()) ?: return null
        val h = m.groupValues[1].toInt()
        val min = m.groupValues[2].toInt()
        return if (h <= 23 && min <= 59) h * 60 + min else null
    }

    /** 屏上确实写着这个时刻:有一处读得准、读出来就是它。 */
    fun shows(screen: String, t: Int): Boolean = mentions(screen).any { it.isExactly(t) }

    /** 屏上可能写着这个时刻:读得准的就是它,或读不准的那几处里有可能是它(核对「消失」时用:有可能还在就不算消失)。 */
    fun mayShow(screen: String, t: Int): Boolean = mentions(screen).any { it.mayBe(t) }

    fun mentions(screen: String): List<Mention> {
        val s = ascii(screen)
        val found = ArrayList<Found>()
        for (m in COLON.findAll(s)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            if (h <= 23 && min <= 59) found += Found(h, min, true, marks(s, m.range.first, m.range.last + 1))
        }
        for (m in DIAN.findAll(s)) dian(s, m)?.let { found += it }
        for (m in SHI.findAll(s)) {
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            val end = m.range.last + 1
            if (h <= 23 && min <= 59 && !SECONDS.containsMatchIn(s.substring(end))) found += Found(h, min, true, marks(s, m.range.first, end))
        }
        val twelve = found.any { it.marks.any } || s.lineSequence().any { standalone(it.trim()) != null }
        return found.map { resolve(it, twelve) }
    }

    /** [plain]:不带标记时也算一个写全了的时刻(「3:42」「3点半」算;光一个「3点」不算)。 */
    private class Found(val h: Int, val minute: Int?, val plain: Boolean, val marks: Marks)

    /** [same]:和时刻同一行、紧挨着的标记(前、后);[loose]:单独占一行、挨着时刻那一行的标记。 */
    private class Marks(val same: List<Period>, val loose: List<Period>) {
        val any: Boolean get() = same.isNotEmpty() || loose.isNotEmpty()
    }

    private fun resolve(f: Found, twelve: Boolean): Mention {
        val same = f.marks.same
        if (same.isNotEmpty()) {
            val hs = same.map { it.hour(f.h) }
            val one = hs.filterNotNull().distinct().singleOrNull()
            return if (one != null && hs.none { it == null }) Mention(setOf(one), f.minute, f.minute != null)
            else Mention(either(f.h) + hs.filterNotNull(), f.minute, false)
        }
        if (f.marks.loose.isNotEmpty()) return Mention(either(f.h) + f.marks.loose.mapNotNull { it.hour(f.h) }, f.minute, false)
        // 不带标记:0 点、13 点以后只有一种读法;1–12 点在 12 小时制的屏上读不准
        if (!twelve || f.h == 0 || f.h >= 13) return Mention(setOf(f.h), f.minute, f.minute != null && f.plain)
        return Mention(either(f.h), f.minute, false)
    }

    /** 12 小时制下这个钟点可能是的两个时刻(13 点以后只有它自己)。 */
    private fun either(h: Int): Set<Int> = when (h) {
        0, 12 -> setOf(0, 12)
        in 1..11 -> setOf(h, h + 12)
        else -> setOf(h)
    }

    private fun dian(s: String, m: MatchResult): Found? {
        val h = m.groupValues[1].toInt()
        if (h > 23) return null
        val end = m.range.last + 1
        if (SECONDS.containsMatchIn(s.substring(end))) return null
        val marks = marks(s, m.range.first, end)
        val two = m.groupValues[4]
        val withFen = m.groupValues[5]
        val minute = when {
            m.groupValues[2].isNotEmpty() -> 30
            m.groupValues[3].isNotEmpty() -> 0
            two.isNotEmpty() -> two.toInt()
            withFen.isNotEmpty() -> withFen.toInt()
            // 「3点一刻」「3点多」「3点5」:分钟读不出
            s.getOrNull(end)?.let { it.isDigit() || it in VAGUE_MINUTE } == true -> null
            // 光一个「3点」:带标记(「下午3点」)才算整点
            else -> return Found(h, 0, false, marks)
        }
        if (minute != null && minute > 59) return null
        return Found(h, minute, true, marks)
    }

    private fun marks(s: String, start: Int, end: Int): Marks {
        val lineStart = s.lastIndexOf('\n', start - 1) + 1
        val lineEnd = s.indexOf('\n', end).let { if (it < 0) s.length else it }
        val before = s.substring(lineStart, start).trimEnd()
        val after = s.substring(end, lineEnd).trimStart()
        val loose = ArrayList<Period>(2)
        if (before.isEmpty() && lineStart > 0) {
            val prevEnd = lineStart - 1
            standalone(s.substring(s.lastIndexOf('\n', prevEnd - 1) + 1, prevEnd).trim())?.let(loose::add)
        }
        if (after.isEmpty() && lineEnd < s.length) {
            val nextEnd = s.indexOf('\n', lineEnd + 1).let { if (it < 0) s.length else it }
            standalone(s.substring(lineEnd + 1, nextEnd).trim())?.let(loose::add)
        }
        return Marks(listOfNotNull(prefix(before), suffix(after)), loose)
    }

    /** 时刻前面紧挨着的标记。中文标记总认;AM / PM 前面紧挨着另一个时刻时(「3:42 PM 5:00」)是前一个的,不认。 */
    private fun prefix(before: String): Period? {
        WORDS.firstOrNull { before.endsWith(it.first) }?.let { return it.second }
        val m = LATIN_END.find(before) ?: return null
        if (before.substring(0, m.range.first).trimEnd().lastOrNull()?.isDigit() == true) return null
        return latin(m)
    }

    /** 时刻后面紧挨着的标记。AM / PM 总认;中文标记后面还连着字(「3:42 晚上吃药」是标签)或紧跟另一个时刻(「3:42 下午 5:00」)时不认。 */
    private fun suffix(after: String): Period? {
        LATIN_START.find(after)?.let { return latin(it) }
        val (word, period) = WORDS.firstOrNull { after.startsWith(it.first) } ?: return null
        val rest = after.substring(word.length)
        if (rest.firstOrNull()?.isLetterOrDigit() == true || rest.trimStart().firstOrNull()?.isDigit() == true) return null
        return period
    }

    /** 整行就是一个标记(和时刻不在同一个节点里)。 */
    private fun standalone(line: String): Period? =
        WORDS.firstOrNull { it.first == line }?.second ?: LATIN_ONLY.matchEntire(line)?.let(::latin)

    private fun latin(m: MatchResult): Period = if (m.groupValues[1].equals("a", ignoreCase = true)) Period.AM else Period.PM

    /** 上下午标记;[hour]:标记下的钟点 [h] 是 24 小时制的几点,对不上(拿不准)为 null。 */
    private enum class Period(vararg val words: String) {
        AM("上午", "午前", "오전"),
        PM("下午", "午後", "午后", "오후"),
        DAWN("凌晨"),
        MORNING("早上", "清晨", "早晨"),
        NOON("中午", "正午"),
        DUSK("傍晚"),
        NIGHT("晚上", "夜晚", "晚间", "夜间", "夜里"),
        MIDNIGHT("午夜", "半夜", "深夜");

        fun hour(h: Int): Int? = when (this) {
            AM -> when (h) { 0, 12 -> 0; in 1..11 -> h; else -> null }
            PM -> when (h) { 0, 12 -> 12; in 1..11 -> h + 12; else -> h }
            DAWN -> when (h) { 0, 12 -> 0; in 1..6 -> h; else -> null }
            MORNING -> if (h in 4..11) h else null
            NOON -> when (h) { in 11..14 -> h; 1, 2 -> h + 12; else -> null }
            DUSK -> when (h) { in 4..8 -> h + 12; in 16..20 -> h; else -> null }
            NIGHT -> when (h) { in 6..11 -> h + 12; in 18..23 -> h; else -> null }
            MIDNIGHT -> when (h) { 0, 12 -> 0; in 1..5 -> h; 10, 11 -> h + 12; 22, 23 -> h; else -> null }
        }
    }

    /**
     * 屏上走着的计时器还剩几秒(每一处一个数):只认三段的「0:09:58」「00:09:58」和写明了分、秒的「0 小时9分58秒」「9分58秒」。
     * 两段的「09:58」不认:和状态栏、闹钟上的时刻分不开(上午 9:58 读成剩 9 分 58 秒),认了会把没设上的说成设上,不认只是确认不了。
     * 带毫秒的(「00:09:58.12」,秒表)不认。
     */
    fun remainingSeconds(screen: String): List<Int> {
        val t = ascii(screen)
        val colon = TIMER_COLON.findAll(t).map { m -> m.groupValues[1].toInt() * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt() }
        val words = TIMER_WORDS.findAll(t).map { m ->
            (m.groupValues[1].takeIf(String::isNotEmpty)?.toInt() ?: 0) * 3600 + m.groupValues[2].toInt() * 60 + m.groupValues[3].toInt()
        }
        return (colon + words).toList()
    }

    private val TIMER_COLON = Regex("(?<![\\d:.])(\\d{1,2}):([0-5]\\d):([0-5]\\d)(?![\\d:.])")
    private val TIMER_WORDS = Regex("(?<![\\d.])(?:(\\d{1,2}) ?(?:小时|小時) ?)?(\\d{1,2}) ?分(?:钟|鐘)? ?([0-5]?\\d) ?秒")

    private val WORDS: List<Pair<String, Period>> = Period.entries.flatMap { p -> p.words.map { it to p } }

    private val EXPECTED = Regex("(\\d{1,2}):(\\d{2})")
    // 前面不连着数字、也不是「数字:」「数字.」的后半截;后面不连着数字,也不是「:秒」「.毫秒」
    private val COLON = Regex("(?<!\\d)(?<!\\d[:.])(\\d{1,2}):(\\d{2})(?![:.]?\\d)")
    // 3点半 / 3点整、3点钟 / 3点05(分) / 3点5分 / 3点
    private val DIAN = Regex("(?<![\\d.:])(\\d{1,2}) ?[点點](?:(半)|(整|钟|鐘)| ?(\\d{2})(?!\\d) ?分?| ?(\\d{1,2}) ?分)?")
    private val SHI = Regex("(?<![\\d.:])(\\d{1,2}) ?[时時] ?(\\d{1,2}) ?分")
    private val SECONDS = Regex("^ ?\\d{1,2} ?秒")
    private const val VAGUE_MINUTE = "一二两三四五六七八九十零〇刻多来几"
    private val LATIN_END = Regex("(?<![a-z])([ap])\\.?m\\.?$", RegexOption.IGNORE_CASE)
    private val LATIN_START = Regex("^([ap])\\.?m\\.?(?![a-z0-9])", RegexOption.IGNORE_CASE)
    private val LATIN_ONLY = Regex("([ap])\\.?m\\.?", RegexOption.IGNORE_CASE)

    /** 全角数字、字母、冒号换成半角,几种冒号、空格写法统一;换行原样留着(标记是不是单独一行要看它)。 */
    private fun ascii(s: String): String {
        if (s.all { it.code < 0x80 }) return s
        val b = StringBuilder(s.length)
        for (c in s) b.append(when (c) {
            in '！'..'～' -> c - 0xFEE0
            '∶', '﹕', '︓' -> ':'
            '　', ' ', ' ', ' ', ' ' -> ' '
            else -> c
        })
        return b.toString()
    }
}
