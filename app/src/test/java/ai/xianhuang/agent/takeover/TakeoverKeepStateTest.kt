package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.agent.TaskState
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2「我来操作」继承副屏状态:先原样挪同一个任务(不重新启动);挪不动才在主屏重新打开,并标出 [Takeover.Problem.Reopened]
 * 让卡片说「没能接着原页面，已重新打开」;交回时同一个任务原样挪回副屏。
 */
class TakeoverKeepStateTest {
    private class Port(
        private val reopenTo: Int,
        val inner: TakeoverControllerTest.FakePort = TakeoverControllerTest.FakePort(),
    ) : TakeoverPort by inner {
        val reopens = mutableListOf<String>()
        var refreshes = false
        override suspend fun refreshesOnMove(taskId: Int) = refreshes
        var moveToMainOk: Boolean
            get() = inner.moveToMainOk
            set(v) { inner.moveToMainOk = v }
        override suspend fun reopenOnMain(packageName: String): Int {
            reopens += packageName
            if (reopenTo >= 0) { inner.displays[reopenTo] = 0; inner.packages[reopenTo] = packageName }
            return reopenTo
        }
    }

    private val waiting = TaskState.WaitingTakeover("login", "请登录")
    private lateinit var takeover: Takeover

    private fun test(port: Port, body: suspend TestScope.() -> Unit) = runTest {
        takeover = Takeover(port, backgroundScope) { testScheduler.currentTime }
        body()
    }

    @Test
    fun movesTheSameTaskAndNeverReopensWhenTheMoveWorks() {
        val port = Port(reopenTo = 5)
        test(port) {
            takeover.onState(waiting)
            assertTrue(takeover.handOver())
            assertEquals(listOf("toMain:1", "unmute:a.app"), port.inner.log)
            assertTrue(port.reopens.isEmpty())
            assertNull(takeover.problem.value)
            // 交回:同一个任务挪回副屏
            assertTrue(takeover.handBack())
            assertEquals(TakeoverControllerTest.AGENT, port.inner.displays[1])
            assertTrue("back:1" in port.inner.log)
        }
    }

    @Test
    fun reopensOnMainOnlyAfterTheMoveFailsAndSaysSo() {
        val port = Port(reopenTo = 5).apply { moveToMainOk = false }
        test(port) {
            takeover.onState(waiting)
            assertTrue(takeover.handOver())
            assertEquals(listOf("a.app"), port.reopens)
            assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
            assertEquals(Takeover.Problem.Reopened, takeover.problem.value)
            assertTrue(port.inner.notes.any { "reopened a.app" in it })
            // 交回时挪的是重新打开的那个任务
            assertTrue(takeover.handBack())
            assertTrue("back:5" in port.inner.log)
            assertNull(takeover.problem.value)
        }
    }

    @Test
    fun staysWaitingWhenNeitherMoveNorReopenWorks() {
        val port = Port(reopenTo = -1).apply { moveToMainOk = false }
        test(port) {
            takeover.onState(waiting)
            assertFalse(takeover.handOver())
            assertEquals(Takeover.Stage.Waiting, takeover.stage.value)
            assertEquals(Takeover.Problem.MoveToMainFailed, takeover.problem.value)
        }
    }

    @Test
    fun paymentIsNeverReopened() {
        val port = Port(reopenTo = 5).apply { moveToMainOk = false }
        test(port) {
            takeover.onState(TaskState.WaitingTakeover(Takeover.PAYMENT, "请付款"))
            assertFalse(takeover.handOver())
            assertTrue(port.reopens.isEmpty())
            assertEquals(Takeover.Problem.MoveToMainFailed, takeover.problem.value)
        }
    }

    @Test
    fun saysThePageRefreshesAndHandsBackThePageTheUserStoppedOn() {
        val port = Port(reopenTo = 5).apply { refreshes = true }
        port.inner.main = AgentScreenText("a.app", "a.app", listOf("搜索  结果", "搜索 结果", "x", "第二条"))
        test(port) {
            takeover.onState(waiting)
            assertTrue(takeover.handOver())
            // 同一个任务原样挪过去,不重开;卡片如实说会刷新页面
            assertTrue(port.reopens.isEmpty())
            assertEquals(Takeover.Problem.PageRefreshes, takeover.problem.value)
            assertTrue(port.inner.notes.any { "relaunches on display change" in it })
            assertTrue(takeover.handBack())
            val back = port.inner.results.single()
            assertTrue(back.pageRefreshed)
            assertEquals(listOf("搜索 结果", "第二条"), back.pageBefore)
            assertNull(takeover.problem.value)
        }
    }

    @Test
    fun warnsThatThePageRefreshesBeforeTheUserTakesOver() {
        val port = Port(reopenTo = 5).apply { refreshes = true }
        test(port) {
            takeover.onState(waiting)
            testScheduler.runCurrent()
            // 还没点「我来操作」:卡片和通知已经能说「换屏会刷新页面」,也没挪任何东西
            assertTrue(takeover.pageRefreshes.value)
            assertNull(takeover.problem.value)
            assertFalse(port.inner.log.any { it.startsWith("toMain") })
            // 挪过去后仍是 true,problem 是 PageRefreshes
            assertTrue(takeover.handOver())
            assertTrue(takeover.pageRefreshes.value)
            assertEquals(Takeover.Problem.PageRefreshes, takeover.problem.value)
            // 交回后清掉
            assertTrue(takeover.handBack())
            assertFalse(takeover.pageRefreshes.value)
        }
    }

    @Test
    fun noEarlyWarningWhenTheAppHandlesColorModeOrIsGone() {
        val port = Port(reopenTo = 5)
        test(port) {
            takeover.onState(waiting)
            testScheduler.runCurrent()
            assertFalse(takeover.pageRefreshes.value)
        }
        val gone = Port(reopenTo = 5).apply { refreshes = true; inner.displays.clear() }
        test(gone) {
            takeover.onState(waiting)
            testScheduler.runCurrent()
            assertFalse(takeover.pageRefreshes.value)
        }
    }

    @Test
    fun cancellingOrLeavingTheWaitClearsTheWarning() {
        val port = Port(reopenTo = 5).apply { refreshes = true }
        test(port) {
            takeover.onState(waiting)
            testScheduler.runCurrent()
            assertTrue(takeover.pageRefreshes.value)
            takeover.cancel()
            assertFalse(takeover.pageRefreshes.value)
            takeover.onState(TaskState.WaitingTakeover("login", "再登录一次"))
            testScheduler.runCurrent()
            assertTrue(takeover.pageRefreshes.value)
            takeover.onState(TaskState.Running(1, "note"))
            assertFalse(takeover.pageRefreshes.value)
        }
    }

    @Test
    fun skippingAPageThatRefreshesDoesNotClaimAPage() {
        val port = Port(reopenTo = 5).apply { refreshes = true }
        test(port) {
            takeover.onState(waiting)
            assertTrue(takeover.handOver())
            assertTrue(takeover.skip())
            assertFalse(port.inner.results.single().pageRefreshed)
        }
    }

    @Test
    fun noRefreshNoticeWhenTheAppHandlesColorMode() {
        val port = Port(reopenTo = 5)
        test(port) {
            takeover.onState(waiting)
            assertTrue(takeover.handOver())
            assertNull(takeover.problem.value)
            assertTrue(takeover.handBack())
            assertFalse(port.inner.results.single().pageRefreshed)
        }
    }
}
