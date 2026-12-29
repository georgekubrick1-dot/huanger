package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("i${++seq}", name, args)
private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
private const val DONE = "好了"
private fun finish() = ai.xianhuang.agent.core.testing.answerReply("好了")

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopInputTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun ask(options: String = ""","options":["同事张伟","同学张伟"]""") = call("ask_user", """{"prompt":"发给哪个张伟?"$options}""")
    private fun loop(m: FakeModel, timeoutMs: Long = 15 * 60_000L, sink: RunSink = RunSink.NONE) =
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink, inputTimeoutMs = timeoutMs)

    /** 第 [i] 次请求里配对 [c] 的工具结果,并断言后面没有另起的用户消息。 */
    private fun FakeModel.resultFor(c: Part.ToolCall, i: Int = 1): JsonObject {
        val h = requests[i].withoutRuntime()
        val at = h.indexOfFirst { m -> m.parts.any { it is Part.ToolCall && it.id == c.id } }
        val r = h[at + 1].parts.filterIsInstance<Part.ToolResult>().single()
        assertEquals(c.id, r.callId)
        assertEquals("answer is the tool result, no extra user message", at + 2, h.size)
        return Json.parseToJsonElement(r.content).jsonObject
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun answerIsToolResult() = runTest {
        val c = ask()
        val m = FakeModel(tools(c), finish(), finish())
        val l = loop(m)
        val run = async { l.run("t") }
        runCurrent() // advanceUntilIdle 会把虚拟时间推过追问时限
        assertEquals(TaskState.WaitingInput("发给哪个张伟?", listOf("同事张伟", "同学张伟")), l.state.value)
        assertTrue(l.answerInput("就第一个吧"))
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        // 用户答了、模型什么也没做就要交回答:提醒一次照做(或说明为什么不做),第二次照常收下
        val nudge = ai.xianhuang.agent.core.agent.ContextBuilder.bodyOf(m.requests[2].last()).orEmpty()
        assertTrue(nudge, "发给哪个张伟?" in nudge && "carried out now" in nudge && "Carry it out" !in nudge)
        assertEquals(3, m.requests.size)
        val r = m.resultFor(c)
        assertEquals("true", r.s("ok")); assertEquals("就第一个吧", r.s("answer"))
        assertEquals(Role.Tool, m.requests[1].withoutRuntime().last().role)
    }

    /**
     * 提问卡挂着时用户在输入框发了一句和这一问无关的话(界面分流成「补充」,照插话交进收件箱):
     * 这一问不被顶掉、不被取消,还在等;之后在卡上做的决定照常作为这次提问的回答(工具结果)交给模型,那句话也交给模型。
     */
    @Test fun unrelatedMessageWhileAskingKeepsTheAskAndTheLaterDecisionReachesTheModel() = runTest {
        val c = ask()
        val m = FakeModel(tools(c), finish(), finish(), finish())
        val l = loop(m)
        val inbox = ai.xianhuang.agent.core.run.RunInbox()
        val run = async { l.run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("r"), "t", "c"), inbox) }
        runCurrent()
        val waiting = TaskState.WaitingInput("发给哪个张伟?", listOf("同事张伟", "同学张伟"))
        assertEquals(waiting, l.state.value)
        assertEquals(ai.xianhuang.agent.core.run.InputReceipt.Accepted, inbox.steer("m1", "顺便看看飞行模式开没开"))
        runCurrent()
        // 还在等这一问;模型没有因为这句话另起一步
        assertEquals(waiting, l.state.value)
        assertEquals(1, m.requests.size)
        // 在卡上选了:这次提问的挂起请求还在,收下
        assertEquals(ai.xianhuang.agent.core.run.InputReceipt.Accepted, inbox.send(ai.xianhuang.agent.core.run.RunInput.Answer("同学张伟")))
        run.await()
        val r = m.anyResultFor(c)
        assertEquals("true", r.s("ok")); assertEquals("同学张伟", r.s("answer"))
        // 那句无关的话也到了模型手里(回答之后的下一步)
        assertTrue(m.requests.drop(1).any { req -> req.any { msg -> msg.parts.any { "顺便看看飞行模式开没开" in it.toString() } } })
    }

    /** 这一问已经有了结果(在输入框里答了)之后,卡上再交的决定执行层不收:没有挂起的请求,不会再传给模型。 */
    @Test fun aDecisionAfterTheAskWasAnsweredIsNotAccepted() = runTest {
        val c = ask()
        val again = call("phone_observe")
        val m = FakeModel(tools(c), tools(again), finish(), finish())
        val l = loop(m)
        val inbox = ai.xianhuang.agent.core.run.RunInbox()
        val run = async { l.run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("r"), "t", "c"), inbox) }
        runCurrent()
        assertEquals(ai.xianhuang.agent.core.run.InputReceipt.Accepted, inbox.send(ai.xianhuang.agent.core.run.RunInput.Answer("发给同事那个")))
        // 过期的卡再交一次:不收
        assertEquals(ai.xianhuang.agent.core.run.InputReceipt.NoPendingInteraction, inbox.send(ai.xianhuang.agent.core.run.RunInput.Answer("同学张伟")))
        run.await()
        assertEquals("发给同事那个", m.anyResultFor(c).s("answer"))
        assertFalse(m.requests.any { req -> req.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().any { "同学张伟" in it.content && "\"answer\"" in it.content } })
    }

    @Test fun optionTextReturnedVerbatim() = runTest {
        val c = ask()
        val m = FakeModel(tools(c), finish())
        val l = loop(m)
        val run = async { l.run("t") }
        runCurrent() // advanceUntilIdle 会把虚拟时间推过追问时限
        l.answerInput("同学张伟")
        run.await()
        assertEquals("同学张伟", m.resultFor(c).s("answer"))
    }

    /** 第 [i] 次请求里配对 [c] 的工具结果(后面可以跟着收尾提醒)。 */
    private fun FakeModel.anyResultFor(c: Part.ToolCall, i: Int = 1): JsonObject {
        val r = requests[i].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single { it.callId == c.id }
        return Json.parseToJsonElement(r.content).jsonObject
    }

    @Test fun vagueAnswerToAChoiceIsAskedAgainNotTakenAsAChoice() = runTest {
        // 0.6.13 OPPO P6:问「你自己发还是等我」,语音答「是」不能当成选了哪一个;模型拿到 ambiguous_answer 重新问,再答清楚才往下
        val c = call("ask_user", """{"prompt":"要你自己发还是等我?","options":["我自己发","等我"]}""")
        val again = call("ask_user", """{"prompt":"请选一个:你自己发还是等我?","options":["我自己发","等我"]}""")
        val sink = ListSink()
        val m = FakeModel(tools(c), tools(again), finish(), finish())
        val l = loop(m, sink = sink)
        val run = async { l.run("t") }
        runCurrent()
        assertTrue(l.answerInput("是"))
        runCurrent()
        val r = m.anyResultFor(c)
        assertEquals("false", r.s("ok")); assertEquals("ambiguous_answer", r.s("error")); assertEquals("是", r.s("user_said"))
        assertNull(r["answer"])
        assertTrue(r.s("message"), "The question is still open" in r.s("message") && "ask_user options" in r.s("message"))
        assertTrue(sink.events.any { it is RunEvent.State && it.name == "answer_ambiguous" })
        // 第二次问:答的是选项,照常收下
        assertTrue(l.state.value is TaskState.WaitingInput)
        assertTrue(l.answerInput("等我"))
        run.await()
        assertEquals("等我", m.anyResultFor(again, 2).s("answer"))
    }

    @Test fun timeoutIsErrorNotEmptyAnswerAndWrapsUp() = runTest {
        val c = ask()
        val m = FakeModel(tools(c), finish())
        val sink = ListSink()
        val l = loop(m, timeoutMs = 60_000, sink = sink)
        val run = async { l.run("t") }
        runCurrent()
        advanceTimeBy(59_000); runCurrent()
        assertTrue(l.state.value is TaskState.WaitingInput)
        advanceTimeBy(2_000); runCurrent()
        // P1:等用户超时没人理之后的收尾,回了文字也记受阻没办成(停法 user_absent),界面不弹恢复卡
        val end = run.await()
        assertTrue("$end", end is TaskState.Failed && end.reason == DONE && end.stop == StopKind.UserAbsent)
        val r = m.anyResultFor(c)
        assertEquals("false", r.s("ok")); assertEquals("no_answer", r.s("error"))
        assertEquals("No answer came within the time limit.", r.s("message")); assertEquals("true", r.s("recoverable"))
        assertEquals("false", r.s("counts_as_failure"))
        assertNull(r["answer"])
        // 没人回答:不再接着问、接着做,只给收尾一轮(只剩 end_not_done),交代停在哪一步
        val last = ContextBuilder.bodyOf(m.requests[1].last()).orEmpty()
        assertTrue(last, "did not answer or take over within the time limit" in last)
        assertTrue(m.offeredTools[1].toString(), m.offeredTools[1].all { it == "end_not_done" })
        assertEquals(2, m.requests.size)
        assertTrue(sink.events.any { it is RunEvent.State && it.name == "user_absent" })
        // 超时后才到的回答不算数,界面据此告诉用户来晚了
        assertFalse(l.answerInput("晚了"))
    }

    @Test fun defaultTimeoutIsTenMinutes() = runTest {
        assertEquals(10 * 60_000L, AgentLoop.DEFAULT_INPUT_TIMEOUT_MS)
        val c = ask()
        val m = FakeModel(tools(c), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE")
        val run = async { l.run("t") }
        runCurrent()
        advanceTimeBy(10 * 60_000L - 1_000); runCurrent()
        assertTrue(l.state.value is TaskState.WaitingInput)
        advanceTimeBy(2_000)
        run.await()
        assertEquals("no_answer", m.anyResultFor(c).s("error"))
    }

    @Test fun answeredInTimeKeepsWorking() = runTest {
        // 答了就照常往下做,不收尾
        val c = ask()
        val m = FakeModel(tools(c), tools(call("phone_list_apps")), finish(), finish())
        val l = loop(m, timeoutMs = 60_000)
        val run = async { l.run("t") }
        runCurrent()
        assertTrue(l.answerInput("同事张伟"))
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertTrue(m.requests.size >= 3)
    }

    @Test fun cancelDuringWaitEndsCancelled() = runTest {
        val m = FakeModel(tools(ask()))
        val l = loop(m)
        val run = async { l.run("t") }
        advanceTimeBy(1_000); runCurrent()
        assertTrue(l.state.value is TaskState.WaitingInput)
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, l.state.value)
        assertEquals(1, m.requests.size)
    }

    @Test fun answerNotWrittenToRunRecord() = runTest {
        val sink = ListSink()
        val m = FakeModel(tools(ask(options = "")), finish())
        val l = loop(m, sink = sink)
        val run = async { l.run("t") }
        runCurrent() // advanceUntilIdle 会把虚拟时间推过追问时限
        l.answerInput("验证码 834921")
        run.await()
        assertFalse(sink.events.toString(), "834921" in sink.events.toString())
        assertTrue(sink.events.any { it is RunEvent.ToolResult && it.tool == "ask_user" })
    }

}
