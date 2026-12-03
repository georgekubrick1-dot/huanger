package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.knowledge.Link
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 不受加速开关限制的流(`accel.exemptFlows`):评测验证过的读法流(美团搜店、高德驾车)在加速关着时照留,
 * 连同它各步认的卡片;同一 App 的下单流、别的卡片、直达链接仍按开关去掉。
 */
class AccelExemptFlowsTest {
    private val mt = "com.sankuai.meituan"
    private val amap = "com.autonavi.minimap"

    private fun card(id: String, pkg: String, type: String = id.substringAfter('.')) =
        PageCard(id, pkg, type, id, emptyList(), emptyList(), emptyList(), emptyList())

    private fun step(on: String, action: String, expect: String? = null, uri: String? = null, pkg: String? = null) =
        FlowStep(on, action, if (action == "tap") "x" else null, if (action == "link") "query" else null, null,
            null, null, expect, null, uri = uri, linkPackage = pkg)

    private fun flow(id: String, pkg: String, intent: String, vararg steps: FlowStep) =
        RuleFlow(id, pkg, intent, listOf("query"), steps.toList(), 10, 30_000, true, 800)

    private val set = PageRuleSet(2, 99, "", emptyList(),
        cards = listOf(
            card("mt.home", mt, "home"), card("mt.shop_results", mt, "search_results"),
            card("mt.wm_cart", mt, "cart"),
            card("amap.home", amap, "map_home"), card("amap.route_result", amap, "route_result"),
        ),
        flows = listOf(
            flow("mt.shop.search", mt, "search",
                step("mt.home", "link", "search_results", "imeituan://www.meituan.com/search?q={keyword}", mt)),
            flow("mt.flow.takeout", mt, "order_food", step("mt.home", "tap", "mt.wm_cart")),
            flow("amap.drive.route", amap, "route",
                step("amap.home", "link", "amap.route_result", "amapuri://route/plan?dname={keyword}", amap)),
            flow("amap.ride.to", amap, "ride_to", step("amap.home", "tap", "amap.taxi_home")),
        ),
        links = listOf(Link("搜", "imeituan://search?q={keyword}", mt)),
    )

    /** 0.7.1.2 默认:美团、高德加速关。 */
    private val off get() = AccelSwitches(true, mapOf(mt to false, amap to false), two)

    /** 0.7.1.2 内置放过的两条读法流;规则 rev 26、27 把它们停用后内置名单清空,这里的用例照旧按这两条验放行机制。 */
    private val two = setOf("mt.shop.search", "amap.drive.route")

    @Test fun builtinListIsEmptySinceBothReadFlowsWereTurnedOff() {
        assertTrue(AccelSwitches.EXEMPT_FLOWS_BUILTIN.isEmpty())
        assertEquals(AccelSwitches.EXEMPT_FLOWS_BUILTIN, AccelSwitches(true, mapOf(mt to false)).exemptFlows)
        // 没有放行名单时,加速关着的 App 一条流都不留
        assertTrue(set.gated(AccelSwitches(true, mapOf(mt to false, amap to false))::on, AccelSwitches.EXEMPT_FLOWS_BUILTIN).flowsFor(mt).isEmpty())
    }

    @Test fun exemptReadFlowsSurviveAccelOffButOrderFlowsDoNot() {
        val g = set.gated(off::on, off.exemptFlows)
        assertEquals(listOf("mt.shop.search"), g.flowsFor(mt).map { it.id })
        assertEquals(listOf("amap.drive.route"), g.flowsFor(amap).map { it.id })
        // 流各步认的卡片留着(按 id 或 type),下单流的购物车卡去掉
        assertEquals(setOf("mt.home", "mt.shop_results"), g.cardsFor(mt).map { it.id }.toSet())
        assertEquals(setOf("amap.home", "amap.route_result"), g.cardsFor(amap).map { it.id }.toSet())
        // apps[].links 仍按开关
        assertTrue(g.linksFor(listOf(mt)).isEmpty())
        // 留下的读法流里有 link 步,allowFlowLinks 能登记
        assertTrue(g.flowsFor(mt).single().steps.any { it.action == "link" })
    }

    @Test fun emptyListMeansEverythingFollowsTheSwitch() {
        val g = set.gated(off::on, emptySet())
        assertTrue(g.flowsFor(mt).isEmpty())
        assertTrue(g.flowsFor(amap).isEmpty())
        assertTrue(g.cardsFor(mt).isEmpty())
        assertEquals(g, set.gated(off::on))
    }

    @Test fun orderFlowCannotRideOnExemptList() {
        // 名单只认流 id:就算服务端误把美团整包关掉,下单流不在名单里就不留
        val g = set.gated(off::on, setOf("mt.shop.search"))
        assertTrue(g.flowsFor(mt).none { it.intent == "order_food" })
        assertTrue(g.flowsFor(amap).isEmpty())
    }

    @Test fun accelOnUnchanged() {
        assertSame(set, set.gated(AccelSwitches.ALL_ON::on, AccelSwitches.EXEMPT_FLOWS_BUILTIN))
    }

    @Test fun serverListOverridesBuiltinAndRoundTrips() {
        val server = AccelSwitches.parse("""{"default":true,"apps":{"$mt":false},"exemptFlows":["amap.drive.route"]}""")!!
        assertEquals(setOf("amap.drive.route"), server.exemptFlows)
        assertEquals(server, AccelSwitches.parse(server.toJson()))
        val none = AccelSwitches.parse("""{"default":true,"apps":{},"exemptFlows":[]}""")!!
        assertTrue(none.exemptFlows.isEmpty())
        // 老服务端没下发:用内置
        assertEquals(AccelSwitches.EXEMPT_FLOWS_BUILTIN, AccelSwitches.parse("""{"default":true,"apps":{}}""")!!.exemptFlows)
    }

    @Test fun portPassesExemptList() {
        val port = PageCardsPort.gatedSet({ set }, { off })
        assertEquals(listOf("mt.shop.search"), port().flowsFor(mt).map { it.id })
        val strict = PageCardsPort.gatedSet({ set }, { off.copy(exemptFlows = emptySet()) })
        assertTrue(strict().flowsFor(mt).isEmpty())
    }
}
