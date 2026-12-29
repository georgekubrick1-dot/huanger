package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.tool.HandBackOutcome
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * XH4-001:付款交接的只读取证,以及付款交还后被支付 SDK 拉起的付款 App 不留在主屏(任务结束时随副屏关掉)。
 * 商家 App(任务 1,a.app)在副屏上用微信支付 SDK 拉起了微信(任务 2)。
 */
class TakeoverSecurePayTest {
    private val port = TakeoverControllerTest.FakePort().apply {
        displays[2] = TakeoverControllerTest.AGENT
        packages[2] = WECHAT
    }
    private val pay = TaskState.WaitingTakeover("payment", "请在微信里完成付款", "黄焖鸡米饭", "¥26.80", "公司前台")

    private fun TestScope.takeover() = Takeover(port, backgroundScope) { testScheduler.currentTime }

    @Test
    fun handOverAndHandBackAreProbedAndWechatClosesAtEnd() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        // 挪到主屏的是副屏最上面的微信支付任务
        assertEquals(0, port.displays[2])
        assertEquals(listOf("handover:$WECHAT:2"), port.probes)
        assertTrue(port.closing.isEmpty())
        assertTrue(t.handBack())
        // 交回:微信挪回副屏,记一笔取证,任务结束时随副屏关掉(不按默认挪到主屏后面留着)
        assertEquals(TakeoverControllerTest.AGENT, port.displays[2])
        assertEquals(listOf("handover:$WECHAT:2", "hand_back:$WECHAT:2"), port.probes)
        assertEquals(listOf(WECHAT), port.closing)
    }

    @Test
    fun finishedMyselfIsProbedToo() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        assertTrue(t.finishedMyself())
        assertEquals("finished_myself:$WECHAT:2", port.probes.last())
        assertEquals(listOf(WECHAT), port.closing)
    }

    @Test
    fun autoReturnClosesThePaymentApp() = runTest {
        val t = takeover()
        t.onState(pay)
        port.screen = AgentScreenText(WECHAT, "a.app", listOf("支付成功", "¥26.80", "完成"))
        testScheduler.advanceTimeBy(Takeover.PAY_WATCH_INTERVAL_MS * 3)
        testScheduler.runCurrent()
        assertEquals("¥26.80", port.results.single().paidAmount)
        // 没交到主屏过:取证记副屏最上面的任务
        assertEquals(listOf("auto_return:$WECHAT:2"), port.probes)
        assertEquals(listOf(WECHAT), port.closing)
    }

    @Test
    fun skippedPaymentAlsoClosesTheCashier() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.skip())
        assertEquals(HandBackOutcome.skipped, port.results.single().outcome)
        assertEquals(listOf("skipped:$WECHAT:2"), port.probes)
        assertEquals(listOf(WECHAT), port.closing)
    }

    @Test
    fun supersededPaymentIsProbed() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        assertTrue(t.supersede("这单我自己付"))
        assertEquals("superseded:$WECHAT:2", port.probes.last())
        assertEquals(listOf(WECHAT), port.closing)
    }

    @Test
    fun cancelIsProbedButNothingIsMoved() = runTest {
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        t.cancel()
        assertEquals("cancel:$WECHAT:2", port.probes.last())
        // 取消:App 留在用户眼前,不挪、不标关掉
        assertEquals(0, port.displays[2])
        assertTrue(port.closing.isEmpty())
    }

    @Test
    fun merchantCashierIsNotClosed() = runTest {
        // 商家 App 自己的收银台(没拉起付款 App):交回后照默认处理
        port.displays.remove(2)
        port.packages.remove(2)
        val t = takeover()
        t.onState(pay)
        assertTrue(t.handOver())
        assertTrue(t.handBack())
        assertEquals("hand_back:a.app:1", port.probes.last())
        assertTrue(port.closing.isEmpty())
    }

    @Test
    fun wechatOpenedByTheTaskItselfIsKept() = runTest {
        // 「在微信里给某人转账」:微信就是这次任务本来要开的 App,付完不关
        port.displays.remove(2)
        port.packages.remove(2)
        port.packages[1] = WECHAT
        port.targetPkg = WECHAT
        val t = takeover()
        t.onState(TaskState.WaitingTakeover("payment", "请在微信里确认转账", "转账给张三", "¥200.00", null))
        assertTrue(t.handOver())
        assertTrue(t.handBack())
        assertEquals("hand_back:$WECHAT:1", port.probes.last())
        assertTrue(port.closing.isEmpty())
    }

    @Test
    fun wechatOpenedByTheTaskIsKeptOnAutoReturnToo() = runTest {
        port.displays.remove(2)
        port.packages.remove(2)
        port.packages[1] = WECHAT
        port.targetPkg = WECHAT
        val t = takeover()
        t.onState(TaskState.WaitingTakeover("payment", "请在微信里确认转账", "转账给张三", "¥200.00", null))
        port.screen = AgentScreenText(WECHAT, WECHAT, listOf("支付成功", "¥200.00", "完成"))
        testScheduler.advanceTimeBy(Takeover.PAY_WATCH_INTERVAL_MS * 3)
        testScheduler.runCurrent()
        assertEquals(listOf("auto_return:$WECHAT:1"), port.probes)
        assertTrue(port.closing.isEmpty())
    }

    @Test
    fun otherTakeoversAreNotProbed() = runTest {
        val t = takeover()
        t.onState(TaskState.WaitingTakeover("login", "请登录"))
        assertTrue(t.handOver())
        assertTrue(t.handBack())
        assertTrue(port.probes.isEmpty())
        assertTrue(port.closing.isEmpty())
    }

    private companion object { const val WECHAT = "com.tencent.mm" }
}
