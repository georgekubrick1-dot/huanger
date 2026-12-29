package ai.xianhuang.agent.core.knowledge

import ai.xianhuang.agent.core.prompt.Feedback
import java.io.File

private val GENERIC = setOf("app", "apps", "web", "www", "site", "browser")

// 太泛的中文词:只有 “打开/进入/去”+词 这种明确点名时才算命中(“设置一个闹钟”不算)
private val GENERIC_ZH = setOf(
    "设置", "浏览器", "搜索", "地图", "相机", "相册", "日历", "时钟", "天气", "音乐",
    "视频", "文件", "短信", "电话", "邮件", "商城", "应用", "手机",
    // 「最上面三篇笔记的标题」里的「笔记」是小红书的帖子,不是系统的笔记 App(2026-11-22 荣耀 1 档对照)
    "笔记",
    // 「首页头条新闻」里的「头条」是新闻栏目名,不是今日头条 App(KL-1:chrome-6 39/40 次被误拆段)
    "头条",
    // 「我绑了几张银行卡,分别是哪家银行」里的「银行」说的是卡,不是银行 App(R5-5:zfb-14 21/21 次被误拆段)
    "银行",
)
private val NAMING_PREFIXES = listOf("打开", "进入", "去")
// 「记到笔记里」这种往里写的说法也是点名;只给上面这种「内容也叫这个名字」的词用,别的泛词不变
private val WRITE_INTO = listOf("记到", "写到", "存到", "加到", "记在", "写在", "存在", "记进", "写进", "存进")
private val WRITTEN_INTO = setOf("笔记")

// 常见的系统类 App 名。品牌词后面紧跟着它(「某牌应用市场」)时,说的是这个 App,不是品牌自己的商城等条目
private val APP_KINDS = listOf(
    "应用市场", "应用商店", "浏览器", "钱包", "日历", "时钟", "相机", "图库", "文件管理", "主题", "云空间",
    "运动健康", "计算器", "便签", "备忘录", "录音机", "游戏中心", "手机管家", "天气",
)

/**
 * 内置知识 + 用户补充:[notes] 按条目名(App 名或站点域名),附在对应条目正文后面并标明是用户自己写的;
 * [learnedNotes] 是 Huanger 自学的 App 知识补充,附在最后并标明试用中还是已核实。
 * 匹配是确定性的字符串匹配,不调用模型。
 */
