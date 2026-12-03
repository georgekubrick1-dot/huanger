package ai.xianhuang.agent.core.decision

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.IntentGate
import ai.xianhuang.agent.core.agent.MessageRoute
import ai.xianhuang.agent.core.agent.MessageRouter
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Route
import ai.xianhuang.agent.core.replay.RouteChoice
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.TemplateSlots
import ai.xianhuang.agent.core.routebook.ReferenceBook
import ai.xianhuang.agent.core.routebook.RouteReference
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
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
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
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
            MessageRouter.ROLE to (MessageRouter.QUESTION to false), RouteReference.ROLE to (RouteReference.QUESTION to true),
            RouteMatcher.ROLE to (RouteMatcher.QUESTION to true), IntentGate.ROLE to (IntentGate.QUESTION to false),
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
                // 先抽参数的两个场景:题里的 slots 必须和代码按模板唯一抽出的一致(题集不能写代码给不出的 state)
                val listKey = mapOf(RouteMatcher.ROLE to ("routes" to "template"), RouteReference.ROLE to ("books" to "task"))[role]
                if (listKey != null) {
                    val st = item.getValue("state").jsonObject
                    val request = st.getValue("request").jsonPrimitive.content
                    st.getValue(listKey.first).jsonObject.forEach { (opt, c) ->
                        val o = c.jsonObject
                        val text = o.getValue(listKey.second).jsonPrimitive.content
                        assertEquals("$id $opt", TemplateSlots.Binding.Unique(o.getValue("slots").jsonArray.map { it.jsonPrimitive.content }),
                            TemplateSlots.bind(text, request))
                    }
                }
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

    // ---- IntentGate ----

    @Test fun intentGateOnAdoptsAndShadowKeepsTheLlm() = runBlocking {
        val fake = FakeDecisionModel().answer(IntentGate.QUESTION, choice("read", 0.9, "act" to 0.05))
        val llm = FakeModel(answerReply("ACT"))
        assertEquals(IntentGate.Intent.Read, IntentGate(llm).assess("现在帮我查一下今天的订单", emptyList(), decider(fake, DecisionMode.On)))
        assertTrue(llm.requests.isEmpty())
        assertEquals(IntentGate.Intent.Act, IntentGate(FakeModel(answerReply("ACT"))).assess("现在帮我查一下今天的订单", emptyList(), decider(fake, DecisionMode.Shadow)))
        withTimeout(2_000) { while (decisions().size < 2) delay(10) }
        assertEquals("act", decisions().last().llmChoice)
        assertEquals(listOf("discuss", "read", "act"), DecisionPrompts.choice(IntentGate.ROLE).options.keys.toList())
    }

    @Test fun intentGateOnAdoptsActButNeverDiscuss() = runBlocking {
        // act 有把握:直接采用,不问大模型
        val act = FakeDecisionModel().answer(IntentGate.QUESTION, choice("act", 0.97, "discuss" to 0.02))
        val quiet = FakeModel(answerReply("DISCUSS"))
        assertEquals(IntentGate.Intent.Act, IntentGate(quiet).assess("帮我在淘宝买一包抽纸", emptyList(), decider(act, DecisionMode.On)))
        assertTrue(quiet.requests.isEmpty())
        assertTrue(decisions().last().adopted)

        // discuss 把握再高也回落到大模型,按大模型的结论走,记录里两边结论都有
        val discuss = FakeDecisionModel().answer(IntentGate.QUESTION, choice("discuss", 0.99, "act" to 0.005))
        val llm = FakeModel(answerReply("ACT"))
        assertEquals(IntentGate.Intent.Act, IntentGate(llm).assess("把明天早上7点的闹钟关掉", emptyList(), decider(discuss, DecisionMode.On)))
        assertEquals(1, llm.requests.size)
        val e = decisions().last()
        assertFalse(e.adopted)
        assertEquals("discuss", e.answers[IntentGate.QUESTION])
        assertEquals("act", e.llmChoice)

        // 大模型也说 discuss 时才是 discuss
        assertEquals(IntentGate.Intent.Discuss,
            IntentGate(FakeModel(answerReply("DISCUSS"))).assess("淘宝和京东哪个买家电更划算?", emptyList(), decider(discuss, DecisionMode.On)))

        assertEquals(IntentGate.Intent.Read, IntentGate.adoptable("read"))
        assertEquals(IntentGate.Intent.Act, IntentGate.adoptable("act"))
        assertNull(IntentGate.adoptable("discuss"))
        assertNull(IntentGate.adoptable("unsure"))
    }

    // ---- RouteReference(routebook_pick)----

    private val train = ReferenceBook("b1", "在携程订{1}到{2}的火车票", 2, listOf("ctrip.android.view"),
        JsonArray(listOf("打开携程", "点「火车票」", "在出发地输入 {1}").map(::JsonPrimitive)), contributors = 12)
    private val hotel = ReferenceBook("b2", "在携程订{1}的酒店", 1, listOf("ctrip.android.view"), JsonArray(listOf(JsonPrimitive("打开携程"))), contributors = 3)
    private val knowledge = KnowledgeStore(listOf(KnowledgeEntry("ctrip", "携程", Surface.Android, listOf("ctrip.android.view"), emptyList(), listOf("携程"), null, "", "正文")))
    private val goal = "在携程订北京到上海的火车票"

    @Test fun routebookOptionsAreCandidatesPlusNone() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteReference.QUESTION, choice("b1", 0.9, "none" to 0.05))
        val llm = FakeModel()
        val pick = RouteReference(llm, knowledge, books = { listOf(train, hotel) }).prepare(goal, decider = decider(fake, DecisionMode.On))!!
        assertTrue(llm.requests.isEmpty())
        assertEquals("b1", pick.book.id)
        assertEquals(listOf("北京", "上海"), pick.slots)
        val q = fake.calls.single().questions.getValue(RouteReference.QUESTION) as DecisionQuestion.Choice
        // 「在携程订{1}的酒店」从原话里抽不出槽值:不交给决策模型
        assertEquals(listOf("b1", "none"), q.options.keys.toList())
        assertEquals("Use routebook b1 as listed in the state.", q.options["b1"])
        // state 写法:scenario、request、books(选项名 → 说法、代码抽好的槽值、工具);路书自己的编号不发
        val state = fake.calls.single().state.jsonObject
        assertEquals(listOf("scenario", "request", "books"), state.keys.toList())
        val b1 = state.getValue("books").jsonObject.getValue("b1").jsonObject
        assertEquals("在携程订{1}到{2}的火车票", b1.getValue("task").jsonPrimitive.content)
        assertEquals(listOf("北京", "上海"), b1.getValue("slots").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("task", "slots", "tools"), b1.keys.toList())
        assertFalse(state.toString().contains("\"id\""))
    }

    @Test fun routebookNoneIsAdoptedAsNoReference() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteReference.QUESTION, choice("none", 0.9, "b1" to 0.05))
        val llm = FakeModel()
        val r = RouteReference(llm, knowledge, books = { listOf(train, hotel) })
        assertNull(r.prepare(goal, decider = decider(fake, DecisionMode.On)))
        assertTrue(llm.requests.isEmpty())
        assertNull(r.used)
    }

    @Test fun routebookSkipsTheDecisionModelWhenNoBookBinds() = runBlocking {
        // 原话和路书的固定文字对不上(「买」不是「订」):代码抽不出槽值,不白问决策模型,直接问大模型
        val fake = FakeDecisionModel().answer(RouteReference.QUESTION, choice("b1", 0.95))
        val llm = FakeModel(text("""{"book": null}"""))
        assertNull(RouteReference(llm, knowledge, books = { listOf(train, hotel) }).prepare("在携程买北京到上海的火车票", decider = decider(fake, DecisionMode.On)))
        assertEquals(1, llm.requests.size)
        assertTrue(fake.calls.isEmpty())
        assertTrue(decisions().isEmpty())
    }

    @Test fun routebookShadowLabelsAnUnboundLlmPick() = runBlocking {
        // 大模型挑的那本代码抽不出槽值(决策模型没见过它):记成 unbound,算不一致
        val loose = ReferenceBook("b9", "在携程订火车票", 0, listOf("ctrip.android.view"), JsonArray(listOf(JsonPrimitive("打开携程"))), contributors = 1)
        val fake = FakeDecisionModel().answer(RouteReference.QUESTION, choice("b1", 0.95))
        val llm = FakeModel(text("""{"book": 2, "slots": []}"""))
        RouteReference(llm, knowledge, books = { listOf(train, loose) }).prepare(goal, decider = decider(fake, DecisionMode.Shadow))
        val e = awaitDecision()
        assertEquals(RouteReference.UNBOUND, e.llmChoice)
        assertEquals(false, e.agrees)
    }

    @Test fun routebookShadowLabelsTheLlmPick() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteReference.QUESTION, choice("b1", 0.95))
        val llm = FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}"""))
        assertEquals("b1", RouteReference(llm, knowledge, books = { listOf(train, hotel) }).prepare(goal, decider = decider(fake, DecisionMode.Shadow))!!.book.id)
        val e = awaitDecision()
        assertEquals("b1", e.llmChoice)
        assertEquals(true, e.agrees)
    }

    // ---- RouteMatcher(route_match)----

    private val memo = Route("m", "在备忘录里写{1}", 1, listOf("com.notes"), emptyMap(), emptyList(), lastUsedMs = 0)

    @Test fun routeMatchOnAdoptsWithCodeExtractedSlots() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteMatcher.QUESTION, choice("r1", 0.9, "none" to 0.05))
        val llm = FakeModel()
        assertEquals(RouteChoice(memo, listOf("今天天气不错")), RouteMatcher(llm, MemRoutes(memo), null).choose("在备忘录里写今天天气不错", decider(fake, DecisionMode.On)))
        assertTrue(llm.requests.isEmpty())
        val r1 = fake.calls.single().state.jsonObject.getValue("routes").jsonObject.getValue("r1").jsonObject
        assertEquals(listOf("template", "slots", "tools"), r1.keys.toList())
        assertEquals(listOf("今天天气不错"), r1.getValue("slots").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun routeMatchOnlyOffersRoutesThatBind() = runBlocking {
        // 「给{1}发{2}」对「给张发三发消息」有两种切法,不交给决策模型;剩下的「给{1}发消息」是 r1
        val ambiguous = memo.copy(id = "a", template = "给{1}发{2}", slots = 2)
        val single = memo.copy(id = "s", template = "给{1}发消息", slots = 1)
        val fake = FakeDecisionModel().answer(RouteMatcher.QUESTION, choice("r1", 0.9, "none" to 0.05))
        val picked = RouteMatcher(FakeModel(), MemRoutes(ambiguous, single), null).choose("给张发三发消息", decider(fake, DecisionMode.On))
        assertEquals(RouteChoice(single, listOf("张发三")), picked)
        val q = fake.calls.single().questions.getValue(RouteMatcher.QUESTION) as DecisionQuestion.Choice
        assertEquals(listOf("r1", "none"), q.options.keys.toList())
    }

    @Test fun routeMatchSkipsTheDecisionModelWhenNothingBinds() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteMatcher.QUESTION, choice("r1", 0.95))
        val llm = FakeModel(text("""{"route": null}"""))
        assertNull(RouteMatcher(llm, MemRoutes(memo), null).choose("在备忘录里记今天天气不错", decider(fake, DecisionMode.On)))
        assertEquals(1, llm.requests.size)
        assertTrue(fake.calls.isEmpty())
    }

    @Test fun routeMatchFallsBackWhenNotConfident() = runBlocking {
        val fake = FakeDecisionModel().answer(RouteMatcher.QUESTION, choice("r1", 0.55, "none" to 0.45))
        val llm = FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}"""))
        assertEquals(RouteChoice(memo, listOf("今天天气不错")), RouteMatcher(llm, MemRoutes(memo), null).choose("在备忘录里写今天天气不错", decider(fake, DecisionMode.On)))
        assertEquals(1, llm.requests.size)
        assertEquals("r1", decisions().single().llmChoice)
    }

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
            DecisionPrompts.candidates(RouteReference.ROLE, listOf("Bad-Name" to mapOf("option" to "x")))
            throw AssertionError("should fail")
        } catch (_: IllegalArgumentException) {}
    }
}
