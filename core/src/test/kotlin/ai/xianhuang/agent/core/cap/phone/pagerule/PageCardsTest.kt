package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 页面卡片:规则文件里 `apps[].pages` 与 `cards.mode` 的解析,和对一份读屏认页面。 */
class PageCardsTest {
    private val set = PageCardFixtures.set()

    @Test fun parsesPagesControlsAndMode() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        assertEquals(CardsMode.Hint, set.cardsMode)
        assertEquals(listOf("shop.home", "shop.search", "shop.results"), set.cardsFor(PageCardFixtures.PKG).map { it.id })
        assertTrue(set.cardsFor("com.other").isEmpty())
        val results = set.cards.single { it.id == "shop.results" }
        assertEquals("search_results", results.type)
        assertEquals(Risk.Reversible, results.controls.single { it.name == "filter" }.risk)
        assertEquals(Risk.Commit, results.controls.single { it.name == "add_to_cart" }.risk)
        assertEquals("search", results.controls.single { it.name == "back" }.to)
    }

    @Test fun riskNotWrittenOrUnknownCountsAsCommit() {
        assertEquals(Risk.Commit, set.cards.single { it.id == "shop.results" }.controls.single { it.name == "unmarked" }.risk)
        assertEquals(Risk.Commit, Risk.parse(null))
        assertEquals(Risk.Commit, Risk.parse("safe"))
        assertEquals(Risk.Irreversible, Risk.parse("irreversible"))
    }

    @Test fun modeMissingOrUnknownIsOff() {
        assertEquals(CardsMode.Off, PageRuleSet.parse("""{"version":1,"revision":1,"apps":[]}""")!!.cardsMode)
        assertEquals(CardsMode.Off, PageCardFixtures.set("turbo").cardsMode)
        assertEquals(CardsMode.Off, PageRuleSet.parse("""{"version":1,"revision":1,"cards":"act","apps":[]}""")!!.cardsMode)
        for (m in CardsMode.entries) assertEquals(m, PageCardFixtures.set(m.wire).cardsMode)
        assertTrue(CardsMode.Act > CardsMode.Hint && CardsMode.Hint > CardsMode.Shadow && CardsMode.Shadow > CardsMode.Off)
    }

    /** 随包带的规则文件包含清障规则与页面卡片:解析干净,默认档位为关(等服务端或评测切档)。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun bundledFileParsesCleanAndStaysOffByDefault() {
        val bundled = PageRuleSet.bundled()
        assertTrue(bundled.problems.toString(), bundled.problems.isEmpty())
        assertTrue(bundled.rules.isNotEmpty())
        assertTrue(bundled.cards.isNotEmpty())
        assertEquals(CardsMode.Off, bundled.cardsMode)
    }

    @Test fun badCardsAreDroppedAndReportedWithoutLosingTheRest() {
        val s = PageRuleSet.parse("""
        {"version":1,"revision":2,"cards":{"mode":"shadow"},"apps":[{"package":"com.example.shop","pages":[
          {"id":"ok.page","type":"home","match":{"all":[{"vid":"a"}]}},
          {"id":"x","type":"home","match":{"all":[{"vid":"a"}]}},
          {"id":"bad.type","type":"Home Page","match":{"all":[{"vid":"a"}]}},
          {"id":"no.match","type":"home"},
          {"id":"empty.all","type":"home","match":{"all":[]}},
          {"id":"empty.sel","type":"home","match":{"all":[{}]}},
          {"id":"bad.control","type":"home","match":{"all":[{"vid":"a"}]},"controls":{"Bad Name":{"sel":{"vid":"b"}}}},
          {"id":"no.sel","type":"home","match":{"all":[{"vid":"a"}]},"controls":{"back":{"label":"返回"}}},
          {"id":"ok.page","type":"search","match":{"all":[{"vid":"b"}]}},
          "nonsense"
        ]}]}
        """.trimIndent())!!
        assertEquals(listOf("ok.page"), s.cards.map { it.id })
        assertEquals("home", s.cards.single().type)
        assertEquals(9, s.problems.size)
        assertTrue(s.problems.toString(), s.problems.any { "duplicate id ok.page" in it })
    }

    @Test fun cardIdMustNotCollideWithRuleId() {
        val s = PageRuleSet.parse("""
        {"version":1,"revision":2,"apps":[{"package":"com.example.shop",
          "rules":[{"id":"same.id","name":"n","scene":"update","match":{"text":"以后再说"}}],
          "pages":[{"id":"same.id","type":"home","match":{"all":[{"vid":"a"}]}}]}]}
        """.trimIndent())!!
        assertEquals(1, s.rules.size)
        assertTrue(s.cards.isEmpty())
    }

    @Test fun recognizesEachPageAndTellsSearchFromResults() {
        val cards = set.cards
        assertEquals("shop.home", PageCardMatcher.match(cards, PageCardFixtures.home())?.card?.id)
        // 「历史搜索」只在窗口树里(不可点的文字),也认得出
        assertEquals("shop.search", PageCardMatcher.match(cards, PageCardFixtures.search())?.card?.id)
        assertEquals("shop.results", PageCardMatcher.match(cards, PageCardFixtures.results())?.card?.id)
        assertNull(PageCardMatcher.match(cards, PageCardFixtures.other()))
    }

    @Test fun otherPackageOrNoPackageIsNeverRecognized() {
        assertNull(PageCardMatcher.match(set.cards, PageCardFixtures.home().copy(packageName = "com.another.app")))
        assertNull(PageCardMatcher.match(set.cards, PageCardFixtures.home().copy(packageName = null)))
        assertNull(PageCardMatcher.match(emptyList(), PageCardFixtures.home()))
    }

    @Test fun controlsResolveToElementsOnlyWhenUnambiguous() {
        val m = PageCardMatcher.match(set.cards, PageCardFixtures.results())!!
        assertEquals("@e3", m.controls["filter"]?.ref)
        assertEquals("@e1", m.controls["back"]?.ref)
        assertEquals("@e6", m.controls["add_to_cart"]?.ref)
        // 两个排序标签都对得上、都可点:不替模型挑
        assertFalse("tab" in m.controls)
        val home = PageCardMatcher.match(set.cards, PageCardFixtures.home())!!
        assertEquals(setOf("search_box"), home.controls.keys)
    }

    @Test fun activityIdsNarrowTheCardWhenTheActivityIsKnown() {
        val card = set.cards.first().copy(activityIds = listOf(".MainActivity", "com.example.shop.Launcher"))
        assertTrue(card.activityMatches(null))
        assertTrue(card.activityMatches("com.example.shop.MainActivity"))
        assertTrue(card.activityMatches("com.example.shop.Launcher"))
        assertFalse(card.activityMatches("com.example.shop.SearchActivity"))
        assertNull(PageCardMatcher.match(listOf(card), PageCardFixtures.home(), "com.example.shop.SearchActivity"))
        assertNotNull(PageCardMatcher.match(listOf(card), PageCardFixtures.home(), "com.example.shop.MainActivity"))
    }

    /** DESIGN §5.2:page 行只说位置,不列控件编号(上一版列编号诱导模型抢答)。 */
    @Test fun hintLineIsLocationOnlyWithoutControlRefs() {
        val line = PageCardMatcher.match(set.cards, PageCardFixtures.results())!!.hint()
        assertEquals("示例商城·搜索结果(search_results)", line)
        assertFalse(line, "@e" in line)
        assertFalse(line, "filter" in line)
    }

    /** act 档:这一页是某个流的一步(非 stop)就提示可声明的意图;已声明、只有 stop 步、别的 App 的流都不提。 */
    @Test fun actHintOffersFlowIntentUntilDeclared() {
        val home = PageCardMatcher.match(set.cards, PageCardFixtures.home())!!
        val flow = RuleFlow("shop.flow.search", PageCardFixtures.PKG, "search", listOf("query"),
            listOf(FlowStep("shop.home", "tap", "search_box", null, null, null, null, null, null), FlowStep("search_results", "stop", null, null, null, null, null, null, "read")),
            6, 30_000, true, 800)
        val line = home.hint(listOf(flow), null)
        assertTrue(line, line.endsWith("| engine can run this: phone_intent search {\"query\":…}"))
        assertFalse(line, "search_box" in line)
        assertEquals(home.hint(), home.hint(listOf(flow), "search"))
        assertEquals(home.hint(), home.hint(listOf(flow.copy(enabled = false)), null))
        assertEquals(home.hint(), home.hint(listOf(flow.copy(packageName = "com.other")), null))
        val results = PageCardMatcher.match(set.cards, PageCardFixtures.results())!!
        assertEquals(results.hint(), results.hint(listOf(flow), null))
    }

    @Test fun nestedWrapperElementsPickInnermostWhileDisjointDuplicatesStayUnresolved() {
        val cardSet = PageRuleSet.parse("""
        {"version":1,"revision":1,"cards":{"mode":"act"},"apps":[{"package":"com.example.map","pages":[
          {"id":"map.detail","type":"poi_detail","name":"地图·详情","verified":true,
           "match":{"all":[{"vid":"poi_root"}]},
           "controls":{
             "back":{"label":"返回","sel":{"desc":"返回","clickable":true},"risk":"reversible"},
             "sort":{"label":"排序","sel":{"className":"Button","clickable":true},"risk":"reversible"}
           }}
        ]}]}
        """.trimIndent())!!
        val snap = ai.xianhuang.agent.core.uistate.ScreenSnapshot(
            snapshotId = "m1",
            packageName = "com.example.map",
            elements = listOf(
                ai.xianhuang.agent.core.uistate.UiElement("@e1", "ViewGroup", "", 50, 50, listOf(0, 0, 1000, 1600), "com.example.map:id/poi_root", false, false, false),
                // 同一个返回按钮的两层嵌套可点容器 -> 取最内层 @e3
                ai.xianhuang.agent.core.uistate.UiElement("@e2", "ViewGroup", "返回", 86, 142, listOf(38, 94, 134, 190), null, true, false, false),
                ai.xianhuang.agent.core.uistate.UiElement("@e3", "ViewGroup", "返回", 86, 142, listOf(39, 95, 132, 188), null, true, false, false),
                // 两个并排互不包含的按钮 -> 不替模型乱挑
                ai.xianhuang.agent.core.uistate.UiElement("@e4", "Button", "距离优先", 200, 300, listOf(100, 270, 300, 330), null, true, false, false),
                ai.xianhuang.agent.core.uistate.UiElement("@e5", "Button", "好评优先", 500, 300, listOf(400, 270, 600, 330), null, true, false, false),
            ),
            width = 1080,
            height = 2400,
            windows = listOf(ai.xianhuang.agent.core.uistate.UiWindowTree(1, "application", 0, null, "com.example.map", true, true, listOf(
                ai.xianhuang.agent.core.uistate.UiTreeNode("ViewGroup", listOf(38, 94, 134, 190), ref = "@e2", clickable = true),
                ai.xianhuang.agent.core.uistate.UiTreeNode("ViewGroup", listOf(39, 95, 132, 188), ref = "@e3", clickable = true),
            ))),
        )
        val m = PageCardMatcher.match(cardSet.cards, snap)!!
        assertEquals("@e3", m.controls["back"]?.ref)
        assertFalse("sort" in m.controls)
    }
}
