package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.run.SteerSignal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class FinalDispatchBoundaryTest {
    @Test fun livePendingAfterWaitStopsRatherThanReusingEntryPermission() = runBlocking {
        val pending = MutableStateFlow(false)
        val boundary = FinalDispatchBoundary.capture(coroutineContext + SteerSignal(pending))
        withContext(boundary) {
            FinalDispatchBoundary.check()
            yield()
            pending.value = true
            assertEquals("skipped_for_new_message", stopped())
        }
    }

    @Test fun originalJobCancellationRemainsVisibleInsideNonCancellable() = runBlocking {
        val original = Job()
        val boundary = FinalDispatchBoundary.capture(coroutineContext + original)
        withContext(boundary + NonCancellable) {
            FinalDispatchBoundary.check()
            original.cancel()
            assertEquals("task_cancelled", stopped())
        }
    }

    @Test fun threadHopsAndNestedTasksRestoreTheirOwnLiveState() = runBlocking {
        val outerPending = MutableStateFlow(false)
        val innerPending = MutableStateFlow(true)
        val outer = FinalDispatchBoundary.capture(coroutineContext + SteerSignal(outerPending))
        // A separate context, not capture from inside outer: nested executor calls must retain their owner.
        val inner = FinalDispatchBoundary.capture(coroutineContext + SteerSignal(innerPending))
        withContext(outer + Dispatchers.Default) {
            FinalDispatchBoundary.check()
            withContext(inner + Dispatchers.IO) { assertEquals("skipped_for_new_message", stopped()) }
            FinalDispatchBoundary.check()
            outerPending.value = true
            withContext(Dispatchers.IO) { assertEquals("skipped_for_new_message", stopped()) }
        }
    }

    @Test fun executorInstallsLiveBoundaryAndRecordsStoppedDispatchWithoutReplay() = runBlocking {
        for (interrupt in listOf(false, true)) {
            val pending = MutableStateFlow(false)
            var sends = 0
            val screen = object : ai.xianhuang.agent.core.uistate.ScreenPort by ai.xianhuang.agent.core.tool.FakeScreen() {
                override suspend fun tapXY(x: Int, y: Int): ai.xianhuang.agent.core.uistate.ActionResult {
                    assertNotNull(FinalDispatchBoundary.current())
                    if (interrupt) pending.value = true
                    FinalDispatchBoundary.check()
                    sends++
                    return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
                }
            }
            val tools = ai.xianhuang.agent.core.assembly.toolDispatcher(screen)
            val executor = ActionExecutor(tools, ai.xianhuang.agent.core.guard.OperationGuards(), null,
                gate = {}, recorder = ActionRecorder(object : ai.xianhuang.agent.core.record.RunSink {
                    override fun event(e: ai.xianhuang.agent.core.record.RunEvent) = Unit
                }), autonomous = true)
            val outcome = withContext(SteerSignal(pending)) {
                executor.run(ai.xianhuang.agent.core.model.Part.ToolCall("tap", "phone_tap", "{\"x\":20,\"y\":30}"), Origin.Model(1))
            }
            assertEquals(if (interrupt) 0 else 1, sends)
            if (interrupt) {
                val content = outcome.execution().content.toString()
                assertTrue(content.contains("skipped_for_new_message"))
                assertTrue(content.contains("partial_or_unknown"))
                assertFalse(content.contains("\"executed\":false"))
            }
        }
    }

    private fun stopped(): String = try {
        FinalDispatchBoundary.check()
        fail("dispatch should stop")
        error("unreachable")
    } catch (e: DispatchStopped) { e.reason }
}
