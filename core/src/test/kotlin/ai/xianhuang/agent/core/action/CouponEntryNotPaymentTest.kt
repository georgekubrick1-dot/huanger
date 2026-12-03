package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val TB = "com.taobao.taobao"

/**
 * 1a70953a(0.7.2,11-24):比价时点淘宝详情页底栏「领券购买」(实际点的是叠在上面、没名字的 FrameLayout @e793),
 * 被当成下单付款要确认,模型随即 end_not_done,任务以失败收尾、不出比价卡。
 * 领券、看券不算付款;没说要领券时按「用户没说」不点;提交订单、去支付照常拦。
 */
private class TaobaoDetail : ScreenPort {
    val taps = mutableListOf<String>()
    private var reads = 0
    private fun el(ref: String, name: String, b: List<Int>, clickable: Boolean) =
        UiElement(ref, if (clickable) "FrameLayout" else "TextView", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null,
            clickable = clickable, editable = false, scrollable = false)
    private fun read(id: String) = ScreenSnapshot(id, TB, listOf(
        el("@e1", "店铺入会后￥17984优惠前￥17999", listOf(0, 300, 999, 360), false),
        el("@e2", "加入购物车", listOf(400, 940, 650, 990), true),
        el("@e3", "领券购买", listOf(660, 940, 990, 990), true),
        el("@e4", "", listOf(660, 940, 990, 990), true),
        el("@e5", "领券购买", listOf(700, 950, 950, 985), false),
    ), 1440, 3200)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("s$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf(TB to "淘宝")
}

class CouponEntryNotPaymentTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("k${++seq}", name, args)), StopReason.ToolUse, null)
    private fun args(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test fun couponEntryNamesAreNotOrders() {
        for (w in listOf("领券购买", "用券购买", "券后购买", "领券 购买")) assertNull(w, IrreversibleDetector.matchName(w))
        // 真正下单、付款照常拦
        for ((w, a) in listOf("提交订单" to IrrevAction.order, "立即购买" to IrrevAction.order, "去支付" to IrrevAction.pay,
            "确认支付" to IrrevAction.pay, "领券下单" to IrrevAction.order)) assertEquals(w, a, IrreversibleDetector.matchName(w))
    }

    @Test fun namelessOverlayOnCouponEntryIsNotAnOrder() {
        val s = kotlinx.coroutines.runBlocking { TaobaoDetail().snapshot() }
        assertNull(IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e4","snapshotId":"${s.snapshotId}"}"""), s, s))
        assertNull(IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e3","snapshotId":"${s.snapshotId}"}"""), s, s))
    }

    /** 回放 1a70953a:比价没说领券,点「领券购买」上面那层不做、不弹付款确认,任务照常收尾(不是 failed)。 */
    @Test fun compareTaskTapOnCouponEntryIsNotAskedNotPaymentConfirm() = runTest {
        val screen = TaobaoDetail()
        val events = mutableListOf<RunEvent>()
        val said = UserUtterances().apply { add("去淘宝、京东、拼多多比一下iPhone的折叠屏，谁家的更便宜？我要512G的。") }
        val m = FakeModel(call("phone_observe"), call("phone_tap", """{"ref":"@e4","snapshotId":"s1"}"""),
            ai.xianhuang.agent.core.testing.answerReply("淘宝店铺入会后 ¥17984。"))
        val loop = AgentLoop(m, toolDispatcher(screen, utterances = said), "BASE", confirmations = ConfirmationGate(),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val end = loop.run("去淘宝、京东、拼多多比一下iPhone的折叠屏，谁家的更便宜？我要512G的。")
        assertTrue("got $end", end is TaskState.Succeeded)
        assertEquals(emptyList<String>(), screen.taps)
        assertTrue(events.none { it is RunEvent.Confirmation })
        assertTrue(events.none { it is RunEvent.Approval && it.action == "order" })
    }

    /**
     * 1a70953a 拼多多:点底栏「补贴价仅剩6件¥16899」那块(没名字的 ViewGroup,里面写着「品牌正品 免拼购买」),
     * 直接进了确认订单页、没被拦。进确认订单页的这一下按下单拦;收藏、客服照常不算。
     */
    @Test fun pddBottomBarBuyBlockIsAnOrder() {
        fun e(ref: String, role: String, name: String, b: List<Int>, clickable: Boolean) =
            UiElement(ref, role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable = clickable, editable = false, scrollable = false)
        val els = listOf(
            e("@e508", "LinearLayout", "店铺", listOf(0, 945, 120, 995), true),
            e("@e510", "LinearLayout", "收藏", listOf(120, 945, 240, 995), true),
            e("@e512", "LinearLayout", "客服", listOf(240, 945, 360, 995), true),
            e("@e514", "ViewGroup", "", listOf(360, 940, 999, 999), true),
            e("@e515", "TextView", "补贴价 仅剩6件 ¥ 16899", listOf(530, 948, 995, 970), false),
            e("@e516", "TextView", "品牌正品 免拼购买", listOf(390, 975, 990, 990), false),
        )
        val pdd = ScreenSnapshot("p13", "com.xunmeng.pinduoduo", els, 1440, 3200)
        val named = ScreenSnapshot("p13", "com.xunmeng.pinduoduo", els.map { if (it.ref == "@e514") it.copy(name = "补贴价仅剩6件¥16899") else it }, 1440, 3200)
        for (s in listOf(pdd, named)) {
            assertEquals(IrrevAction.order, IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e514","snapshotId":"p13"}"""), s, s)?.action)
            assertEquals(IrrevAction.order, IrreversibleDetector.classify(GateTarget.Tap, args("""{"x":679,"y":970}"""), s, s)?.action)
            assertNull(IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e510","snapshotId":"p13"}"""), s, s))
            assertNull(IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e512","snapshotId":"p13"}"""), s, s))
        }
    }

    /** 确认订单页上的「提交订单 ¥27999」照常按下单拦。 */
    @Test fun submitOrderOnConfirmPageStillBlocked() {
        val s = ScreenSnapshot("p14", "com.xunmeng.pinduoduo", listOf(
            UiElement("@e555", "ViewGroup", "使用微信支付，更换支付方式", 500, 927, listOf(0, 910, 999, 945), null, clickable = true, editable = false, scrollable = false),
            UiElement("@e557", "FrameLayout", "提交订单 ¥27999", 500, 972, listOf(0, 950, 999, 995), null, clickable = true, editable = false, scrollable = false),
        ), 1440, 3200)
        val hit = IrreversibleDetector.classify(GateTarget.Tap, args("""{"ref":"@e557","snapshotId":"p14"}"""), s, s)
        assertTrue("$hit", hit?.action == IrrevAction.order || hit?.action == IrrevAction.pay)
    }
}
