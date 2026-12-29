package ai.xianhuang.agent.core.record

import ai.xianhuang.agent.core.observation.PlaceKind

/**
 * 回答末尾的「内容卡」:找内容的题(在 App 或网页里搜、挑帖子、视频、书、商品、店……)做完后,
 * 回答里点名的那几条内容各成一张卡,点开把那个 App 拉到前台、尽量直达那条内容。
 *
 * 全由代码从运行记录里找,不靠模型另写:回答里加粗或书名号括起来的名字,在本次读过的某个 App 界面或网页的同一行里原样出现过,
 * 就是「选出来的内容」,出处是读到它的那个 App(包名)或那一页(网址,只认 http/https)。
 * 出处先认标题就是这个名字的那一页(它自己的详情页,取最后读的;搜索结果页不算),再认 App,最后才是别的网页。
 * 只在找东西、看东西的任务里出:没办成(失败、取消、出错)、有对外动作(发送、提交)或经过付款审批的运行不出卡。
 */
data class ContentCard(
    /** 回答里写的名字(去掉书名号、加粗)。 */
    val title: String,
    /** 回答里同一行名字后面的说明(作者、播放量、价格等),截短;没有为 null。 */
    val meta: String?,
    /** 读到它的 App;网页上读到的为 null。 */
    val pkg: String?,
    /** 网页上读到的:那一页的域名。 */
    val host: String?,
    /** 直达这条内容的 App 链接(如 `bilibili://video/BV…`);认不出为 null。 */
    val appUrl: String?,
    /** 这条内容的网页地址;认不出为 null。 */
    val webUrl: String?,
)

object ContentCards {
    const val MAX = 3
    /** 界面上算「办完了」的两种结局(见 TaskEnded.outcome)。 */
    private val DONE = setOf("succeeded", "unverified")
    private const val META_MAX = 60
    /** 加粗的名字至少要有这么多个非数字的字,挡住「8.6 分」「18186 人评价」「小结」这类加粗;书名号里的是明说的名字,两个字就够。 */
    private const val MIN_BOLD_CHARS = 6
    private const val MIN_BOOK_CHARS = 2

    private val bold = Regex("""\*\*(.+?)\*\*""")
    private val book = Regex("""《([^《》\n]+)》""")
    private val bv = Regex("""\bBV[0-9A-Za-z]{10}\b""")
    /** 视频号离名字那一行最多隔这么多行:详情页上标题下面是播放量、弹幕数、日期几行,再就是以视频号开头的简介。 */
    private const val BV_WINDOW = 12
    /** 网址里单独成段的 search(search.douban.com、/search?q=、/search_result、subject_search):搜索结果页。 */
    private val searchUrl = Regex("""(^|[/._-])search([/._-]|$)""", RegexOption.IGNORE_CASE)

    fun of(events: List<RunEvent>): List<ContentCard> {
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull() ?: return emptyList()
        // 办完了的才出:succeeded,以及 unverified(回答交出去了,只是有几处没核实上;卡片上的名字都是在屏上原样读到的,不受影响)
        if (ended.outcome !in DONE) return emptyList()
        if (events.any { it is RunEvent.Activity && it.outward }) return emptyList()
        if (events.any { it is RunEvent.Approval && it.payment }) return emptyList()
        // 网页只认 http(s) 的:卡片点开要交给 App 或浏览器,别的协议(file、content、intent……)不给
        val seen = events.filterIsInstance<RunEvent.Observed>().filter { o ->
            val p = o.place
            p != null && (p.kind == PlaceKind.App || (p.kind == PlaceKind.Page && hostOf(p.name) != null))
        }
        if (seen.isEmpty()) return emptyList()
        val out = mutableListOf<ContentCard>()
        val keys = HashSet<String>()
        val usedIds = HashSet<String>()
        for (c in candidates(ended.answerOrReason)) {
            val key = norm(c.name)
            if (key in keys || key.count { !it.isDigit() } < (if (c.book) MIN_BOOK_CHARS else MIN_BOLD_CHARS)) continue
            val hits = seen.filter { o ->
                o.text.lineSequence().any { norm(it).contains(key) } || (o.title != null && norm(o.title).contains(key))
            }
            if (hits.isEmpty()) continue
            // 出处:先认标题就是它的那一页(它自己的详情页,如豆瓣条目);再认 App(晃儿真去看过、用户能接着看的地方);最后才是别的网页。
            // 同一处读到多次取最后一次(详情页在列表之后)
            // 标题命中的取最后一页:先搜后点进详情;搜索结果页标题里也有这个名字,不算它自己的页面
            val titled = hits.lastOrNull { o -> o.title != null && norm(o.title).contains(key) && !isSearchPage(o) }
            val first = titled ?: hits.firstOrNull { it.place?.kind == PlaceKind.App } ?: hits.first()
            val obs = titled ?: hits.last { group(it) == group(first) }
            keys += key
            val place = obs.place!!
            val meta = metaOf(c.name, c.line, c.book)
            out += if (place.kind == PlaceKind.Page) {
                ContentCard(c.name, meta, null, hostOf(place.name), null, place.name)
            } else {
                // B 站详情页上有视频号(BV…):在读到这个名字的界面里找(见 videoId),一个视频号只给回答里先说到的那条
                val id = if (place.name == BILIBILI) {
                    hits.asReversed().firstNotNullOfOrNull { o -> videoId(o, key)?.takeIf { it !in usedIds } }
                } else null
                id?.let(usedIds::add)
                ContentCard(c.name, meta, place.name, null, id?.let { "bilibili://video/$it" }, id?.let { "https://www.bilibili.com/video/$it" })
            }
            if (out.size == MAX) break
        }
        return out
    }

