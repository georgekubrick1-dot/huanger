package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面编辑第二轮复验(13r_c2b、s23_c2a):用户在提问卡上选了「先停下，我自己看看桌面」「我自己来拖」,模型照着收尾,
 * 却被闲晃自己的两道关卡推回去接着动手——end_not_done 被「这一步可以交给用户」退回,收尾的话被「目标没办完」退回。
 * 这里管第一道:用户刚答完卡、模型没再做别的就 end_not_done,是它读了回答后的决定,不再提醒转交;
 * 答完又去做了别的再放弃,照旧提醒一次。第二道见 GoalTrackerTest.droppedByUserIsNotPushedBack。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StopAfterCardAnswerTest {
    private class Scripted(vararg script: ModelReply) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
        val script = script.toMutableList()
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = script.removeAt(0)
    }

    private var seq = 0
    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c${++seq}", name, args)), StopReason.ToolUse, null)
    private val launch = call("phone_launch_app", """{"package":"com.x"}""")
    private val ask = call("ask_user", """{"prompt":"步数到上限了，还要继续吗？","options":["继续，挪到第 3 页","先停下，我自己看看桌面"]}""")
    private fun end(m: String) = call("end_not_done", """{"message":"$m"}""")

    private suspend fun TestScope.run(answer: String, vararg after: ModelReply): Pair<TaskState, List<RunEvent.State>> {
        val model = Scripted(launch, ask, *after)
        val events = mutableListOf<RunEvent>()
        val inbox = RunInbox()
        val loop = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
        val running = async { loop.run(RunSpec(RunId("stop-after-card"), "把笔记挪到第 3 页", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer(answer, loop.activeAsk!!.askId)))
        val end = running.await()
        assertTrue("script left: ${model.script.size}", model.script.isEmpty())
        return end to events.filterIsInstance<RunEvent.State>()
    }

    @Test fun endingRightAfterTheUsersAnswerIsNotNudgedToHandOver() = runTest {
        val (end, states) = run("先停下，我自己看看桌面", end("按你的意思先停在这里"))
        assertEquals(TaskState.Failed("按你的意思先停在这里", FailKind.GaveUp), end)
        assertTrue(states.none { it.name == "handoff_nudged" })
    }

    @Test fun givingUpAfterDoingSomethingElseIsStillNudgedOnce() = runTest {
        val (end, states) = run("继续，挪到第 3 页", call("phone_list_apps", "{}"), end("拖不过去"), end("还是拖不过去"))
        assertEquals(TaskState.Failed("还是拖不过去", FailKind.GaveUp), end)
        assertEquals(1, states.count { it.name == "handoff_nudged" })
    }
}
