package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunEvent

/** 用户要的是屏上一串条目:全部(哪些、分别是什么)、排在最前的几个(前三名)、挑几个。由目标说明写([TaskSpec.list]),不按关键词猜。 */
internal data class ListAsk(val want: Want, val count: Int? = null) {
    enum class Want(val wire: String) { All("all"), First("first"), Pick("pick") }

    /** 目标说明里的写法:「all」「first 3」「pick 3」。 */
    val wire: String get() = listOfNotNull(want.wire, count).joinToString(" ")

    /** 要几个只认用户说过的数:[words] 里没有这个数(「最近的是哪几个」)就按全部算,不拿模型补的数去要求答复。 */
    fun checked(words: String): ListAsk {
        val n = count ?: return this
        val said = Regex("\\d+|[一两二三四五六七八九十]+").findAll(words).any { ListAnswerGuard.number(it.value) == n }
        return if (said) this else ListAsk(Want.All)
    }

    companion object {
        /** 读「all」「first 3」「pick 3」;「count」(只要个数)、「no」、没写、要几个却没说几个、只要一个的都为 null(没有一串条目可核对)。 */
        fun parse(s: String): ListAsk? {
            val parts = s.trim().lowercase().split(Regex("\\s+"))
            val w = Want.entries.firstOrNull { it.wire == parts[0] } ?: return null
            if (w == Want.All) return ListAsk(w)
            return parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 2..MAX }?.let { ListAsk(w, it) }
        }

        private const val MAX = 500
    }
}

/**
 * 列表类答复的核对(0.7.3.16,ADR 0083):只读任务里用户要的是一串条目时,答复交出前数一遍它自己列了几条,
 * 和它写的总数、用户要的个数比([countGap]),再看有没有同一条列了两遍、连总数也跟着多算的([repeated])。只由代码数,不调模型:让模型对照读到的原文判漏项和顺序试过,
 * 半数对的答复被误退(数据见 ADR)。
 *
 * 对不上就把差在哪告诉模型,让它补读或改写;**一次任务最多退回一次**,之后的答复照常交出。一个任务一个实例。
 *
 * 0.7.3.21 补两处(农场 12-25 起的记录):目标说明没归成列表的只读问题(「有没有订单」),答复自己又写总数又列条目的也数;
 * 要全部条目、答复里却一条没列,而清单在前面的过程话或被退回的草稿里([missing]),另退回一次让它重发——用户只看得到最后这段。
 */
