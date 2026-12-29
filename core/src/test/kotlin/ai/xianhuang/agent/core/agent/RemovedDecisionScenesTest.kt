package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionMode
import ai.xianhuang.agent.core.decision.DecisionPolicy
import ai.xianhuang.agent.core.decision.FakeDecisionModel
import ai.xianhuang.agent.core.decision.FakeDecisionModel.Companion.choice
import ai.xianhuang.agent.core.knowledge.KnowledgeEntry
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.knowledge.Surface
import ai.xianhuang.agent.core.lushu.LushuReference
import ai.xianhuang.agent.core.lushu.ReferenceBook
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.react.MessageReaction
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 0.7.3.6 删掉决策模型这条路的场景(用户拍板判无效):不论决策模型开在哪一档、后端名单里是否还列着它们,
 * 这些判断都只问大模型,和以前的关档一样。决策模型故意答一个和大模型不同、把握很高的结论,能看出有没有被问到、被采用。
 * 整体档用 [DecisionPolicy.of](不带按场景的名单):这时任何场景名都按整体档,还有调用的话一定会问到决策模型。
 * 点表情(message_react)在同一版里随后删掉(dm-eval 对人标:决策模型的表情约 21% 一致,大模型 66–77%)。
 */
class RemovedDecisionScenesTest {
    private val removed = setOf("intent_gate", "playway_match", "lushu_pick", "message_react", "soft_replay")

    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)

    @Test fun removedScenesAreUnknownAndStayOffWhenTheBackendStillListsThem() {
        for (role in removed) assertFalse(role, role in DecisionPolicy.KNOWN_ROLES)
        // 后端名单照旧列着(老 App 还在用),新 App 一律按关,也不因为它们去建决策模型客户端
        val listed = DecisionPolicy(DecisionMode.On, roles = removed.associateWith { DecisionMode.On }, roleDefault = DecisionMode.Off)
        for (role in removed) assertEquals(role, DecisionMode.Off, listed.modeFor(role))
        assertFalse(listed.consults)
    }

    @Test fun intentGateAsksOnlyTheLlmAtEveryTier() {
        for (mode in DecisionMode.entries) {
            val events = CopyOnWriteArrayList<RunEvent>()
            // 决策模型很有把握地说「去做」;大模型说「只读」
            val fake = FakeDecisionModel(fallback = { _, _ -> choice("act", 0.99, "read" to 0.005) })
            val gate = FakeModel(answerReply("READ"))
            val main = FakeModel(ModelReply(listOf(Part.ToolCall("c1", "phone_list_apps", "{}")), StopReason.ToolUse, null), answerReply("装了这些"))
            runBlocking {
                AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = gate, sink = sink(events),
                    decisionModel = fake, decisionPolicy = DecisionPolicy.of(mode)).run("现在看看装了哪些 App")
            }
            assertTrue("$mode", fake.calls.none { it.role in removed })
            assertEquals("$mode", 1, gate.requests.size)
            assertTrue("$mode", events.filterIsInstance<RunEvent.State>().any { it.name == "intent_gate" && it.detail == "Read" })
            assertTrue("$mode", events.filterIsInstance<RunEvent.Decision>().none { it.role in removed })
        }
    }

    @Test fun routeMatchAsksOnlyTheLlmAtEveryTier() {
        for (mode in DecisionMode.entries) {
            val events = CopyOnWriteArrayList<RunEvent>()
            // 决策模型很有把握地说「哪条都不选」;大模型选了那条路线,回放照它走
            val fake = FakeDecisionModel(fallback = { _, _ -> choice("none", 0.99, "r1" to 0.005) })
            val picker = FakeModel(text("""{"route": 1, "slots": ["今天天气不错"]}"""))
            runBlocking {
                AgentLoop(FakeModel(text("写好了")), toolDispatcher(Notes.screen()), "BASE", sink = sink(events), flags = SpeedFlags(replay = true),
                    routes = RouteMatcher(picker, MemRoutes(Notes.route()), null),
                    decisionModel = fake, decisionPolicy = DecisionPolicy.of(mode)).run("在备忘录里写今天天气不错")
            }
            assertTrue("$mode", fake.calls.none { it.role in removed })
            assertEquals("$mode", 1, picker.requests.size)
            assertTrue("$mode", events.filterIsInstance<RunEvent.Decision>().none { it.role in removed })
        }
    }

    @Test fun lushuPickAsksOnlyTheLlmAtEveryTier() {
        val train = ReferenceBook("b1", "在携程订{1}到{2}的火车票", 2, listOf("ctrip.android.view"),
            JsonArray(listOf("打开携程", "点「火车票」", "在出发地输入 {1}").map(::JsonPrimitive)), contributors = 12)
        val knowledge = KnowledgeStore(listOf(KnowledgeEntry("ctrip", "携程", Surface.Android, listOf("ctrip.android.view"), emptyList(), listOf("携程"), null, "", "正文")))
        for (mode in DecisionMode.entries) {
            val events = CopyOnWriteArrayList<RunEvent>()
            // 决策模型很有把握地说「不给路书」;大模型挑了 b1(槽值代码能唯一抽出,以前会交给决策模型)
            val fake = FakeDecisionModel(fallback = { _, _ -> choice("none", 0.99, "b1" to 0.005) })
            val picker = FakeModel(text("""{"book": 1, "slots": ["北京", "上海"]}"""))
            val ref = LushuReference(picker, knowledge, books = { listOf(train) })
            runBlocking {
                AgentLoop(FakeModel(answerReply("收到")), toolDispatcher(FakeScreen()), "BASE", sink = sink(events), knowledge = knowledge, lushu = ref,
                    decisionModel = fake, decisionPolicy = DecisionPolicy.of(mode)).run("在携程订北京到上海的火车票")
            }
            assertTrue("$mode", fake.calls.none { it.role in removed })
            assertEquals("$mode", 1, picker.requests.size)
            assertEquals("$mode", "b1", ref.used?.book?.id)
            assertTrue("$mode", events.filterIsInstance<RunEvent.Decision>().none { it.role in removed })
        }
    }

    /**
     * 点表情不属于哪次运行:以前 App 按档建一个 [Decider] 传进 `MessageReaction.pick`,现在 pick 不收 [Decider],
     * 哪一档都接不上决策模型(删之前的代码这里第一条就过不了);每一档都只问一次大模型、用它挑的表情。
     */
    @Test fun messageReactAsksOnlyTheLlmAtEveryTier() {
        assertTrue(MessageReaction::class.java.declaredMethods.none { m -> m.parameterTypes.any { Decider::class.java.isAssignableFrom(it) } })
        for (mode in DecisionMode.entries) {
            val events = CopyOnWriteArrayList<RunEvent>()
            // 决策模型很有把握地说「高铁」;大模型挑了 ✈️
            val fake = FakeDecisionModel(fallback = { _, _ -> choice("train", 0.99, "flight" to 0.005) })
            val decider = Decider(fake, DecisionPolicy.of(mode), sink(events))
            assertEquals("$mode", mode != DecisionMode.Off, decider.activeFor("message_react"))
            val llm = FakeModel(answerReply("✈️"))
            assertEquals("$mode", "✈️", runBlocking { MessageReaction.pick(llm, "帮我订明天去上海的机票") })
            assertEquals("$mode", 1, llm.requests.size)
            assertTrue("$mode", fake.calls.isEmpty())
            assertTrue("$mode", events.isEmpty())
        }
    }
}
