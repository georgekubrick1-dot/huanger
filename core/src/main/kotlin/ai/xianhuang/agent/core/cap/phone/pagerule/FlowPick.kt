package ai.xianhuang.agent.core.cap.phone.pagerule

/**
 * 同一个 App、同一个意图开着几条流时选哪条(0.7.1.2 scenes:美团 search 意图有团购 `mt.flow.search` 和进店读 `mt.shop.search`)。
 * 以前按规则文件里的顺序取第一条,两条都打开时会选错;这里给出确定的优先级,和文件顺序无关:
 *
 * 1. 页面匹配度:有 [card] 时,流里有一步 `on` 等于卡片 id 的 > 只等于卡片 type 的 > 不认这页的;
 * 2. 流自己声明的 `keywords` 在原话里命中的个数(多的先;内置关键词各流相同,不参与);
 * 3. 显式 [RuleFlow.priority](大的先);
 * 4. 流 id 字典序(兜底,保证结果确定)。
 *
 * 纯函数,只排序不过滤:是否 enabled、意图对不对、停没停用由调用方先筛。
 */
object FlowPick {
    fun rank(flows: List<RuleFlow>, goal: String, card: PageCard? = null): List<RuleFlow> {
        val g = FlowIntent.norm(goal)
        return flows.sortedWith(
            compareByDescending<RuleFlow> { pageFit(it, card) }
                .thenByDescending { f -> f.keywords.map(FlowIntent::norm).filter { it.isNotEmpty() }.distinct().count { g.contains(it) } }
                .thenByDescending { it.priority }
                .thenBy { it.id },
        )
    }

    fun best(flows: List<RuleFlow>, goal: String, card: PageCard? = null): RuleFlow? = rank(flows, goal, card).firstOrNull()

    /** 2:有一步 on 是这张卡片的 id;1:只按 type 认;0:不认这页(或没给页)。 */
    internal fun pageFit(flow: RuleFlow, card: PageCard?): Int = when {
        card == null -> 0
        flow.steps.any { it.on == card.id } -> 2
        flow.steps.any { it.on == card.type } -> 1
        else -> 0
    }
}
