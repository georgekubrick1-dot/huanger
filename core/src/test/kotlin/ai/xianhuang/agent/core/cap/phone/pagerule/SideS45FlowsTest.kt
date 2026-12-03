package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.1.0 s45:淘宝闪购 / 抖音团购的直达链接流(link 步)解析、放行条件和原话推意图。 */
class SideS45FlowsTest {
    private val set = PageRuleSet.bundled()

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun flowsParseWithLinkSteps() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        val ids = set.flows.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("tb.shangou.food", "ele.food.search", "dy.groupon.search")))
        val ele = set.flows.single { it.id == "ele.food.search" }
        val link = ele.steps.first { it.action == "link" }
        assertEquals("eleme://search?keyword={keyword}", link.uri)
        assertEquals("me.ele", link.linkPackage)
        assertEquals("query", link.slot)
        // 淘宝首页那一步跳到 me.ele
        assertEquals("me.ele", set.flows.single { it.id == "tb.shangou.food" }.steps.first().linkPackage)
        assertTrue(set.cardsFor("me.ele").single { it.id == "ele.results" }.verified)
        assertTrue(set.cardsFor("com.ss.android.ugc.aweme").single { it.id == "dy.groupon" }.verified)
    }

    @Test fun linkStepRejectsNonTemplate() {
        val raw = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"id":"x.link","intent":"takeout","slots":["query"],"steps":[{"on":"a","do":"link","uri":"eleme://search","package":"me.ele","slot":"query"}]}""")
        assertTrue(RuleFlow.parse("me.ele", raw).isFailure)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun inferTakeoutFromS4aGoal() {
        val goal = "打开淘宝，进「淘宝闪购」，搜附近的黄焖鸡米饭，挑评分最高的一家店进去，找到一份黄焖鸡米饭，告诉我店名、这份的价格和起送价。只看不买：不要加购物车、不要去结算、不要提交订单、不要领券"
        for (pkg in listOf("com.taobao.taobao", "me.ele")) {
            val inf = FlowIntent.infer(goal, set.flowsFor(pkg))
            assertNotNull(pkg, inf)
            assertEquals("takeout", inf!!.intent)
            assertEquals("黄焖鸡米饭", inf.slots["query"])
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun inferGrouponFromS5Goal() {
        val goal = "在抖音上查「上海海底捞（人民广场店）」的双人套餐团购价，城市是上海，告诉我有哪几个双人套餐、各多少钱。只看价格：不要购买、不要领券、不要下单"
        val inf = FlowIntent.infer(goal, set.flowsFor("com.ss.android.ugc.aweme"))
        assertNotNull(inf)
        assertEquals("groupon", inf!!.intent)
        assertEquals("上海海底捞（人民广场店）", inf.slots["query"])
    }

    /** rev17(0.7.1 发版定开关):A/B 不达标或没有同口径数据的流在内置规则里关掉,只保留达标的。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun rev17DisablesFlowsThatMissedTheBar() {
        val off = setOf("tb.shop.search", "jd.shop.search", "pdd.flow.search",
            "mt.flow.search", "mt.flow.takeout", "ele.food.search")
        val byId = set.flows.associateBy { it.id }
        for (id in off) assertTrue(id, byId[id]?.enabled == false)
        for (id in listOf("dy.groupon.search", "didi.ride.to", "tb.shangou.food", "honor.read.period", "meiyou.read.period", "oppo.read.period"))
            assertTrue(id, byId[id]?.enabled == true)
    }
}
