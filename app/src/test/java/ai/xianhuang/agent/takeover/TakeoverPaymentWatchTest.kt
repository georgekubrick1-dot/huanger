package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.action.PaymentResult
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.tool.HandBackOutcome
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 付款交给用户后,只读地看 Agent 屏:看到付款成功、金额对上就按「用户已交回」自动交还。 */
class TakeoverPaymentWatchTest {
    private val port = TakeoverControllerTest.FakePort()
    private val pay = TaskState.WaitingTakeover("payment", "请在支付宝里完成付款", "红米 13C 4+128G", "¥418.00", "上海市…")
    private val alipaySuccess = AgentScreenText(
        "com.eg.android.AlipayGphone", "com.wuba.zhuanzhuan",
        listOf("支付成功", "¥", "418.00", "转转", "完成"),
    )

    private fun TestScope.takeover() = Takeover(port, backgroundScope) { testScheduler.currentTime }
    private fun TestScope.tick(n: Int = 1) {
        testScheduler.advanceTimeBy(Takeover.PAY_WATCH_INTERVAL_MS * n)
        testScheduler.runCurrent()
    }

    @Test
    fun successResumesAutomatically() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = AgentScreenText("com.eg.android.AlipayGphone", "com.wuba.zhuanzhuan", listOf("请验证指纹", "¥418.00"))
        tick(3)
        assertTrue(port.results.isEmpty())
        port.screen = alipaySuccess
        tick(1)
        // 看到一次不算:页面过渡里的一闪不交还
        assertTrue(port.results.isEmpty())
        tick(1)
        val back = port.results.single()
        assertEquals(HandBackOutcome.complete, back.outcome)
        assertEquals("¥418.00", back.paidAmount)
        assertEquals("支付成功", back.paidPhrase)
        assertEquals(listOf("¥418.00"), port.paid)
        assertEquals(Takeover.Stage.None, t.stage.value)
        // 只读:没挪任务、没改声音
        assertEquals(listOf("resume:complete"), port.log)
        // 交还后不再读屏
        val reads = port.reads
        tick(5)
        assertEquals(reads, port.reads)
    }

    @Test
    fun failurePageKeepsWaiting() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = AgentScreenText("com.eg.android.AlipayGphone", null, listOf("支付失败", "余额不足", "¥418.00"))
        tick(10)
        assertTrue(port.results.isEmpty())
        assertTrue(t.lastPaymentVerdict is PaymentResult.Verdict.Failed)
        assertEquals(Takeover.Stage.Waiting, t.stage.value)
        // 卡片照旧:用户仍可「跳过」「我来处理」
        assertTrue(t.skip())
        assertEquals(HandBackOutcome.skipped, port.results.single().outcome)
    }

    @Test
    fun onlyPaymentReason() = runTest {
        val t = takeover()
        t.onState(TaskState.WaitingTakeover("login", "请登录", amount = "¥418.00"))
        port.screen = alipaySuccess
        tick(10)
        assertTrue(port.results.isEmpty())
        assertEquals(0, port.reads)
    }

    @Test
    fun notAfterUserTookOver() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        // 挪之前只当场核对过一次(没看到付款成功才挪)
        val before = port.reads
        port.screen = alipaySuccess
        tick(10)
        // 进了接管页的照旧由用户点「处理好了」交还,不再自动看
        assertTrue(port.results.isEmpty())
        assertEquals(before, port.reads)
        assertEquals(Takeover.Stage.HandedOver, t.stage.value)
    }

    @Test
    fun waitsWhileUserIsTouching() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = alipaySuccess
        port.busy = true
        tick(6)
        assertTrue(port.results.isEmpty())
        port.busy = false
        tick(1)
        assertEquals("¥418.00", port.results.single().paidAmount)
    }

    @Test
    fun amountMismatchKeepsWaiting() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = alipaySuccess.copy(texts = listOf("支付成功", "¥", "18.00"))
        tick(10)
        assertTrue(port.results.isEmpty())
        assertEquals(PaymentResult.Verdict.Unknown("amount_mismatch"), t.lastPaymentVerdict)
    }

    @Test
    fun alreadyPaidOnAgentScreenIsNotMovedToMain() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = alipaySuccess
        // 用户点「我来处理」时副屏已经是付款成功页:不挪到主屏、不再请用户处理,按付款完成交还
        assertTrue(!t.handOver())
        assertTrue(port.log.none { it.startsWith("toMain") })
        assertEquals("¥418.00", port.results.single().paidAmount)
        assertEquals(listOf("¥418.00"), port.paid)
        assertEquals(Takeover.Stage.None, t.stage.value)
    }

    @Test
    fun alreadyPaidBeforeTheCardIsShown() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = alipaySuccess
        assertTrue(t.settleIfAlreadyPaid(pay))
        assertEquals("¥418.00", port.results.single().paidAmount)
        // 其他原因、没付成功都照常等用户
        val t2 = takeover()
        val login = TaskState.WaitingTakeover("login", "请登录")
        t2.onState(login)
        assertTrue(!t2.settleIfAlreadyPaid(login))
    }

    @Test
    fun movesTheCashierTaskOnTop() = runTest {
        // 商家 App(任务 1)上面开着支付宝收银台(任务 2,独立任务):挪的是最上面显示收银台的那个,不是商家的旧任务
        port.displays[2] = TakeoverControllerTest.AGENT
        port.packages[2] = "com.eg.android.AlipayGphone"
        port.screen = AgentScreenText("com.eg.android.AlipayGphone", "a.app", listOf("确认付款", "¥418.00"))
        port.main = AgentScreenText("com.eg.android.AlipayGphone", "a.app", listOf("请输入支付密码", "¥418.00"))
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        assertTrue("toMain:2" in port.log)
        assertTrue("toMain:1" !in port.log)
        assertEquals(null, t.problem.value)
        assertEquals(null, t.movedPage.value)
        assertTrue(port.notes.isEmpty())
    }

    @Test
    fun wrongPageAfterMoveIsReported() = runTest {
        port.screen = AgentScreenText("a.app", "a.app", listOf("确认订单", "¥418.00", "提交订单"))
        port.main = AgentScreenText("a.app", "a.app", listOf("确认订单", "红米 13C", "¥418.00", "提交订单"))
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        // 主屏上不是收银台:记下来,卡片如实说现在在哪一页
        assertEquals(Takeover.Problem.NotPaymentPage, t.problem.value)
        assertEquals("确认订单", t.movedPage.value)
        assertEquals(1, port.notes.size)
        // 交还后清掉
        assertTrue(t.handBack())
        assertEquals(null, t.movedPage.value)
    }
}
