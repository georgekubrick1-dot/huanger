package ai.xianhuang.agent.task

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch

class BoundedCleanupTest {
    @Test fun finishedStepReturnsItsResult() = runBlocking {
        assertEquals(3, BoundedCleanup.step("ok", Dispatchers.Default, timeoutMs = 1_000) { 1 + 2 })
    }

    @Test fun failingStepDoesNotStopTheNextOnes() = runBlocking {
        val r: Int? = BoundedCleanup.step("boom", Dispatchers.Default, timeoutMs = 1_000) { error("broken") }
        assertNull(r)
        assertEquals("next", BoundedCleanup.step("next", Dispatchers.Default, timeoutMs = 1_000) { "next" })
    }

    /** 内置助手的调用不返回(阻塞的 binder):超时就跳过,记下是哪一步。 */
    @Test fun blockedStepIsSkippedAfterTimeout() = runBlocking {
        val gate = CountDownLatch(1)
        val skipped = mutableListOf<String>()
        val r = BoundedCleanup.step("apps_after_task", Dispatchers.IO, timeoutMs = 200, onTimeout = { skipped += it }) {
            gate.await()
            "never"
        }
        assertNull(r)
        assertEquals(listOf("apps_after_task"), skipped)
        gate.countDown()
    }

    /** 挂起不返回的一步也一样跳过。 */
    @Test fun suspendedStepIsSkippedAfterTimeout() = runBlocking {
        var skipped = false
        val r: Unit? = BoundedCleanup.step("page_loan", Dispatchers.Default, timeoutMs = 200, onTimeout = { skipped = true }) { awaitCancellation() }
        assertNull(r)
        assertTrue(skipped)
    }

    /**
     * 收尾某一步卡住时整个收尾照样走完,走到「交回名额」:模拟 TaskRun 的收尾顺序,
     * 最后的放名额(onEnded)照常执行,队里排着的任务被放出来。
     */
    @Test fun hungCleanupStillReleasesTheQueue() = runBlocking {
        val center = TaskCenter<String>({ ParallelLimit(1, null) }, { it.substringBefore('/') }, { it }) { c, g -> "$c/$g" }
        val first = (center.tryStart("a", "一") as StartResult.Started).run
        val second = (center.tryStart("b", "二") as StartResult.Queued).run
        val attention = CompletableDeferred<Unit>()
        val never = CountDownLatch(1)
        // 收尾:第一步卡死,后面照做
        BoundedCleanup.step("apps_after_task", Dispatchers.IO, timeoutMs = 100) { never.await() }
        BoundedCleanup.step("record_close", Dispatchers.IO, timeoutMs = 100) { Unit }
        attention.complete(Unit)
        val started = center.onEnded(first)
        assertEquals(listOf(second), started)
        assertTrue(attention.isCompleted)
        never.countDown()
    }
}

class StopPolicyTest {
    private val ask = ai.xianhuang.agent.core.agent.TaskState.WaitingInput("要哪家？", listOf("A", "B"))
    private val running = ai.xianhuang.agent.core.agent.TaskState.Running(3, "读屏")

    /** 等你回答时按了停止:横幅撤掉,之后循环迟到的「等你回答」不再发出来。 */
    @Test fun stoppedRunDoesNotRepublishAsk() {
        assertTrue(StopPolicy.mayPublish(ask, stopPressed = false))
        org.junit.Assert.assertFalse(StopPolicy.mayPublish(ask, stopPressed = true))
        assertTrue(StopPolicy.mayPublish(running, stopPressed = true))
    }

    @Test fun waitingStatesTurnIntoStopping() {
        assertTrue(StopPolicy.showStopping(ask))
        org.junit.Assert.assertFalse(StopPolicy.showStopping(running))
    }
}
