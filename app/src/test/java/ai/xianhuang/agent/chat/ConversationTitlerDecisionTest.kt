package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/** 话题是否换了(topic_shift)接决策模型的三档。 */
class ConversationTitlerDecisionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val events = CopyOnWriteArrayList<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun decider(model: FakeDecisionModel, mode: DecisionMode) = Decider(model, DecisionPolicy.of(mode), sink)
    private fun decisions() = events.filterIsInstance<RunEvent.Decision>()

    private class Reply(private val reply: String) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8_000, reasoning = false)
        var calls = 0
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            return ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
        }
    }

    private val goal = "帮我在大众点评订今晚6点4个人的位子"

    private fun storeWithTopic(): Pair<ConversationStore, String> {
        val s = ConversationStore(tmp.newFolder("c"))
        val id = s.newConversation()
        s.setTitle(id, "订餐厅")
        s.append(id, Turn("帮我订今晚的餐厅", "好的", "succeeded"))
        return s to id
    }

    @Test fun topicOnAdoptsSameButNewStillNeedsTheLlmTitle() = runBlocking {
        val (s, id) = storeWithTopic()
        val llm = Reply("NEW: 秋天的诗")
        val same = FakeDecisionModel().answer(ConversationTitler.TOPIC_QUESTION, choice("same", 0.9, "new" to 0.05))
        ConversationTitler.splitIfNewTopic(s, id, 1, "改成明天晚上七点吧", { listOf(llm) }, decider(same, DecisionMode.On))
        assertEquals(0, llm.calls)
        assertEquals(1, s.topics(id).size)
        // 有把握的 new 也要问大模型(标题要写字)
        val new = FakeDecisionModel().answer(ConversationTitler.TOPIC_QUESTION, choice("new", 0.95))
        ConversationTitler.splitIfNewTopic(s, id, 1, "写一首关于秋天的诗", { listOf(llm) }, decider(new, DecisionMode.On))
        assertEquals(1, llm.calls)
        assertEquals("秋天的诗", s.topics(id).last().title)
        assertEquals(listOf(true, false), decisions().map { it.adopted })
        assertEquals("new", decisions().last().llmChoice)
    }

    @Test fun topicOffIsUnchanged() = runBlocking {
        val (s, id) = storeWithTopic()
        val fake = FakeDecisionModel().answer(ConversationTitler.TOPIC_QUESTION, choice("same", 0.99))
        ConversationTitler.splitIfNewTopic(s, id, 1, "写一首关于秋天的诗", { listOf(Reply("NEW: 秋天的诗")) }, decider(fake, DecisionMode.Off))
        assertEquals("秋天的诗", s.topics(id).last().title)
        assertTrue(fake.calls.isEmpty())
        assertTrue(events.isEmpty())
    }
}
