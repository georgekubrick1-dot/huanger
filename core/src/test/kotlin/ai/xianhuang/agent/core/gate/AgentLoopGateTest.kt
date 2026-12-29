package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.action.ApprovalSettings
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.SpeedFlags
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.vision.FRAME_A
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.vision.says
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

/**
 * 和张三的聊天页:标题、输入框、右下角按钮,聊天里有一笔要付的「转账 ¥25」:屏上有应付金额,这里的「提交订单」就要花钱,询问时要先同意。
 * 没打字时按钮是「+」,打了字变成「提交订单」(很多聊天 App 这样)。
 * [snapshot] 登记读屏(编号 s1、s2…),[peek] 不登记(编号 p1、p2…)。
 */
private class ChatScreen(var app: String = "com.chat") : ScreenPort {
    val taps = mutableListOf<String>()
    var reads = 0
    var peeks = 0
    var typed = ""
    var png: ByteArray? = null
    /** 第几次之后的 peek 读不到屏。 */
    var peekFailsAfter = Int.MAX_VALUE
    /** 自绘界面:读屏一个元素也没有。 */
    var blank = false
    /** 替换第三个按钮上的字(例如付款按钮)。 */
    var button: String? = null
    private fun read(id: String) = ScreenSnapshot(id, app, if (blank) emptyList() else listOf(
        UiElement("@e1", "text", "张三", 500, 100, listOf(0, 0, 999, 80), null, false, false, false),
        UiElement("@e2", "edit", typed.ifEmpty { "发消息" }, 400, 2300, listOf(0, 900, 790, 999), null, true, true, false, hint = typed.isEmpty()),
        UiElement("@e3", "button", button ?: if (typed.isEmpty()) "+" else "提交订单", 950, 2300, listOf(800, 900, 990, 990), null, true, false, false),
        UiElement("@e4", "text", "转账 ¥25", 500, 1000, listOf(0, 400, 600, 460), null, false, false, false),
        UiElement("@e5", "text", "订单提交后仍需手动付款，不会自动扣款", 500, 700, listOf(0, 600, 999, 790), null, false, false, false),
    ), 1080, 2400)
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot {
        if (peeks >= peekFailsAfter) throw IllegalStateException("screen unreadable")
        return read("p${++peeks}")
    }
    override suspend fun screenshotPng(): ByteArray? = png
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { typed = text; return ActionResult.Ok(changed = true) }
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf("com.chat" to "Chat")
}

private class ListSink : RunSink {
    val events = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { events += e }
}

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("g${++seq}", name, args)
private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
private const val DONE = "发好了"
private val OBSERVE get() = tools(call("phone_observe"))
private val FINISH get() = ai.xianhuang.agent.core.testing.answerReply("发好了")
private val TYPE get() = tools(call("phone_type_text", """{"text":"明天见","ref":"@e2","snapshotId":"s1"}"""))
private fun tapSend(snapshot: String = "s1") = tools(call("phone_tap", """{"ref":"@e3","snapshotId":"$snapshot"}"""))
private fun ask(action: String = "order", target: String = " 张三 ", content: String = "明天见") =
    tools(call("request_confirmation", """{"action":"$action","target":"$target","content":"$content","amount":"¥25","app":"com.chat"}"""))
private fun failure(msg: String) = tools(call("end_not_done", """{"message":"$msg"}"""))

/** 第 [i] 次请求里最后一条工具结果。 */
private fun FakeModel.result(i: Int): JsonObject =
    Json.parseToJsonElement(requests[i].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content).jsonObject

private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

/** 每一步按到目前为止的对话算出回复:@vN 的 snapshotId 是随机的,要从上一次工具结果里取。 */
private class StepModel(vararg steps: (List<Message>) -> ModelReply) : ChatModel {
    override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
    private val steps = steps.toMutableList()
    val results = mutableListOf<JsonObject>()
    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        messages.lastOrNull { it.role == Role.Tool }?.parts?.filterIsInstance<Part.ToolResult>()?.firstOrNull()
            ?.let { results += Json.parseToJsonElement(it.content).jsonObject }
        return steps.removeAt(0)(messages)
    }
}

