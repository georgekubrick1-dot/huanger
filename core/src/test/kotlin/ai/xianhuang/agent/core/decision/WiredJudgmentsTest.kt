package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.MessageRoute
import ai.xianhuang.agent.core.agent.MessageRouter
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.TemplateSlots
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** 已接入决策模型的闭集判断(见 docs/dev/decision-model.md「已接入的判断」):问题文字、选项映射、三档与回落。 */
class WiredJudgmentsTest {
    private val events = CopyOnWriteArrayList<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun decider(model: DecisionModel, mode: DecisionMode) = Decider(model, DecisionPolicy.of(mode), sink)
    private fun decisions() = events.filterIsInstance<RunEvent.Decision>()
    private suspend fun awaitDecision(): RunEvent.Decision = withTimeout(2_000) { while (decisions().isEmpty()) delay(10); decisions().single() }

    // ---- MessageRouter ----

    private val task = "帮我在大众点评订今晚6点4个人的位子"

    @Test fun messageRouteUsesTheStateStyleWithTheTaskBoundary() {
        val q = DecisionPrompts.choice(MessageRouter.ROLE)
        assertEquals(listOf("answer", "task", "new"), q.options.keys.toList())
        // 场景不进 instructions(离线测评:场景塞进 instructions 只有 58%,大量误判成 answer)
        assertEquals("Which kind of message is this?", q.instructions)
        // 改人数 / 时间、否掉全部选项换别的、问着问题时叫停,都算 task
        val task = q.options.getValue("task")
        assertTrue(task, task.contains("people, time") && task.contains("turns down all the offered options") && task.contains("别订了"))
        val state = MessageRouter.state("订海底捞", null, null, "改成4个人")
        assertEquals(listOf("scenario", "task", "question", "message"), state.keys.toList())
        assertEquals("(none)", state.getValue("question").jsonPrimitive.content)
        assertEquals(listOf("scenario", "task", "question", "options", "message"), MessageRouter.state("订海底捞", "哪家?", listOf("A", "B"), "A").keys.toList())
    }

    /** 问法与离线题集 eval/decision/ 里对应的题逐字一致(题集在另一条分支时跳过)。 */
    @Test fun questionsMatchTheOfflineEvalSet() {
        // 角色 → (问题 id, 是否按候选生成选项);topic_shift 在 app 里调用,问题 id 照 ConversationTitler 写,选项按本对话别的话题生成
        val wired = listOf(
            MessageRouter.ROLE to (MessageRouter.QUESTION to false),
            "topic_shift" to ("topic" to true),
        )
        for ((role, spec) in wired) {
            val (question, byCandidate) = spec
            val file = java.io.File("../eval/decision/$role.jsonl").takeIf { it.isFile } ?: continue
            val scenario = DecisionPrompts.state(role, JsonObject(emptyMap())).getValue("scenario").jsonPrimitive.content
            val fixed = DecisionPrompts.entries(role).keys.filter { it.startsWith("option.") }.map { it.removePrefix("option.") }.toSet()
            // 每一道题都核对,不只第一道
            file.readLines().filter { it.isNotBlank() }.forEach { line ->
                val item = kotlinx.serialization.json.Json.parseToJsonElement(line).jsonObject
                val id = item.getValue("id").jsonPrimitive.content
                assertEquals(id, scenario, item.getValue("scenario").jsonPrimitive.content)
                val q = item.getValue("questions").jsonObject.getValue(question).jsonObject
                val criteria = q.getValue("criteria").jsonObject
                val ours = if (!byCandidate) DecisionPrompts.choice(role)
                    else DecisionPrompts.candidates(role, criteria.keys.filter { it !in fixed }.map { it to mapOf("option" to it) })
                assertEquals(id, ours.instructions, q.getValue("instructions").jsonPrimitive.content)
                assertEquals(id, ours.options.keys.toList(), criteria.keys.toList())
                criteria.forEach { (k, v) -> assertEquals("$id $k", ours.options[k], v.jsonPrimitive.content) }
            }
        }
    }

    @Test fun messageRouteOnAdoptsAConfidentTaskWithoutTheLlm() = runBlocking {
        val fake = FakeDecisionModel().answer(MessageRouter.QUESTION, choice("task", 0.9, "new" to 0.06))
        val llm = FakeModel()
        assertEquals(MessageRoute.Amend, MessageRouter.route(task, null, null, "换成5个人", listOf(llm), decider(fake, DecisionMode.On)))
        assertTrue(llm.requests.isEmpty())
        val call = fake.calls.single()
        assertEquals(MessageRouter.ROLE, call.role)
        val state = call.state.jsonObject
        assertEquals("换成5个人", state.getValue("message").jsonPrimitive.content)
        assertEquals(task, state.getValue("task").jsonPrimitive.content)
        assertTrue(decisions().single().adopted)
    }

    @Test fun messageRouteOnFallsBackWhenUnknownOrAnswerWithoutQuestion() = runBlocking {
        // 认不出的选项名:回落到大模型
        val unsure = FakeDecisionModel().answer(MessageRouter.QUESTION, choice("other", 0.95))
        assertEquals(MessageRoute.Amend, MessageRouter.route(task, null, null, "换成5个人", listOf(FakeModel(answerReply("TASK"))), decider(unsure, DecisionMode.On)))
        // 没在提问却选了 answer:不采用
        val answer = FakeDecisionModel().answer(MessageRouter.QUESTION, choice("answer", 0.95))
        assertEquals(MessageRoute.New, MessageRouter.route(task, null, null, "明天天气怎么样", listOf(FakeModel(answerReply("NEW"))), decider(answer, DecisionMode.On)))
        // 正在提问时 answer 可以采用
        assertEquals(MessageRoute.Answer, MessageRouter.route(task, "要哪家店?", listOf("A店", "B店"), "A店吧", listOf(FakeModel()), decider(answer, DecisionMode.On)))
        val recorded = decisions()
        assertEquals(listOf(false, false, true), recorded.map { it.adopted })
        assertEquals(listOf("task", "new", null), recorded.map { it.llmChoice })
    }

