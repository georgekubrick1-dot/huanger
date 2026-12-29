package ai.xianhuang.agent.core.knowledge

/**
 * 用户点名、手机上却没装的 App(0.6.11 回归第 13 条:「用百度地图打车」先问了城市起点,
 * 后来才发现没装,又自己换成滴滴)。动手前查一次,没装就先告诉用户、问换不换,不自己换。
 *
 * 只看知识库认得的安卓 App(名字、别名命中原话);已装列表为空(读不到)时一律不判,免得误报。
 */
object NamedApps {
    /** 点名了、没装的 App。 */
    data class Missing(val entry: KnowledgeEntry, val alternatives: List<String>)

    fun missing(task: String, knowledge: KnowledgeStore, installed: List<Pair<String, String>>): List<Missing> {
        if (installed.isEmpty()) return emptyList()
        val pkgs = installed.map { it.first }.toSet()
        val labels = installed.map { KnowledgeStore.normalizeForMatch(it.second) }.toSet()
        val labelsLower = labels.filter { it.length >= 2 }.toSet()
        // 与 AgentLoop.kt:1157 同口径: 先按 installedOnly=true 找已安装命中项, 已安装 App 覆盖跨度/通用类名时抑制误报(0.7.3 C-10)
        val installedNamed = knowledge.matchTask(task, Int.MAX_VALUE, installed, installedOnly = true)
            .filter { it.surface == Surface.Android && it.packages.isNotEmpty() }
        val named = knowledge.matchTask(task, Int.MAX_VALUE, installed)
            .filter { it.surface == Surface.Android && it.packages.isNotEmpty() }
        return named.filter { e ->
            e.packages.none(pkgs::contains) &&
                KnowledgeStore.normalizeForMatch(e.display) !in labels &&
                !coveredByInstalled(task, e, installedNamed, labelsLower)
        }.map { e -> Missing(e, alternatives(task, e, knowledge, installed)) }
    }

    /**
     * 原话点名了哪几个 App,每个给原话里的叫法:知识库认得的(装没装都算),加上按手机上的显示名说的。
     * 同一个 App 的几种叫法算一个;落在更长的名字里的(「淘宝闪购」里的「淘宝」)不单算。
     */
    fun spoken(task: String, knowledge: KnowledgeStore?, installed: List<Pair<String, String>>): List<String> {
        val t = KnowledgeStore.normalizeForMatch(task)
        val known = knowledge?.matchTask(task, Int.MAX_VALUE, installed).orEmpty().filter { it.surface == Surface.Android && it.packages.isNotEmpty() }
        val names = known.mapNotNull { e -> (entryTerms(e) + installed.filter { it.first in e.packages }.map { KnowledgeStore.normalizeForMatch(it.second) }).filter { it.length >= 2 && it in t }.maxByOrNull { it.length } }
        val covered = known.flatMap { it.packages }.toSet()
        val labels = installed.filter { it.first !in covered }.map { KnowledgeStore.normalizeForMatch(it.second) }.filter { it.length >= 2 && it in t }
        val all = (names + labels).distinct()
        return all.filter { n -> all.none { it != n && n in it } }
    }

    /**
     * 未安装条目 [e] 在 [task] 里命中的所有名称/别名,若都已被已安装 App 的显示名或已安装知识条目([installedNamed])覆盖
     * (如荣耀手机上已装 `com.hihonor.health` 叫「运动健康/荣耀运动健康」,原话里只说了「荣耀运动健康」或通用词「运动健康」),
     * 则视为由本机已装同类 App 承接,不误报 `named_app_missing`;一旦原话点名了本机未装的专有名(如「小米运动健康」),照旧报缺包。
     */
    private fun coveredByInstalled(
        task: String,
        e: KnowledgeEntry,
        installedNamed: List<KnowledgeEntry>,
        labelsLower: Set<String>,
    ): Boolean {
        val t = KnowledgeStore.normalizeForMatch(task)
        val matched = entryTerms(e).filter { it in t }
        if (matched.isEmpty()) return false
        val installedMatchedTerms = installedNamed.flatMap { inst -> entryTerms(inst).filter { it in t } }
        return matched.all { term ->
            term in labelsLower || installedMatchedTerms.any { instTerm -> instTerm == term || term in instTerm }
        }
    }

    private fun entryTerms(e: KnowledgeEntry): List<String> =
        (listOf(e.display, e.name) + e.aliases).map(KnowledgeStore::normalizeForMatch).filter { it.length >= 2 }.distinct()

    /**
     * 已装、做得了这件事的 App,显示名。按用途挑:原话点到的用途(「打车」)要由候选的知识库描述写明
     * (同义词算一组:打车/叫车/网约车……);原话没点用途时,用途有一项相同就行。
     * 挑不出就返回空,由模型列出已装的 App 让用户选——不能把只是同类(都是地图)的 App 当成做得了。
     */
    private fun alternatives(task: String, e: KnowledgeEntry, knowledge: KnowledgeStore, installed: List<Pair<String, String>>): List<String> {
        val uses = uses(e)
        if (uses.isEmpty()) return emptyList()
        val asked = uses.filter { u -> canon(u).any { task.contains(it) } }
        return installed.mapNotNull { (pkg, label) ->
            val other = knowledge.byPackage(pkg)?.takeIf { it.name != e.name } ?: return@mapNotNull null
            val theirs = uses(other)
            val ok = if (asked.isNotEmpty()) asked.all { u -> covers(theirs, u) } else uses.any { u -> covers(theirs, u) }
            label.takeIf { ok }
        }.distinct().take(MAX_ALTERNATIVES)
    }

    /** [theirs] 里有一项是 [use] 或它的同义词(「网约车:专车、快车」也算打车)。 */
    private fun covers(theirs: Set<String>, use: String): Boolean {
        val words = canon(use)
        return theirs.any { t -> t == use || words.any { t.contains(it) } }
    }

    /** 一个用途和它的同义词。 */
    private fun canon(use: String): Set<String> = SYNONYMS.firstOrNull { g -> g.any { use.contains(it) } } ?: setOf(use)

    private val SYNONYMS = listOf(
        setOf("打车", "叫车", "网约车", "专车", "快车", "顺风车", "出租车", "叫个车", "打个车", "约车"),
        setOf("外卖", "点餐"),
        setOf("导航", "路线规划"),
    )

    private fun uses(e: KnowledgeEntry) = e.description.split('、', ',', ',', '/', ' ', ':', ':', ';', ';').map { it.trim() }.filter { it.length >= 2 }.toSet()

    private const val MAX_ALTERNATIVES = 4
}