private fun step(r: ModelReply): (List<Message>) -> ModelReply = { r }
private fun locate(target: String, text: String) = step(tools(call("phone_find_visually", """{"target":"$target","text":"$text"}""")))
private fun StepModel.tapLocated(): (List<Message>) -> ModelReply = {
    val r = results.last()
    tools(call("phone_tap", """{"ref":"${r.s("ref")}","snapshotId":"${r.s("snapshotId")}"}"""))
}

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopGateTest {
    @org.junit.After fun resetRules() { Rules.overrides = { emptyMap() } }
    private fun loop(m: FakeModel, s: ChatScreen, sink: RunSink = RunSink.NONE, gate: ConfirmationGate? = ConfirmationGate(), maxSteps: Int = 60) =
        AgentLoop(m, toolDispatcher(s), "BASE", maxSteps = maxSteps, sink = sink, confirmations = gate)

    @Test fun blockedWithoutConfirmation() = runTest {
        val s = ChatScreen(); val sink = ListSink()
        val m = FakeModel(OBSERVE, TYPE, tapSend(), tools(call("phone_type_text", """{"text":"明天见","pressEnter":true}""")), failure("没发"))
        assertEquals(TaskState.Failed("没发", FailKind.GaveUp), loop(m, s, sink).run("给张三发明天见"))
        assertTrue(s.taps.isEmpty())
        // 模型手里的读屏(s1)上按钮还是「+」,此刻已变成「提交订单」:按此刻的判
        val r = m.result(3)
        assertEquals("false", r.s("ok")); assertEquals("confirmation_required", r.s("error"))
        assertEquals("order", r.s("action")); assertEquals("提交订单", r.s("matched"))
        assertTrue(r.s("message").startsWith("This step spends money (order), so it was not run. First call request_confirmation"))
        assertTrue(r.s("message"), "uses it up whether it succeeds or not" in r.s("message"))
        // 打字后回车是发送:发消息不花钱,屏上有金额也照常做
        assertEquals(null, m.result(4)["error"])
        assertTrue("request_confirmation" in m.offeredTools[0])
        assertEquals(listOf("required"), sink.events.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    // C1:读屏后界面变了(「+」变「提交订单」),不带 target 的坐标点击也要拦
    @Test fun coordinateTapJudgedOnFreshScreen() = runTest {
        val s = ChatScreen()
        val m = FakeModel(OBSERVE, tools(call("phone_tap", """{"x":900,"y":950}""")), TYPE, tools(call("phone_tap", """{"x":900,"y":950}""")), failure("没发"))
        loop(m, s).run("t")
        assertEquals("「+」照常点", 1, s.taps.size)
        assertEquals("confirmation_required", m.result(4).s("error"))
        assertEquals(1, s.taps.size)
    }

    @Test fun allowedOnceAfterApproval() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val s = ChatScreen(); val sink = ListSink()
        val m = FakeModel(OBSERVE, TYPE, ask(), tapSend(), tapSend(), FINISH)
        val l = loop(m, s, sink)
        val run = async { l.run("给张三发明天见") }
        advanceUntilIdle()
        assertEquals(TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "张三", "明天见", "¥25", "com.chat")), l.state.value)
        l.answerConfirmation(true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals("true", m.result(3).s("approved"))
        assertTrue("uses it up whether it succeeds or not" in m.result(3).s("message"))
        assertEquals(listOf("@e3"), s.taps)
        assertEquals("confirmation_required", m.result(5).s("error"))
        assertEquals(listOf(null, "approved", "required"), sink.events.filterIsInstance<RunEvent.Confirmation>().map { it.decision })
    }

    // C3:同意绑定申报内容,中间点了别处就作废
    @Test fun approvalBoundToRequestAndNextAction() = runTest {
        val s = ChatScreen()
        val m = FakeModel(OBSERVE, TYPE, ask(target = "李四"), tapSend(), ask(), tools(call("phone_tap", """{"x":500,"y":40}""")), tapSend(), failure("没发"))
        val l = loop(m, s)
        val run = async { l.run("t") }
        advanceUntilIdle(); l.answerConfirmation(true)
        advanceUntilIdle(); l.answerConfirmation(true)
        run.await()
        val r = m.result(4)
        assertEquals("confirmation_mismatch", r.s("error"))
        assertTrue(r.s("message"), "call request_confirmation again" in r.s("message"))
        // 第二次同意后先点了标题(放行执行),同意作废,再点发送又要确认
        assertEquals("confirmation_required", m.result(7).s("error"))
        assertEquals(1, s.taps.size)
    }

    /**
     * 0.7.3.4 真机 F-04:删除确认卡上选了「拒绝」,模型如实 end_not_done 收尾时被「这一步可以交给用户」的提示推着
     * 出了「请你处理」卡,让用户自己去点删除。用户拒绝过之后,收尾是用户的决定,不再给这条提示;没拒绝过的照旧提示一次。
     */
    @Test fun afterTheUserRefusesGivingUpIsNotNudgedToHandTheSameStepOver() = runTest {
        val launch = { tools(call("phone_launch_app", """{"package":"com.chat"}""")) }
        // 对照:App 开着、没人拒绝过,放弃前照旧提示一次交给用户
        val control = ListSink()
        val plain = FakeModel(launch(), failure("发不出去"), failure("还是发不出去"))
        assertEquals(TaskState.Failed("还是发不出去", FailKind.GaveUp), loop(plain, ChatScreen(), control).run("给张三发明天见"))
        assertEquals(1, control.events.filterIsInstance<RunEvent.State>().count { it.name == "handoff_nudged" })
        // 用户在确认卡上拒绝之后收尾:不提示,直接按用户的决定结束
        val sink = ListSink(); val s = ChatScreen()
        val m = FakeModel(launch(), OBSERVE, TYPE, ask(), failure("你拒绝了，没有发送，消息还在输入框里"))
        val l = loop(m, s, sink)
        val run = async { l.run("给张三发明天见") }
        advanceUntilIdle()
        l.answerConfirmation(false)
        assertEquals(TaskState.Succeeded("你拒绝了，没有发送，消息还在输入框里", verified = false, reviewed = false, stop = ai.xianhuang.agent.core.agent.StopKind.UserDropped), run.await())
        assertTrue(sink.events.filterIsInstance<RunEvent.State>().none { it.name == "handoff_nudged" })
        assertTrue(m.requests.flatMap { r -> r.flatMap { it.parts } }.filterIsInstance<Part.Text>().none { "Before giving up" in it.text })
        assertTrue(s.taps.isEmpty())
    }

    @Test fun declinedReturnsErrorAndModelStops() = runTest {
        val s = ChatScreen()
        val m = FakeModel(OBSERVE, TYPE, ask(), tapSend(), ask(target = "张三"), failure("用户没同意,没有发送"))
        val l = loop(m, s)
        val run = async { l.run("给张三发明天见") }
        advanceUntilIdle()
        l.answerConfirmation(false)
        // 用户不同意后如实收尾:是用户的决定,不记成失败(不弹恢复卡)
        assertEquals(TaskState.Succeeded("用户没同意,没有发送", verified = false, reviewed = false, stop = ai.xianhuang.agent.core.agent.StopKind.UserDropped), run.await())
        assertEquals("confirmation_declined", m.result(3).s("error"))
        // 0.7.3.5(真机 F-04):用户在卡上拒绝的说明写清拒绝的是这件事本身,换一条路、让用户代做都算同一件事;如实说没做、东西还在
        val refused = m.result(3).s("message")!!
        assertTrue(refused, refused.startsWith("The user refused this operation on the confirmation card, so it was not done"))
        assertTrue(refused, "not about who performs it or by which route" in refused && "hand_to_user card that has the user do the step by hand" in refused)
        assertTrue(refused, "the item is still there" in refused && "ends the task" in refused)
        assertEquals("confirmation_required", m.result(4).s("error"))
        // M2:同一 App 同类操作不再问,直接拒
        assertEquals("confirmation_declined", m.result(5).s("error"))
        assertTrue(s.taps.isEmpty())
    }

    @Test fun blockDoesNotTripFailureCircuit() = runTest {
        val s = ChatScreen()
        val taps = listOf(800 to 900, 850 to 900, 900 to 900, 950 to 900, 800 to 950, 850 to 950)
            .map { (x, y) -> tools(call("phone_tap", """{"x":$x,"y":$y}""")) }
        val m = FakeModel(OBSERVE, TYPE, *taps.toTypedArray(), FINISH)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m, s).run("t"))
        assertTrue(s.taps.isEmpty())
        for (i in 3..8) {
            val res = m.result(i)
            assertEquals("confirmation_required", res.s("error"))
            assertFalse(res.toString(), "too_many_failures" in res.toString())
        }
    }

    @Test fun mismatchWhenDeclaredAppIsNotOnScreen() = runTest {
        val s = ChatScreen(app = "com.other")
        val m = FakeModel(OBSERVE, ask(), FINISH)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m, s).run("t"))
        assertEquals("confirmation_mismatch", m.result(2).s("error"))
        // M4:核对前台用 peek,不登记编号
        assertEquals(1, s.reads)
    }

    // I1
    @Test fun paymentRequestIsRefused() = runTest {
        val s = ChatScreen()
        val m = FakeModel(OBSERVE, ask(action = "pay"), FINISH)
        val l = loop(m, s)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("t"))
        val r = m.result(2)
        assertEquals("payment_requires_takeover", r.s("error"))
        assertTrue(r.s("message"), "hand_to_user" in r.s("message"))
    }

    @Test fun payTapBlockedPointsToTakeoverOnly() = runTest {
        val s = ChatScreen().apply { button = "立即支付" }
        val m = FakeModel(OBSERVE, tapSend(), FINISH)
        loop(m, s).run("t")
        assertTrue(s.taps.isEmpty())
        val r = m.result(2)
        assertEquals("confirmation_required", r.s("error")); assertEquals("pay", r.s("action"))
        val msg = r.s("message")
        // 付款单说一条路:不叫先申请确认再说付款不用它
        assertTrue(msg, "First call request_confirmation" !in msg)
        assertTrue(msg, "hand_to_user" in msg && "reason=payment" in msg)
        assertTrue(msg, "item" in msg && "amount" in msg && "address" in msg)
    }

    @Test fun cancelWhileWaitingConfirmation() = runTest {
        val m = FakeModel(OBSERVE, ask())
        val l = loop(m, ChatScreen())
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertTrue(l.state.value is TaskState.WaitingConfirmation)
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, l.state.value)
    }

    @Test fun waitingDoesNotUseSteps() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val s = ChatScreen()
        val l = loop(FakeModel(OBSERVE, TYPE, ask(), tapSend(), FINISH), s, maxSteps = 5)
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.answerConfirmation(true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals(listOf("@e3"), s.taps)
    }

    @Test fun approvalDoesNotCarryToNextTask() = runTest {
        val s = ChatScreen()
        // 同意了却没发就要交回答:先被提醒一次,第二次照常收下
        val m = FakeModel(OBSERVE, TYPE, ask(), FINISH, FINISH, OBSERVE, tapSend("s2"), FINISH)
        val l = loop(m, s)
        val first = async { l.run("t1") }
        advanceUntilIdle()
        l.answerConfirmation(true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, first.await())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("t2"))
        assertTrue(s.taps.isEmpty())
        assertEquals("confirmation_required", m.result(7).s("error"))
    }

    // 唐煜 XH1-003:上一轮(另一个 run)16:32 比价读到 ¥22,这一轮申报 ¥25:确认卡带上价格变化,结果里也写
    @Test fun confirmationCarriesPriceChangeFromEarlierRun() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val s = ChatScreen()
        val zone = java.time.ZoneId.systemDefault()
        val readAt = java.time.LocalDateTime.of(2026, 11, 10, 16, 32).atZone(zone).toInstant().toEpochMilli()
        val prior = listOf(ai.xianhuang.agent.core.agent.Turn("比比价", "张三那家 22 元最低", "succeeded",
            prices = listOf(ai.xianhuang.agent.core.general.PriceQuote("张三 · 明天见", 22.0, readAt, ""),
                ai.xianhuang.agent.core.general.PriceQuote("李四 · 明天见", 24.0, readAt, ""))))
        val m = FakeModel(OBSERVE, TYPE, ask(), tapSend(), FINISH)
        val l = loop(m, s)
        val run = async { l.run("直接下单", prior) }
        advanceUntilIdle()
        val waiting = l.state.value as TaskState.WaitingConfirmation
        assertEquals(ai.xianhuang.agent.core.general.PriceChange("张三 · 明天见", 22.0, readAt, 25.0), waiting.request.priceChange)
        l.answerConfirmation(true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals("16:32 ¥22 → ¥25", m.result(3).s("priceChange"))
    }

    // 没比过价(或同价)时确认卡照旧,不写变化
    @Test fun confirmationWithoutEarlierTableHasNoPriceChange() = runTest {
        val s = ChatScreen()
        val prior = listOf(ai.xianhuang.agent.core.agent.Turn("比比价", "25 元", "succeeded",
            prices = listOf(ai.xianhuang.agent.core.general.PriceQuote("张三 · 明天见", 25.0, 1L, ""))))
        for (turns in listOf(emptyList(), prior)) {
            val m = FakeModel(OBSERVE, TYPE, ask(), tapSend(), FINISH)
            val l = loop(m, s)
            val run = async { l.run("直接下单", turns) }
            advanceUntilIdle()
            assertEquals(null, (l.state.value as TaskState.WaitingConfirmation).request.priceChange)
            l.answerConfirmation(true)
            run.await()
            assertFalse("priceChange" in m.result(3))
        }
    }

    // 价格表的行由宿主按时钟记下读到的时刻;任务结束后整张表可随这一轮存下
    @Test fun priceTableStampsReadTimeAndIsKeptForTheTurn() = runTest {
        val s = ChatScreen()
        val zone = java.time.ZoneId.systemDefault()
        val t0 = java.time.LocalDateTime.of(2026, 11, 10, 16, 32).atZone(zone).toInstant().toEpochMilli()
        val m = FakeModel(
            tools(call("price_table", """{"option":"美团 · 特价车","price":26.1,"source":"打车页","extraFees":"约 17 元高速费需另行支付"}""")),
            // 假屏上读不到这些数:收尾核对退回一次,第二次照收
            ai.xianhuang.agent.core.testing.answerReply("16:32 美团特价车一口价 26.1 元,另付约 17 元高速费,以下单时为准。"),
            ai.xianhuang.agent.core.testing.answerReply("16:32 美团特价车一口价 26.1 元,另付约 17 元高速费,以下单时为准。"),
        )
        val l = AgentLoop(m, toolDispatcher(s), "BASE", maxSteps = 60, confirmations = ConfirmationGate(), clock = { t0 })
        val end = l.run("帮我比比价打车哪家便宜") as TaskState.Succeeded
        assertTrue(end.answer, "另付约 17 元高速费" in end.answer)
        assertEquals("16:32", m.result(1).s("readAt"))
        assertEquals(listOf(ai.xianhuang.agent.core.general.PriceQuote("美团 · 特价车", 26.1, t0, "约 17 元高速费需另行支付")), l.priceQuotes)
        val shown = m.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(shown, "read 16:32" in shown && "extra fees: 约 17 元高速费需另行支付" in shown)
    }

    @Test fun withoutGateNothingIsBlocked() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val s = ChatScreen()
        val m = FakeModel(OBSERVE, TYPE, tapSend(), ask(), FINISH)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m, s, gate = null).run("t"))
        assertEquals(listOf("@e3"), s.taps)
        assertFalse("request_confirmation" in m.offeredTools[0])
        // M5
        assertEquals("unknown_tool", m.result(4).s("error"))
    }

    // M3
    @Test fun unresolvedTapIsLoggedWithWhere() = runTest {
        val sink = ListSink()
        loop(FakeModel(OBSERVE, tools(call("phone_tap", """{"x":500,"y":500}""")), tools(call("phone_tap", """{"ref":"@e3","snapshotId":"gone"}""")), FINISH), ChatScreen(), sink).run("t")
        val logs = sink.events.filterIsInstance<RunEvent.State>().filter { it.name == "gate_unresolved" }.map { it.detail }
        assertEquals(2, logs.size)
        assertEquals("phone_tap x=500,y=500 freshRead=true", logs[0])
        assertEquals("phone_tap ref=@e3 snapshotId=gone age=unknown", logs[1])
    }

    private fun visionLoop(m: ChatModel, s: ChatScreen, vararg vision: Any, approvals: ApprovalSettings = ApprovalSettings.ASK) = AgentLoop(
        m, toolDispatcher(s, vision = VisionService(says(*vision), JvmTestImageOps)), "BASE", confirmations = ConfirmationGate(),
        approvals = approvals,
    )

    private fun lookFor(target: String) = step(tools(call("phone_find_visually", """{"target":"$target"}""")))

    // 自绘界面上(读屏没有元素)看图找到的点:视觉模型看到「发送」,不花钱,直接点
    @Test fun locatedSendOnBlankScreenRunsWithoutAsking() = runTest {
        val s = ChatScreen().apply { png = FRAME_A; blank = true }
        lateinit var m: StepModel
        m = StepModel(lookFor("右下角的图标"), { m.tapLocated()(it) }, step(failure("停")))
        visionLoop(m, s, """{"bbox_2d":[800,900,990,990],"seen":"发送"}""", "是").run("t")
        assertEquals("vision", m.results[0].s("source"))
        assertEquals(1, s.taps.size)
    }

    // 读屏没有文字、视觉模型也没给所见文字:看不出要花钱,照样点
    @Test fun locatedTapWithNothingToJudgeRunsWithoutAsking() = runTest {
        val s = ChatScreen().apply { png = FRAME_A; blank = true }
        lateinit var m: StepModel
        m = StepModel(lookFor("右下角的图标"), { m.tapLocated()(it) }, step(failure("停")))
        visionLoop(m, s, """{"bbox_2d":[800,900,990,990]}""", "是").run("t")
        assertEquals(1, s.taps.size)
    }

    // 裁定:自绘界面上复看确认过的所见文字就是判定依据;没有不可逆的词就放行(留痕)
    @Test fun locatedTapWithHarmlessSeenIsAllowed() = runTest {
        val s = ChatScreen().apply { png = FRAME_A; blank = true }
        val sink = ListSink()
        lateinit var m: StepModel
        m = StepModel(lookFor("开始按钮"), { m.tapLocated()(it) }, step(FINISH))
        val l = AgentLoop(m, toolDispatcher(s, vision = VisionService(says("""{"bbox_2d":[300,400,700,500],"seen":"开始游戏"}""", "是"), JvmTestImageOps)),
            "BASE", sink = sink, confirmations = ConfirmationGate())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("t"))
        assertEquals(1, s.taps.size)
        assertEquals(1, sink.events.filterIsInstance<RunEvent.State>().count { it.name == "gate_unresolved" })
    }

    // 复审 2:看过 phone_describe 之后的坐标点击按看图得来的点对待
    @Test fun coordinateTapAfterDescriptionIsVisionSourced() = runTest {
        val s = ChatScreen().apply { png = FRAME_A; blank = true }
        val desc = tools(call("phone_describe", """{"task":"点右下角","reason":"读屏是空的"}"""))
        val m = FakeModel(desc, tools(call("phone_tap", """{"x":900,"y":950}""")), tools(call("phone_tap", """{"x":900,"y":950,"target":"右下角图标"}""")), failure("停"))
        visionLoop(m, s, "[屏幕] 自绘页面").run("t")
        val noTarget = m.result(2)
        assertEquals("invalid_arguments", noTarget.s("error")); assertTrue("target" in noTarget.s("message"))
        // 看不出要花钱:照样点
        assertEquals(1, s.taps.size)
    }

    // 0.7.3.20:没写 target、写了这一步的用意:用意就是「点的是什么」,照点;用意说的是付款,照付款拦(vivo-phigros 几次原样)
    @Test fun reasonNamesTheCoordinateTapAfterDescription() = runTest {
        for ((reason, tapped) in listOf("点右上角的设置图标" to 1, "点「立即支付 ¥25」按钮" to 0)) {
            val s = ChatScreen().apply { png = FRAME_A; blank = true }
            val desc = tools(call("phone_describe", """{"task":"看看有什么","reason":"读屏是空的"}"""))
            val m = FakeModel(desc, tools(call("phone_tap", """{"x":900,"y":950,"reason":"$reason"}""")), failure("停"))
            visionLoop(m, s, "[屏幕] 自绘页面").run("t")
            assertEquals(reason, tapped, s.taps.size)
            assertTrue(m.result(2).toString(), "invalid_arguments" !in m.result(2).toString())
        }
    }

    @Test fun coordinateTapAfterDescriptionOnNamedElementIsAllowed() = runTest {
        val s = ChatScreen().apply { png = FRAME_A }
        val desc = tools(call("phone_describe", """{"task":"看聊天对象","reason":"确认"}"""))
        val m = FakeModel(OBSERVE, desc, tools(call("phone_tap", """{"x":500,"y":40,"target":"标题 张三"}""")), FINISH)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, visionLoop(m, s, "[屏幕] 聊天页").run("t"))
        assertEquals(1, s.taps.size)
    }

    // M6:phone_find_visually 找到的 @vN 也按那一点上的元素判
    @Test fun locatedTapIsGated() = runTest {
        val s = ChatScreen().apply { png = FRAME_A }
        lateinit var m: StepModel
        m = StepModel(step(OBSERVE), step(TYPE), locate("提交订单按钮", "提交订单"), { m.tapLocated()(it) }, step(failure("没发")))
        assertEquals(TaskState.Failed("没发", FailKind.GaveUp), visionLoop(m, s).run("给张三发明天见"))
        assertEquals("@v1", m.results[2].s("ref"))
        assertEquals("confirmation_required", m.results[3].s("error"))
        assertEquals("order", m.results[3].s("action"))
        assertTrue(s.taps.isEmpty())
    }

    @Test fun harmlessLocatedTapIsAllowed() = runTest {
        val s = ChatScreen().apply { png = FRAME_A }
        lateinit var m: StepModel
        m = StepModel(step(OBSERVE), locate("聊天标题", "张三"), { m.tapLocated()(it) }, step(FINISH))
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, visionLoop(m, s).run("t"))
        assertEquals(listOf("540,96"), s.taps)
    }

    // 那一点此刻读不到屏:看不出要花钱,照样点
    @Test fun locatedTapRunsWhenScreenUnreadable() = runTest {
        val s = ChatScreen().apply { png = FRAME_A; peekFailsAfter = 1 }
        lateinit var m: StepModel
        m = StepModel(step(OBSERVE), locate("聊天标题", "张三"), { m.tapLocated()(it) }, step(FINISH))
        visionLoop(m, s).run("t")
        assertEquals(1, s.taps.size)
    }

    // 申报必须带金额(只有花钱要同意)
    @Test fun requestNeedsAmount() = runTest {
        val noAmount = tools(call("request_confirmation", """{"action":"order","target":"耳机","content":"买一副耳机","app":"com.chat"}"""))
        val m = FakeModel(OBSERVE, noAmount, FINISH)
        loop(m, ChatScreen()).run("t")
        val r = m.result(2)
        assertEquals("invalid_arguments", r.s("error"))
        assertTrue(r.s("message"), "amount" in r.s("message"))
    }

    // 有同意在手时不收 do_steps:先单独做已同意的那一步,同意不会被批里的步用掉
    @Test fun approvalRejectsDoStepsUpFront() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val s = ChatScreen()
        val batch = tools(call("do_steps", """{"steps":[{"tool":"phone_tap","args":{"ref":"@e3","snapshotId":"s1"}},{"tool":"phone_back","args":{}}]}"""))
        val m = FakeModel(OBSERVE, TYPE, ask(), batch, tapSend(), FINISH)
        val l = AgentLoop(m, toolDispatcher(s), "BASE", confirmations = ConfirmationGate(), flags = SpeedFlags(batchSteps = true))
        val run = async { l.run("给张三发明天见") }
        advanceUntilIdle()
        l.answerConfirmation(true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals("approved_step_first", m.result(4).s("error"))
        assertTrue(m.result(4).s("message").startsWith("Do the approved step on its own first"))
        assertEquals(listOf("@e3"), s.taps)
    }
}
