package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.tool.HandBackOutcome
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 付款验证(输密码、验指纹,0.7.2.0 用户 11-21):不把任务拉到主屏,副屏小窗放到最大、触控权交给用户;
 * 用户点「完成」或副屏上出了付款成功页就收回、小窗恢复原来大小,接着往下做。没有副屏画面、前台模式时退回挪到主屏。
 */
class TakeoverPayOnPipTest {
    private val port = TakeoverControllerTest.FakePort()
    private lateinit var takeover: Takeover

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        takeover = Takeover(port, backgroundScope) { testScheduler.currentTime }
        body()
    }

    private val payment = TaskState.WaitingTakeover("payment", "请输入支付密码", item = "农家小炒肉套餐", amount = "¥32.5")

    @Test fun passwordPageIsHandedOnTheMaximizedSecondScreenWithoutMovingToMain() = test {
        port.pipOk = true
        takeover.onState(payment)
        assertTrue(takeover.handPaymentOnPip())
        assertTrue(port.pipFull)
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
        assertTrue(takeover.handedOnPip.value)
        assertFalse("not moved to the main screen", port.log.any { it.startsWith("toMain") })
        // 用户点「完成」:收回、小窗恢复,接着做
        assertTrue(takeover.handBack())
        assertFalse(port.pipFull)
        assertEquals(listOf("pip:full", "pip:restore", "resume:complete"), port.log)
        assertFalse(takeover.handedOnPip.value)
    }

    @Test fun paymentResultPageTakesControlBackAutomatically() = test {
        port.pipOk = true
        takeover.onState(payment)
        takeover.handPaymentOnPip()
        port.screen = AgentScreenText("com.sankuai.meituan", "com.sankuai.meituan", listOf("支付成功", "¥32.5"))
        advanceTimeBy(Takeover.PAY_WATCH_INTERVAL_MS * (Takeover.PAY_SEEN_READS + 1) + 10)
        assertEquals(1, port.paid.size)
        assertFalse(port.pipFull)
        assertEquals(HandBackOutcome.complete, port.results.single().outcome)
        assertTrue(port.log.none { it.startsWith("toMain") })
    }

    @Test fun cancelOnThePipSkipsAndRestores() = test {
        port.pipOk = true
        takeover.onState(payment)
        takeover.handPaymentOnPip()
        assertTrue(takeover.skip())
        assertFalse(port.pipFull)
        assertEquals(HandBackOutcome.skipped, port.results.single().outcome)
    }

    @Test fun noSecondScreenFallsBackToTheExistingHandover() = test {
        port.pipOk = false
        takeover.onState(payment)
        assertFalse(takeover.handPaymentOnPip())
        assertEquals(Takeover.Stage.Waiting, takeover.stage.value)
        // 用户点「我来处理」:照旧挪到主屏
        assertTrue(takeover.handOver())
        assertTrue(port.log.contains("toMain:1"))
    }

    @Test fun foregroundModeAndOtherReasonsAreNotPutOnThePip() = test {
        port.pipOk = true
        port.onMain = true
        takeover.onState(payment)
        assertFalse(takeover.handPaymentOnPip())
        takeover.cancel()
        port.onMain = false
        takeover.onState(TaskState.WaitingTakeover("captcha", "请拖动滑块"))
        assertFalse(takeover.handPaymentOnPip())
        assertFalse(port.pipFull)
    }
}
