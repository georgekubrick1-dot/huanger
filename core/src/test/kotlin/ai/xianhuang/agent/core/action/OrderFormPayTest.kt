package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.11 付款线 P2 / P6(ADR 0079):确认订单页上只写着付款的按钮(淘宝、美团外卖的「立即支付」)是生成订单的那一下。
 *
 * - P6:它归「帮你下单」,不归「推进到付款」。以前「帮你下单」开、「推进到付款」关时,淘宝连下单都不帮着点。
 * - P2:美团外卖确认订单页的「立即支付」是可点容器里一段不可点的字,整页因此被当成收银台:点下去就记成已下单;
 *   随后被自取协议、餐具弹窗打断(这一单其实没下成),名额不退,之后真正的「立即支付」一律 purchase_already_committed。
 *
 * 0.7.3.11 真机(vivo,淘宝天猫超市的确认订单页)上 P6 没生效:那一页的「立即支付」在树里是四个并排的节点——不可点的
 * 「立即支付¥12.8按钮」(整条底栏的描述)、没名字的可点节点、不可点的「立即支付」、「¥12.8」。只把落点上那一段「立即支付」
 * 不当收银台的依据,整条底栏的描述仍让这一页被当成收银台。[tmallForm] 按那一页的结构合成。
 *
 * 屏都是合成的(没有真实账号、地址、电话、商品)。
 */
class OrderFormPayTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val MT = "com.sankuai.meituan"
    private val TB = "com.taobao.taobao"

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = false, role: String = if (clickable) "button" else "text") =
        UiElement("@e${++n}", role, name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    /** 外卖确认订单页:底部「立即支付」是不可点的一段字(外面的容器可点、没名字),真机上就是这样。 */
    private fun takeoutForm() = screen(MT,
        el("自取时间", 100), el("示例奶茶店(演示路店)", 160), el("示例奶茶(大杯)", 300), el("x1", 340),
        el("小计", 600), el("备注", 660), el("口味、偏好等要求", 700), el("餐具数量", 760),
        el("其他支付", 820), el("含微信支付、支付宝支付、云闪付等", 860),
        el("", 930, clickable = true, role = "ViewGroup"), el("立即支付", 931))

    private fun at(name: String, l: Int, t: Int, r: Int, b: Int, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, (l + r) / 2, (t + b) / 2, listOf(l, t, r, b), null, clickable, false, false)

    /** 真机上那种付款字样按钮在树里的四个节点(见类说明);模型点的是没名字的那个可点节点。 */
    private fun payBar(l: Int = 0, r: Int = 999) = arrayOf(
        at("立即支付¥12.8按钮", l, 928, r, 999), at("", l, 935, r, 982, clickable = true),
        at("立即支付", 356, 946, 517, 970), at("¥12.8", 522, 945, 632, 969))

    /** 按真机那一页的结构合成的确认订单页:哪些节点有名字、订单表单的字在哪、按钮怎么拆,都和真机一致;地址、收货人、商品是编的。 */
    private fun tmallForm() = screen(TB, *tmallFormEls())
    private fun tmallFormEls() = arrayOf(
        at("", 0, 0, 96, 43, clickable = true), at("返回", 19, 7, 83, 36), at("假一赔十·破损包退·极速退款", 311, 0, 764, 43),
        at("", 43, 111, 957, 161, clickable = true), at("演示路 1 号演示大厦", 99, 111, 835, 132), at("示例收货人", 99, 140, 168, 161),
        at("示例超市", 129, 215, 302, 241), at("", 43, 252, 957, 360, clickable = true), at("示例薯片 演示口味", 281, 260, 753, 278),
        at("优惠后", 774, 256, 878, 277), at("¥6.8", 878, 255, 957, 277), at("口味:演示口味;购买规格:1件;", 281, 286, 788, 305), at("×1", 920, 313, 957, 334),
        at("配送12:00前付款，预计今天15:00-17:00送达送货上门  晚到必赔  自营配送  运费¥6点击修改配送时间", 0, 360, 999, 464, clickable = true),
        at("12:00前付款，预计今天15:00-17:00送达", 322, 380, 957, 399), at("配送", 43, 401, 195, 422),
        at("送货上门  晚到必赔  自营配送  运费¥6", 195, 403, 957, 424), at("指定位置", 43, 477, 182, 498),
        at("", 393, 469, 539, 505, clickable = true), at("家门口", 414, 477, 518, 498),
        at("明细共1件共减¥1.00按钮", 0, 881, 999, 928, clickable = true), at("明细", 43, 892, 124, 917), at("共1件", 135, 894, 220, 915),
        *payBar(),
        at("价格明细", 43, 929, 957, 952, clickable = true), at("商品总价,共1件宝贝,,￥7.80,,按钮", 43, 964, 957, 999, clickable = true))

    /** 这一单生成之后的收银台(另一个页面),付款按钮在树里的拆法和 [tmallForm] 的一样,另有收银台才有的字样。 */
    private fun tmallCashier() = screen(TB,
        at("支付剩余时间 14:59", 300, 60, 700, 90), at("¥12.8", 400, 120, 600, 170), at("选择支付方式", 43, 240, 400, 270),
        at("支付宝", 43, 300, 957, 350, clickable = true), at("花呗", 43, 360, 957, 410, clickable = true), *payBar())

    /** 只有金额、付款方式和付款按钮的收银台:没有收银台字样,也没有订单表单的字。 */
    private fun bareCashier() = screen(TB,
        at("¥12.8", 400, 120, 600, 170), at("支付宝", 43, 300, 957, 350, clickable = true), at("花呗", 43, 360, 957, 410, clickable = true), *payBar())

    /** 付款面板是另一个窗口,盖在确认订单页上面:面板上只有金额、付款方式和「立即支付」,底下那张确认订单页的节点还在树里。 */
    private fun sheetOverForm(): ScreenSnapshot {
        val form = tmallFormEls().toList()
        val sheet = listOf(at("¥12.8", 400, 620, 600, 670), at("支付宝", 43, 700, 957, 750, clickable = true)) + payBar(30, 969)
        fun window(id: Int, els: List<UiElement>) =
            UiWindowTree(id, "application", id, null, TB, id == 2, id == 2, els.map { UiTreeNode(it.role, it.bounds, it.ref, it.name) })
        return ScreenSnapshot("s${++n}", TB, form + sheet, 1080, 2400, windows = listOf(window(1, form), window(2, sheet)))
    }

    /** 这一单的收银台(另一个页面):有收银台才有的字样。 */
    private fun cashier() = screen(MT,
        el("收银台", 60), el("支付剩余时间 14:59", 120), el("¥5.7", 200), el("选择支付方式", 300), el("微信支付", 360, true), el("确认支付", 940, true))

    /** 下单成功页。 */
    private fun success() = screen(MT, el("下单成功", 60), el("订单详情", 120), el("示例奶茶(大杯)", 300), el("查看订单", 940, true))

    /** 订单已生成、待付款。 */
    private fun unpaid() = screen(TB, el("订单详情", 60), el("等待买家付款", 120), el("实付款 ¥6.25", 600), el("取消订单", 940, true), el("去支付", 1000, true))

    /** 淘宝新版确认订单页:树里只有没名字的整屏容器,字全在屏上文字里。 */
    private fun blankForm() = ScreenSnapshot("b${++n}", TB, listOf(
        UiElement("@b1", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), null, true, false, false),
        UiElement("@b2", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), "content_container", true, false, false),
    ), 1080, 2400)
    private val blankFormText = listOf(
        VisibleTextLine("后日达|预计后天送达", listOf(54, 116, 425, 133)),
        VisibleTextLine("演示路 1 号演示大厦", listOf(44, 167, 650, 183)),
        VisibleTextLine("实付¥6.25", listOf(310, 236, 525, 264)),
        VisibleTextLine("示例回形针 五角星", listOf(99, 400, 600, 430)),
        VisibleTextLine("立即支付 ¥6.25", listOf(360, 948, 641, 967)),
    )

    private class Phone(var now: ScreenSnapshot, var ocr: List<VisibleTextLine> = emptyList()) {
        val taps = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun readVisibleText() = ocr
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }

    private class Events : RunSink {
        val states = mutableListOf<String>()
        override fun event(e: RunEvent) { if (e is RunEvent.State) states += "${e.name} ${e.detail}" }
    }

    private class Run(val phone: Phone, val tools: ToolDispatcher, val ex: ActionExecutor, val cards: Cards, val events: Events)

    private val said = "帮我点一杯示例奶茶,自取,直接下单付款"

    private fun run(phone: Phone, switches: PaySwitches = PaySwitches.DEFAULT): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards()
        val events = Events()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(events),
            askFirstConfirm = cards, paySwitches = { switches })
        return Run(phone, tools, ex, cards, events)
    }

    private var call = 0
    private suspend fun Run.tap(label: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
    }
    private suspend fun Run.tapAt(json: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        return ex.run(Part.ToolCall("t${++call}", "phone_tap", json), Origin.Model(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    // ---------- P6:确认订单页的「立即支付」归「帮你下单」 ----------

    @Test fun payWordedButtonOnTheOrderFormFollowsPlaceOrder() = runTest {
        // 帮你下单开、推进到付款关:以前报 pay_switch_pay,不帮着下单
        val r = run(Phone(takeoutForm()), PaySwitches(placeOrder = true, advanceToPay = false))
        assertNull(r.events.states.toString(), error(r.tap("立即支付")))
        assertEquals(1, r.phone.taps.size)
        assertTrue(r.cards.asked.isEmpty())
        assertTrue(r.events.states.toString(), "pay_switch allowed order" in r.events.states)
    }

    @Test fun placeOrderOffStopsThePayWordedButtonOnTheOrderForm() = runTest {
        val r = run(Phone(takeoutForm()), PaySwitches(placeOrder = false, advanceToPay = true))
        assertEquals(Refusals.PAY_SWITCH_ORDER, error(r.tap("立即支付")))
        assertTrue(r.phone.taps.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
    }

    @Test fun orderFormReadFromOnScreenTextWhenTheTreeIsBlank() = runTest {
        // 淘宝新版确认订单页:树读不到,订单表单和按钮的字都在屏上文字里
        val r = run(Phone(blankForm(), blankFormText), PaySwitches(placeOrder = true, advanceToPay = false))
        assertNull(r.events.states.toString(), error(r.tapAt("""{"target":"底部「立即支付 ¥6.25」按钮","x":500,"y":957}""")))
        assertEquals(1, r.phone.taps.size)
        assertTrue(r.events.states.toString(), "pay_switch allowed order" in r.events.states)
        val off = run(Phone(blankForm(), blankFormText), PaySwitches(placeOrder = false, advanceToPay = true))
        assertEquals(Refusals.PAY_SWITCH_ORDER, error(off.tapAt("""{"target":"底部「立即支付 ¥6.25」按钮","x":500,"y":957}""")))
        assertTrue(off.phone.taps.isEmpty())
    }

    @Test fun payEntryOfAnExistingOrderStillFollowsAdvanceToPay() = runTest {
        // 订单已经有了(待付款页):「去支付」照旧归推进到付款
        val r = run(Phone(unpaid()), PaySwitches(placeOrder = true, advanceToPay = false))
        assertEquals(Refusals.PAY_SWITCH_PAY, error(r.tap("去支付")))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun orderFormIsToldFromCashierAndExistingOrders() {
        val form = takeoutForm()
        assertTrue(PurchaseCommitGuard.orderForm(form, button = "立即支付"))
        assertTrue(PurchaseCommitGuard.orderForm(blankForm(), blankFormText.map { it.text }, "立即支付 ¥6.25"))
        assertFalse(PurchaseCommitGuard.orderForm(cashier(), button = "确认支付"))
        assertFalse(PurchaseCommitGuard.orderForm(unpaid(), button = "去支付"))
        assertFalse(PurchaseCommitGuard.orderForm(success()))
        // 没有订单表单的字(只有一个按钮):看不出,照旧
        assertFalse(PurchaseCommitGuard.orderForm(screen(TB, el("去支付", 900, true)), button = "去支付"))
        val pay = form.elements.first { it.name == "立即支付" }
        assertEquals(PayStep.PayEntry, PayStep.of(null, pay, form, "立即支付"))
        assertEquals(PayStep.Order, PayStep.of(null, pay, form, "立即支付", orderForm = true))
        // 收银台上的确认支付不受影响
        val c = cashier()
        assertEquals(PayStep.CashierConfirm, PayStep.of(null, c.elements.first { it.name == "确认支付" }, c, "确认支付", orderForm = true))
    }

    // ---------- 0.7.3.11 真机:按钮在树里拆成几个节点(淘宝天猫超市确认订单页) ----------

    /** 点 [s] 上那个没名字的可点付款按钮节点(真机上模型点的就是它)。 */
    private suspend fun Run.tapPayBar(s: ScreenSnapshot = phone.now): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = s.elements.last { it.name.isEmpty() && it.clickable && it.bounds[1] == 935 && it.bounds[3] == 982 }
        return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${s.snapshotId}"}"""), Origin.Model(call))
    }

    @Test fun splitPayButtonOnTheOrderFormIsPlacedWhenPlaceOrderIsOn() = runTest {
        // 帮你下单开、推进到付款关:真机上报 pay_switch_pay payentry,没帮着下单
        val r = run(Phone(tmallForm()), PaySwitches(placeOrder = true, advanceToPay = false))
        assertNull(r.events.states.toString(), error(r.tapPayBar()))
        assertEquals(1, r.phone.taps.size)
        assertTrue(r.cards.asked.isEmpty())
        assertTrue(r.events.states.toString(), "pay_switch allowed order" in r.events.states)
    }

    @Test fun splitPayButtonOnTheOrderFormIsStoppedWhenPlaceOrderIsOff() = runTest {
        // 帮你下单关、推进到付款开:真机上 pay_switch allowed payentry,点了,生成了一笔待付款单
        val r = run(Phone(tmallForm()), PaySwitches(placeOrder = false, advanceToPay = true))
        assertEquals(Refusals.PAY_SWITCH_ORDER, error(r.tapPayBar()))
        assertTrue(r.phone.taps.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
        assertTrue(r.events.states.toString(), "pay_switch pay_switch_order order" in r.events.states)
    }

    @Test fun sameSplitButtonOnTheCashierStillFollowsAdvanceToPay() = runTest {
        // 订单生成之后的收银台:按钮拆法一样,仍归推进到付款,和帮你下单无关
        for (cashier in listOf(::tmallCashier, ::bareCashier)) {
            val off = run(Phone(cashier()), PaySwitches(placeOrder = true, advanceToPay = false))
            assertEquals(Refusals.PAY_SWITCH_PAY, error(off.tapPayBar()))
            assertTrue(off.phone.taps.isEmpty())
            val on = run(Phone(cashier()), PaySwitches(placeOrder = false, advanceToPay = true))
            assertNull(on.events.states.toString(), error(on.tapPayBar()))
            assertEquals(1, on.phone.taps.size)
            assertTrue(on.events.states.toString(), on.events.states.none { "order" in it && it.startsWith("pay_switch") })
        }
    }

    @Test fun payPanelInAnotherWindowOverTheOrderFormIsNotTheOrderForm() = runTest {
        // 付款面板是另一个窗口、盖在确认订单页上:面板上的「立即支付」不拿底下那一页的字当依据,仍归推进到付款
        val s = sheetOverForm()
        val bar = s.elements.last { it.name.isEmpty() && it.clickable }
        assertFalse(PurchaseCommitGuard.orderForm(s, button = "立即支付", own = setOf("立即支付¥12.8按钮"), ref = bar.ref))
        val r = run(Phone(s), PaySwitches(placeOrder = true, advanceToPay = false))
        val err = error(r.tapPayBar(s))
        assertEquals(r.events.states.toString(), Refusals.PAY_SWITCH_PAY, err)
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun interruptedSplitPayButtonGivesTheSlotBack() = runTest {
        // 点完页面还是那张确认订单页(被弹窗打断):整条底栏的描述也是按钮自己的字,不当收银台的依据,名额退回
        val r = run(Phone(tmallForm()))
        assertNull(error(r.tapPayBar()))
        r.phone.now = tmallForm()
        assertNull(r.events.states.toString(), error(r.tapPayBar()))
        assertEquals(2, r.phone.taps.size)
        // 真到了收银台:同一单的付款,只放一次
        r.phone.now = tmallCashier()
        assertNull(r.events.states.toString(), error(r.tapPayBar()))
        r.phone.now = tmallCashier()
        assertEquals(Refusals.PURCHASE_COMMITTED, error(r.tapPayBar()))
        assertEquals(3, r.phone.taps.size)
    }

    @Test fun onlyNodesCarryingTheButtonsWordsAreItsOwn() {
        val form = tmallForm()
        val bar = form.elements.first { it.name.isEmpty() && it.bounds == listOf(0, 935, 999, 982) }
        assertEquals(setOf("立即支付", "立即支付¥12.8按钮"), Landing.own(bar, form, 499 to 958, "立即支付"))
        assertTrue(PurchaseCommitGuard.orderForm(form, button = "立即支付", own = Landing.own(bar, form, 499 to 958, "立即支付")))
        // 只拿落点上那一段字去比(修之前):整条底栏的描述让这一页被当成收银台
        assertFalse(PurchaseCommitGuard.orderForm(form, button = "立即支付"))
        // 盖住落点、名字里没有按钮字的(面板标题)不算按钮自己的:收银台字样照旧算数
        val titled = screen(TB, at("收银台", 0, 900, 999, 999), *payBar(), at("配送", 43, 401, 195, 422))
        assertEquals(setOf("立即支付", "立即支付¥12.8按钮"), Landing.own(null, titled, 499 to 958, "立即支付"))
        assertFalse(PurchaseCommitGuard.orderForm(titled, button = "立即支付", own = Landing.own(null, titled, 499 to 958, "立即支付")))
    }

    // ---------- P2:被弹窗打断的那一下不算已下单 ----------

    @Test fun interruptedInstantPayIsNotCountedAsAnOrder() = runTest {
        val r = run(Phone(takeoutForm()))
        assertNull(error(r.tap("立即支付")))
        // 弹出自取协议、餐具选择(弹窗没有无障碍节点),这一单没下成:页面还是那张确认订单页
        r.phone.now = takeoutForm()
        assertNull(r.events.states.toString(), error(r.tap("立即支付")))
        assertEquals(2, r.phone.taps.size)
        assertTrue(r.events.states.toString(), r.events.states.none { "refused" in it })
        assertTrue(r.cards.asked.isEmpty())
    }

    @Test fun afterTheFormPayTheCashierConfirmIsTheSameOrderAndOnlyOnce() = runTest {
        val r = run(Phone(takeoutForm()))
        assertNull(error(r.tap("立即支付")))
        r.phone.now = cashier()
        assertNull(r.events.states.toString(), error(r.tap("确认支付")))
        // 同一单在收银台上只付一次
        r.phone.now = cashier()
        assertEquals(Refusals.PURCHASE_COMMITTED, error(r.tap("确认支付")))
        assertEquals(2, r.phone.taps.size)
    }

    @Test fun aPlacedOrderStillBlocksASecondOne() = runTest {
        val r = run(Phone(takeoutForm()))
        assertNull(error(r.tap("立即支付")))
        // 点完到了下单成功页(主循环读到这一屏时按它结算):这一单真下了
        r.phone.now = success()
        assertTrue(r.ex.orderPlaced(r.phone.now))
        // 之后又回到一张确认订单页再点:第二单,照旧拦
        r.phone.now = takeoutForm()
        assertEquals(Refusals.PURCHASE_COMMITTED, error(r.tap("立即支付")))
        assertEquals(1, r.phone.taps.size)
    }

    @Test fun theTappedButtonsOwnWordsAreNotCashierEvidence() {
        val form = takeoutForm()
        // 不知道点的是哪个按钮时:不可点的「立即支付」照旧算收银台的字(老行为)
        assertEquals(PurchaseCommitGuard.Companion.Stage.Placed, PurchaseCommitGuard.stage(form))
        assertEquals(PurchaseCommitGuard.Companion.Stage.BeforeOrder, PurchaseCommitGuard.stage(form, formButton = "立即支付"))
        // 真的到了收银台:别的字样还在,照旧算已下单
        assertEquals(PurchaseCommitGuard.Companion.Stage.Placed, PurchaseCommitGuard.stage(cashier(), formButton = "立即支付"))
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit, formButton = "立即支付")
        assertFalse(g.placed(form))
        g.reserve(PurchaseCommitGuard.Kind.Submit, formButton = "立即支付")
        assertTrue(g.placed(cashier()))
        assertTrue(g.confirmed())
    }
}
