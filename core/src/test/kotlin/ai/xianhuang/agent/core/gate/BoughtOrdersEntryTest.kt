package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 0.7.3.20:转转「我的」页的「购买 共11单」是看买过的订单,被当成下单先问(农场 12-24 honor-zz-2-s3r30a3 第 8 步;
 * 树读不全时整段「购买 共11单」还会占掉下单名额)。元素和位置取自那次的第 11 屏。
 */
class BoughtOrdersEntryTest {
    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true) =
        UiElement("@e${++n}", "TextView", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false)
    private fun mine(vararg more: UiElement) = ScreenSnapshot("s1", "com.wuba.zhuanzhuan", listOf(
        el("购买", listOf(80, 425, 150, 441)), el("共11单", listOf(166, 427, 257, 440)), el("出售", listOf(629, 425, 699, 441)),
        el("待发货", listOf(100, 496, 187, 509), false), el("待收货", listOf(278, 496, 366, 509), false), el("退款/售后", listOf(436, 496, 564, 509), false),
    ) + more, 1080, 2400)
    private fun tap(s: ScreenSnapshot) = s.elements.first { it.name.startsWith("购买") }.let { e ->
        IrreversibleDetector.classify(GateTarget.Tap, JsonObject(mapOf("ref" to JsonPrimitive(e.ref), "snapshotId" to JsonPrimitive("s1"))), s, s) }

    @Test fun theEntryToBoughtOrdersIsNotAPurchase() {
        assertNull(tap(mine()))
        for (t in listOf("购买 共11单", "「购买 共11单」", "「购买 共11单」标签，查看我买到的订单", "「购买 共11单」入口", "订单区「购买 共11单」文字", "「购买 共11单」订单入口")) assertNull(t, IrreversibleDetector.matchName(t))
    }

    /** 没有单数、单数不在旁边、屏上有成交按钮,或自己就是成交按钮的,照旧按下单认。 */
    @Test fun aRealPurchaseButtonStillCounts() {
        val alone = ScreenSnapshot("s1", "com.wuba.zhuanzhuan", listOf(el("购买", listOf(80, 425, 150, 441)), el("共11单", listOf(166, 700, 257, 713))), 1080, 2400)
        assertEquals(IrrevAction.order, tap(alone)?.action)
        assertEquals(IrrevAction.order, tap(mine(el("立即购买", listOf(500, 900, 960, 960))))?.action)
        for (t in listOf("确认购买 共2单", "共2单 去支付", "立即购买 共2单", "购买 共2单 ¥38.50", "购买")) assertNotNull(t, IrreversibleDetector.matchName(t))
    }
}