internal class ListAnswerGuard(
    private val emit: (RunEvent) -> Unit,
    private val now: () -> Long,
) {
    /** 退回过了:这次任务不再核对。 */
    var bounced = false
        private set

    /** 因为没带清单退回过了。 */
    private var resent = false

    /** 两种核对都用掉了,不用再来。 */
    val done get() = bounced && resent

    /**
     * [answer] 要当最终答复交出。放行为 null,否则是给模型的提醒。[ask] 为 null:目标说明没归成列表,只看它自己写的总数。
     * [earlier]:这次任务里它之前写过的话(含被退回的草稿),从新到旧。
     */
    fun check(ask: ListAsk?, answer: String, earlier: Sequence<String> = emptySequence()): Notice? {
        if (!resent && ask != null && missing(ask, answer, earlier)) {
            resent = true
            return bounce(ask, Feedback["list_missing"])
        }
        if (bounced) return null
        val problem = if (ask == null) totalGap(answer) else countGap(ask, answer) ?: repeated(ask, answer)
        if (problem == null) {
            if (ask != null) emit(RunEvent.State(now(), CHECKED_STATE, ask.wire))
            return null
        }
        bounced = true
        return bounce(ask, problem)
    }

    private fun bounce(ask: ListAsk?, problem: String): Notice {
        emit(RunEvent.State(now(), OFF_STATE, (ask?.wire ?: UNASKED) + ": " + problem))
        return Notice(Feedback["unconfirmed_source"], Feedback.format("list_held", "problem" to problem))
    }

    companion object {
        /** 运行事件:核对过、数得上(或没有可数的);detail 是要哪一类。 */
        const val CHECKED_STATE = "list_checked"
        /** 运行事件:条数对不上,退回了一次;detail 是要哪一类、差在哪。 */
        const val OFF_STATE = "list_mismatch"

        /** 目标说明没归成列表时,事件里写的类别。 */
        private const val UNASKED = "unasked"
        /** 之前的话里至少列了这么多条,才算「清单写在前面了」。 */
        private const val EARLIER_ENTRIES = 3

        private val ITEM = Regex("""^(?:[-*•>#]\s*)*(?:\*\*)?(\d{1,3})(?:[.、)）](?!\d)|\s*\|)\s*\S""")
        private val ROW = Regex("""^\|\s*\**(\d{1,3})\**\s*\|""")
        private val BULLET = Regex("""^[-*•]\s+\S""")
        /** 表头下面那行分隔线。 */
        private val RULE = Regex("""^\|?[\s:|-]+$""")
        private const val UNITS = "个家件条台张篇份款部场位只本首辆笔套单班趟"
        /** 「9 家」「三台」这样的数;前面是小数、价钱、「第」「前」「每」的不算,后面是「个月」「个小时」「张图」的不算。 */
        private val COUNT = Regex("""(?<![\d.¥￥第前近每])(?<![第前近每]\s)(\d{1,3}|[一两二三四五六七八九十])\s*[$UNITS](?!半|月|小时|人|多|左右|图|照)""")
        private val TOTAL = Regex("""(?:(?:共计|总共|一共|合计|共)(?:有|是|找到|读到|看到|能看到|能查到)?|能看到|能查到)\s*(\d{1,3}|[一两二三四五六七八九十])\s*[$UNITS](?!半|月|小时|人|多|左右|图|照)""")
        private val DIGITS = mapOf("一" to 1, "两" to 2, "二" to 2, "三" to 3, "四" to 4, "五" to 5, "六" to 6, "七" to 7, "八" to 8, "九" to 9, "十" to 10)
        internal fun number(s: String): Int? = s.toIntOrNull() ?: DIGITS[s]

        /** 条目的名字到这里为止,后面是它的说明(状态、价钱、时间)。 */
        private val NAME_END = Regex("""\s*(?:[—–：，；|\t]|\s-\s|[:,;](?!\d))""")

        /**
         * 要全部的列表里同一条编了两个号、写的总数又把它算了两次(真机:8 家店答 9 家,第 6 条和第 9 条一字不差)。
         * 只认整条相同,或名字相同而其中一条没有说明;同名但说明不同的(同款两件不同价、同名的两张券)是两条,不算。
         * 真有两条一模一样的也会问一次,让模型核对,由它决定。
         */
        internal fun repeated(ask: ListAsk, answer: String): String? {
            if (ask.want != ListAsk.Want.All) return null
            val (runs, lead) = numbered(answer) ?: return null
            val text = lead.replace("*", "")
            val said = TOTAL.find(text)?.let { number(it.groupValues[1]) } ?: COUNT.find(text)?.let { number(it.groupValues[1]) } ?: return null
            if (said != runs.sum()) return null
            fun plain(s: String) = s.filter { it.isLetterOrDigit() }.lowercase()
            val seen = mutableMapOf<String, MutableList<Pair<Int, String>>>()
            for (line in answer.lineSequence()) {
                val l = line.trim()
                val m = ITEM.find(l) ?: continue
                val body = l.substring(m.range.last).replace("*", "").trim()
                val end = NAME_END.find(body)
                val name = plain(end?.let { body.substring(0, it.range.first) } ?: body)
                val rest = plain(end?.let { body.substring(it.range.last + 1) }.orEmpty())
                if (name.length < 2) continue
                val same = seen.getOrPut(name) { mutableListOf() }
                val n = m.groupValues[1].toInt()
                same.firstOrNull { it.second == rest || it.second.isEmpty() || rest.isEmpty() }
                    ?.let { return Feedback.format("list_twice", "a" to it.first, "b" to n) }
                same += n to rest
            }
            return null
        }

        /** 答复里编号的或表格里的条目有几条。 */
        private fun entries(answer: String): Int = (numbered(answer)?.first ?: table(answer)?.runs).orEmpty().sum()

        /**
         * 没归成列表的问题(「有没有订单」):只在答复写明了总数、又列了条目时比这两个数。
         * 列出的不到总数一半是摘了几条(「共 22 班,最早的几班」),用户本来也没要全部,不算。
         */
        internal fun totalGap(answer: String): String? {
            val lead = (numbered(answer)?.second ?: table(answer)?.lead ?: return null).replace("*", "")
            val total = TOTAL.find(lead)?.let { number(it.groupValues[1]) } ?: return null
            return if (entries(answer) * 2 > total) countGap(ListAsk(ListAsk.Want.All), answer) else null
        }

        /** 要全部条目,[answer] 里没有清单(只有几条「-」说明,不到一半的也算没有),而清单写在 [earlier] 里。 */
        internal fun missing(ask: ListAsk, answer: String, earlier: Sequence<String>): Boolean {
            if (ask.want != ListAsk.Want.All || entries(answer) > 0) return false
            val notes = answer.lineSequence().count { BULLET.containsMatchIn(it.trim()) }
            return earlier.any { said -> entries(said).let { it >= EARLIER_ENTRIES && notes * 2 < it } }
        }

        /** 答复里列了条目没有:编号的、「-」开头的或表格里的一行都算。 */
        internal fun lists(answer: String): Boolean = answer.lineSequence().any { l ->
            l.trim().let { ITEM.containsMatchIn(it) || BULLET.containsMatchIn(it) || it.startsWith("|") }
        }

        /**
         * 这一条只有编号、没写内容(s23-ele-15:「一共 9 家」,第 9 条是「……」):正文里一个字母、数字、汉字都没有。
         * 编号照样往下接,但不算列出了一条。
         */
        private fun hollow(body: String): Boolean = body.none { it.isLetterOrDigit() } && body.none { it.isSurrogate() }

        /** 答复里编了号的条目:每串从 1 起连着编的有几条(接着上一串往下编的算同一串),和第一条之前的那段话。没有编号条目为 null。 */
        internal fun numbered(answer: String): Pair<List<Int>, String>? {
            val runs = mutableListOf<Int>()
            var last = 0
            var first = -1
            var at = 0
            for (line in answer.lineSequence()) {
                val l = line.trim()
                val m = ITEM.find(l) ?: ROW.find(l)
                val n = m?.groupValues?.get(1)?.toIntOrNull()
                if (m != null && n != null) {
                    // 并列名次(1、2、2)各算一条
                    if (runs.isNotEmpty() && (n == last + 1 || n == last)) { if (!hollow(l.substring(m.groups[1]!!.range.last + 1))) runs[runs.lastIndex]++; last = n }
                    else if (n == 1) { runs += 1; last = 1 }
                    if (first < 0 && runs.isNotEmpty()) first = at
                }
                at += line.length + 1
            }
            return if (runs.isEmpty()) null else runs to answer.substring(0, first)
        }

        /**
         * 没编号的表格(0.7.3.20):去掉表头,一行一条。[runs] 是每张表几行,[lead] 是第一张之前的话。
         * [also] 是同一张表换个数法也说得通的条数:横着一样一列的对比表有几列;第一格相同的几行合起来算有几样
         * (同一个车次到两个站各占一行,说「17 个车次」)。「-」开头的不数:它多半是一条里的几项说明,试过,误退太多。
         */
        private class Table(val runs: List<Int>, val lead: String, val also: Set<Int>)

        private fun table(answer: String): Table? {
            val lines = answer.lines()
            val tables = ArrayList<IntRange>()
            var from = -1
            for (i in 0..lines.size) {
                val row = i < lines.size && lines[i].trim().startsWith("|")
                if (row && from < 0) from = i
                if (!row && from >= 0) { tables += from until i; from = -1 }
            }
            fun cells(i: Int) = lines[i].trim().trim('|').split('|').map(String::trim)
            // 表头、分隔行之外的才是条目
            val lists = tables.filter { t -> t.count() > 2 && RULE.matches(lines[t.first + 1].trim()) }
            if (lists.isEmpty()) return null
            fun rows(t: IntRange) = (t.first + 2..t.last).filter { !hollow(lines[it]) }
            return Table(lists.map { rows(it).size }, lines.take(lists.first().first).joinToString("\n"),
                lists.flatMap { t -> listOf(cells(t.first).size - 1, rows(t).map { cells(it).first() }.distinct().size) }.toSet())
        }

        private fun indent(line: String) = line.length - line.trimStart().length

        /**
         * 答复列出的条数和它写的总数、用户要的个数对不上时,说明差在哪;对得上、没编号、没写数都为 null。
         * 写明只列了其中几条的(「共 40 件,先列前 34 件」「只找到 2 件」)不算对不上:列出的条数它自己说了。
         */
        internal fun countGap(ask: ListAsk, answer: String): String? {
            val plain = numbered(answer)
            val table = if (plain == null) table(answer) ?: return null else null
            val runs = plain?.first ?: table!!.runs
            val text = (plain?.second ?: table!!.lead).replace("*", "")
            val listed = runs.sum()
            val said = COUNT.findAll(text).mapNotNull { number(it.groupValues[1]) }.toList()
            if (ask.want == ListAsk.Want.All) {
                if (listed < 2) return null
                val total = TOTAL.find(text)?.let { number(it.groupValues[1]) } ?: said.firstOrNull() ?: return null
                // 「1 班也没有」「一个页面」说的不是表里有几条
                if (table != null && total < 2) return null
                if (total in runs || listed in said || total == listed || total in table?.also.orEmpty()) return null
                // 前半编号、后半用「-」列的:没编号的那些也可能是条目,加上够数就不算对不上
                // 缩进在编号下面的「-」是那一条的说明(「   - 18:52 出发」),不是条目
                val edge = answer.lineSequence().filter { ITEM.containsMatchIn(it.trim()) }.minOfOrNull(::indent) ?: 0
                val more = answer.lineSequence().count { l -> indent(l) <= edge && l.trim().let { BULLET.containsMatchIn(it) && !ITEM.containsMatchIn(it) } }
                if (plain != null && total in listed..listed + more) return null
                return Feedback.format("list_total_off", "said" to total, "listed" to listed)
            }
            val asked = ask.count ?: return null
            if (asked in runs || listed == asked || asked in table?.also.orEmpty() || (listed < asked && listed in said)) return null
            // 要前三名、列完前三又附上后面几名的不算错;自己说「三台」却列了四条的才算
            if (ask.want == ListAsk.Want.First && listed > asked && (asked !in said || listed in said)) return null
            return Feedback.format("list_asked_off", "asked" to asked, "listed" to listed)
        }
    }
}
