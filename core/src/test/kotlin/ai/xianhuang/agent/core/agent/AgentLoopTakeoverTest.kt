package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.verify.Verifier
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("t${++seq}", name, args)
private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
private const val ANSWER = "付好了"
private fun finish() = ai.xianhuang.agent.core.testing.answerReply("付好了")
private const val FAIL = """{"checks": [{"criterion": "已付款", "status": "unmet", "quote": null}], "verdict": "fail", "reason": "接管被跳过,没有付款"}"""

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTakeoverTest {
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun takeover(args: String = """{"reason":"login","message":"请登录"}""") = call("hand_to_user", args)

    /** 跑到等待接管,交回 [back],返回结束状态和交回后的那次模型请求里的最后一条消息。 */
    private suspend fun TestScope.handBack(
        back: HandBack, main: FakeModel = FakeModel(tools(takeover()), finish()),
        verifier: Verifier? = null, sink: RunSink = RunSink.NONE,
    ): Pair<TaskState, AgentLoop> {
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink, verifier = verifier)
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertTrue(l.state.value.toString(), l.state.value is TaskState.WaitingTakeover)
        l.resumeAfterTakeover(back)
        return run.await() to l
    }

    private fun FakeModel.takeoverResult(): JsonObject {
        val r = requests[1].withoutRuntime().last()
        assertEquals(Role.Tool, r.role)
        return Json.parseToJsonElement(r.parts.filterIsInstance<Part.ToolResult>().single().content).jsonObject
    }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test fun expressPaymentRefusalThenActualPaymentTakeoverKeepsMerchantUntouched() = runTest {
        var dispatches = 0
        val screen = object : ai.xianhuang.agent.core.uistate.ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ai.xianhuang.agent.core.uistate.ScreenSnapshot("s1", "merchant", listOf(
                ai.xianhuang.agent.core.uistate.UiElement("@e1", "button", "极速支付", 500, 900, listOf(0, 800, 999, 999), null, true, false, false),
            ), 1000, 1000)
            override suspend fun peek() = snapshot()
            override suspend fun tapRef(ref: String, snapshotId: String): ai.xianhuang.agent.core.uistate.ActionResult {
                dispatches++
                return ai.xianhuang.agent.core.uistate.ActionResult.Ok(changed = true)
            }
        }
        val main = FakeModel(
            tools(call("phone_observe")),
            tools(call("phone_tap", """{"ref":"@e1","snapshotId":"s1"}""")),
            tools(takeover("""{"reason":"payment","message":"请本人确认付款","item":"合成商品×1","amount":"¥12","address":"合成地址"}""")),
            finish(),
        )
        val sink = ListSink()
        val l = AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink)
        val run = async { l.run("购买合成商品") }
        advanceUntilIdle()
        assertTrue(l.state.value.toString(), l.state.value is TaskState.WaitingTakeover)
        assertEquals("payment", (l.state.value as TaskState.WaitingTakeover).reason)
        assertEquals(0, dispatches)
        assertTrue(sink.events.any { it is RunEvent.ModelReply && it.tool == "hand_to_user" })
        l.resumeAfterTakeover(HandBack(HandBackOutcome.skipped))
        run.await()
        assertEquals(0, dispatches)
    }

    @Test fun paymentFieldsCarriedToState() = runTest {
        val main = FakeModel(tools(takeover("""{"reason":"payment","message":"请付款","item":"咖啡豆 500g ×1","amount":"¥89.00","address":"上海市某路 1 号"}""")), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertEquals(TaskState.WaitingTakeover("payment", "请付款", item = "咖啡豆 500g ×1", amount = "¥89.00", address = "上海市某路 1 号"), l.state.value)
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete))
        run.await()
    }

    @Test fun replyRecordedOnceOnNormalHandBack() = runTest {
        val sink = ListSink()
        handBack(HandBack(HandBackOutcome.complete), sink = sink)
        assertEquals(1, sink.events.count { it is RunEvent.ModelReply && it.tool == "hand_to_user" })
    }

    @Test fun completeResultHasNoteAndCounts() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        val sink = ListSink()
        val (end, _) = handBack(HandBack(HandBackOutcome.complete, durationMs = 4200, inputCount = 3, stoppedAt = "订单详情"), main, sink = sink)
        ai.xianhuang.agent.core.testing.assertAnswered(ANSWER, end)
        val r = main.takeoverResult()
        assertTrue(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("complete", r.s("outcome"))
        assertEquals("4200", r.s("durationMs")); assertEquals("3", r.s("inputCount")); assertEquals("订单详情", r.s("stoppedAt"))
        assertEquals(UserExchange.HANDBACK_NOTE, r.s("note"))
        assertNull(r["instruction"])
        val ev = sink.events.filterIsInstance<RunEvent.Takeover>().single()
        assertEquals(RunEvent.Takeover(ev.atMs, "login", "complete", 4200, 3), ev)
    }

    @Test fun skippedIsNotSuccess() = runTest {
        // 跳过后模型直接回答:付款是不可逆的事,另请核查;核查器拿到的动作清单写明接管被跳过,判不通过,回答标成未确认
        val main = FakeModel(tools(takeover("""{"reason":"payment","message":"请付款","amount":"¥89.00"}""")), finish(), finish(), finish())
        val checker = FakeModel(text(FAIL), text(FAIL), text(FAIL))
        val (end, _) = handBack(HandBack(HandBackOutcome.skipped), main, verifier = Verifier(checker, null))
        val r = main.takeoverResult()
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("skipped", r.s("outcome")); assertEquals("takeover_skipped", r.s("reason"))
        assertEquals("false", r.s("counts_as_failure")); assertEquals(UserExchange.SKIPPED_NOTE, r.s("note"))
        assertTrue(r["skippedByUser"]!!.jsonPrimitive.boolean)
        val verifierPrompt = checker.requests.first().joinToString("\n") { m -> m.parts.filterIsInstance<Part.Text>().joinToString { it.text } }
        assertTrue(verifierPrompt, "hand_to_user(payment) 接管被跳过" in verifierPrompt)
        assertTrue(end.toString(), end is TaskState.Succeeded && !end.verified && end.unconfirmed.isNotEmpty())
    }

    @Test fun waitingWithinTheLimitKeepsTheSameRunAlive() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val run = async { l.run("t") }
        advanceUntilIdle()
        val waiting = l.state.value
        // 接管的时限由界面一侧的 Takeover 计(到时交回 timeout);核心自己不在中途结束
        advanceTimeBy(16 * 60_000L)
        assertTrue(run.isActive)
        assertEquals(waiting, l.state.value)
        assertTrue(main.requests.size == 1)
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete))
        ai.xianhuang.agent.core.testing.assertAnswered(ANSWER, run.await())
        assertEquals("complete", main.takeoverResult().s("outcome"))
    }

    @Test fun nobodyTookOverWrapsUpAndEnds() = runTest {
        // 等接管到时限没人理:收尾一轮交代停在哪一步,任务结束(不占着名额挡别的对话)
        val main = FakeModel(tools(takeover()), finish())
        val sink = ListSink()
        val (end, _) = handBack(HandBack(HandBackOutcome.timeout), main, sink = sink)
        ai.xianhuang.agent.core.testing.assertAnswered(ANSWER, end)
        assertEquals(2, main.requests.size)
        assertTrue(main.offeredTools[1].toString(), main.offeredTools[1].all { it == "end_not_done" })
        val last = ContextBuilder.bodyOf(main.requests[1].last()).orEmpty()
        assertTrue(last, "did not answer or take over within the time limit" in last)
        assertTrue(sink.events.any { it is RunEvent.State && it.name == "user_absent" })
    }

    @Test fun skippedTakeoverDoesNotWrapUp() = runTest {
        // 用户点了「跳过」是回答,不是不在:照常往下做
        val main = FakeModel(tools(takeover()), tools(call("phone_list_apps")), finish(), finish())
        handBack(HandBack(HandBackOutcome.skipped), main)
        assertTrue(main.requests.size >= 3)
    }

    @Test fun skippedTellsModelNotToRetryAnotherWay() = runTest {
        // 用户点「跳过」:单独一句说明(不要换办法完成它),不是超时那句「换个办法」
        val main = FakeModel(tools(takeover()), finish())
        handBack(HandBack(HandBackOutcome.skipped), main)
        val r = main.takeoverResult()
        assertEquals(UserExchange.SKIPPED_NOTE, r.s("note"))
        assertTrue(r["skippedByUser"]!!.jsonPrimitive.boolean)
        assertTrue(UserExchange.SKIPPED_NOTE, "Do not try to get it done any other way" in UserExchange.SKIPPED_NOTE)
        assertFalse("try another way" in UserExchange.SKIPPED_NOTE)
    }

    @Test fun skippedCaptchaOnlySkipsTheStepNotTheTask() = runTest {
        // 0.6.14 S6:人机验证卡上点「跳过」只是跳过这一步:先看屏、能换路就接着做,不能当成放弃任务直接收尾
        val main = FakeModel(tools(takeover("""{"reason":"captcha","message":"请完成验证"}""")), finish())
        handBack(HandBack(HandBackOutcome.skipped), main)
        val r = main.takeoverResult()
        assertEquals("skipped", r.s("outcome")); assertTrue(r["skippedByUser"]!!.jsonPrimitive.boolean)
        assertEquals(UserExchange.SKIPPED_STEP_NOTE, r.s("note"))
        assertTrue("does not mean giving up the task" in UserExchange.SKIPPED_STEP_NOTE)
        assertTrue("Read the screen first" in UserExchange.SKIPPED_STEP_NOTE)
        // 登录、付款的跳过照旧:不换法子再做
        val login = FakeModel(tools(takeover()), finish())
        handBack(HandBack(HandBackOutcome.skipped), login)
        assertEquals(UserExchange.SKIPPED_NOTE, login.takeoverResult().s("note"))
    }

    @Test fun loginSkippedOnceIsNotHandedOverAgainForTheSameApp() = runTest {
        // 同一 run 里同一 App 的登录被跳过后,再交给用户登录:不弹卡,直接回已跳过
        val main = FakeModel(tools(takeover()), tools(takeover()), finish())
        val sink = ListSink()
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink)
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertTrue(l.state.value is TaskState.WaitingTakeover)
        l.resumeAfterTakeover(HandBack(HandBackOutcome.skipped))
        advanceUntilIdle()
        ai.xianhuang.agent.core.testing.assertAnswered(ANSWER, run.await())
        assertEquals(3, main.requests.size)
        val again = Json.parseToJsonElement(main.requests[2].withoutRuntime().last().parts.filterIsInstance<Part.ToolResult>().single().content).jsonObject
        assertEquals("skipped", again.s("outcome")); assertEquals("com.x", again.s("app"))
        assertTrue(again["alreadySkipped"]!!.jsonPrimitive.boolean); assertTrue(again["skippedByUser"]!!.jsonPrimitive.boolean)
        assertEquals(UserExchange.SKIPPED_AGAIN_NOTE, again.s("note"))
        assertEquals(1, sink.events.count { it is RunEvent.State && it.name == "waiting_takeover" })
        assertTrue(sink.events.any { it is RunEvent.State && it.name == "takeover_already_skipped" })
    }

    @Test fun skippedLoginDoesNotBlockOtherReasons() = runTest {
        // 跳过的是登录;同一 App 的付款等别的原因照常交给用户
        val main = FakeModel(tools(takeover()), tools(takeover("""{"reason":"captcha","message":"请过验证"}""")), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.resumeAfterTakeover(HandBack(HandBackOutcome.skipped))
        advanceUntilIdle()
        assertTrue(l.state.value.toString(), l.state.value is TaskState.WaitingTakeover)
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete))
        run.await()
    }

    @Test fun timeoutResultShape() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        handBack(HandBack(HandBackOutcome.timeout), main)
        val r = Json.parseToJsonElement(main.requests[1].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().single().content).jsonObject
        assertFalse(r["ok"]!!.jsonPrimitive.boolean)
        assertEquals("timeout", r.s("outcome")); assertEquals("takeover_timeout", r.s("reason"))
        assertEquals("false", r.s("counts_as_failure")); assertEquals(UserExchange.NO_HANDBACK_NOTE, r.s("note"))
        assertNull(r["skippedByUser"])
        assertNull(r["durationMs"])
    }

    @Test fun userFinishedAddsVerifyOnlyRule() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        handBack(HandBack(HandBackOutcome.complete, userFinished = true), main)
        val r = main.takeoverResult()
        assertEquals("complete", r.s("outcome")); assertEquals("true", r.s("userFinished"))
        assertEquals(UserExchange.HANDBACK_NOTE, r.s("note"))
        assertEquals(UserExchange.USER_FINISHED_PROMPT, r.s("instruction"))
    }

    @Test fun paymentSeenTellsModelToCheckTheOrder() = runTest {
        val sink = ListSink()
        val main = FakeModel(tools(takeover("""{"reason":"payment","message":"请付款","amount":"¥418.00"}""")), finish())
        handBack(HandBack(HandBackOutcome.complete, paidAmount = "¥418.00", paidPhrase = "支付成功"), main, sink = sink)
        val r = main.takeoverResult()
        assertEquals("complete", r.s("outcome")); assertEquals("true", r.s("paymentSeen"))
        assertEquals("支付成功 ¥418.00", r.s("seenOnScreen"))
        assertTrue(r.s("instruction").contains("¥418.00") && r.s("instruction").contains("merchant app"))
        assertEquals("payment_seen", sink.events.filterIsInstance<RunEvent.Takeover>().single().outcome)
    }

    @Test fun takeoverResultPairsWithCall() = runTest {
        val c = takeover()
        val main = FakeModel(tools(c), finish())
        handBack(HandBack(HandBackOutcome.complete), main)
        val history = main.requests[1].withoutRuntime()
        val i = history.indexOfFirst { m -> m.parts.any { it is Part.ToolCall && it.id == c.id } }
        val result = history[i + 1].parts.filterIsInstance<Part.ToolResult>().single()
        assertEquals(c.id, result.callId)
        assertTrue(result.content, "\"outcome\":\"complete\"" in result.content)
        // 交回结果就是工具结果,后面不再另起一条用户消息
        assertEquals(i + 2, history.size)
    }

    @Test fun abortedCancelsTask() = runTest {
        val sink = ListSink()
        val (end, l) = handBack(HandBack(HandBackOutcome.aborted), sink = sink)
        // 取消了也留下这次模型回复,且记在等待接管之前
        val reply = sink.events.indexOfFirst { it is RunEvent.ModelReply && it.tool == "hand_to_user" }
        assertTrue(sink.events.toString(), reply >= 0)
        assertTrue(reply < sink.events.indexOfFirst { it is RunEvent.State && it.name == "waiting_takeover" })
        assertEquals(TaskState.Cancelled, end)
        assertEquals(TaskState.Cancelled, l.state.value)
    }

    @Test fun legacyNoteWrapperStillHandsBack() = runTest {
        val main = FakeModel(tools(takeover()), finish())
        val l = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE")
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.resumeAfterTakeover(AgentLoop.USER_FINISHED_NOTE)
        run.await()
        val r = main.takeoverResult()
        assertEquals("complete", r.s("outcome")); assertEquals(UserExchange.USER_FINISHED_PROMPT, r.s("instruction"))
    }
}
