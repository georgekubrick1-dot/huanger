package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 D3(R2-08):纯聊天、问答不等目标说明就开工(原来每次都先等最多 4 秒);手机任务照旧在开局等它定好只读和工具表。
 * 发过请求以后目标说明才到的,工具表不改(C1:工具表一变,之后每次请求的缓存都失效),只读标记按它改(0.7.3.20,标记不进工具表)。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatStartTest {
    /** 目标说明写得慢(比开局等的 4 秒还慢)。 */
    private fun slowSpec(json: String, ms: Long = TaskSpecWriter.OPENING_TIMEOUT_MS + 1_000L) = object : ChatModel by FakeModel() {
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            kotlinx.coroutines.delay(ms)
            return answerReply(json)
        }
    }

    private class Sink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
        fun state(name: String) = events.filterIsInstance<RunEvent.State>().filter { it.name == name }.map { it.detail }
    }

    @Test fun smallTalkStartsWithoutWaitingForTheSpec() = runTest {
        val sink = Sink()
        var firstCallAt = -1L
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (firstCallAt < 0) firstCallAt = currentTime
                return answerReply("哈哈,今天心情不错就好")
            }
        }
        AgentLoop(main, toolDispatcher(FakeScreen()), "B", specJudge = slowSpec("""{"intent":"discuss","goal":"闲聊"}"""), sink = sink)
            .run("今天心情不错")
        assertTrue("first call at $firstCallAt", firstCallAt in 0 until TaskSpecWriter.OPENING_TIMEOUT_MS)
        assertEquals(listOf("deferred"), sink.state("task_spec"))
    }

    @Test fun phoneTasksStillWaitAndALateSpecKeepsTheTools() = runTest {
        val sink = Sink()
        val dispatcher = toolDispatcher(FakeScreen())
        val readOnly = mutableListOf<Boolean>()
        var calls = 0
        var firstCallAt = -1L
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (firstCallAt < 0) firstCallAt = currentTime
                readOnly += dispatcher.ctx.readOnlyTask
                return if (++calls == 1) {
                    kotlinx.coroutines.delay(2_000L)
                    ModelReply(listOf(ai.xianhuang.agent.core.model.Part.ToolCall("o1", "phone_observe", "{}")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null)
                } else answerReply("看到了")
            }
        }
        AgentLoop(main, dispatcher, "B", specJudge = slowSpec("""{"intent":"read","goal":"看看设置","skills":["phone-settings"]}"""),
            skills = ai.xianhuang.agent.core.knowledge.GuideCatalog.loadBundled(), sink = sink).run("打开设置把亮度调高")
        // 要办事的手机任务:开局照旧等满目标说明的时限
        assertTrue("first call at $firstCallAt", firstCallAt >= TaskSpecWriter.OPENING_TIMEOUT_MS)
        assertEquals(listOf("timeout"), sink.state("task_spec"))
        assertEquals(1, sink.state("task_spec_late").size)
        // 迟到的目标说明说是只读:下一步起按它算,另记一笔;工具表不改,计划卡片不补发
        assertEquals(listOf(false, true), readOnly)
        assertEquals(listOf("false->true"), sink.state("task_spec_late_readonly"))
        assertTrue(sink.events.none { it is RunEvent.Plan })
        val late = sink.events.indexOfFirst { it is RunEvent.State && it.name == "task_spec_late" }
        assertTrue(sink.events.drop(late).none { it is RunEvent.State && it.name == "tools_preloaded" })
    }

    @Test fun chatOnlyNeedsEveryOpeningSignalToBeQuiet() {
        assertTrue(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 0, 0, false, false, false))
        // 轻规则认出要读手机(「看看装了哪些 App」「在三星健康里查看」):照旧等,只读标记要按目标说明定
        assertFalse(AgentLoopOpening.chatOnly(IntentGate.Intent.Read, emptyList(), emptyList(), 0, 0, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(IntentGate.Intent.Act, emptyList(), emptyList(), 0, 0, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, listOf("phone"), emptyList(), 0, 0, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), listOf("phone_set_alarm"), 0, 0, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 1, 0, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 0, 1, false, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 0, 0, true, false, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 0, 0, false, true, false))
        assertFalse(AgentLoopOpening.chatOnly(null, emptyList(), emptyList(), 0, 0, false, false, true))
    }
}
