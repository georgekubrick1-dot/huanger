package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 荣耀运动健康·生理周期(0.7.1.0 rules,AGI-AN00 评测读屏还原):周期页、记录日历、统计页认得出,read_period 流
 * 从周期页/记录页点「统计」到统计页停下读。会写记录的「经期开始了吗？」开关(mc_switch)和日历日格不是控件。
 */
class HonorHealthPeriodCardsTest {
    private val set = PageRuleSet.bundled()
    private val pkg = "com.hihonor.health"

    /** 元素表一项 + 同编号的树节点(文字/描述/资源名取树上原值,和真机读屏一样)。 */
    private class N(val e: UiElement, val t: UiTreeNode)

    private fun el(ref: String, role: String, name: String, vid: String?, b: List<Int>, click: Boolean = false, text: Boolean = false): N {
        val id = vid?.let { "$pkg:id/$it" }
        return N(UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, id, click, false, false),
            UiTreeNode(role, b, ref, text = name.takeIf { text && it.isNotEmpty() }, description = name.takeIf { !text && it.isNotEmpty() },
                resourceId = id, clickable = click))
    }

    private fun snap(id: String, vararg ns: N) = ScreenSnapshot(id, pkg, ns.map { it.e }, 1200, 2664,
        windows = listOf(UiWindowTree(1, "application", 0, "荣耀运动健康", pkg, true, true,
            listOf(UiTreeNode("FrameLayout", listOf(0, 0, 999, 2000), children = ns.map { it.t })))))

    private val stats = el("@e7", "ImageView", "统计", "iv_note", listOf(78, 151, 143, 180), click = true)
    private val sw = el("@e15", "Switch", "", "mc_switch", listOf(799, 640, 935, 699), click = true)

    private fun cycle() = snap("c1",
        el("@e3", "LinearLayout", "周期", null, listOf(500, 68, 673, 128)), stats,
        el("@e8", "View", "11月19日周四,排卵期第 8 天,周期共 28 天", "cycle_view", listOf(175, 195, 825, 488)), sw,
    )

    private fun record() = snap("r1",
        el("@e1", "LinearLayout", "记录", null, listOf(327, 68, 500, 128)), stats,
        el("@e20", "ViewPager", "", "vp_month", listOf(65, 245, 935, 489)),
        el("@e21", "View", "", null, listOf(65, 245, 935, 489), click = true), sw,
    )

    private fun statsPage() = snap("s1",
        el("@e2", "TextView", "5 天", "ov_value_menstrual", listOf(65, 138, 478, 168), text = true),
        el("@e3", "TextView", "28 天", "ov_value_cycle", listOf(522, 138, 935, 168), text = true),
        el("@e10", "TextView", "11月3日-11月30日", "tv_date", listOf(65, 334, 365, 354), text = true),
        el("@e13", "ViewGroup", "统计", "toolbar", listOf(0, 0, 999, 68)),
    )

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun recognizesPagesAndFlowStopsOnStats() {
        assertTrue(set.problems.toString(), set.problems.isEmpty())
        val cards = set.cardsFor(pkg)
        val c = PageCardMatcher.match(cards, cycle())!!
        assertEquals("honor.period.cycle", c.card.id)
        assertEquals(setOf("stats"), c.controls.keys)
        val r = PageCardMatcher.match(cards, record())!!
        assertEquals("honor.period.record", r.card.id)
        assertEquals("honor.period.stats", PageCardMatcher.match(cards, statsPage())!!.card.id)
        // 会写记录的开关与日格不列为控件
        for (card in cards) assertFalse(card.id, card.controls.any { "mc_switch" in it.sel.toString() || it.risk != Risk.Reversible })

        val flow = set.flowsFor(pkg).single { it.id == "honor.read.period" }
        assertEquals("tap", flow.stepFor(c.card)!!.action)
        assertEquals("stats", flow.stepFor(r.card)!!.control)
        assertEquals("stop", flow.stepFor(PageCardMatcher.match(cards, statsPage())!!.card)!!.action)
        assertTrue(c.hint(set.flowsFor(pkg), null).endsWith("phone_intent read_period {}"))
    }

    @Test fun otherHonorPageNotRecognized() {
        assertNull(PageCardMatcher.match(set.cardsFor(pkg), snap("o", stats)))
    }
}