class KnowledgeStore(private val bundled: List<KnowledgeEntry>, notes: Map<String, String> = emptyMap(),
    learnedNotes: Map<String, LearnedNote> = emptyMap(),
    /** 只管一个 App 的那份(见 [forApp]):开局不按任务文字找,这一份总是给。 */
    private val pinned: Boolean = false) {
    private val entries: List<KnowledgeEntry> = bundled.map { e ->
        val personal = notes[e.name]
        val learned = learnedNotes[e.name]
        if (personal == null && learned == null) return@map e
        e.copy(body = listOfNotNull(e.body, personal?.let { "$NOTES_HEADER\n$it" },
            learned?.let { Feedback.format(if (it.trial) "knowledge.learned_trial" else "knowledge.learned", "notes" to it.text) }).joinToString("\n\n"),
            trial = learned?.trial == true)
    }

    /** 条目 [name] 的内置正文本身(不带用户补充和自学补充);起草自学补充时拿它当「现有的说明」。 */
    fun builtIn(name: String): String? = bundled.firstOrNull { it.name == name && it.body != null }?.body

    private fun pick(c: List<KnowledgeEntry>): KnowledgeEntry? = c.firstOrNull { it.body != null } ?: c.firstOrNull()

    fun byPackage(pkg: String): KnowledgeEntry? = pick(entries.filter { pkg in it.packages })

    /** 主机名对上的站点知识(最具体的域名优先,见 [SiteMatch])。 */
    fun byDomain(host: String): KnowledgeEntry? = pick(SiteMatch.best(host, entries) { it.domains })

    /**
     * 命中任务文字的条目。已安装 App 的条目排最前,其次有正文的,再按命中词长度(越长越具体)。
     * [installed] 是已安装 App(包名, 显示名):命中词后面紧跟着某个已安装 App 的名字时,
     * 说的是那个 App(如「某牌」+「应用市场」),不算命中。
     */
    /**
     * [installedOnly]:知道装了哪些 App 时只给装了的 App 的知识(给模型看的知识用它,荣耀上问「运动健康」拿到小米的,0.7.2.5 补缺口);
     * 点名了没装的 App([NamedApps.missing])要看没装的条目,不开。
     */
    fun matchTask(
        text: String,
        limit: Int = 2,
        installed: List<Pair<String, String>> = emptyList(),
        installedOnly: Boolean = false,
    ): List<KnowledgeEntry> {
        if (pinned) return entries.take(limit)
        val t = normalizeForMatch(text)
        val urlSpans = findUrlSpans(t)
        val packages = installed.map { it.first }.toSet()
        val followers = (APP_KINDS.map(::normalizeForMatch) + installed.map { normalizeForMatch(it.second) }.filter { it.length >= 2 }).distinct()
        val hits = entries
            // 知道装了哪些 App 时,没装的 App 的知识不给(荣耀上问「运动健康」拿到了小米运动健康的知识,0.7.2.5 补缺口荣耀 hhealth);
            // 没有包名的条目(站点、技能)和不知道装了什么时照旧
            .filter { e -> !installedOnly || packages.isEmpty() || e.packages.isEmpty() || e.packages.any(packages::contains) }
            .mapNotNull { e -> spans(e, t, followers, urlSpans).takeIf { it.isNotEmpty() }?.let { e to it } }
        // 命中词整个落在别的 App 更长的命中词里面(「淘宝闪购」里的「淘宝」)时,说的是那个 App,这一处不算;
        // 一处都不剩的条目不算命中(「淘宝和淘宝闪购比价」里淘宝另有一处,照算)
        fun covered(e: KnowledgeEntry, s: IntRange) = hits.any { (o, other) ->
            o.service != e.service && other.any { it.first <= s.first && it.last >= s.last && it.count() > s.count() }
        }
        val ranked = hits.mapNotNull { (e, own) -> own.filterNot { covered(e, it) }.maxOfOrNull { it.count() }?.let { e to it } }
            .sortedWith(compareBy({ it.first.packages.none(packages::contains) }, { it.first.body == null }, { -it.second }))
            .map { it.first }
        // 同一服务的 App 与站点只给排序靠前的那份(KL-1:除 service 外,跨面互引或域名主段同名也去重);另一份进入该 App/站点时再按包名/域名给
        fun sameServiceAcrossSurfaces(a: KnowledgeEntry, b: KnowledgeEntry): Boolean {
            if (a.surface == b.surface) return false
            if (a.name in b.related || b.name in a.related) return true
            val app = if (a.surface == Surface.Android) a else b
            val site = if (a.surface == Surface.Web) a else b
            return site.name.substringBefore('.').equals(app.name, ignoreCase = true)
        }
        val deduped = mutableListOf<KnowledgeEntry>()
        for (e in ranked) {
            val dup = deduped.any { kept -> kept.service == e.service || sameServiceAcrossSurfaces(kept, e) }
            if (!dup) deduped += e
        }
        return deduped.take(limit)
    }

    /**
     * 只含 [pkg] 那个 App 的知识(带用户补充、自学补充)的一份:多屏比价时每块屏的子任务只管一个 App,
     * 开局就拿到它的说明和搜索直达链接,别的 App 的知识和链接一概没有。这个 App 没有知识时为 null。
     */
    fun forApp(pkg: String): KnowledgeStore? = byPackage(pkg)?.let { KnowledgeStore(listOf(it), pinned = true) }

    /** “小红书”→ com.xingin.xhs;按名称/显示名/别名精确匹配(忽略大小写和空白),只看安卓条目。 */
    fun packageFor(nameOrAlias: String): String? {
        val q = normalizeForMatch(nameOrAlias)
        if (q.isEmpty()) return null
        return entries.filter { it.packages.isNotEmpty() }
            .filter { e -> (listOf(e.name, e.display) + e.aliases).any { normalizeForMatch(it) == q } }
            .let { c -> c.firstOrNull { it.body != null } ?: c.firstOrNull() }
            ?.let { e -> e.packageAliases.entries.firstOrNull { normalizeForMatch(it.key) == q }?.value ?: e.packages.first() }
    }

    /** [e] 在 [text] 里的每一处命中(起止下标);没命中为空。 */
    private fun spans(e: KnowledgeEntry, text: String, followers: List<String>, urlSpans: List<IntRange>): List<IntRange> {
        val out = mutableListOf<IntRange>()
        val terms = (listOf(e.display, e.name) + e.aliases).map(::normalizeForMatch).distinct()
        // 条目自己的名字(如「某牌商城」)不算「另一个 App」
        val others = followers.filter { f -> terms.none { it.endsWith(f) } }
        fun insideUrl(range: IntRange) = urlSpans.any { u -> range.first >= u.first && range.last <= u.last }
        for (x in terms) {
            if (x.length < 2 || x in GENERIC || (x.all { it.isDigit() } && x.length < 3)) continue
            if (x in GENERIC_ZH) {
                for (p in if (x in WRITTEN_INTO) NAMING_PREFIXES + WRITE_INTO else NAMING_PREFIXES) all(text, p + x).forEach {
                    val r = (it + p.length) until (it + p.length + x.length)
                    if (!insideUrl(r)) out += r
                }
            } else occurrences(text, x, others).forEach {
                val r = it until (it + x.length)
                if (!insideUrl(r)) out += r
            }
        }
        for (d in e.domains) {
            val x = d.trim().lowercase()
            if (x.length >= 3) all(text, x).forEach { out += it until (it + x.length) }
        }
        return out
    }

    private fun all(text: String, term: String): List<Int> = buildList {
        var i = text.indexOf(term)
        while (i >= 0) { add(i); i = text.indexOf(term, i + 1) }
    }

    // 英文/数字词要求单词边界,免得 "mm" 命中 "command";中文直接子串
    // [others] 是别的 App 的名字:命中词后面紧跟着它时,命中词只是那个 App 名字的一部分
    private fun occurrences(text: String, term: String, others: List<String> = emptyList()): List<Int> = all(text, term).filter { i ->
        val before = text.getOrNull(i - 1)
        val after = text.getOrNull(i + term.length)
        val leftOk = !term.first().isAsciiAlnum() || before == null || !before.isAsciiAlnum()
        val rightOk = !term.last().isAsciiAlnum() || after == null || !after.isAsciiAlnum()
        leftOk && rightOk && others.none { text.startsWith(it, i + term.length) }
    }

    private fun Char.isAsciiAlnum() = this in 'a'..'z' || this in '0'..'9'

    companion object {
        /** 附在 App/站点知识后面的用户补充的标题。 */
        const val NOTES_HEADER = "## The user's own notes (written by the user; when they differ from the text above or the current screen, the current screen takes precedence)"

        // 线性时间匹配 URL/域名片段(禁止嵌套量词防回溯):http(s)://... 或含点号的域名,再用 KNOWN_TLDS 排除版本号(如 0.7.3.6)
        private val URL_SPAN = Regex(
            "https?://[^\\s\\u4e00-\\u9fff，,。；;！!？?（）()「」『』“”\"']+|" +
                "(?<![a-z0-9])[a-z0-9-]+(?:\\.[a-z0-9-]+)+(?:/[^\\s\\u4e00-\\u9fff，,。；;！!？?（）()「」『』“”\"']*)?",
        )
        private val KNOWN_TLDS = setOf(
            "com", "cn", "net", "org", "io", "tv", "cc", "me", "gov", "edu", "app", "top", "xyz",
            "co", "hk", "tw", "info", "biz", "vip", "site", "online", "shop", "club", "work", "tech",
        )

        private fun Char.isAsciiAlnumChar() = this in 'a'..'z' || this in '0'..'9'

        /**
         * 知识匹配用归一化(KL-1):小写化,去掉非英文单词边界的空白(如「B 站」→「b站」、「QQ 浏览器」→「qq浏览器」),
         * 保留两个 ASCII 字母/数字之间的单个空格以保住英文单词边界(如 "run command now")。
         */
        fun normalizeForMatch(s: String): String {
            val lower = s.trim().lowercase()
            if (lower.isEmpty()) return ""
            val sb = StringBuilder(lower.length)
            var pendingSpace = false
            for (ch in lower) {
                if (ch.isWhitespace()) {
                    pendingSpace = true
                } else {
                    if (pendingSpace && sb.isNotEmpty() && sb[sb.length - 1].isAsciiAlnumChar() && ch.isAsciiAlnumChar()) {
                        sb.append(' ')
                    }
                    pendingSpace = false
                    sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun findUrlSpans(normalizedText: String): List<IntRange> =
            URL_SPAN.findAll(normalizedText).mapNotNull { m ->
                val v = m.value
                if (v.startsWith("http://") || v.startsWith("https://") || v.startsWith("www.")) return@mapNotNull m.range
                val host = v.substringBefore('/')
                val tld = host.substringAfterLast('.')
                if (tld in KNOWN_TLDS) m.range else null
            }.toList()

        /**
         * 读构建时生成的索引里的 App(APP.md,安卓)与站点(SITE.md,网页)知识;正文取主文件去掉头部,
         * App 与站点通过 [KnowledgeEntry.related] 互相关联。
         */
        fun loadBundled(loader: ClassLoader = KnowledgeStore::class.java.classLoader): List<KnowledgeEntry> {
            val catalog = GuideCatalog.loadBundled(loader)
            val infos = catalog.items.associateBy { it.kind to it.name }
            return catalog.rows.filter { it.kind == KnowledgeIndex.APP || it.kind == KnowledgeIndex.SITE }.map { e ->
                val app = e.kind == KnowledgeIndex.APP
                KnowledgeEntry(
                    name = e.name, display = e.display, surface = if (app) Surface.Android else Surface.Web,
                    packages = e.packages, domains = e.domains, aliases = e.aliases,
                    open = e.open, description = e.description,
                    body = catalog.fullText(infos.getValue(e.kind to e.name))?.trim()?.ifEmpty { null },
                    packageAliases = e.packageAliases,
                    links = e.links.map { raw -> raw.split('|').map(String::trim).let { Link(it[0], it[1], it.getOrNull(2)) } },
                    related = if (app) e.sites else e.apps,
                    commands = e.commands,
                )
            }
        }

        /** 用户对某个 App/站点的补充:`<dir>/apps/<id>/NOTES.md`、`<dir>/sites/<id>/NOTES.md`,按条目名。 */
        fun loadNotes(dir: File): Map<String, String> =
            listOf("apps", "sites").flatMap { sub ->
                File(dir, sub).listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }.mapNotNull { d ->
                    File(d, "NOTES.md").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }?.let { d.name to it }
                }
            }.toMap()
    }
}
