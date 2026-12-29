package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.action.AskFirstConfirm
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.execution
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.order.OrderCardCheck
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.1.2 下单保险(用户问题报告 11-20,iQOO 真机淘宝 / 美团 / 拼多多):
 * 0 拦下不崩;4 防重复下单按页面判断、再付一笔走确认卡;5 卡上选项不当预算;3 订单卡提醒看事实;7 接手后只答一遍。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderGuard0712Test {
    @org.junit.After fun resetRules() { Rules.overrides = { emptyMap() } }
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("g${++seq}", name, args)
    private fun tools(vararg calls: Part.ToolCall) = ModelReply(calls.toList(), StopReason.ToolUse, null)
    private fun finish(s: String = "办好了") = ai.xianhuang.agent.core.testing.answerReply(s)
    private val tap = """{"ref":"@e1","snapshotId":"s1"}"""
    private class ListSink : RunSink {
        val events = mutableListOf<RunEvent>()
        override fun event(e: RunEvent) { events += e }
    }

    private fun el(id: String, name: String, click: Boolean, y: Int) =
        UiElement(id, if (click) "button" else "text", name, 500, y, listOf(0, y - 50, 999, y + 50), null, click, false, false)

    /**
     * 确认订单页:「提交订单」按钮 + 实付金额。[placesOrder] 为 true 时点了提交就到下单成功页(页面上出订单编号),
     * 为 false 时点完还停在确认订单页(没下成单)。[manual] 页面写明提交后仍需手动付款(不弹付款卡)。
     */
    private class Checkout(var placesOrder: Boolean = true, val manual: Boolean = false, val total: String = "实付 ¥8.60") : ScreenPort by FakeScreen() {
        var dispatches = 0
        var placed = false
        override suspend fun snapshot() = ScreenSnapshot("s1", "merchant", buildList {
            add(UiElement("@e1", "button", "提交订单", 500, 900, listOf(0, 800, 999, 999), null, true, false, false))
            add(UiElement("@e2", "text", total, 500, 300, listOf(0, 250, 999, 350), null, false, false, false))
            if (manual) add(UiElement("@e3", "text", "订单提交后仍需手动付款，不会自动扣款", 500, 100, listOf(0, 50, 999, 150), null, false, false, false))
            if (placed) add(UiElement("@e9", "text", "下单成功 订单编号 20261120001", 500, 600, listOf(0, 550, 999, 650), null, false, false, false))
        }, 1000, 1000)
        override suspend fun peek() = snapshot()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            dispatches++
            if (placesOrder) placed = true
            return ActionResult.Ok(changed = true)
        }
    }

    private val recorder = ActionRecorder(object : RunSink { override fun event(e: RunEvent) = Unit })

    private suspend fun executor(screen: ScreenPort, confirm: AskFirstConfirm?, attendance: Attendance = Attendance.Present): Pair<ActionExecutor, ai.xianhuang.agent.core.tool.ToolDispatcher> {
        val tools = toolDispatcher(screen)
        tools.execute(Part.ToolCall("read", "phone_observe", "{}"))
        return ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = recorder, autonomous = true,
            provenance = RunProvenance(RunOrigin.Ui, attendance), askFirstConfirm = confirm) to tools
    }

    // ---------- 问题 0:拦下不崩 ----------

    @Test fun purchaseAlreadyCommittedGoesBackToTheModelInsteadOfEndingTheTask() = runTest {
        Rules.overrides = { mapOf(EffectSwitches.RECONCILE to Tier.Shadow, EffectSwitches.HANDBACK to Tier.Shadow) }
        val screen = Checkout(manual = true)
        val main = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", tap)), tools(call("phone_observe")), tools(call("phone_tap", tap)), finish("已经下过一单了"))
        val end = AgentLoop(main, toolDispatcher(screen), "BASE", autonomous = true).run("帮我买一包纸巾")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals("第二下没派发", 1, screen.dispatches)
        val r = main.requests[4].last()
        assertEquals(Role.Tool, r.role)
        val content = r.parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(content, Refusals.PURCHASE_COMMITTED in content)
        assertTrue("交给模型的说明里带着已付金额", "¥8.60" in content)
    }

    @Test fun budgetRefusalGoesBackToTheModelInsteadOfEndingTheTask() = runTest {
        val screen = Checkout(manual = true, total = "实付 ¥21.00")
        val main = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", tap)), finish("超预算了,没下单"))
        val end = AgentLoop(main, toolDispatcher(screen), "BASE", autonomous = true).run("预算20元帮我买一包纸巾")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(0, screen.dispatches)
        val content = main.requests[2].last().parts.filterIsInstance<Part.ToolResult>().single().content
        assertTrue(content, "budget_" in content)
    }

    @Test fun everyRefusalCodeHandedToTheModelIsWhitelisted() {
        assertTrue(Refusals.PURCHASE_COMMITTED in Refusals.HANDED_TO_MODEL)
        assertTrue("budget_limit_unknown" in Refusals.HANDED_TO_MODEL)
        assertTrue(ai.xianhuang.agent.core.action.PurchaseBudget.CODES.all { it in Refusals.HANDED_TO_MODEL })
    }

    // ---------- 问题 4:按页面判断,再付一笔走确认卡 ----------

    @Test fun tapThatStaysOnTheConfirmPageReleasesTheSlot() = runTest {
        val screen = Checkout(placesOrder = false)
        val (e, tools) = executor(screen, AskFirstConfirm { AskFirstChoice.Once })
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Ran)
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        // 还停在确认订单页(还有「提交订单」):上一下没下单,再点一次照常派发,不拦成「已经下过单」
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(2)) is ActionOutcome.Ran)
        assertEquals(2, screen.dispatches)
    }

    /**
     * 0.7.2.0 13R B1:淘宝闪购确认订单页无障碍树只有「返回」「更多」,「立即支付 ¥28.4」只在屏上文字里。
     * 第一下只弹出选地址、页面没变;第二下不能被拦成「已经下过单」。
     */
    private class TreeBlindConfirm(val ocr: List<String>) : ScreenPort by FakeScreen() {
        var dispatches = 0
        override suspend fun snapshot() = ScreenSnapshot("s1", "me.ele", listOf(
            UiElement("@e1", "ImageView", "返回", 61, 74, listOf(26, 58, 97, 89), null, true, false, false),
            UiElement("@e2", "FrameLayout", "更多", 964, 74, listOf(929, 49, 999, 98), null, true, false, false),
        ), 1080, 2460)
        override suspend fun peek() = snapshot()
        override suspend fun readVisibleText() = ocr.mapIndexed { i, t ->
            ai.xianhuang.agent.core.uistate.VisibleTextLine(t, listOf(100, 100 + i * 40, 900, 130 + i * 40), 0.9f)
        }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { dispatches++; return ActionResult.Ok(changed = true) }
    }
    private val payTap = """{"x":499,"y":963,"target":"底部橙色「立即支付 ¥28.4」按钮"}"""
    private val eleConfirm = listOf("外卖到家", "到店自取", "请选择收货地址>", "使用", "立即送出", "预约配送", "打包费",
        "配送费@惊喜优惠", "闪购红包", "合计", "共2件", "立即支付¥28.4")

    @Test fun treeBlindConfirmPageSecondPayTapIsNotRefusedAsAlreadyOrdered() = runTest {
        val screen = TreeBlindConfirm(eleConfirm)
        val (e, tools) = executor(screen, AskFirstConfirm { AskFirstChoice.Once })
        assertTrue(e.run(call("phone_tap", payTap), Origin.Model(1)) is ActionOutcome.Ran)
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        val second = e.run(call("phone_tap", payTap), Origin.Model(2))
        assertTrue("还停在确认订单页:第二下照常派发 $second", second is ActionOutcome.Ran)
        assertEquals(2, screen.dispatches)
    }

    @Test fun treeBlindCashierStillBlocksASecondPayAndUnknownDoesNotClaimAnOrder() = runTest {
        // 屏上文字是收银台:照旧算已下单,第二下拦住
        val cashier = TreeBlindConfirm(listOf("收银台", "支付剩余时间 14:58", "¥28.40", "立即支付¥28.4"))
        val (e, tools) = executor(cashier, AskFirstConfirm { AskFirstChoice.Once })
        assertTrue(e.run(call("phone_tap", payTap), Origin.Model(1)) is ActionOutcome.Ran)
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        val refused = e.run(call("phone_tap", payTap), Origin.Model(2))
        assertTrue("$refused", refused is ActionOutcome.Refused)
        assertEquals(1, cashier.dispatches)
        // 屏上文字看不出阶段:照样拦,但说明不断言已下单、已到收银台
        val unknown = TreeBlindConfirm(listOf("支付宝", "立即支付¥28.4"))
        val (e2, tools2) = executor(unknown, AskFirstConfirm { AskFirstChoice.Once })
        assertTrue(e2.run(call("phone_tap", payTap), Origin.Model(1)) is ActionOutcome.Ran)
        tools2.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        val r = e2.run(call("phone_tap", payTap), Origin.Model(2))
        assertTrue("$r", r is ActionOutcome.Refused)
        assertEquals(1, unknown.dispatches)
        val msg = (r as ActionOutcome.Refused).content.toString()
        assertFalse(msg, "already placed an order" in msg)
    }

    /**
     * 0.7.3.19:树读不到的屏上坐标点击没写 target、点落在屏上文字的一行里时,系统替它把那行字写成 target。
     * 付款保护看到的必须和模型自己写了这行字时一样:收银台上第二下「立即支付」照旧拦住,写没写 target 都一样。
     */
    @Test fun treeBlindPayTapWithoutTargetIsGuardedLikeOneThatNamesIt() = runTest {
        // 第 4 行「立即支付¥28.4」的框是 (100,220)-(900,250)
        for (args in listOf("""{"x":499,"y":235,"target":"「立即支付¥28.4」"}""", """{"x":499,"y":235}""")) {
            val cashier = TreeBlindConfirm(listOf("收银台", "支付剩余时间 14:58", "¥28.40", "立即支付¥28.4"))
            val (e, tools) = executor(cashier, AskFirstConfirm { AskFirstChoice.Once })
            val first = e.run(call("phone_tap", args), Origin.Model(1))
            assertTrue("$args 第一下照常派发:$first", first is ActionOutcome.Ran)
            tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
            val second = e.run(call("phone_tap", args), Origin.Model(2))
            assertTrue("$args 第二下拦住:$second", second is ActionOutcome.Refused)
            assertEquals(args, 1, cashier.dispatches)
        }
    }

    @Test fun descriptiveCheckoutEntryDoesNotBecomePaymentRepeat() = runTest {
        val screen = object : ScreenPort by FakeScreen() {
            var dispatches = 0
            override suspend fun snapshot() = ScreenSnapshot("s1", "merchant", listOf(
                UiElement("@e1", "button", "右下角红色「去结算」按钮", 500, 900,
                    listOf(0, 800, 999, 999), null, true, false, false),
            ), 1000, 1000)
            override suspend fun peek() = snapshot()
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                dispatches++
                return ActionResult.Ok(changed = true)
            }
        }
        val asked = mutableListOf<AskFirst.Hit>()
        val (e, _) = executor(screen, AskFirstConfirm { hit -> asked += hit; AskFirstChoice.Once })
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Ran)
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(2)) is ActionOutcome.Ran)
        assertEquals(2, screen.dispatches)
        assertTrue(asked.none { it.category == AskFirst.PAYMENT_REPEAT })
    }

    @Test fun placedButUnpaidOrderIsBlockedWithoutClaimingItWasPaid() = runTest {
        val screen = Checkout()
        val asked = mutableListOf<AskFirst.Hit>()
        val (e, tools) = executor(screen, AskFirstConfirm { hit -> asked += hit; AskFirstChoice.Once })
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Ran)
        tools.execute(Part.ToolCall("read2", "phone_observe", "{}"))
        val second = e.run(call("phone_tap", tap), Origin.Model(2))
        assertTrue(second is ActionOutcome.Refused)
        assertEquals(1, screen.dispatches)
        assertTrue("没有付款成功事实，不得弹已付过一笔", asked.none { it.category == AskFirst.PAYMENT_REPEAT })
    }

    @Test fun resumedRunDoesNotCarryAnUnpaidOrderIntoPaymentRepeat() = runTest {
        val prior = Checkout()
        val (first, firstTools) = executor(prior, AskFirstConfirm { AskFirstChoice.Once })
        assertTrue(first.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Ran)
        firstTools.execute(Part.ToolCall("prior-read", "phone_observe", "{}"))

        // “从断点继续”会创建新的执行器；上一轮只到下单/收银台，没有任何付款成功事实。
        val resumed = Checkout()
        val asked = mutableListOf<AskFirst.Hit>()
        val (second, _) = executor(resumed, AskFirstConfirm { hit -> asked += hit; AskFirstChoice.Once })
        assertTrue(second.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Ran)
        assertTrue("续跑不能继承未付款状态为已付款", asked.none { it.category == AskFirst.PAYMENT_REPEAT })
    }

    @Test fun declineOrNoAnswerOnTheRepeatCardIsNotDone() = runTest {
        for (choice in listOf(AskFirstChoice.Deny, null, AskFirstChoice.Expired)) {
            val screen = Checkout()
            val (e, _) = executor(screen, AskFirstConfirm { hit -> if (hit.category == AskFirst.PAYMENT_REPEAT) choice else AskFirstChoice.Once })
            e.notePaid("¥8.60")
            val next = e.run(call("phone_tap", tap), Origin.Model(1))
            assertTrue("$choice", next is ActionOutcome.Refused)
            assertEquals("$choice", 0, screen.dispatches)
        }
    }

    @Test fun unattendedRunNeverPaysASecondTime() = runTest {
        val screen = Checkout(manual = true)
        val (e, _) = executor(screen, AskFirstConfirm { AskFirstChoice.Once }, Attendance.Unattended)
        e.notePaid("¥8.60")
        val r = e.run(call("phone_tap", tap), Origin.Model(1))
        assertTrue(r is ActionOutcome.Refused)
        assertEquals(0, screen.dispatches)
        assertTrue(r.execution().content.toString(), "nobody is here" in r.execution().content.toString())
    }

    @Test fun takeoverPaymentCountsAsPaidAndFeedsTheRepeatCard() = runTest {
        val screen = Checkout()
        val asked = mutableListOf<AskFirst.Hit>()
        val (e, _) = executor(screen, AskFirstConfirm { hit -> asked += hit; AskFirstChoice.Deny })
        e.notePaid("¥3.33")
        assertTrue(e.run(call("phone_tap", tap), Origin.Model(1)) is ActionOutcome.Refused)
        assertEquals(0, screen.dispatches)
        assertEquals(AskFirst.PAYMENT_REPEAT, asked.single().category)
        assertEquals("已付 ¥3.33", asked.single().items.first())
    }

    // ---------- 问题 5:卡上的选项不当预算 ----------

    @Test fun pickedCardOptionIsNotABudgetButTypedWordsAre() {
        val options = listOf("最多人选择 10包¥8.6", "3包¥3.2")
        assertTrue(AgentLoop.picksOption("最多人选择 10包¥8.6", options))
        assertFalse(AgentLoop.picksOption("别超过10块", options))
        assertFalse(AgentLoop.picksOption("最多人选择 10包¥8.6", null))
    }

    @Test fun answeringACardWithAnOptionLeavesTheBudgetEmpty() = runTest {
        val main = FakeModel(tools(call("ask_user", """{"prompt":"要哪种?","options":["最多人选择 10包¥8.6","3包¥3.2"]}""")), finish("好的"))
        val d = toolDispatcher(FakeScreen())
        val l = AgentLoop(main, d, "BASE")
        val run = async { l.run("帮我买纸巾") }
        runCurrent()
        assertTrue("${l.state.value} ${main.requests.last().last().parts}", l.state.value is TaskState.WaitingInput)
        l.answerInput("最多人选择 10包¥8.6")
        run.await()
        assertNull("点的选项不是预算", d.ctx.purchaseBudget.render())
    }

    // ---------- 问题 3、7:订单卡提醒看事实;接手后只答一遍 ----------

    @Test fun takeoverPaidRecordsTheFactAndTheNextConfirmationIsNotAnApproval() = runTest {
        val sink = ListSink()
        val main = FakeModel(
            tools(call("hand_to_user", """{"reason":"payment","message":"请付款","amount":"¥3.33"}""")),
            tools(call("request_confirmation", """{"action":"order","target":"美团","content":"柠檬水券","amount":"¥3.33","app":"com.sankuai.meituan"}""")),
            finish("买好了"), finish("买好了"), finish("买好了"),
        )
        val d = toolDispatcher(FakeScreen())
        val l = AgentLoop(main, d, "BASE", sink = sink)
        val run = async { l.run("帮我买一张柠檬水券") }
        advanceUntilIdle()
        assertTrue("${l.state.value}", l.state.value is TaskState.WaitingTakeover)
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete, paidAmount = "¥3.33", paidPhrase = "购买成功"))
        advanceUntilIdle()
        assertFalse("不再弹确认卡", l.state.value is TaskState.WaitingConfirmation)
        run.await()
        val raw = main.requests[2].last().parts.filterIsInstance<Part.ToolResult>().single().content
        val confirm = Json.parseToJsonElement(raw).jsonObject
        assertTrue(raw, UserExchange.USER_OPERATED == confirm["outcome"]?.jsonPrimitive?.content)
        assertEquals("false", confirm["approved"]!!.jsonPrimitive.content)
        assertTrue(OrderCardCheck.TAKEOVER_PAID in d.ctx.orderFacts)
        assertTrue(sink.events.any { it is RunEvent.State && it.name == "takeover_paid" && it.detail == "¥3.33" })
        // 接手交回的结果本身就是「请看当前页面」:不再另补一条亲手操作的提醒
        assertFalse(main.requests.drop(1).any { req -> req.any { m -> m.parts.any { it is Part.Text && "operated this screen by hand" in it.text } } })
    }

    @Test fun orderCardNudgeFollowsFactsNotWording() = runTest {
        // 回答写「购买成功」(旧说法表不认),但用户接手付了款:事实记下了,提醒按事实判(提醒本身要有 order_result_card 工具,见 OrderCardCheckTest)
        val main = FakeModel(
            tools(call("hand_to_user", """{"reason":"payment","message":"请付款","amount":"¥3.33"}""")),
            finish("购买成功"), finish("购买成功"), finish("购买成功"),
        )
        val d = toolDispatcher(FakeScreen())
        val l = AgentLoop(main, d, "BASE")
        val run = async { l.run("帮我买一张柠檬水券") }
        advanceUntilIdle()
        l.resumeAfterTakeover(HandBack(HandBackOutcome.complete, paidAmount = "¥3.33", paidPhrase = "购买成功"))
        run.await()
        assertTrue(OrderCardCheck.shouldNudge(d.ctx.orderFacts, cardShown = false))
    }

    @Test fun noOrderFactMeansNoNudgeEvenIfTheAnswerSaysOrdered() = runTest {
        val sink = ListSink()
        val main = FakeModel(finish("已下单"), finish("已下单"))
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("帮我点个外卖")
        assertEquals(0, sink.events.count { it is RunEvent.State && it.name == "order_card_nudge" })
    }
}
