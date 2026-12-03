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
        val labels = installed.map { it.second.trim() }.toSet()
        val named = knowledge.matchTask(task, Int.MAX_VALUE, installed).filter { it.surface == Surface.Android && it.packages.isNotEmpty() }
        return named.filter { e -> e.packages.none(pkgs::contains) && e.display !in labels }
            .map { e -> Missing(e, alternatives(task, e, knowledge, installed)) }
    }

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
