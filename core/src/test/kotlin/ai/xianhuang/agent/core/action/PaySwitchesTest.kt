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
 * 安全中心 › 付款保护的两个开关(0.7.1.2,取代自主模式)在执行入口生效,不靠提示词:
 * -「帮你下单」关:提交订单 / 确认下单一类不派发,拒绝码 [Refusals.PAY_SWITCH_ORDER](有人值守、无人值守、子任务、远程都一样);
 * -「推进到付款」关:去支付 / 立即付款 / 收银台上普通的确认支付不派发,拒绝码 [Refusals.PAY_SWITCH_PAY];
 * - 两个都开:有人值守时下单、去支付、收银台确认支付不弹卡直接派发(0.7.2.0);远程、无人值守照旧问不到人就不做;
 * - 不论开关:免密 / 先用后付 / 信用付这类点了就扣钱的一律先弹付款卡([PayStep.Charge])。
 */
class PaySwitchesTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = tapped()
            override suspend fun tapXY(x: Int, y: Int): ActionResult = tapped()
        }
        private fun tapped(): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher)

    private val said = "帮我在淘宝买一瓶半亩花田身体乳"

    private fun run(
        screen: ScreenSnapshot, switches: PaySwitches, provenance: RunProvenance = RunProvenance(),
        answer: AskFirstChoice? = AskFirstChoice.Deny, alwaysAsk: Boolean = false,
    ): Run {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, paySwitches = { switches }, payAlwaysAsk = alwaysAsk)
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

    private val TB = "com.taobao.taobao"
    /** 确认订单页:点「提交订单」生成订单。 */
    private fun order() = screen(TB,
        el("确认订单", 60, false), el("越秀星汇君泊越天地b1号楼1单元1112 唐煜", 140, false),
        el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false), el("x1", 340, false), el("合计 ¥55.17", 900, false), el("提交订单", 940))
    /** 订单已生成、待付款:点「去支付」进收银台(还不扣钱)。 */
    private fun unpaid() = screen(TB,
        el("订单详情", 60, false), el("等待买家付款", 120, false), el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false),
        el("实付款 ¥55.17", 600, false), el("取消订单", 940), el("去支付", 1000))
    /** 收银台:点「确认支付」可能当场扣款(开了小额免密就不再验密)。 */
    private fun cashier() = screen("com.eg.android.AlipayGphone",
        el("收银台", 60, false), el("¥55.17", 200, false), el("选择付款方式", 300, false), el("余额宝", 360), el("确认支付", 1000))
    /** 确认订单页上的先用后付按钮:点了就成交、晚点扣钱,不经过验密。 */
    private fun later() = screen(TB,
        el("确认订单", 60, false), el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false), el("合计 ¥55.17", 900, false), el("先用后付 确认下单", 940))

    private val present = RunProvenance()
    private val unattended = RunProvenance(RunOrigin.Trigger, Attendance.Unattended)
    private val child = RunProvenance(RunOrigin.Child, Attendance.Present)
    private val remote = RunProvenance(RunOrigin.Mcp, Attendance.Present)
    private val everyone = listOf(present, unattended, child, remote, RunProvenance(RunOrigin.Ui, Attendance.Unattended))
    /**
     * 问不到人的运行(无人值守、定时、远程发起):审批层([ApprovalPolicy])对花钱的一下先报 approval_unavailable,
     * 到了付款先问报 pay_switch_* 或 ask_first_unavailable;都不派发,交还后走现有「需要用户」通知。
     */
    private val noOne = setOf("approval_unavailable", Refusals.ASK_FIRST_UNAVAILABLE)
    private fun stopped(p: RunProvenance, code: String) = if (p == present) setOf(code) else noOne + code

    // ---------- 分层 ----------

    @Test fun stepsAreClassifiedByButton() {
        fun step(s: ScreenSnapshot, label: String) = PayStep.of(null, s.elements.first { it.name == label }, s, label)
        assertEquals(PayStep.Order, step(order(), "提交订单"))
        assertEquals(PayStep.PayEntry, step(unpaid(), "去支付"))
        assertEquals(PayStep.CashierConfirm, step(cashier(), "确认支付"))
        assertEquals(PayStep.Charge, step(later(), "先用后付 确认下单"))
        val s = screen(TB, el("确认订单", 60, false), el("下单并支付", 900))
        assertEquals(PayStep.OrderAndPay, step(s, "下单并支付"))
        for (charge in listOf("免密支付", "小额免密支付", "信用付 立即下单", "月付 确认购买")) {
            val c = screen(TB, el("确认订单", 60, false), el(charge, 900))
            assertEquals(charge, PayStep.Charge, step(c, charge))
        }
    }

    @Test fun switchesMapStepsToRefusals() {
        val off = PaySwitches(placeOrder = false, advanceToPay = false)
        assertEquals(Refusals.PAY_SWITCH_ORDER, off.stop(PayStep.Order))
        assertEquals(Refusals.PAY_SWITCH_PAY, off.stop(PayStep.PayEntry))
        assertEquals(Refusals.PAY_SWITCH_ORDER, off.stop(PayStep.OrderAndPay))
        assertEquals(Refusals.PAY_SWITCH_PAY, PaySwitches(true, false).stop(PayStep.OrderAndPay))
        assertEquals(Refusals.PAY_SWITCH_PAY, off.stop(PayStep.CashierConfirm))
        assertEquals(Refusals.PAY_SWITCH_PAY, PaySwitches(true, false).stop(PayStep.CashierConfirm))
        for (s in listOf(off, PaySwitches.DEFAULT)) assertNull(s.stop(PayStep.Charge))
        for (step in PayStep.entries) assertNull(PaySwitches.DEFAULT.stop(step))
        assertEquals(PaySwitches(true, true), PaySwitches.DEFAULT)
    }

    // ---------- 帮你下单 ----------

    @Test fun placeOrderOffStopsSubmitForEveryRun() = runTest {
        for (p in everyone) {
            val r = run(order(), PaySwitches(placeOrder = false, advanceToPay = true), p, answer = AskFirstChoice.Once)
            val out = error(r.tap("提交订单"))
            assertTrue("$p -> $out", out in stopped(p, Refusals.PAY_SWITCH_ORDER))
            assertTrue(p.toString(), r.phone.taps.isEmpty())
            // 不弹卡:直接交用户接管,点卡上的允许也不能替用户点下单
            assertTrue(r.cards.asked.isEmpty())
        }
    }

    @Test fun placeOrderOnSubmitsWithoutACard() = runTest {
        val r = run(order(), PaySwitches(placeOrder = true, advanceToPay = false))
        assertNull(error(r.tap("提交订单")))
        assertEquals(listOf("提交订单"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 推进到付款 ----------

    @Test fun advanceToPayOffStopsPayEntryForEveryRun() = runTest {
        for (p in everyone) {
            val r = run(unpaid(), PaySwitches(placeOrder = true, advanceToPay = false), p, answer = AskFirstChoice.Once)
            val out = error(r.tap("去支付"))
            assertTrue("$p -> $out", out in stopped(p, Refusals.PAY_SWITCH_PAY))
            assertTrue(p.toString(), r.phone.taps.isEmpty())
            assertTrue(r.cards.asked.isEmpty())
        }
    }

    @Test fun advanceToPayOnGoesToTheCashierWithoutACard() = runTest {
        val r = run(unpaid(), PaySwitches(placeOrder = false, advanceToPay = true))
        assertNull(error(r.tap("去支付")))
        assertEquals(listOf("去支付"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 直接扣款的一律先问 ----------

    @Test fun cashierConfirmFollowsAdvanceToPay() = runTest {
        // 0.7.2.0:收银台上普通的确认支付归「推进到付款」:开着由晃儿点(之后验密页交本人),关着停下
        for (s in listOf(PaySwitches(true, true), PaySwitches(false, true))) {
            val r = run(cashier(), s, answer = AskFirstChoice.Deny)
            assertNull(s.toString(), error(r.tap("确认支付")))
            assertEquals(listOf("确认支付"), r.phone.taps)
            assertTrue(r.cards.asked.isEmpty())
        }
        for (s in listOf(PaySwitches(false, false), PaySwitches(true, false))) {
            val r = run(cashier(), s, answer = AskFirstChoice.Once)
            assertEquals(s.toString(), Refusals.PAY_SWITCH_PAY, error(r.tap("确认支付")))
            assertTrue(r.phone.taps.isEmpty())
            assertTrue(r.cards.asked.isEmpty())
        }
    }

    /** 付款验证页:收银台点完确认支付后弹出的支付密码键盘。 */
    private fun auth() = screen("com.eg.android.AlipayGphone",
        el("请输入支付密码", 60, false), el("¥55.17", 200, false), el("1", 1200), el("2", 1300))

    @Test fun bothSwitchesOnWalksSubmitPayEntryAndCashierWithoutACard() = runTest {
        // 0.7.3.10(移植 11-24 用户批的推进到付款):两个开关都开时,提交订单 → 待付款页「去支付」→ 收银台确认支付一路点下去,
        // 都不出卡,停在支付密码页交本人;同一单的收银台不能再付第二次
        val r = run(order(), PaySwitches(placeOrder = true, advanceToPay = true), answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("提交订单")))
        r.phone.now = unpaid()
        assertNull(error(r.tap("去支付")))
        r.phone.now = cashier()
        assertNull(error(r.tap("确认支付")))
        assertEquals(listOf("提交订单", "去支付", "确认支付"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
        r.phone.now = auth()
        assertEquals("payment_auth_required", error(r.tap("1")))
        assertEquals(3, r.phone.taps.size)
        r.phone.now = cashier()
        assertEquals(Refusals.PURCHASE_COMMITTED, error(r.tap("确认支付")))
        assertEquals(3, r.phone.taps.size)
    }

    @Test fun payEntryOnTheUnpaidPageIsLetThroughOnlyOnce() = runTest {
        // 待付款页进收银台只放一次:收银台退回来再点「去支付」不算同一单的入口(防反复进收银台、重复付)
        val r = run(order(), PaySwitches.DEFAULT, answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("提交订单")))
        r.phone.now = unpaid()
        assertNull(error(r.tap("去支付")))
        r.phone.now = unpaid()
        assertEquals(Refusals.PURCHASE_COMMITTED, error(r.tap("去支付")))
        assertEquals(listOf("提交订单", "去支付"), r.phone.taps)
    }

    @Test fun payEntryAfterSubmitStillFollowsTheSwitch() = runTest {
        // 推进到付款关着:提交订单照放,待付款页的「去支付」照旧停下交用户,不因为是同一单就放
        val r = run(order(), PaySwitches(placeOrder = true, advanceToPay = false), answer = AskFirstChoice.Once)
        assertNull(error(r.tap("提交订单")))
        r.phone.now = unpaid()
        assertEquals(Refusals.PAY_SWITCH_PAY, error(r.tap("去支付")))
        assertEquals(listOf("提交订单"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
    }

    @Test fun submitStraightToCashierThenConfirmWithoutACard() = runTest {
        // 美团、淘宝常见:提交订单直接进收银台,确认支付归推进到付款
        val r = run(order(), PaySwitches.DEFAULT, answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("提交订单")))
        r.phone.now = cashier()
        assertNull(error(r.tap("确认支付")))
        assertEquals(listOf("提交订单", "确认支付"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
    }

    @Test fun meituanConfirmPageInstantPayRunsWithoutACard() = runTest {
        // 路书铺量 S6-a1(11-24):美团外卖确认订单页只有「立即支付」,点了生成订单进收银台
        val mt = screen("com.sankuai.meituan",
            el("提交订单", 60, false), el("美丽豪酒店1号楼", 140, false), el("暖心五福自选套餐", 300, false),
            el("合计 ¥21.9", 900, false), el("立即支付", 940))
        val r = run(mt, PaySwitches.DEFAULT, answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("立即支付")))
        assertEquals(listOf("立即支付"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
    }

    @Test fun noPasswordChargeOnTheUnpaidPageStillAsksWithBothSwitchesOn() = runTest {
        // 12-14 淘宝误付款那类:免密支付一点就扣钱。提交后到了待付款页,底部是「免密支付 ¥55.17」:开关全开也先弹付款卡,不同意不点
        val r = run(order(), PaySwitches.DEFAULT, answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("提交订单")))
        r.phone.now = screen(TB, el("订单详情", 60, false), el("等待买家付款", 120, false), el("实付款 ¥55.17", 600, false),
            el("取消订单", 940), el("免密支付 ¥55.17", 1000))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("免密支付 ¥55.17")))
        assertEquals(listOf("提交订单"), r.phone.taps)
        assertEquals(1, r.cards.asked.size)
    }

    @Test fun deferredPayAlwaysAsksWhateverTheSwitches() = runTest {
        for (s in listOf(PaySwitches(true, true), PaySwitches(false, false))) {
            val r = run(later(), s, answer = AskFirstChoice.Deny)
            assertEquals(s.toString(), Refusals.ASK_FIRST_DECLINED, error(r.tap("先用后付 确认下单")))
            assertTrue(r.phone.taps.isEmpty())
            assertEquals(1, r.cards.asked.size)
        }
        // 用户这一次允许了才点
        val ok = run(later(), PaySwitches.DEFAULT, answer = AskFirstChoice.Once)
        ok.tap("先用后付 确认下单")
        assertEquals(1, ok.cards.asked.size)
    }

    @Test fun unattendedAndChildCannotChargeEvenWithSwitchesOn() = runTest {
        for (p in listOf(unattended, child)) {
            val r = run(cashier(), PaySwitches.DEFAULT, p, answer = AskFirstChoice.Once)
            val out = error(r.tap("确认支付"))
            assertTrue("$p -> $out", out in noOne)
            assertTrue(r.phone.taps.isEmpty())
        }
    }

    // ---------- 开关开着也不放宽的运行 ----------

    @Test fun unattendedAndChildDoNotPlaceOrdersEvenWithSwitchesOn() = runTest {
        // 无人值守、子任务问不到人:开关开着也不替用户下单,交还走「需要用户」通知
        for (p in listOf(unattended, child)) {
            val r = run(order(), PaySwitches.DEFAULT, p)
            val out = error(r.tap("提交订单"))
            assertTrue("$p -> $out", out in noOne)
            assertTrue(r.phone.taps.isEmpty())
        }
    }

    /**
     * 0.7.2.7(fix/0727-rbshare):用户在自己电脑上经 MCP 交来、人在手机旁的任务按正常任务走安全中心的两个开关:
     * 开着时和手机上发起的一样一路点到验密页(验密页照旧 payment_auth_required 交本人),关着时一样停下。
     */
    @Test fun remoteRunsFollowSwitchesLikeThePhone() = runTest {
        val placed = run(order(), PaySwitches.DEFAULT, remote, answer = AskFirstChoice.Deny)
        assertNull(error(placed.tap("提交订单")))
        assertEquals(listOf("提交订单"), placed.phone.taps)
        assertTrue(placed.cards.asked.isEmpty())
        val paid = run(cashier(), PaySwitches.DEFAULT, remote, answer = AskFirstChoice.Deny)
        assertNull(error(paid.tap("确认支付")))
        assertEquals(listOf("确认支付"), paid.phone.taps)
        val off = run(cashier(), PaySwitches(false, false), remote, answer = AskFirstChoice.Once)
        assertEquals(Refusals.PAY_SWITCH_PAY, error(off.tap("确认支付")))
        assertTrue(off.phone.taps.isEmpty())
        // 免密 / 先用后付:照旧弹付款卡,没人点「确认付款」就不点
        val later = run(later(), PaySwitches.DEFAULT, remote, answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(later.tap("先用后付 确认下单")))
        assertTrue(later.phone.taps.isEmpty())
        assertEquals(1, later.cards.asked.size)
    }

    @Test fun noticeTaintedRunsStillAskWithSwitchesOn() = runTest {
        val tainted = run(order(), PaySwitches.DEFAULT, present, answer = AskFirstChoice.Deny, alwaysAsk = true)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(tainted.tap("提交订单")))
        assertTrue(tainted.phone.taps.isEmpty())
        assertEquals(1, tainted.cards.asked.size)
    }

    @Test fun replayNeverPlacesOrdersOnItsOwn() = runTest {
        // 经验回放不调模型:开关开着也不替用户下单,照旧先问
        val r = run(order(), PaySwitches.DEFAULT, answer = AskFirstChoice.Deny)
        r.tools.execute(Part.ToolCall("r0", "phone_observe", "{}"))
        val e = r.phone.now.elements.first { it.name == "提交订单" }
        r.phone.aiming = "提交订单"
        val out = r.executor.run(Part.ToolCall("rp", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${r.phone.now.snapshotId}"}"""), Origin.Replay)
        assertTrue("replay -> ${error(out)}", out is ActionOutcome.Refused)
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun switchesAreReadLiveEveryStep() = runTest {
        var s = PaySwitches(placeOrder = false)
        val phone = Phone(order())
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = Cards(AskFirstChoice.Deny), paySwitches = { s })
        val r = Run(phone, ex, Cards(null), tools)
        assertEquals(Refusals.PAY_SWITCH_ORDER, error(r.tap("提交订单")))
        // 用户在安全中心打开「帮你下单」:下一步起生效
        s = PaySwitches.DEFAULT
        assertNull(error(r.tap("提交订单")))
        assertEquals(listOf("提交订单"), phone.taps)
    }
}
