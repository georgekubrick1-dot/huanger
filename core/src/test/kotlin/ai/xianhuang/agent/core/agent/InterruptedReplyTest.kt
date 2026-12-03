package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunInput
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.InterruptibleStream
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.testing.fakeModel
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 插话撤掉正在流式输出的请求时,用户已经看到的那段字记进历史,接在插话前面;
 * 回复刚好先说完、插话随后才到时,说完的那段挂到插话上方(界面不丢)。
 */
class InterruptedReplyTest {
    private fun spec() = RunSpec(RunId("r1"), "查今天的天气", "thread-1")
    private val steerText = "改成查明天"

    private class Events : RunSink {
        val interrupted = mutableListOf<String>()
        override fun event(e: RunEvent) {
            if (e is RunEvent.State && e.name == "reply_interrupted") interrupted += e.detail
        }
    }

    /** 跑一次:第一次请求流出 [chunks] 后停住,插一句话,模型随后回答。返回第二次请求看到的消息。 */
    private suspend fun kotlinx.coroutines.test.TestScope.steerDuring(
        chunks: List<String>, events: Events = Events(), streamReplies: Boolean = true,
    ): List<Message> {
        val inner = fakeModel("main") { answer("明天多云。") }
        val model = InterruptibleStream(inner, chunks)
        val inbox = RunInbox()
        val running = async {
            AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = streamReplies, sink = events).run(spec(), inbox)
        }
        model.entered.await()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Steer("m1", steerText)))
        val end = running.await()
        assertTrue(model.cancelled)
        assertTrue(end is TaskState.Succeeded)
        assertEquals(1, inner.requests.size)
        return inner.requests[0].messages
    }

    private fun List<Message>.huangerTexts() =
        filter { it.role == Role.Assistant && it.author == Author.Huanger }.map { m -> m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text } }

    @Test fun keepsTheTextTheUserSawRightBeforeTheSteer() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("好的,我先", "好的,我先查今天的天气 "), events)
        val kept = messages.indexOfLast { it.role == Role.Assistant }
        assertEquals(listOf("好的,我先查今天的天气"), messages.huangerTexts())
        assertEquals(listOf(Part.Text("好的,我先查今天的天气")), messages[kept].parts)
        val next = messages[kept + 1]
        assertEquals(Author.User, next.author)
        assertEquals("${AgentLoop.STEER_MARKER}\n$steerText", (next.parts.first() as Part.Text).text)
        assertEquals(listOf("好的,我先查今天的天气"), events.interrupted)
    }

    @Test fun nothingIsKeptWhenNoTextWasShown() = runTest {
        val events = Events()
        val messages = steerDuring(emptyList(), events)
        assertTrue(messages.huangerTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun textClearedByARetryIsNotKept() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("先看一下", ""), events)
        assertTrue(messages.huangerTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun nothingIsKeptWhenRepliesAreNotStreamedToTheScreen() = runTest {
        val events = Events()
        val messages = steerDuring(listOf("好的,我先查今天的天气"), events, streamReplies = false)
        assertTrue(messages.huangerTexts().isEmpty())
        assertTrue(events.interrupted.isEmpty())
    }

    @Test fun aModelThatDoesNotStreamLeavesNothingBehind() = runTest {
        val entered = CompletableDeferred<Unit>()
        val requests = mutableListOf<List<Message>>()
        val model = object : ChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                requests += messages
                if (requests.size == 1) { entered.complete(Unit); awaitCancellation() }
                return answerReply("明天多云。")
            }
        }
        val inbox = RunInbox()
        val running = async { AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = true).run(spec(), inbox) }
        entered.await()
        inbox.send(RunInput.Steer("m1", steerText))
        running.await()
        assertTrue(requests[1].huangerTexts().isEmpty())
    }

    private class AllStates : RunSink {
        val states = mutableListOf<Pair<String, String>>()
        override fun event(e: RunEvent) { if (e is RunEvent.State) states += e.name to e.detail }
        fun detail(name: String) = states.filter { it.first == name }.map { it.second }
    }

    // 回复刚好先完整说完、插话随后才到:这一轮照常交出这个回答,插话留给下一轮,不挂到这一轮里
    @Test fun aReplyThatFinishedJustBeforeTheSteerIsHandedOverAndTheSteerWaits() = runTest {
        val full = "今天晴,最高 25 度,傍晚有风。"
        val inbox = RunInbox()
        val all = AllStates()
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                all.event(e)
                if (e is RunEvent.ModelReply && e.step == 1) runBlocking { inbox.send(RunInput.Steer("late", steerText)) }
            }
        }
        val model = FakeModel(answerReply(full), answerReply("明天多云。"))
        val end = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", streamReplies = true, sink = sink).run(spec(), inbox)
        assertEquals(full, (end as TaskState.Succeeded).answer)
        assertEquals(1, model.requests.size)
        assertTrue(all.detail("steer_received").isEmpty())
        assertEquals(listOf(steerText), inbox.nextTaskMessages().map { it.text })
    }
}
