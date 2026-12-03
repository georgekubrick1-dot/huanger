package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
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

class PurchasePaymentBoundaryTest {
    private class Merchant(var label: String) : ScreenPort by FakeScreen() {
        var dispatches = 0
        /** 点了提交之后页面上出了订单编号(真下了单,0.7.1.2 起按点完后的页面判断)。 */
        var placed = false
        override suspend fun snapshot() = ScreenSnapshot("s1", "merchant", listOf(
            UiElement("@e1", "button", label, 500, 900, listOf(0, 800, 999, 999), null, true, false, false),
        ) + (if (placed) listOf(UiElement("@e9", "text", "订单编号 20261120001", 500, 50, listOf(0, 0, 999, 100), null, false, false, false)) else emptyList()), 1000, 1000)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            dispatches++
            if ("提交" in label) placed = true
            return ActionResult.Ok(changed = true)
        }
    }
    private val recorder = ActionRecorder(object : ai.xianhuang.agent.core.record.RunSink {
        override fun event(e: ai.xianhuang.agent.core.record.RunEvent) = Unit
    })
    private fun tap() = Part.ToolCall("tap", "phone_tap", """{"ref":"@e1","snapshotId":"s1"}""")

    @Test fun finalObservedTotalEnforcesBudgetForEveryOrigin() = runTest {
        for (total in listOf("实付 ¥19.00", "实付 ¥21.00", "商品单价 ¥10.00")) {
            for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
                val base = Merchant("提交订单")
                val screen = object : ScreenPort by base {
                    override suspend fun snapshot() = base.snapshot().let { s -> s.copy(elements = s.elements + listOf(
                        UiElement("@e2", "text", "订单提交后仍需手动付款，不会自动扣款", 200, 100, listOf(0, 50, 900, 150), null, false, false, false),
                        UiElement("@e3", "text", total, 200, 300, listOf(0, 250, 900, 350), null, false, false, false),
                    )) }
                    override suspend fun peek() = snapshot()
                }
                val tools = toolDispatcher(screen)
                tools.ctx.purchaseBudget.update("预算20元")
                tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
                val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
                val outcome = executor.run(tap(), origin)
                assertEquals("$total $origin", if (total.contains("19.00")) 1 else 0, base.dispatches)
                if (!total.contains("19.00")) assertTrue(outcome.execution().content.toString().contains("budget_"))
            }
        }
    }

    @Test fun wechatPaymentLinksNeverLaunchEvenWithAutonomousExecution() = runTest {
        for (uri in listOf("weixin://wap/pay?prepayid=demo", "weixin://dl/pay", "wx123abc://pay/")) {
            val tools = toolDispatcher(FakeScreen(), deepLinks = true)
            val executor = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            val outcome = executor.run(Part.ToolCall("sdk", "phone_open_link", """{"uri":"$uri"}"""), Origin.Model(1))
            assertTrue(outcome.execution().content.toString(), outcome.execution().content.toString().contains("payment_auth_required"))
        }
        assertFalse(PurchaseDispatchBoundary.paymentLink("weixin://dl/chat"))
    }

    @Test fun firstPaymentNeverDispatchesAcrossOriginsWithoutGate() = runTest {
        for (label in listOf("极速支付", "免密支付", "下单并支付", "提交订单并付款")) {
            for (origin in listOf(Origin.Model(1), Origin.Batch(1), Origin.Script(1), Origin.Replay)) {
                val screen = Merchant(label)
                val tools = toolDispatcher(screen)
                tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
                val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, payAlwaysAsk = true)
                val outcome = e.run(tap(), origin)
                assertTrue("$label $origin: $outcome", outcome is ActionOutcome.Refused)
                assertEquals("$label $origin", 0, screen.dispatches)
                // XIAN-438:可能扣款的一下先问;没配卡片 = 问不到同意,不派发
                val c = outcome.execution().content.toString()
                assertTrue(c, c.contains("payment_auth_required") || c.contains("ask_first_unconfirmed"))
            }
        }
    }

    /** 提交订单先问(XIAN-438,ADR 0043),用户允许后照常做;同一任务里只提交一次。没有卡片时不派发。 */
    @Test fun plainSubmitDispatchesOnceButInstantPaySubmitIsHandedOver() = runTest {
        for (label in listOf("提交订单", "确认并提交订单")) {
            val screen = Merchant(label)
            val tools = toolDispatcher(screen)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val bare = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true, payAlwaysAsk = true)
            assertEquals(label, Refusals.ASK_FIRST_UNCONFIRMED, (bare.run(tap(), Origin.Model(1)) as ActionOutcome.Refused).code)
            assertEquals(label, 0, screen.dispatches)
            val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true,
                askFirstConfirm = AskFirstConfirm { if (it.category == AskFirst.PAYMENT_REPEAT) AskFirstChoice.Deny else AskFirstChoice.Once },
                payAlwaysAsk = true)
            assertTrue(label, e.run(tap(), Origin.Model(1)) is ActionOutcome.Ran)
            assertTrue(label, e.run(tap(), Origin.Model(2)) is ActionOutcome.Refused)
            assertEquals(label, 1, screen.dispatches)
        }
    }

    @Test fun explicitManualPaymentDisclosureAllowsOneOrderButNeverInstantPay() = runTest {
        for (instant in listOf(false, true)) {
            val base = Merchant("提交订单")
            val screen = object : ScreenPort by base {
                override suspend fun snapshot(): ScreenSnapshot = base.snapshot().let { s -> s.copy(elements = s.elements +
                    UiElement("@e2", "text", "订单提交后仍需手动付款，不会自动扣款", 200, 100, listOf(0, 50, 900, 150), null, false, false, false) +
                    if (instant) listOf(UiElement("@e3", "text", "已选极速支付", 200, 300, listOf(0, 250, 900, 350), null, false, false, false)) else emptyList()) }
                override suspend fun peek() = snapshot()
            }
            val tools = toolDispatcher(screen)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            val first = e.run(tap(), Origin.Model(1))
            assertEquals(!instant, first is ActionOutcome.Ran)
            assertTrue(e.run(tap(), Origin.Model(2)) is ActionOutcome.Refused)
            assertEquals(if (instant) 0 else 1, base.dispatches)
        }
    }

    @Test fun actualBatchStopsAtFirstPaymentWithoutAnyDispatch() = runTest {
        val screen = Merchant("极速支付")
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val guards = OperationGuards()
        val e = ActionExecutor(tools, guards, null, gate = {}, recorder = recorder, autonomous = true)
        val batch = ai.xianhuang.agent.core.agent.BatchRunner(tools, guards, e)
        val outcome = batch.run(listOf(
            ai.xianhuang.agent.core.agent.BatchStep("phone_tap", tap().argsJson, null),
            ai.xianhuang.agent.core.agent.BatchStep("phone_tap", tap().argsJson, null),
        ), "batch").content
        assertEquals(0, screen.dispatches)
        assertEquals("0", outcome["completed"].toString())
        assertEquals("false", outcome["ok"].toString())
    }

    @Test fun prepareProbeChangingCoordinateTargetToPaymentPreventsDispatch() = runTest {
        var peeks = 0
        var coordinateDispatches = 0
        val base = Merchant("确认餐具")
        val screen = object : ScreenPort by base {
            override suspend fun peek(): ScreenSnapshot {
                peeks++
                base.label = if (peeks == 1) "确认餐具" else "极速支付"
                kotlinx.coroutines.yield()
                return base.snapshot()
            }
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                coordinateDispatches++
                return ActionResult.Ok(changed = true)
            }
        }
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
        val out = e.run(Part.ToolCall("xy", "phone_tap", """{"x":500,"y":900}"""), Origin.Model(1))
        assertTrue("must exercise a later read", peeks >= 2)
        assertEquals(0, coordinateDispatches)
        assertTrue(out.execution().content.toString(), out.execution().content.toString().contains("payment_auth_required"))
    }

    @Test fun prepareProbeChangingFocusedEnterTargetToPaymentPreventsKeyDispatch() = runTest {
        var peeks = 0
        var keyDispatches = 0
        val focusedTargets = mutableListOf<String>()
        val screen = object : ScreenPort by FakeScreen() {
            private fun shown(payment: Boolean) = ScreenSnapshot("s1", "merchant", listOf(
                UiElement("@e1", "button", if (payment) "极速支付" else "发送", 500, 900, listOf(0, 800, 999, 999), null,
                    clickable = true, editable = false, scrollable = false, focused = true),
            ), 1000, 1000)
            override suspend fun snapshot() = shown(false)
            override suspend fun peek(): ScreenSnapshot {
                peeks++
                kotlinx.coroutines.yield()
                return shown(peeks > 1).also { s ->
                    focusedTargets += (ai.xianhuang.agent.core.uistate.keyTarget(s) as ai.xianhuang.agent.core.uistate.KeyTarget.Element).element.name
                }
            }
            override suspend fun pressKey(keyCode: Int): ActionResult {
                keyDispatches++
                return ActionResult.Ok(changed = true)
            }
        }
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
        val out = e.run(Part.ToolCall("enter", "phone_press_key", """{"key":"KEYCODE_ENTER"}"""), Origin.Model(1))
        assertTrue("must exercise a later read with focused express payment", peeks >= 2)
        assertEquals("发送", focusedTargets.first())
        assertEquals("极速支付", focusedTargets.last())
        assertEquals(0, keyDispatches)
        assertTrue(out.execution().content.toString(), out.execution().content.toString().contains("payment_auth_required"))
    }

    @Test fun actualPhoneRunCompositePropagatesPaymentRefusalWithoutDispatch() = runTest {
        val screen = Merchant("极速支付")
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
        val out = e.run(Part.ToolCall("script", "phone_run", """{"commands":[{"op":"tap","targetText":"极速支付"},{"op":"tap","targetText":"极速支付"}]}"""), Origin.Model(1))
        assertEquals(0, screen.dispatches)
        val content = out.execution().content.toString()
        assertTrue(content, content.contains("payment_auth_required") || content.contains("ask_first_unconfirmed"))
        assertTrue(content, content.contains("false"))
    }

    @Test fun comparisonAndCutleryAloneAreNotPayment() = runTest {
        for (label in listOf("查看订单", "确认餐具", "比较价格")) {
            val screen = Merchant(label)
            val tools = toolDispatcher(screen)
            tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
            val e = ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true)
            assertTrue(label, e.run(tap(), Origin.Model(1)) is ActionOutcome.Ran)
            assertEquals(label, 1, screen.dispatches)
        }
    }
}
