package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 按 App 开关(运营后台「副屏加速」页,`accel`)收窄规则:关着的 App 不接管(卡片、页面流、直达链接都没有),
 * 清障规则和安全卡(禁区页、带禁点控件的页)照常。
 */
class AccelGateTest {
    private val bundled = PageRuleSet.bundled()
    private val amap = "com.autonavi.minimap"
    private val didi = "com.sdu.didi.psnger"
    private val taobao = "com.taobao.taobao"

    @Test fun allOnReturnsSameSet() {
        assertSame(bundled, bundled.gated(AccelSwitches.ALL_ON::on))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun closedAppLosesFlowsAndOrdinaryCardsButKeepsPopupRulesAndSafetyCards() {
        val a = AccelSwitches(true, mapOf(amap to false))
        val g = bundled.gated(a::on)
        assertTrue("内置高德要有流", bundled.flowsFor(amap).isNotEmpty())
        assertTrue(g.flowsFor(amap).isEmpty())
        // 清障规则不动
        assertEquals(bundled.forPackage(amap), g.forPackage(amap))
        // 只剩安全卡(禁区页 / 有禁点控件的页)
        val kept = g.cardsFor(amap)
        assertTrue(kept.isNotEmpty() && kept.size < bundled.cardsFor(amap).size)
        assertTrue(kept.all { c -> c.forbidden || c.controls.any { it.deny } })
        // 别的 App 不受影响
        assertEquals(bundled.flowsFor(didi), g.flowsFor(didi))
        assertEquals(bundled.cardsFor(didi), g.cardsFor(didi))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun defaultOffClosesUnlistedApps() {
        val a = AccelSwitches(false, mapOf(didi to true))
        val g = bundled.gated(a::on)
        assertEquals(bundled.flowsFor(didi), g.flowsFor(didi))
        assertTrue(g.flowsFor(taobao).isEmpty())
        // 淘宝详情页有禁点控件(加购、购买):留着
        assertTrue(g.cardsFor(taobao).any { it.id == "tb.detail" })
        assertTrue(g.cardsFor(taobao).none { c -> !c.forbidden && c.controls.none { it.deny } })
    }

    @Test fun linksFollowTheSwitch() {
        val s = PageRuleSet(2, 1, "", emptyList(), links = listOf(
            ai.xianhuang.agent.core.knowledge.Link("搜", "taobao://s.taobao.com/search?q={keyword}", taobao),
            ai.xianhuang.agent.core.knowledge.Link("搜", "eleme://search?keyword={keyword}", "me.ele"),
        ))
        val g = s.gated(AccelSwitches(true, mapOf(taobao to false))::on)
        assertEquals(listOf("me.ele"), g.links.map { it.packageName })
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun portRecomputesOnlyWhenRulesOrSwitchesChange() {
        var accel = AccelSwitches.ALL_ON
        val set = PageCardsPort.gatedSet({ bundled }, { accel })
        val first = set()
        assertSame(first, set())
        accel = AccelSwitches(true, mapOf(amap to false))
        val second = set()
        assertFalse(second === first)
        // 内置豁免名单清空后(规则 rev 26、27 停用了美团搜店、高德驾车):关掉高德开关一条流都不留
        assertTrue(second.flowsFor(amap).isEmpty())
        // 服务端下发了豁免名单的照旧留着那一条
        accel = AccelSwitches(true, mapOf(amap to false), setOf("amap.drive.route"))
        assertEquals(listOf("amap.drive.route"), set().flowsFor(amap).map { it.id })
        accel = AccelSwitches(true, mapOf(amap to false))
        assertSame(set(), set())
        val again = set()
        assertSame(again, set())
    }
}
