package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** ADR 0039:普通「提交订单」由晃儿点下,一笔只派发一次;重复提交拒绝。 */
class PurchaseCommitExecutorTest {
    private val recorder = ActionRecorder(object : ai.xianhuang.agent.core.record.RunSink {
        override fun event(e: ai.xianhuang.agent.core.record.RunEvent) = Unit
    })
    private class Merchant : ScreenPort by FakeScreen() {
        var label = "提交订单"
        var calls = 0
        /** 点了提交之后页面上出了订单编号(真下了单,0.7.1.2 起按点完后的页面判断)。 */
        var placed = false
        override suspend fun snapshot() = ScreenSnapshot("s1", "merchant", listOf(
            UiElement("@e1", "button", label, 500, 900, listOf(0, 800, 999, 999), null, true, false, false),
            UiElement("@e2", "button", "查看价格", 500, 200, listOf(0, 100, 999, 300), null, true, false, false),
        ) + (if (placed) listOf(UiElement("@e9", "text", "订单编号 20261120001", 500, 50, listOf(0, 0, 999, 100), null, false, false, false)) else emptyList()), 1000, 1000)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            calls++
            if (ref == "@e1" && "提交" in label) placed = true
            return ActionResult.Ok(changed = true)
        }
    }
    /** 付款先问卡(XIAN-438):提交订单一类用户允许这一次,收银台上的付款不允许(本人付)。 */
    private val submitOnly = AskFirstConfirm { hit -> if ("提交订单" in hit.subject && hit.category != AskFirst.PAYMENT_REPEAT) AskFirstChoice.Once else AskFirstChoice.Deny }
    private fun tap(id: String, ref: String = "@e1") = Part.ToolCall(id, "phone_tap", """{"ref":"$ref","snapshotId":"s1"}""")

    @Test fun everyOriginSubmitsOnceAndAllowsComparisonAcrossTurns() = runTest {
        for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
            val screen = Merchant()
            val tools = toolDispatcher(screen)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, askFirstConfirm = submitOnly)
            assertTrue(e.run(tap("first"), origin) is ActionOutcome.Ran)
            assertTrue(e.run(tap("compare", "@e2"), Origin.Model(2)) is ActionOutcome.Ran)
            assertTrue(e.run(tap("retry"), Origin.Batch(3)) is ActionOutcome.Refused)
            assertEquals("提交一次 + 查看价格一次，重试零派发", 2, screen.calls)
        }
    }

    @Test fun cutleryThenSubmitBothRunThenCashierIsHandedOver() = runTest {
        val screen = Merchant().apply { label = "确认餐具" }
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, askFirstConfirm = submitOnly, payAlwaysAsk = true)
        assertTrue(e.run(tap("cutlery"), Origin.Model(1)) is ActionOutcome.Ran)
        screen.label = "确认并提交订单"
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        assertTrue(e.run(tap("commit"), Origin.Batch(2)) is ActionOutcome.Ran)
        screen.label = "确认支付"
        tools.execute(Part.ToolCall("read3", "phone_observe", "{}"))
        val pay = e.run(tap("pay"), Origin.Model(3))
        assertTrue("收银台交本人", pay is ActionOutcome.Refused)
        assertEquals("餐具和提交派发，付款零派发", 2, screen.calls)
        assertEquals(Refusals.ASK_FIRST_DECLINED, (pay as ActionOutcome.Refused).code)
    }

    @Test fun historicalPaidPageDoesNotAuthorizeAnotherSubmission() = runTest {
        val screen = Merchant().apply { label = "支付成功" }
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, askFirstConfirm = submitOnly)
        screen.label = "提交订单"
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        assertTrue(e.run(tap("first"), Origin.Model(1)) is ActionOutcome.Ran)
        assertTrue("旧的支付成功页不授权再提交一笔", e.run(tap("again"), Origin.Model(2)) is ActionOutcome.Refused)
        assertEquals(1, screen.calls)
    }

    @Test fun newNegativeSteerDuringFreshTargetReadPreventsDispatch() = runTest {
        val inbox = ai.xianhuang.agent.core.run.RunInbox()
        var armed = false
        val delegate = Merchant().apply { label = "确认餐具" }
        val screen = object : ScreenPort by delegate {
            override suspend fun peek(): ScreenSnapshot {
                if (armed) { armed = false; inbox.steer("cancel-buy", "不要再买") }
                return delegate.snapshot()
            }
        }
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, askFirstConfirm = submitOnly)
        armed = true
        val result = kotlinx.coroutines.withContext(inbox.signal) { e.run(tap("first"), Origin.Model(1)) }
        assertEquals(0, delegate.calls)
        assertTrue(result.execution().content.toString().contains("skipped_for_new_message"))
    }

    @Test fun originalApprovalDenialStillPrecedesCommitGuard() = runTest {
        val screen = Merchant()
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = recorder)
        assertEquals("confirmation_required", (e.run(tap("first"), Origin.Model(1)) as ActionOutcome.Refused).code)
        assertEquals(0, screen.calls)
    }
}
