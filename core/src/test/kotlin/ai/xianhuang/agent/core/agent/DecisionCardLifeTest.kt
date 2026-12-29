package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.InputReceipt
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回归:小明 2026-11-14 大莲花演唱会停车(运行 20261114-164626-w6p0gu)。
 * 导航起点的决策卡挂着,用户两次说「我要看大莲花到停车场、饭店的距离」,当时只回了一句「收到补充」,
 * 卡干等 10 分钟、超时收尾。现在:新的话一到就不再干等,卡和规则建议送进模型,模型先作废卡再去查距离。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DecisionCardLifeTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("d${++seq}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    private fun say(s: String, vararg c: Part.ToolCall) = ModelReply(listOf(Part.Text(s)) + c, if (c.isEmpty()) StopReason.EndTurn else StopReason.ToolUse, null)
    private fun finish() = ai.xianhuang.agent.core.testing.answerReply("距离查好了：停车场步行约 15 分钟。")

    private class Sink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
        fun cards() = events.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoop.DECISION_CARD_EVENT }.map { it.detail }
        fun has(name: String) = events.filterIsInstance<RunEvent.State>().any { it.name == name }
    }

    private val navAsk get() = call("ask_user",
        """{"prompt":"到旭辉大厦停车场的驾车方案：方案1 36分钟。起点就用当前定位，还是从别的地址出发？","options":["就用当前定位","从天源公馆1号楼出发","从美丽豪酒店出发"]}""")
    private val distance = "我主要要看一下，就是大莲花到你说那个停车场的距离，还有还有那个饭店的距离。"

    private fun text(m: FakeModel, i: Int) = m.requests[i].flatMap { it.parts }.joinToString("\n") { (it as? Part.Text)?.text ?: (it as? Part.ToolResult)?.content ?: "" }

    private suspend fun kotlinx.coroutines.test.TestScope.start(m: FakeModel, sink: Sink): Pair<AgentLoop, kotlinx.coroutines.Deferred<TaskState>> {
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 10 * 60_000L)
        val inbox = RunInbox()
        val run = async { l.run(RunSpec(RunId("r"), "用高德地图导航看一下。", "c"), inbox) }
        runCurrent()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingInput)
        // 界面分流成「补充」:进收件箱,并且不再干等这张卡(TaskRun.followLatest)
        assertEquals(InputReceipt.Accepted, inbox.steer("m1", distance))
        assertTrue(l.supersedeInput())
        return l to run
    }

    @Test fun theDistanceRequestVoidsTheCardAndTheLookupRuns() = runTest {
        val lookup = call("phone_observe")
        val sink = Sink()
        val m = FakeModel(tools(navAsk), say("""<decision_card id="card-1" action="void"/>好，先查三个地点到大莲花的距离。""", lookup), finish(), finish())
        val (l, run) = start(m, sink)
        run.await()
        // 卡没被干等到超时:提问以 input_superseded 交回,下一次请求里有悬置卡、建议作废、新的话也在
        val second = text(m, 1)
        assertTrue(second, "input_superseded" in second)
        assertTrue(second, "<pending_decision_card>" in second && "id: card-1" in second && "rule_hint: void" in second)
        assertTrue(second, distance in second)
        assertTrue("no 10-minute wait", !sink.has("no_answer"))
        // 卡作废,接着真的执行了查询
        assertEquals(listOf("card-1|pending|", "card-1|voided|"), sink.cards())
        assertEquals(CardState.Voided, l.decisions.all.single().state)
        assertTrue(m.requests.drop(2).any { req -> req.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().any { it.callId == lookup.id } })
    }

    @Test fun aOneLineAckWithoutActionIsSentBackOnceAndTheCardFallsBackToTheRule() = runTest {
        val lookup = call("phone_observe")
        val sink = Sink()
        // 模型照当时那样只回一句、不写处置也不动手
        val m = FakeModel(tools(navAsk), say("收到，我会先核对当前步骤再继续。"), tools(lookup), finish(), finish())
        val (l, run) = start(m, sink)
        run.await()
        assertTrue(sink.has("decision_card_fallback"))
        assertTrue(sink.has("decision_card_act_nudge"))
        assertEquals(CardState.Voided, l.decisions.all.single().state)
        // 被退回后真的去查了
        assertTrue(m.requests.any { req -> req.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().any { it.callId == lookup.id } })
    }

    @Test fun pickingAnOptionStillWorksAndChoosesTheCard() = runTest {
        val sink = Sink()
        val m = FakeModel(tools(navAsk), finish(), finish(), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = 10 * 60_000L)
        val run = async { l.run("用高德地图导航看一下。") }
        runCurrent()
        assertTrue(l.answerInput("就用当前定位"))
        run.await()
        assertEquals(listOf("card-1|pending|", "card-1|chosen|就用当前定位"), sink.cards())
    }
}
