package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * run5 20261121-212718-b5nowt:目标说明写超时(task_spec timeout),没有步数预算,正常任务又没有固定步数上限,
 * 小米商城里兜了 115 步也没问用户要不要接着做。没有目标说明时按 mid 档给预算,用完照常续一份、再问用户。
 */
class FallbackBudgetTest {
    private fun sink(into: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { into += e } }

    @Test fun specFailureStillGetsAStepBudget() = runBlocking {
        val evs = mutableListOf<RunEvent>()
        // 写目标说明的模型报错:和超时一样写不出来
        val spec = FakeModel(IllegalStateException("spec down"), repeatLast = true)
        AgentLoop(FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的")), toolDispatcher(FakeScreen()), "B",
            maxSteps = AgentLoop.UNLIMITED_STEPS, specJudge = spec, sink = sink(evs)).run("帮我比比小米手环9哪家最便宜")
        assertEquals("mid", evs.filterIsInstance<RunEvent.State>().single { it.name == "budget_fallback" }.detail)
    }

    @Test fun fallbackBudgetWarnsThenRunsOutLikeMid() {
        val b = TierBudget(AgentLoop.FALLBACK_TIER, 0, writes = true)
        assertEquals(40, b.steps)
        assertEquals(TierBudget.Signal.Warn, (1..40).firstNotNullOf { b.check(it, 0) })
        assertEquals(TierBudget.Signal.Exceeded, (33..41).firstNotNullOf { b.check(it, 0) })
        // 续了一次之后再用完:动手任务问用户还要不要接着做(不会一直兜到 115 步)
        assertEquals("budget_extended_write", TierBudget.noticeKey(TierBudget.Signal.Exceeded, IntentGate.Intent.Act, 1))
        assertEquals("budget_exceeded", TierBudget.noticeKey(TierBudget.Signal.Exceeded, IntentGate.Intent.Act, 2))
    }

    @Test fun noSpecWriterGetsNoFallback() = runBlocking {
        val evs = mutableListOf<RunEvent>()
        AgentLoop(FakeModel(ai.xianhuang.agent.core.testing.answerReply("好的")), toolDispatcher(FakeScreen()), "B",
            maxSteps = AgentLoop.UNLIMITED_STEPS, sink = sink(evs)).run("你好")
        assertFalse(evs.any { it is RunEvent.State && it.name == "budget_fallback" })
    }
}
