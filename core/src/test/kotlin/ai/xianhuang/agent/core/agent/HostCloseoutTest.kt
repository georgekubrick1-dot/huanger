package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0732 修法 H3 续:app 的兜底(单步停滞、请模型次数上限)到了,不直接取消,先给一次只许写小结的收尾轮
 * (AgentLoop.requestCloseout)。原句:小结带出去;反例:收尾又调操作工具,按宿主给的结局结束。
 */
class HostCloseoutTest {
    private val failure = TaskState.Failed("到了上限", FailKind.StepLimit)

    /** 第 [at] 次请求时宿主要求收尾;之后按脚本回复。 */
    private class Model(private val at: Int, vararg script: ModelReply) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false, groundingVerified = true)
        private val script = script.toMutableList()
        val requests = mutableListOf<List<Message>>()
        val offered = mutableListOf<List<String>>()
        var loop: AgentLoop? = null
        var accepted: Boolean? = null
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            requests += messages; offered += tools.map { it.name }
            if (requests.size == at) accepted = loop!!.requestCloseout("no progress on the same step for 5 minutes", TaskState.Failed("到了上限", FailKind.StepLimit))
            return script.removeAt(0)
        }
    }

    private fun call(name: String, args: String) = ModelReply(listOf(Part.ToolCall("c$name$args".hashCode().toString(), name, args)), StopReason.ToolUse, null)

    @Test fun hostLimitGetsOneSummaryOnlyCloseout() = runTest {
        val summary = "改到第三个设置项时一直没反应,前两项已改好并在屏上确认;停在设置页。"
        val m = Model(1, call("wait", """{"seconds":0.2}"""), ai.xianhuang.agent.core.testing.answerReply(summary))
        val loop = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").also { m.loop = it }
        val r = loop.run("t")
        assertEquals(true, m.accepted)
        assertEquals(2, m.requests.size)
        val notice = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.single { "app's safety limit" in it }
        assertTrue(notice, "5 minutes" in notice)
        assertEquals(listOf("end_not_done"), m.offered.last())
        assertTrue("$r", r is TaskState.Succeeded && summary in r.answer)
    }

    @Test fun closeoutThatActsAgainEndsWithHostFailure() = runTest {
        val tap = call("phone_tap", """{"x":10,"y":10,"target":"确定"}""")
        val m = Model(1, call("wait", """{"seconds":0.2}"""), tap, tap, tap)
        val loop = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").also { m.loop = it }
        val r = loop.run("t")
        assertEquals(failure, r)
    }

    @Test fun notAcceptedWhenNotRunning() {
        val loop = AgentLoop(Model(99), toolDispatcher(FakeScreen()), "BASE")
        assertFalse(loop.requestCloseout("x", failure))
    }
}