    @Test fun messageRouteOnFallsBackOnError() = runBlocking {
        val broken = FakeDecisionModel().apply { failWith = ModelError.Server(500) }
        assertEquals(MessageRoute.Amend, MessageRouter.route(task, null, null, "换成5个人", listOf(FakeModel(answerReply("TASK"))), decider(broken, DecisionMode.On)))
    }

    @Test fun messageRouteShadowKeepsTheLlmAndRecordsAgreement() = runBlocking {
        val fake = FakeDecisionModel().answer(MessageRouter.QUESTION, choice("new", 0.9))
        assertEquals(MessageRoute.Amend, MessageRouter.route(task, null, null, "换成5个人", listOf(FakeModel(answerReply("TASK"))), decider(fake, DecisionMode.Shadow)))
        val e = awaitDecision()
        assertEquals("shadow", e.mode)
        assertFalse(e.adopted)
        assertEquals("task", e.llmChoice)
        assertEquals(false, e.agrees)
    }

    @Test fun messageRouteOffIsUnchanged() = runBlocking {
        val fake = FakeDecisionModel().answer(MessageRouter.QUESTION, choice("new", 0.99))
        assertEquals(MessageRoute.Amend, MessageRouter.route(task, null, null, "换成5个人", listOf(FakeModel(answerReply("TASK"))), decider(fake, DecisionMode.Off)))
        assertTrue(fake.calls.isEmpty())
        assertTrue(events.isEmpty())
    }

    // ---- TemplateSlots(经验回放的槽值切分)----

    @Test fun templateSlotsFollowTheFixedText() {
        assertEquals(listOf("北京", "上海"), TemplateSlots.extract("在携程订{1}到{2}的火车票", "在携程订 北京 到上海的火车票"))
        assertEquals(listOf("张三丰", "晚上好"), TemplateSlots.extract("给{1}发消息说{2}", "给张三丰发消息说晚上好"))
        assertNull(TemplateSlots.extract("在备忘录里写{1}", "在备忘录写今天天气不错"))
        assertNull(TemplateSlots.extract("给{2}发消息", "给张三发消息"))
        assertEquals(emptyList<String>(), TemplateSlots.extract("打开蓝牙", "打开 蓝牙"))
        assertEquals(listOf("a"), TemplateSlots.extract("{1}和{1}", "a和a"))
        assertNull(TemplateSlots.extract("{1}和{1}", "a和b"))
    }

    @Test fun templateSlotsRefuseAmbiguousSplits() {
        // 两种切法都能把原话拼回去:张/三发消息、张发三/消息——不猜
        assertEquals(TemplateSlots.Binding.Ambiguous, TemplateSlots.bind("给{1}发{2}", "给张发三发消息"))
        assertEquals(2, TemplateSlots.splits("给{1}发{2}", "给张发三发消息", limit = 5)!!.size)
        // 固定文字在原话里只出现一次:唯一
        assertEquals(TemplateSlots.Binding.Unique(listOf("张三", "晚上好")), TemplateSlots.bind("给{1}发{2}", "给张三发晚上好"))
        // 「说」在第二段里又出现了一次
        assertEquals(TemplateSlots.Binding.Ambiguous, TemplateSlots.bind("给{1}说{2}", "给妈妈说我说到了"))
        // 两个槽挨着没有分界
        assertEquals(TemplateSlots.Binding.Ambiguous, TemplateSlots.bind("{1}{2}", "北京上海"))
        // 对不上
        assertEquals(TemplateSlots.Binding.Mismatch, TemplateSlots.bind("在京东买{1}", "在淘宝买抽纸"))
    }

    @Test fun templateSlotsKeepTheRequestsInnerSpaces() {
        // 比对时不看空白,槽值从原话取:中间的空格保留、首尾去掉
        assertEquals(listOf("Hello World"), TemplateSlots.extract("在备忘录里写{1}", "在备忘录里写 Hello World "))
        assertEquals(listOf("New York", "Paris"), TemplateSlots.extract("订{1}到{2}的机票", "订 New York 到 Paris 的机票"))
    }

    @Test fun templateSlotsGiveUpOnHugeSearches() {
        val goal = "给" + "发".repeat(400) + "发"
        assertEquals(TemplateSlots.Binding.Ambiguous, TemplateSlots.bind("给{1}发{2}发{3}发{4}", goal))
        assertEquals(TemplateSlots.Binding.Ambiguous, TemplateSlots.bind("在备忘录里写{1}", "在备忘录里写" + "x".repeat(TemplateSlots.MAX_CHARS)))
    }

    @Test fun candidateQuestionRejectsBadOptionNames() {
        try {
            DecisionPrompts.candidates("topic_shift", listOf("Bad-Name" to mapOf("option" to "x")))
            throw AssertionError("should fail")
        } catch (_: IllegalArgumentException) {}
    }
}
