package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ClassifiedRisk
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.action.ConfirmChoice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val DIDI = "com.sdu.didi.psnger"

/**
 * 0.7.0.3:「取消订单」不花钱,只确认一次。0.7.0.2 真机 run 20261118-233411-4it9h4:取消订单被归成 order,
 * 第 1 次申报 other 类别对不上、第 2 次申报金额 0 和屏上 ¥9.9 对不上,第 3 次才放行。
 * 真付款(支付、付款、下单、提交订单、充值、转账)的判定和核对一处都不变。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CancelOrderSingleConfirmTest {
    private fun el(name: String, top: Int, clickable: Boolean = false) =
        UiElement("@e${top / 100 + 1}", if (clickable) "button" else "text", name, 500, top + 40, listOf(0, top, 999, top + 90), null, clickable, false, false)

    /** 滴滴行程页:屏上有固定价 ¥9.9 和「当前取消订单无需支付费用」。 */
    private val tripPage = ScreenSnapshot("s1", DIDI, listOf(
        el("距离最近 美丽豪酒店", 0), el("固定价¥9.9", 100), el("当前取消订单无需支付费用", 200), el("取消订单", 300, clickable = true),
    ), 1080, 2400)

    private fun hit(action: IrrevAction, matched: String) = Irreversible(action, matched)
    private fun req(action: IrrevAction, amount: String?, target: String = "滴滴出行", content: String = "取消这单打车") =
        ConfirmationRequest(action, target, content, amount, DIDI)
    private fun approved(r: ConfirmationRequest, step: Int = 1) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(r, DIDI)); decide(true, step)
    }

    @Test fun cancelOrderIsNoLongerAPaymentWord() {
        assertEquals(IrrevAction.delete, IrreversibleDetector.matchName("取消订单"))
        assertEquals(IrrevAction.delete, IrreversibleDetector.matchName("取消 订单"))
        assertTrue(IrreversibleDetector.isCancelHit(hit(IrrevAction.delete, "取消订单")))
        // 状态、入口不算;带别的强词的照旧按那个词判
        assertNull(IrreversibleDetector.matchName("已取消订单"))
        assertNull(IrreversibleDetector.matchName("取消订单记录"))
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("取消订单并重新下单"))
        assertEquals(IrrevAction.order, IrreversibleDetector.matchName("取消订单并退款"))
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("取消订单并支付"))
        // 删除类的普通命中不是取消
        assertTrue(!IrreversibleDetector.isCancelHit(hit(IrrevAction.delete, "删除")))
    }

    @Test fun cancelStillAsksOnceButNeverBecomesAPaymentOrder() {
        val risk = ClassifiedRisk.assess(ai.xianhuang.agent.core.tool.Verb.Tap, hit(IrrevAction.delete, "取消订单")) { tripPage }
        assertTrue(risk.payment) // 还是问一次
        assertEquals(ai.xianhuang.agent.core.action.ActionRisk.Irreversible, risk.level)
    }

    /** 第 1 次就放行:申报 other / delete / order 哪一类、金额写 0 还是 ¥9.9 都认,一次用掉。 */
    @Test fun oneApprovalPermitsTheCancelWhateverKindOrAmountWasDeclared() {
        for ((kind, amount) in listOf(IrrevAction.other to "0 CNY", IrrevAction.order to "0 CNY", IrrevAction.order to "¥9.9",
            IrrevAction.delete to null, IrrevAction.submit to "¥0")) {
            val g = approved(req(kind, amount))
            assertEquals("$kind $amount", Permit.Allowed, g.permits(hit(IrrevAction.delete, "取消订单"), tripPage, 2))
            assertEquals("$kind $amount used up", Permit.NoGrant, g.permits(hit(IrrevAction.delete, "取消订单"), tripPage, 2))
        }
        // 发送、付款一类的同意不能拿来取消
        assertTrue(approved(req(IrrevAction.send, null)).permits(hit(IrrevAction.delete, "取消订单"), tripPage, 2) is Permit.Mismatch)
        // 别的 App 不行;过期不行
        assertTrue(approved(req(IrrevAction.other, "0 CNY")).permits(hit(IrrevAction.delete, "取消订单"), tripPage.copy(packageName = "com.x"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.other, "0 CNY")).permits(hit(IrrevAction.delete, "取消订单"), tripPage, 9) is Permit.Mismatch)
    }

    /** 整笔订单的下单同意不会被「取消」悄悄用掉去放行真下单,反过来也一样。 */
    @Test fun cancelApprovalNeverCarriesOverToARealOrder() {
        val g = approved(req(IrrevAction.other, "0 CNY"))
        assertEquals(Permit.Allowed, g.permits(hit(IrrevAction.delete, "取消订单"), tripPage, 2))
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.order, "提交订单"), tripPage, 2))
    }

    // ---- 真付款一处不松 ----

    @Test fun realPaymentClassificationIsUnchanged() {
        val pay = listOf("支付", "立即支付", "确认付款", "付款", "转账", "充值", "立即充值", "发红包", "收银台", "买单", "支付宝支付")
        pay.forEach { assertEquals(it, IrrevAction.pay, IrreversibleDetector.matchName(it)) }
        val order = listOf("下单", "立即下单", "购买", "结算", "结账", "提交订单", "确认收货", "退款", "申请退款", "去结算(3)")
        order.forEach { assertEquals(it, IrrevAction.order, IrreversibleDetector.matchName(it)) }
        assertEquals(IrrevAction.pay, IrreversibleDetector.matchName("提交订单并支付"))
    }

    @Test fun realOrderApprovalStillChecksKindAndAmount() {
        val order = ScreenSnapshot("s", DIDI, listOf(el("合计 ¥28.8", 100), el("滴滴出行", 0), el("提交订单", 300, clickable = true)), 1080, 2400)
        val submit = hit(IrrevAction.order, "提交订单")
        // 整笔订单的同意照旧核金额:申报 0 或 ¥9.9、屏上合计 ¥28.8,都对不上
        assertTrue(approved(req(IrrevAction.order, "0 CNY", content = "叫车")).permits(submit, order, 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.order, "¥9.9", content = "叫车")).permits(submit, order, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(req(IrrevAction.order, "¥28.8", content = "叫车")).permits(submit, order, 2))
        // 非整笔订单的同意(delete 申报)去放行真下单:类别对不上
        assertTrue(approved(req(IrrevAction.delete, "¥28.8", content = "叫车")).permits(submit, order, 2) is Permit.Mismatch)
        // 付款永远不在这里放行
        assertTrue(approved(req(IrrevAction.send, "¥28.8")).permits(hit(IrrevAction.pay, "立即支付"), order, 2) is Permit.Mismatch)
    }

    @Test fun realOrderStillNeedsConfirmationWhenNotRequested() {
        for (a in listOf(IrrevAction.order, IrrevAction.pay)) {
            assertTrue(ClassifiedRisk.assess(ai.xianhuang.agent.core.tool.Verb.Tap, hit(a, "x")) { null }.payment)
        }
    }

    // ---- 整条流程:取消只问一次 ----

    private class DidiPort : ScreenPort {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = page("s")
        override suspend fun peek() = page("p")
        private fun page(id: String) = ScreenSnapshot(id, DIDI, listOf(
            UiElement("@e1", "text", "固定价¥9.9", 500, 50, listOf(0, 0, 999, 90), null, false, false, false),
            UiElement("@e2", "text", "当前取消订单无需支付费用", 500, 150, listOf(0, 100, 999, 190), null, false, false, false),
            UiElement("@e3", "button", "取消订单", 500, 250, listOf(0, 200, 999, 290), null, true, false, false),
        ), 1080, 2400)
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("unsupported")
        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += if (y * 1000 / 2400 in 200..290) "取消订单" else "?"; return ActionResult.Ok(changed = true) }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back() = ActionResult.Ok()
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = listOf(DIDI to "滴滴出行")
    }

    private fun call(name: String, args: String = "{}") = Part.ToolCall("c-$name-${args.hashCode()}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)

    @Test fun cancelOrderAsksExactlyOnceAndThenTaps() = runTest {
        val port = DidiPort()
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        // 点 y=250/1000 处的「取消订单」按钮(0–999 坐标)
        val tapCancel = tools(call("phone_tap", """{"x":500,"y":250}"""))
        val ask = tools(call("request_confirmation",
            """{"action":"other","target":"滴滴出行","content":"取消这单打车","amount":"0 CNY","app":"$DIDI"}"""))
        val model = FakeModel(tools(call("phone_observe")), tapCancel, ask, tapCancel, ai.xianhuang.agent.core.testing.answerReply("已取消"))
        val loop = AgentLoop(model, toolDispatcher(port, utterances = UserUtterances()), "BASE", sink = sink,
            confirmations = ConfirmationGate())
        val run = async { loop.run("取消。") }
        repeat(4) {
            advanceUntilIdle()
            if (loop.state.value is TaskState.WaitingConfirmation) loop.answerConfirmation(ConfirmChoice.Once)
        }
        run.await()
        val asked = events.filterIsInstance<RunEvent.Confirmation>()
        assertEquals(asked.toString(), 1, asked.count { it.decision == null })
        assertEquals(asked.toString(), 0, asked.count { it.decision == "mismatch" })
        assertEquals(listOf("取消订单"), port.taps)
    }
}
