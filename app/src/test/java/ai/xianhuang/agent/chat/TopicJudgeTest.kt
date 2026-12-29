package ai.xianhuang.agent.chat

import ai.xianhuang.agent.core.agent.TopicScope
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 0.7.2.3 话题三分类:接着当前、回到旧话题、全新话题;每一轮的归属记进 turn-topics。 */
class TopicJudgeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val sink = object : RunSink { override fun event(e: RunEvent) {} }

    private class Reply(private val reply: String, private val wait: Long = 0) : ChatModel {
        override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 8_000, reasoning = false)
        var calls = 0
        var lastInput = ""
        override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
            calls++
            lastInput = messages.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("") { it.text }
            if (wait > 0) delay(wait)
            return ModelReply(listOf(Part.Text(reply)), StopReason.EndTurn, null)
        }
    }

    /** 订餐厅(第 0 轮) → 查天气(第 1 轮,新话题)。 */
    private fun abStore(): Pair<ConversationStore, String> {
        val s = ConversationStore(tmp.newFolder("c"))
        val id = s.newConversation()
        s.setTitle(id, "订明晚海底捞")
        s.append(id, Turn("订明晚7点海底捞2人", "订好了,五角场店", "succeeded"))
        s.append(id, Turn("明天上海天气怎么样", "晴,12~20度", "succeeded"))
        s.addTopic(id, 1, "查明天天气")
        return s to id
    }

    @Test fun llmBackToEarlierTopicIsRecordedAndScopesPrior() = runBlocking {
        val (s, id) = abStore()
        val llm = Reply("BACK: 1")
        val v = ConversationTitler.judgeTopic(s, id, 2, "刚才那家几点关门", { listOf(llm) })
        assertEquals(TopicScope.Verdict.Back(0), v)
        assertTrue(llm.lastInput.contains("<topic number=\"1\">"))
        assertTrue(llm.lastInput.contains("订明晚7点海底捞2人"))
        assertEquals(mapOf(2 to 0), s.turnTopics(id))
        s.append(id, Turn("刚才那家几点关门", "晚上11点", "succeeded"))
        assertEquals(listOf(0, 1, 0), s.owners(id, 3))
        val prior = TopicScope.priorFor(s.turns(id).take(2), s.owners(id, 2), s.topics(id).map { TopicScope.Topic(it.start, it.title) }, v)
        assertEquals(listOf(true, false), prior.map { TopicScope.isNote(it) })
        assertEquals("订明晚7点海底捞2人", prior[1].userText)
        assertTrue(prior[0].outcome.contains("查明天天气"))
    }

    @Test fun followUpInsideReturnedTopicStaysThere() = runBlocking {
        val (s, id) = abStore()
        ConversationTitler.judgeTopic(s, id, 2, "刚才那家几点关门", { listOf(Reply("BACK: 1")) })
        s.append(id, Turn("刚才那家几点关门", "晚上11点", "succeeded"))
        // 接着问还是海底捞:当前话题是回到过的旧话题,交出去的只有它
        val v = ConversationTitler.judgeTopic(s, id, 3, "那改成8点能订上吗", { listOf(Reply("SAME")) })
        assertEquals(TopicScope.Verdict.Back(0), v)
        assertEquals(0, s.turnTopics(id)[3])
    }

    @Test fun newTopicAddsTopicAndKeepsNoPriorTurns() = runBlocking {
        val (s, id) = abStore()
        val v = ConversationTitler.judgeTopic(s, id, 2, "帮我查一下顺丰单号SF1402233到哪了", { listOf(Reply("NEW: 查顺丰快递")) })
        assertEquals(TopicScope.Verdict.New("查顺丰快递"), v)
        assertEquals(listOf(0, 1, 2), s.topics(id).map { it.start })
        val prior = TopicScope.priorFor(s.turns(id), s.owners(id, 2), s.topics(id).map { TopicScope.Topic(it.start, it.title) }, v)
        assertEquals(1, prior.size)
        assertTrue(TopicScope.isNote(prior.single()))
    }

    @Test fun unsureShortAndTimeoutAreSame() = runBlocking {
        val (s, id) = abStore()
        assertEquals(TopicScope.Verdict.Same, ConversationTitler.judgeTopic(s, id, 2, "好的", { listOf(Reply("BACK: 1")) }))
        assertEquals(TopicScope.Verdict.Same, ConversationTitler.judgeTopic(s, id, 2, "刚才那家几点关门", { listOf(Reply("BACK: 7")) }))
        assertEquals(TopicScope.Verdict.Same, ConversationTitler.judgeTopic(s, id, 2, "刚才那家几点关门", { listOf(Reply("BACK: 1", wait = 2_000)) }, timeoutMs = 100))
        assertTrue(s.turnTopics(id).isEmpty())
    }

    @Test fun decisionModelPicksEarlierTopicByOption() = runBlocking {
        val (s, id) = abStore()
        val fake = FakeDecisionModel().answer(ConversationTitler.TOPIC_QUESTION, choice("t1", 0.93, "same" to 0.04))
        val llm = Reply("SAME")
        val v = ConversationTitler.judgeTopic(s, id, 2, "刚才那家几点关门", { listOf(llm) }, Decider(fake, DecisionPolicy.of(DecisionMode.On), sink))
        assertEquals(TopicScope.Verdict.Back(0), v)
        assertEquals(0, llm.calls)
        val state = fake.calls.single().state.jsonObject
        assertEquals("查明天天气", state.getValue("current_topic").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals("订明晚海底捞", state.getValue("earlier_topics").jsonObject.getValue("t1").jsonObject.getValue("title").jsonPrimitive.content)
        assertEquals(listOf("t1", "same", "new", "unsure"), fake.calls.single().questions.getValue(ConversationTitler.TOPIC_QUESTION).let {
            (it as ai.xianhuang.agent.core.decision.DecisionQuestion.Choice).options.keys.toList()
        })
    }

    @Test fun deleteTopicRemovesReturnedTurnsOfItOnlyAndRemapsOwners() = runBlocking {
        val (s, id) = abStore()
        // A(0) B(1) A(2) C(3,新话题)
        s.append(id, Turn("刚才那家几点关门", "晚上11点", "succeeded"))
        s.setTurnTopic(id, 2, 0)
        s.append(id, Turn("讲个笑话", "……", "succeeded"))
        s.addTopic(id, 3, "讲笑话")
        assertEquals(listOf(0, 1, 0, 3), s.owners(id, 4))
        assertEquals(1, s.deleteTopic(id, 1))
        assertEquals(listOf("订明晚7点海底捞2人", "刚才那家几点关门", "讲个笑话"), s.turns(id).map { it.userText })
        assertEquals(listOf(0, 2), s.topics(id).map { it.start })
        assertEquals(listOf(0, 0, 2), s.owners(id, 3))
    }

    @Test fun historyShowsReturnedTopicByItsLatestTurn() {
        val s = ConversationStore(tmp.newFolder("h"))
        val id = s.newConversation()
        s.setTitle(id, "订海底捞")
        s.append(id, Turn("订海底捞", "好", "succeeded", at = 1_000, endedAt = 1_100))
        s.append(id, Turn("明天天气", "晴", "succeeded", at = 2_000, endedAt = 2_100))
        s.addTopic(id, 1, "查天气", at = 2_000)
        // 没回到过旧话题:不记,照旧按下一个话题开始的时间推
        assertTrue(s.topicActive(id).isEmpty())
        s.append(id, Turn("刚才那家几点关门", "11点", "succeeded", at = 3_000, endedAt = 3_200))
        s.setTurnTopic(id, 2, 0)
        assertEquals(mapOf(0 to 3_200L, 1 to 2_100L), s.topicActive(id))
        val summary = s.list().single { it.id == id }
        val rows = ai.xianhuang.agent.ui.topicRows(listOf(summary), s, emptySet(), null)
        assertEquals(3_200L, rows.single { it.start == 0 }.active)
        assertEquals(listOf(0, 1), rows.map { it.start })
    }

    @Test fun turnTopicsAreBackedUpWithTheConversation() {
        val (s, id) = abStore()
        s.setTurnTopic(id, 1, 0)
        val side = s.sidecars(id)
        assertTrue(side.containsKey("turn-topics"))
        val s2 = ConversationStore(tmp.newFolder("d"))
        s2.importSidecars(id, side)
        assertEquals(mapOf(1 to 0), s2.turnTopics(id))
    }
}
