package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.prompt.Feedback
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
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.7 D1(R2-03):提问卡挂着时界面的分流结论交给模型。
 * 判成另一件事的话按插话交,模型另收到「分流认为这是另一件事、那一问还没答」;没判出来的照回答交,ask_user 的结果里如实带一句。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AskRouteNoteTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("r${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private fun finish() = ai.xianhuang.agent.core.testing.answerReply("好了")

    private class Sink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
        fun has(name: String) = events.filterIsInstance<RunEvent.State>().any { it.name == name }
    }

    private fun text(m: FakeModel, i: Int) = m.requests[i].flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.content ?: "" }

    private val memoAsk get() = call("ask_user", """{"prompt":"想记什么备忘呀?有具体时间也一起告诉我"}""")

    /** B16:问「想记什么」时插问天气。这句按插话交:那一问以 input_superseded 交回,模型看到这句话和分流的说明,没有被当成备忘内容。 */
    @Test fun anAsideWhileAskingReachesTheModelAsASteerWithTheRoutingNote() = runTest {
        val ask = memoAsk
        val sink = Sink()
        val m = FakeModel(tools(ask), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "帮我记个备忘", "c"), inbox) }
        runCurrent()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingInput)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "明天武汉天气怎么样", aside = true))
        assertTrue(l.supersedeInput("明天武汉天气怎么样"))
        run.await()
        val second = text(m, 1)
        assertTrue(second, "input_superseded" in second)
        assertTrue(second, "明天武汉天气怎么样" in second)
        assertTrue(second, Feedback["steer_route_aside"] in second)
        // 不是这一问的回答
        val result = m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single { it.callId == ask.id }
        assertFalse(result.content, "\"answer\"" in result.content)
        assertTrue(sink.has("steer_route_aside"))
    }

    /** 普通插话(分流判成补充)不带这句说明。 */
    @Test fun aPlainSteerCarriesNoRoutingNote() = runTest {
        val m = FakeModel(tools(memoAsk), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "帮我记个备忘", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "顺便看看飞行模式开没开"))
        assertTrue(l.supersedeInput("顺便看看飞行模式开没开"))
        run.await()
        assertFalse(text(m, 1).contains(Feedback["steer_route_aside"]))
    }

    /** 决策卡挂着时判成另一件事:卡的规则建议是保持(卡还要用),不是作废;同一句话不带分流结论时照旧建议作废。 */
    @Test fun anAsideKeepsAPendingDecisionCard() = runTest {
        val card = call("ask_user", """{"prompt":"订几个人的位?","options":["2 人","4 人"]}""")
        val m = FakeModel(tools(card), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "订明晚的餐厅", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", "顺便看看明天天气", aside = true))
        assertTrue(l.supersedeInput("顺便看看明天天气"))
        run.await()
        val second = text(m, 1)
        assertTrue(second, "<pending_decision_card>" in second && "rule_hint: keep" in second)
        val c = l.decisions.all.single()
        assertEquals(CardAction.Void, DecisionRules.suggest(c, "顺便看看明天天气").action)
        assertEquals(CardAction.Keep, DecisionRules.suggest(c, "顺便看看明天天气", aside = true).action)
        // 选了选项的话照旧是选它
        assertEquals(CardAction.Choose, DecisionRules.suggest(c, "选第二个", aside = true).action)
    }

    /** 分流没判出来,照回答交:ask_user 的结果照常带 answer,另带一句分流没结论;普通回答不带。 */
    @Test fun anUnsureAnswerSaysSoInTheResult() = runTest {
        val ask = memoAsk
        val sink = Sink()
        val m = FakeModel(tools(ask), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "帮我记个备忘", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("明天下午去机场接人", unsure = true)))
        run.await()
        val r = Json.parseToJsonElement(m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single { it.callId == ask.id }.content).jsonObject
        assertEquals("明天下午去机场接人", r["answer"]!!.jsonPrimitive.content)
        assertEquals(Feedback["answer_route_unsure"], r["routing"]!!.jsonPrimitive.content)
        assertTrue(sink.has("answer_route_unsure"))
    }

    @Test fun aPlainAnswerHasNoRoutingField() = runTest {
        val ask = memoAsk
        val m = FakeModel(tools(ask), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "帮我记个备忘", "c"), inbox) }
        runCurrent()
        assertEquals(InputReceipt.Accepted, inbox.send(RunInput.Answer("明天下午去机场接人")))
        run.await()
        val r = Json.parseToJsonElement(m.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single { it.callId == ask.id }.content).jsonObject
        assertNull(r["routing"])
    }
}
