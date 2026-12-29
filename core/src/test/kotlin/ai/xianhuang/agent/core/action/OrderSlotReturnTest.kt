package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.20:没点出去的一下不占「已下单」名额。农场 12-24 13r-tb-2-s3r30a3 第 2 步:弹窗换了,编号过期(ref_expired),
 * 什么都没点,purchase_orders 却记成 placed=1,之后真要下单、付款时会被当成第二单。
 */
class OrderSlotReturnTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val ZZ = "com.wuba.zhuanzhuan"
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(vararg els: UiElement) = ScreenSnapshot("s${++n}", ZZ, els.toList(), 1080, 2400)

    private fun form() = screen(el("确认订单", 60), el("收货地址", 120), el("红米 Note 13R 8G+128G 子夜黑", 300), el("实付 ¥598", 700), el("提交订单", 940, true))
    private fun cashier() = screen(el("收银台", 60), el("支付剩余时间 14:59", 120), el("¥598", 200), el("选择支付方式", 300), el("微信支付", 360, true), el("确认支付", 940, true))

    private class Phone(var now: ScreenSnapshot) {
        /** 接下来几次点击端口怎么答;用完了都算点上。 */
        val next = ArrayDeque<ActionResult>()
        val sent = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                next.removeFirstOrNull()?.let { return it }
                sent += now.elements.first { it.ref == ref }.name
                return ActionResult.Ok(changed = true)
            }
        }
    }
    private class Run(val phone: Phone, val tools: ToolDispatcher, val ex: ActionExecutor)
    private fun run(first: ScreenSnapshot): Run {
        val said = "帮我买一台红米 Note 13R,直接下单付款"
        val phone = Phone(first)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = object : AskFirstConfirm { override suspend fun ask(hit: AskFirst.Hit) = AskFirstChoice.Deny }
        return Run(phone, tools, ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = cards, paySwitches = { PaySwitches.DEFAULT }))
    }
    private var call = 0
    private suspend fun Run.tap(label: String): String? {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        return when (val o = ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))) {
            is ActionOutcome.Refused -> o.code
            else -> (o.execution().content["error"] as? JsonPrimitive)?.content
        }
    }

    @Test fun theCashierPaymentThatNeverLandedCanBeRetried() = runTest {
        for (why in listOf("ref_expired", "obscured", "keyboard_covered")) {
            val r = run(form())
            assertNull(why, r.tap("提交订单"))
            r.phone.now = cashier()
            r.phone.next += ActionResult.Failed(why)
            assertEquals(why, r.tap("确认支付"))
            assertNull(why, r.tap("确认支付"))
            assertEquals(listOf("提交订单", "确认支付"), r.phone.sent)
            // 真点出去了的那一次照旧只放一次
            assertEquals(Refusals.PURCHASE_COMMITTED, r.tap("确认支付"))
        }
    }

    /** 直接在收银台上付款(没有先提交订单)也一样:没点上的那一下不算付过。 */
    @Test fun aFirstPaymentThatNeverLandedDoesNotUseUpTheOrder() = runTest {
        val r = run(cashier())
        r.phone.next += ActionResult.Failed("ref_expired")
        assertEquals("ref_expired", r.tap("确认支付"))
        assertNull(r.tap("确认支付"))
        assertEquals(Refusals.PURCHASE_COMMITTED, r.tap("确认支付"))
    }

    /** 说不清点没点上的失败(手势没回话)照旧算按下过。 */
    @Test fun anUncertainFailureStillCounts() = runTest {
        val r = run(cashier())
        r.phone.next += ActionResult.Failed("action_failed")
        assertEquals("action_failed", r.tap("确认支付"))
        assertEquals(Refusals.PURCHASE_COMMITTED, r.tap("确认支付"))
    }

    /** 第二单没点上时,账上仍是第一单的样子。 */
    @Test fun theEarlierOrderIsKeptWhenTheNextOneDidNotLand() {
        val g = PurchaseCommitGuard()
        g.declareOrders(2)
        g.reserve(PurchaseCommitGuard.Kind.Submit, "¥20")
        val second = g.reserve(PurchaseCommitGuard.Kind.Submit, "¥30")!!
        g.notExecuted(second)
        assertEquals(2 to 1, g.orderCounts())
        assertEquals("¥20", g.amount())
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit, "¥30"))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
    }
}
