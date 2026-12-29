package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用户自己拒绝了(询问卡点「这次不用」→ phone_declined)、模型照实 end_not_done 收尾:是用户的决定,
 * 不记成失败,界面就不弹「这一轮没做完,接下来怎么办?」恢复卡(0.7.2.7 r4 R4-7651-declined)。真正做不成的照旧算失败。
 */
class UserDeclinedSettleTest {
    private var seq = 0
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)
    private val giveUp = """{"message":"这件事要用手机操作，你随时可以开通。"}"""

    private suspend fun run(launch: ActionResult, vararg replies: ModelReply): Pair<TaskState, List<RunEvent.State>> {
        val events = mutableListOf<RunEvent.State>()
        val screen = FakeScreen().apply { result = launch }
        val loop = AgentLoop(FakeModel(*replies), toolDispatcher(screen), "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { if (e is RunEvent.State) events += e } })
        return loop.run("看看明天的闹钟") to events
    }

    @Test fun phoneDeclinedThenEndNotDoneIsNotAFailure() = runTest {
        val (end, events) = run(ActionResult.Failed("phone_declined"),
            call("phone_launch_app", """{"package":"com.android.deskclock"}"""), call("end_not_done", giveUp))
        val s = end as? TaskState.Succeeded ?: throw AssertionError("not succeeded: $end")
        assertEquals("这件事要用手机操作，你随时可以开通。", s.answer)
        assertTrue(!s.doubtful)
        assertTrue(events.any { it.name == "user_declined_settled" })
        // P1:按语境算办完,但记下停法,不弹恢复卡、不学
        assertEquals(StopKind.UserDropped, s.stop)
        assertTrue(!LearnGate.learnable(s))
        assertTrue(!LearnGate.done(s, RunOutcome.Done))
    }

    @Test fun realFailureStillFails() = runTest {
        val (end, events) = run(ActionResult.Failed("phone_unavailable"),
            call("phone_launch_app", """{"package":"com.android.deskclock"}"""), call("end_not_done", giveUp))
        assertTrue("$end", end is TaskState.Failed && end.kind == FailKind.GaveUp && end.stop == null)
        assertTrue(events.none { it.name == "user_declined_settled" })
    }

    @Test fun declinedCodesCoverUserRefusalsOnly() {
        val codes = AgentLoop.USER_DECLINED_CODES
        assertTrue("phone_declined" in codes && "confirmation_declined" in codes)
        assertTrue("phone_unavailable" !in codes && "ask_first_unconfirmed" !in codes && "ask_first_expired" !in codes)
    }
}
