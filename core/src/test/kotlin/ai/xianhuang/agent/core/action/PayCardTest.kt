package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 付款卡(0.7.2.0 用户 11-21)接到执行层:
 * -「推进到付款」开:去支付、收银台上普通的确认支付由晃儿点,不弹卡;到了输密码页晃儿不按键,交本人;
 * -「推进到付款」关:这一下停下(PAY_SWITCH_PAY),不弹卡;
 * - 免密 / 先用后付:不论开关一律先弹付款卡(带 App、店、商品、金额、支付方式),确认了才点;拒绝、超时、没回答都不点;
 * - 没有「以后都允许」;无人值守、子任务照旧停下;「再付一笔」也走付款卡。
 */
class PayCardTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private val MT = "com.sankuai.meituan"
    private fun unpaid() = ScreenSnapshot("s${++n}", MT, listOf(
        el("订单详情", 60), el("等待支付", 120), el("老乡鸡（光谷店）", 220), el("农家小炒肉套餐", 300), el("实付 ¥32.5", 600), el("去支付", 940, true)), 1080, 2400)
    private fun cashier() = ScreenSnapshot("s${++n}", MT, listOf(el("美团收银台", 60), el("¥32.5", 200), el("微信支付", 400, true), el("确认支付", 940, true)), 1080, 2400)
    private fun authPage() = ScreenSnapshot("s${++n}", MT, listOf(el("请输入支付密码", 300), el("¥32.5", 200), el("1", 1500, true)), 1080, 2400)
    private fun freePay() = ScreenSnapshot("s${++n}", MT, listOf(
        el("确认订单", 60), el("老乡鸡（光谷店）", 220), el("农家小炒肉套餐", 300), el("合计 ¥32.5", 900), el("免密支付", 940, true)), 1080, 2400)
    private fun later() = ScreenSnapshot("s${++n}", "com.taobao.taobao", listOf(
        el("确认订单", 60), el("半亩花田身体乳", 300), el("合计 ¥55.17", 900), el("先用后付 确认下单", 940, true)), 1080, 2400)

    private class Phone(var now: ScreenSnapshot, val moves: Map<String, () -> ScreenSnapshot>) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = tapped()
            override suspend fun tapXY(x: Int, y: Int): ActionResult = tapped()
        }
        private fun tapped(): ActionResult { taps += aiming!!; moves[aiming!!]?.let { now = it() }; return ActionResult.Ok(changed = true) }
    }

    private class Cards(val answer: AskFirstChoice?, val answerOf: (() -> AskFirstChoice?)? = null) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answerOf?.invoke() ?: answer }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher)

    private fun run(
        phone: Phone, switches: PaySwitches, answer: AskFirstChoice? = AskFirstChoice.Deny, provenance: RunProvenance = RunProvenance(),
        said: String = "帮我点个外卖，老乡鸡常点的那个", answerOf: (() -> AskFirstChoice?)? = null,
    ): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards(answer, answerOf)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, paySwitches = { switches })
        return Run(phone, ex, cards, tools)
    }

    private var call = 0
    private suspend fun Run.tap(label: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
    }
    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    private val on = PaySwitches(placeOrder = true, advanceToPay = true)
    private val off = PaySwitches(placeOrder = true, advanceToPay = false)

    // ---------- 1. 开关开:普通付款晃儿点,到验密页交本人 ----------

    @Test fun switchOnTapsPayAndCashierConfirmThenStopsAtThePasswordPage() = runTest {
        val r = run(Phone(unpaid(), mapOf("去支付" to ::cashier, "确认支付" to ::authPage)), on)
        assertNull(error(r.tap("去支付")))
        assertNull(error(r.tap("确认支付")))
        assertEquals(listOf("去支付", "确认支付"), r.phone.taps)
        assertTrue("no card for a plain payment with the switch on", r.cards.asked.isEmpty())
        // 输密码页:晃儿不按键,交给用户本人(之后 hand_to_user reason=payment → 副屏放大交给用户)
        assertEquals(Refusals.PAYMENT_AUTH, error(r.tap("1")))
        assertEquals(2, r.phone.taps.size)
    }

    // ---------- 2. 开关关:停下 ----------

    @Test fun switchOffStopsAtPayAndAtTheCashier() = runTest {
        val a = run(Phone(unpaid(), emptyMap()), off, answer = AskFirstChoice.Once)
        assertEquals(Refusals.PAY_SWITCH_PAY, error(a.tap("去支付")))
        val b = run(Phone(cashier(), emptyMap()), off, answer = AskFirstChoice.Once)
        assertEquals(Refusals.PAY_SWITCH_PAY, error(b.tap("确认支付")))
        assertTrue(a.phone.taps.isEmpty() && b.phone.taps.isEmpty())
        assertTrue("switch off just stops, no card to talk the user into it", a.cards.asked.isEmpty() && b.cards.asked.isEmpty())
    }

    // ---------- 3. 免密 / 先用后付:不论开关先弹付款卡 ----------

    @Test fun passwordFreePayAlwaysShowsThePayCard() = runTest {
        for (s in listOf(on, off, PaySwitches(false, false), PaySwitches(false, true))) {
            val r = run(Phone(freePay(), emptyMap()), s, answer = AskFirstChoice.Deny)
            assertEquals(s.toString(), Refusals.ASK_FIRST_DECLINED, error(r.tap("免密支付")))
            assertTrue(r.phone.taps.isEmpty())
            val hit = r.cards.asked.single()
            assertEquals(AskFirst.Kind.Payment, hit.kind)
            val card = hit.payCard!!
            assertEquals("¥32.5", card.amount)
            assertEquals("老乡鸡（光谷店）", card.merchant)
            assertEquals("免密支付", card.method)
            assertEquals(MT, hit.app)
        }
    }

    @Test fun payLaterShowsThePayCardAndTapsOnlyAfterConfirm() = runTest {
        val r = run(Phone(later(), emptyMap()), on, answer = AskFirstChoice.Once, said = "帮我在淘宝买一瓶半亩花田身体乳")
        assertNull(error(r.tap("先用后付 确认下单")))
        assertEquals(listOf("先用后付 确认下单"), r.phone.taps)
        val card = r.cards.asked.single().payCard!!
        assertEquals("先用后付", card.method)
        assertEquals("¥55.17", card.amount)
    }

    // ---------- 4. 付款卡拒绝、超时、没回答都不点 ----------

    @Test fun denyTimeoutOrNoAnswerNeverTaps() = runTest {
        for ((answer, code) in listOf(
            AskFirstChoice.Deny to Refusals.ASK_FIRST_DECLINED,
            AskFirstChoice.Expired to Refusals.ASK_FIRST_EXPIRED,
            null to Refusals.ASK_FIRST_UNCONFIRMED,
        )) {
            val r = run(Phone(freePay(), emptyMap()), on, answer = answer)
            assertEquals("$answer", code, error(r.tap("免密支付")))
            assertTrue("$answer", r.phone.taps.isEmpty())
            // 再点一次也不放:拒绝之后本任务不再问;超时不算拒绝,会再弹卡(这里又超时);没回答时卡上没答不算同意
            assertTrue("$answer", error(r.tap("免密支付")) != null)
            assertTrue("$answer", r.phone.taps.isEmpty())
        }
    }

    /** U-10:付款卡超时不记成拒绝,再到付款照常弹卡;这次点了同意就付。拒绝的仍然本任务不再问。 */
    @Test fun paymentTimeoutAsksAgainButDenyDoesNot() = runTest {
        var n = 0
        val r = run(Phone(freePay(), emptyMap()), on, answerOf = { if (n++ == 0) AskFirstChoice.Expired else AskFirstChoice.Once })
        assertEquals(Refusals.ASK_FIRST_EXPIRED, error(r.tap("免密支付")))
        assertNull(error(r.tap("免密支付")))
        assertEquals(2, r.cards.asked.size)
        assertEquals(listOf("免密支付"), r.phone.taps)
        var m = 0
        val d = run(Phone(freePay(), emptyMap()), on, answerOf = { if (m++ == 0) AskFirstChoice.Deny else AskFirstChoice.Once })
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(d.tap("免密支付")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(d.tap("免密支付")))
        assertEquals(1, d.cards.asked.size)
        assertTrue(d.phone.taps.isEmpty())
    }

    @Test fun unattendedAndChildRunsStopWithoutACard() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Child, Attendance.Present))) {
            val r = run(Phone(freePay(), emptyMap()), on, answer = AskFirstChoice.Once, provenance = p)
            assertTrue("$p", error(r.tap("免密支付")) in setOf("approval_unavailable", Refusals.ASK_FIRST_UNAVAILABLE))
            assertTrue(r.phone.taps.isEmpty())
        }
    }

    @Test fun payCardReadsTheScreen() {
        val hit = AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, "免密支付", app = MT, items = listOf("金额 ¥32.5"))
        val card = PayCard.of(freePay(), hit, "免密支付")
        assertEquals("¥32.5", card.amount)
        assertEquals("老乡鸡（光谷店）", card.merchant)
        assertEquals("免密支付", card.method)
        assertNull(card.paidBefore)
        val repeat = PayCard.of(cashier(), hit.copy(category = AskFirst.PAYMENT_REPEAT, items = listOf("已付 ¥33.9")), null)
        assertEquals("¥33.9", repeat.paidBefore)
        assertNull(repeat.method)
    }
}