    internal data class Candidate(val name: String, val line: String, val book: Boolean)

    /**
     * 回答里的名字和它所在的那一行,按出现顺序;加粗里整个是书名号的取书名号里那段。
     * 紧跟冒号的加粗是小标题(「**入门顺序**：…」),不算。
     */
    internal fun candidates(answer: String): List<Candidate> = answer.lineSequence().flatMap { line ->
        val bolds = bold.findAll(line).toList()
        // 加粗里面的书名号已随加粗算过,不再单算
        val books = book.findAll(line).filter { b -> bolds.none { b.range.first in it.range } }
        val hits = (bolds + books).sortedBy { it.range.first }
        val found = hits.mapNotNull { m ->
            val isBold = m.value.startsWith("**")
            if (isBold && line.getOrNull(m.range.last + 1).let { it == ':' || it == '：' }) return@mapNotNull null
            val raw = m.groupValues[1].trim()
            val whole = if (isBold) book.matchEntire(raw)?.groupValues?.get(1) else raw
            Candidate((whole ?: raw).trim(), line, book = !isBold || whole != null)
        }
        // 一行里先说的是加粗的名字(一条内容)时,后面的书名号是它的说明(合集、出处),不另成卡
        if (found.firstOrNull()?.book == false) found.take(1) else found
    }.toList()

    /**
     * 这个界面上这条内容的视频号:名字那一行在前、视频号在它后面 [BV_WINDOW] 行以内(详情页的标题和简介开头)才算。
     * 名字在视频号后面的是相关推荐里的另一条;搜索历史里碰巧有个视频号、离名字很远的也不算——宁可没有链接,不给错的。
     */
    private fun videoId(o: RunEvent.Observed, key: String): String? {
        var named = -1
        o.text.lineSequence().forEachIndexed { i, line ->
            if (norm(line).contains(key)) named = i
            if (named >= 0 && i - named <= BV_WINDOW) bv.find(line)?.let { return it.value }
        }
        return null
    }

    /** 搜索结果页:标题里写着「搜索」,或网址(不看参数)里有单独成段的 search。 */
    private fun isSearchPage(o: RunEvent.Observed): Boolean =
        o.title?.contains("搜索") == true || o.place?.name?.substringBefore('?')?.substringBefore('#')?.let(searchUrl::containsMatchIn) == true

    /** 同一处:App 按包名,网页按域名。 */
    private fun group(o: RunEvent.Observed): String? = o.place?.let { if (it.kind == PlaceKind.Page) hostOf(it.name) else it.name }

