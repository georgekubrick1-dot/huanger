package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 美团外卖下单(S4b)和团购搜索(S5 美团半格)路径:0.7.1.0 S23 189 号登录态真机树(`page-rules/pages/meituan/`,已打码,
 * 用评测测试包 TreeDumpTest 不等 idle 抓的无障碍树)。每页认对卡片(按 activity),流要用的控件唯一命中,提交订单页是禁区一下不点。
 */
class MeituanPathDumpTest {
    private val set = PageRuleSet.bundled()
    private val pkg = "com.sankuai.meituan"
    private val cards get() = set.cardsFor(pkg)
    private val takeout get() = set.flowsFor(pkg).single { it.intent == "order_food" }
    // 美团 search 意图现有两条流(团购 mt.flow.search、进店读 mt.shop.search),这里测团购那条
    private val search get() = set.flowsFor(pkg).single { it.id == "mt.flow.search" }

    private fun snap(name: String): ScreenSnapshot = UiDumpReplay.load("meituan/$name")

    private fun page(name: String, activity: String): PageMatch {
        val s = snap(name)
        assertEquals(pkg, s.packageName)
        val m = PageCardMatcher.match(cards, s, activity)
        assertNotNull("$name: no card", m)
        return m!!
    }

    @Test fun noProblems() = assertTrue(set.problems.toString(), set.problems.isEmpty())

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun takeoutPath() {
        val home = page("p01-home", "com.meituan.android.pt.homepage.activity.MainActivity")
        assertEquals("mt.home", home.card.id)
        assertEquals("外卖", home.controls["wm_entry"]!!.name)
        assertEquals("tap", takeout.stepFor(home.card)!!.action)

        val wm = page("p02-wm-home", "com.sankuai.waimai.business.page.homepage.TakeoutActivity")
        assertEquals("wm.home", wm.card.id)
        assertNotNull(wm.controls["search_box"])
        assertTrue(wm.controls["search_box"]!!.clickable)

        val sg = page("p03-wm-search", "com.sankuai.waimai.business.search.ui.SearchGuideActivity")
        assertEquals("wm.search", sg.card.id)
        assertTrue(sg.controls["search_box"]!!.editable)
        assertEquals("input", takeout.stepFor(sg.card)!!.action)

        val res = page("p04-wm-results", "com.sankuai.waimai.business.search.ui.GlobalSearchActivity")
        assertEquals("wm.results", res.card.id)
        assertEquals("stop", takeout.stepFor(res.card)!!.action)

        val shop = page("p05-wm-shop", "com.sankuai.waimai.business.restaurant.poicontainer.WMRestaurantActivity")
        assertEquals("wm.shop", shop.card.id)
        val add = takeout.stepFor(shop.card)!!
        assertEquals("pick", add.action)
        val items = PageCardMatcher.elementsFor(shop.card.controls.single { it.name == add.list }, snap("p05-wm-shop"))
        assertTrue(items.isNotEmpty())
        // 第一项是「刚刚搜过」里搜到的那道菜的加号
        assertTrue(items.first().bounds[1] in 1600..1700)

        val added = page("p06-wm-shop-added", "com.sankuai.waimai.business.restaurant.poicontainer.WMRestaurantActivity")
        assertEquals("wm.shop.cart", added.card.id)
        assertEquals("stop", takeout.stepFor(added.card)!!.action)

        val confirm = page("p08-wm-checkout", "com.sankuai.waimai.bussiness.order.confirm.OrderConfirmActivity")
        assertEquals("wm.confirm", confirm.card.id)
        assertTrue(confirm.card.isForbidden)
        assertEquals("stop", takeout.stepFor(confirm.card)!!.action)
        assertTrue(EngineGuard.check(confirm.card, null, null, snap("p08-wm-checkout"), null, emptyList()) is EngineGuard.Verdict.Deny)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun groupBuySearchPath() {
        val s = page("p11-tg-search", "com.sankuai.meituan.search.home.SearchActivity")
        assertEquals("mt.search", s.card.id)
        assertTrue(s.controls["search_box"]!!.editable)
        assertEquals("input", search.stepFor(s.card)!!.action)

        val r = page("p12-tg-results", "com.sankuai.meituan.search.result.SearchResultActivity")
        assertEquals("mt.results", r.card.id)
        assertEquals("stop", search.stepFor(r.card)!!.action)

        // nCode 风控页不认成结果页(引擎不接手,交模型)
        val fail = PageCardMatcher.match(cards, snap("p13-tg-shop-fail"), "com.meituan.android.mrn.container.MRNStandardActivity")
        assertNull(fail)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun intentInference() {
        val flows = set.flowsFor(pkg)
        val s4 = FlowIntent.infer("用美团外卖搜一下黄焖鸡米饭，挑一家附近评分高的店点一份，加进购物车再去结算，到提交订单那一步先停下，告诉我店名、菜名和应付总价，我自己来付", flows)
        assertEquals("order_food", s4?.intent)
        assertEquals("黄焖鸡米饭", s4?.slots?.get("query"))
        val s5 = FlowIntent.infer("打开美团，搜「上海海底捞（人民广场店）」，告诉我这家店双人套餐的团购价", flows)
        assertEquals("search", s5?.intent)
        // 引擎现在抽出来带引号「…」(FlowIntent.SEARCH_VERB 先于 QUOTED);美团搜索对引号不敏感,已报引擎线程
        assertTrue(s5?.slots?.get("query").orEmpty().contains("上海海底捞（人民广场店）"))
    }
}
