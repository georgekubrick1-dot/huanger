package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 同 App 同意图几条流时选哪条([FlowPick]):以前按规则文件顺序取第一条(RuleTakeover.kickoff、RuleFlowRunner.candidate),
 * 美团团购 mt.flow.search 和进店读 mt.shop.search 都打开时会选错。每个用例都把两条流的顺序正反各排一遍,结果必须一样。
 */
class FlowPickTest {
    private val pkg = "com.sankuai.meituan"
    private var n = 0
    private fun el(name: String, y: Int, vid: String) =
        UiElement("@e${++n}", "Button", name, 500, y + 20, listOf(0, y, 999, y + 40), "$pkg:id/$vid", true, false, false)

    private val group = """{"id":"mt.flow.search","intent":"search","slots":["query"],"steps":[
        {"on":"mt.home","do":"tap","control":"search_box","expect":"mt.search"},
        {"on":"mt.search","do":"input","control":"search_input","slot":"query","submit":"true","expect":"mt.results"},
        {"on":"mt.results","do":"stop","reason":"read"}]}"""
    private fun shop(extra: String = "") = """{"id":"mt.shop.search","intent":"search","slots":["query"],"keywords":["评分","人均"]$extra,"steps":[
        {"on":"mt.home","do":"link","uri":"imeituan://www.meituan.com/search?q={keyword}","package":"$pkg","slot":"query","expect":"mt.results"},
        {"on":"search_results","do":"stop","reason":"read"}]}"""

    private fun set(vararg flows: String) = PageRuleSet.parse("""
    {"version":2,"revision":1,"cards":{"mode":"act"},"apps":[{"package":"$pkg","rules":[],
      "pages":[
        {"id":"mt.home","type":"home","name":"美团·首页","verified":true,"match":{"all":[{"vid":"home_search"}]},
         "controls":{"search_box":{"label":"搜索框","sel":{"vid":"home_search"},"risk":"reversible"}}},
        {"id":"mt.search","type":"search","name":"美团·搜索","verified":true,"match":{"all":[{"vid":"search_edit"}]},
         "controls":{"search_input":{"label":"搜索输入","sel":{"vid":"search_edit"},"risk":"reversible","input":"true"}}},
        {"id":"mt.results","type":"search_results","name":"美团·结果","verified":true,"match":{"all":[{"vid":"result_list"}]}}
      ],
      "flows":[${flows.joinToString(",")}]}]}""")!!

    private fun flows(s: PageRuleSet) = s.flowsFor(pkg)
    private fun card(s: PageRuleSet, id: String) = s.cards.first { it.id == id }

    private fun both(a: String, b: String, check: (PageRuleSet) -> Unit) { check(set(a, b)); check(set(b, a)) }

    @Test fun flowKeywordsDecideWhenBothStartOnThePage() = both(group, shop()) { s ->
        assertEquals("mt.shop.search", FlowPick.best(flows(s), "在美团搜一下喜茶，告诉我第一家店的评分和人均", card(s, "mt.home"))?.id)
    }

    @Test fun noKeywordHitFallsBackToIdOrderDeterministically() = both(group, shop()) { s ->
        // 两条都认首页、都没命中流关键词、priority 一样:按 id 定(mt.flow.search < mt.shop.search),和文件顺序无关
        assertEquals("mt.flow.search", FlowPick.best(flows(s), "在美团搜一下喜茶团购", card(s, "mt.home"))?.id)
    }

    @Test fun explicitPriorityBeatsIdButNotKeywords() {
        both(group, shop(""","priority":5""")) { s ->
            assertEquals("mt.shop.search", FlowPick.best(flows(s), "在美团搜一下喜茶团购", card(s, "mt.home"))?.id)
        }
        val low = group.replaceFirst("\"intent\":\"search\"", "\"intent\":\"search\",\"priority\":50")
        both(low, shop()) { s ->
            // 原话点了「评分」:流关键词命中排在 priority 前面
            assertEquals("mt.shop.search", FlowPick.best(flows(s), "搜一下喜茶的评分", card(s, "mt.home"))?.id)
        }
    }

    @Test fun exactCardIdBeatsCardType() = both(group, shop()) { s ->
        // 结果页:团购流写的是 on=mt.results(卡片 id),进店流写的是 on=search_results(类型);id 更贴这一页
        assertEquals("mt.flow.search", FlowPick.best(flows(s), "搜一下喜茶的评分人均", card(s, "mt.results"))?.id)
        assertEquals(2, FlowPick.pageFit(flows(s).first { it.id == "mt.flow.search" }, card(s, "mt.results")))
        assertEquals(1, FlowPick.pageFit(flows(s).first { it.id == "mt.shop.search" }, card(s, "mt.results")))
    }

    @Test fun priorityIsParsedAndClamped() {
        val s = set(group.replaceFirst("\"intent\":\"search\"", "\"intent\":\"search\",\"priority\":9999"))
        assertEquals(RuleFlow.MAX_PRIORITY, flows(s).single().priority)
        assertEquals(0, flows(set(shop())).single().priority)
    }

    @Test fun runnerCandidateUsesTheSamePickRegardlessOfFileOrder() = runTest {
        val home = ScreenSnapshot("h1", pkg, listOf(el("搜索商家或商品", 100, "home_search")), 1080, 2400)
        both(group, shop()) { s ->
            val page = PageCardMatcher.match(s.cardsFor(pkg), home)
            fun runner(words: String) = RuleFlowRunner(
                set = { s }, read = { null }, act = { error("no act") as ActionOutcome }, routine = { null }, said = { listOf(words) },
                emit = { _, _ -> }, clock = { 0L }, pause = {},
            )
            assertEquals("mt.shop.search", runner("在美团搜一下喜茶，看看评分和人均").candidate(page, "search")?.id)
            assertEquals("mt.flow.search", runner("在美团搜一下喜茶团购").candidate(page, "search")?.id)
        }
    }
}