    /** 名字后面明说「下面是它的说明」的分隔:破折号、冒号、竖线、括号、间隔号。 */
    private const val STRONG_SEPARATORS = "—–-:：|｜（(·•"
    /** 名字后面紧跟这些的,后面是另一句、另一项(或名字只是括号里顺带一提),不是它的说明。 */
    private const val CLAUSE_ENDS = "；;。！？!?、）)"
    /** 一句接一句的标点。 */
    private val clauseBreak = Regex("""[，,。；;！？!?]""")
    /** 行首的列表记号、序号、标题号、引用号。 */
    private val listMarker = Regex("""^\s*(?:[-*+•]|\d+[.、)）]|[（(]\d+[)）]|#+|>)\s*""")

    /**
     * 名字后面那段说明:去掉 Markdown 记号和开头的破折号、冒号。
     *
     * 不是说明的不要(卡片只留名字一行;0.7.3.5 真机回归 F-02:路线类回答的地点卡,第二行一张是「；」、一张是半句话「下车，左侧车门…」):
     * - 去掉记号后不剩字的(只有标点);
     * - 名字后面紧跟句读、顿号的:后面是另一句、另一项;
     * - 名字嵌在一句话里的:它和后面的字之间没有破折号、冒号、括号、竖线这类分隔([STRONG_SEPARATORS]),而且
     *   它前面紧挨着正文(「在 **某站 A 口** 下车」「步行到 **某站**，再…」),
     *   或者它是加粗的名字、后面直接一句接一句(「**某站 A 口** 下车，左侧车门…」)——那是这句话的后半句。
     *   书名号自己就把名字和后面隔开了,「《书名》107.8万播放，值得看」照旧算说明。
     *   嵌在句子里但后面跟着括号的,只取括号里那段。
     */
    private fun metaOf(name: String, line: String, book: Boolean): String? {
        val at = line.indexOf(name).takeIf { it >= 0 } ?: return null
        val tail = line.substring(at + name.length).replace("**", "").trimStart('》', '」', '』', '”', '"').trimStart()
        val lead = tail.firstOrNull() ?: return null
        if (lead in CLAUSE_ENDS) return null
        val embedded = inSentence(line.substring(0, at))
        if (lead !in STRONG_SEPARATORS) {
            if (embedded) return null
            if (!book && lead != '，' && lead != ',' && clauseBreak.containsMatchIn(tail)) return null
        }
        // 嵌在句子里、后面是括号的(「在 **某站**（5 号线）下车」):只有括号里那段是它的说明,括号后面接着的还是这句话
        val described = if (embedded && lead in "（(") tail.substring(0, (tail.indexOfFirst { it in "）)" }.takeIf { it > 0 } ?: return null) + 1) else tail
        val rest = described
            .trimStart('》', ' ', '—', '-', '–', ':', '：', '，', ',', '|', '｜')
            .trim()
            // 同一行里顿号、逗号后面跟着的下一个书名是另一条内容,不算这条的说明
            .let { r -> Regex("""[、，,]\s*《""").find(r)?.let { r.substring(0, it.range.first) } ?: r }
            .trimEnd('，', ',', '、', '；', ';', ' ')
            // 整段只是一对括号(「《书名》（作者，版本）」):去掉括号
            .let { r -> if (r.length > 2 && r.first() in "（(" && r.last() in "）)" && r.substring(1, r.length - 1).none { it in "（()）" }) r.substring(1, r.length - 1) else r }
        if (rest.none { it.isLetterOrDigit() }) return null
        if (rest.length <= META_MAX) return rest
        // 不把一个表情(代理对)从中间截开
        return rest.take(META_MAX).let { if (it.last().isHighSurrogate()) it.dropLast(1) else it } + "…"
    }

    /** 名字前面紧挨着的是不是正文:去掉行首的列表记号、Markdown 记号和名字自己的引号后,最后一个字是字母、数字或汉字。冒号、顿号、逗号结尾的不算。 */
    private fun inSentence(before: String): Boolean =
        before.replace("**", "").replace(listMarker, "").trimEnd().trimEnd('《', '「', '『', '“', '"').trimEnd()
            .lastOrNull()?.isLetterOrDigit() == true

    /** 只留字母和数字(小写),比对时不管标点、括号、空格。 */
    internal fun norm(s: String): String = buildString { s.forEach { if (it.isLetterOrDigit()) append(it.lowercaseChar()) } }

    private fun hostOf(url: String): String? = Regex("""^https?://([^/?#]+)""").find(url)?.groupValues?.get(1)

    const val BILIBILI = "tv.danmaku.bili"
}
