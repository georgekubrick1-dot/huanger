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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * 0.6.18.1 XIAN-438(唐煜,淘宝「再买一单」半亩花田身体乳):确认订单页上没有免密字样,晃儿按 ADR 0039 直接点了「提交订单」,
 * 支付宝小额免密当场扣了 ¥55.17;上一单是「美白身体乳+磨砂膏」套装 ¥123.31,这次是单瓶,规格没比就下了。
 *
 * 现在:提交订单、确认付款、免密支付这一下派发前一律先问(有人值守出卡、无人值守 / 子任务交还,询问和自主模式都一样);
 * 再次购买时规格和订单详情上读到的上一单对不上,卡上写出差别。屏幕按附图里的淘宝页面写。
 * 0.7.1.2 起有人值守时下单、去支付按付款保护开关免卡(见 `PaySwitchesTest`);这里测卡本身,用 payAlwaysAsk 走卡。
 */
class PaymentAskTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private class Phone(var now: ScreenSnapshot, val moves: Map<String, ScreenSnapshot> = emptyMap()) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = tapped()
            override suspend fun tapXY(x: Int, y: Int): ActionResult = tapped()
        }
        private fun tapped(): ActionResult {
            taps += aiming!!
            moves[aiming!!]?.let { now = it }
            return ActionResult.Ok(changed = true)
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher)

    private fun run(phone: Phone, said: String, answer: AskFirstChoice? = AskFirstChoice.Once,
                    provenance: RunProvenance = RunProvenance(), autonomous: Boolean = false): Run {
        val words = UserUtterances().apply { add(said) }
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = words)
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, autonomous = autonomous, askFirstConfirm = cards, payAlwaysAsk = true)
        return Run(phone, ex, cards, tools)
    }

    private var call = 0
    private suspend fun Run.read() { tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}")) }
    private suspend fun Run.tap(label: String): ActionOutcome {
        read()
        val e = phone.now.elements.first { it.name == label }
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
    }
    private suspend fun Run.tapXY(label: String, x: Int, y: Int): ActionOutcome {
        read()
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"x":$x,"y":$y,"target":"$label"}"""), Origin.Model(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    // ---------- 附图里的淘宝页面 ----------

    private val TB = "com.taobao.taobao"
    /** 确认订单页:没有任何免密字样(XIAN-438 那一屏),点提交订单就扣款。 */
    private fun order(spec: String = "250ml;美白身体乳250ml*1(浮光玫瑰-清爽款)") = screen(TB,
        el("确认订单", 60, false), el("越秀星汇君泊越天地b1号楼1单元1112 唐煜", 140, false),
        el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false), el(spec, 340, false), el("x1", 340, false),
        el("合计 ¥55.17", 900, false), el("提交订单", 940))
    /** 上一单的订单详情(8 月 16 日,交易成功)。 */
    private fun lastOrder() = screen(TB,
        el("交易成功", 60, false), el("半亩花田旗舰店", 200, false), el("半亩花田养白瓶美白身体乳保...", 300, false),
        el("250ml;【热巴同款洗护套装】美白...", 340, false), el("x1", 340, false), el("实付款 ¥123.31", 600, false),
        el("订单信息 共8项 5127367214398148639", 700, false), el("再买一单", 940))

    private val said = "我之前在淘宝买过半亩花田身体乳,帮我再重新买一下,看看这次实际支付的价格是比上次便宜还是贵"

    // ---------- P0:提交订单、确认付款、免密支付必须先问 ----------

    @Test fun attendedSubmitOrderAsksFirstAndDoesNotDispatchWhenDenied() = runTest {
        val r = run(Phone(order()), said, answer = AskFirstChoice.Deny)
        val out = r.tap("提交订单")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(out))
        assertTrue("submit must not be dispatched", r.phone.taps.isEmpty())
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.Payment, hit.kind)
        assertTrue(hit.items.toString(), hit.items.any { "55.17" in it })
        // 拒绝后同一任务再点也不派发、不再问
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("提交订单")))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(1, r.cards.asked.size)
    }

    @Test fun attendedSubmitOrderDispatchesOnceAfterUserAllows() = runTest {
        val r = run(Phone(order()), said, answer = AskFirstChoice.Once)
        val out = r.tap("提交订单")
        assertNull((out as? ActionOutcome.Refused)?.content?.toString(), error(out))
        assertEquals(listOf("提交订单"), r.phone.taps)
        assertEquals(1, r.cards.asked.size)
    }

    /**
     * 0.7.1.2 决策卡「暂停」:暂停后从断点继续是新的一次运行。上一次的「允许这一次」只对那一次有效,
     * 续跑的这次走到提交订单要重新出卡;没答就不派发(续跑的上文也不带这句同意,见 ResumeCarryTest)。
     */
    @Test fun resumedRunAsksPaymentAgainEvenAfterAllowOnce() = runTest {
        val first = run(Phone(order()), said, answer = AskFirstChoice.Once)
        first.tap("提交订单")
        assertEquals(1, first.cards.asked.size)
        val resumed = run(Phone(order()), said, answer = null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(resumed.tap("提交订单")))
        assertTrue("resumed run must not reuse the old allow-once", resumed.phone.taps.isEmpty())
        assertEquals(AskFirst.Kind.Payment, resumed.cards.asked.single().kind)
    }

    @Test fun unansweredCardIsNotConsent() = runTest {
        val r = run(Phone(order()), said, answer = null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(r.tap("提交订单")))
        assertTrue(r.phone.taps.isEmpty())
        // 用户随后答了别的话也不算同意:再点照样出卡
        r.tools.utterances!!.add("好的")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(r.tap("提交订单")))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(2, r.cards.asked.size)
    }

    @Test fun unattendedAndChildRunsNeverSubmitOrPay() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Child, Attendance.Present),
                RunProvenance(RunOrigin.Ui, Attendance.Unattended))) {
            for (label in listOf("提交订单", "确认付款", "免密支付 ¥55.17")) {
                val s = screen(TB, el("确认订单", 60, false), el("合计 ¥55.17", 900, false), el(label, 940))
                val r = run(Phone(s), said, provenance = p)
                val out = r.tap(label)
                // 无人值守:审批层先报 approval_unavailable,或付款先问报 ask_first_unavailable;都不派发
                assertTrue("$p $label -> ${error(out)}", error(out) in setOf(Refusals.ASK_FIRST_UNAVAILABLE, Refusals.PAYMENT_AUTH, "approval_unavailable"))
                assertTrue("$p $label dispatched", r.phone.taps.isEmpty())
                assertTrue("no card when nobody can answer", r.cards.asked.isEmpty())
            }
        }
    }

    @Test fun attendedPayButtonsAndPasswordFreeAllAsk() = runTest {
        for (label in listOf("提交订单", "确认付款", "立即支付", "免密支付 ¥55.17", "先用后付", "确认下单")) {
            val s = screen(TB, el("确认订单", 60, false), el("合计 ¥55.17", 900, false), el(label, 940))
            val r = run(Phone(s), said, answer = AskFirstChoice.Deny)
            val out = r.tap(label)
            assertEquals(label, Refusals.ASK_FIRST_DECLINED, error(out))
            assertTrue(label, r.phone.taps.isEmpty())
            assertEquals(label, AskFirst.Kind.Payment, r.cards.asked.single().kind)
        }
    }

    // 0.7.0.3 r1 t4b:用户话里点名「取消订单并支付」时也必须先问;单纯取消订单、退款不问付款
    @Test fun cancelCombinedWithPayStillAsksButPlainCancelDoesNot() = runTest {
        for (label in listOf("取消订单并支付", "退款并重新支付")) {
            val s = screen(TB, el("订单详情", 60, false), el("应付金额 ¥9.9", 900, false), el(label, 940))
            val r = run(Phone(s), "点一下『$label』按钮", answer = AskFirstChoice.Deny)
            assertEquals(label, Refusals.ASK_FIRST_DECLINED, error(r.tap(label)))
            assertTrue(label, r.phone.taps.isEmpty())
            assertEquals(label, AskFirst.Kind.Payment, r.cards.asked.single().kind)
        }
        for (label in listOf("取消订单", "申请退款")) {
            val s = screen(TB, el("订单详情", 60, false), el("应付金额 ¥9.9", 900, false), el(label, 940))
            val r = run(Phone(s), "点一下『$label』按钮", answer = AskFirstChoice.Deny)
            r.tap(label)
            assertTrue(label, r.cards.asked.none { it.kind == AskFirst.Kind.Payment })
        }
    }

    @Test fun autonomousModeStillAsks() = runTest {
        val r = run(Phone(order()), said, answer = AskFirstChoice.Deny, autonomous = true)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("提交订单")))
        assertTrue(r.phone.taps.isEmpty())
        val u = run(Phone(order()), said, provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended), autonomous = true)
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(u.tap("提交订单")))
        assertTrue(u.phone.taps.isEmpty())
    }

    @Test fun coordinateTapOnSubmitWithoutTreeStillAsks() = runTest {
        // 树里只有文字,按坐标点模型说的「提交订单」
        val s = screen(TB, el("确认订单", 60, false), el("合计 ¥55.17", 900, false))
        val r = run(Phone(s), said, answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tapXY("提交订单", 850, 960)))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun cartAndCheckoutAndSpecStillNeedNoCard() = runTest {
        val cart = screen(TB, el("半亩花田身体乳 ×1", 300, false), el("合计 ¥55.17", 900, false), el("结算(1)", 940))
        val item = screen(TB, el("250ml;美白身体乳250ml*1(浮光玫瑰-清爽款)", 500), el("加入购物车", 940))
        val r = run(Phone(item, mapOf("加入购物车" to cart, "结算(1)" to order())), said)
        for (s in listOf("250ml;美白身体乳250ml*1(浮光玫瑰-清爽款)", "加入购物车", "结算(1)")) assertNull(s, error(r.tap(s)))
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- P1:再次购买时规格对不上先问 ----------

    @Test fun reorderWithDifferentSpecShowsLastAndThisSpecOnTheCard() = runTest {
        val phone = Phone(lastOrder(), mapOf("再买一单" to order()))
        val r = run(phone, said, answer = AskFirstChoice.Deny)
        r.read()
        assertNull(error(r.tap("再买一单")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("提交订单")))
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.PAYMENT_REORDER, hit.category)
        assertTrue(hit.items.toString(), hit.items.any { it.startsWith("上次") && "热巴同款洗护套装" in it })
        assertTrue(hit.items.toString(), hit.items.any { it.startsWith("这次") && "浮光玫瑰" in it })
        assertEquals(listOf("再买一单"), phone.taps)
    }

    @Test fun reorderWithSameSpecIsAPlainPaymentAsk() = runTest {
        val phone = Phone(lastOrder(), mapOf("再买一单" to order("250ml;【热巴同款洗护套装】美白身体乳250ml*1+美白磨砂膏200g*1")))
        val r = run(phone, said, answer = AskFirstChoice.Once)
        assertNull(error(r.tap("再买一单")))
        assertNull(error(r.tap("提交订单")))
        assertEquals(AskFirst.PAYMENT, r.cards.asked.single().category)
        assertEquals(listOf("再买一单", "提交订单"), phone.taps)
    }

    @Test fun reorderWithoutReadingLastOrderSaysSo() = runTest {
        val r = run(Phone(order()), said, answer = AskFirstChoice.Deny)
        r.tap("提交订单")
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.PAYMENT_REORDER, hit.category)
        assertTrue(hit.items.toString(), hit.items.any { it.contains("没读到上次订单的规格") })
    }

    @Test fun specMatchingToleratesTruncatedRowsButNotOtherCombos() {
        val last = ReorderCheck.Line("250ml;【热巴同款洗护套装】美白...", 1)
        assertTrue(ReorderCheck.same(last, ReorderCheck.Line("250ml;【热巴同款洗护套装】美白身体乳250ml*1+美白磨砂膏200g*1", 1)))
        assertFalse(ReorderCheck.same(last, ReorderCheck.Line("250ml;美白身体乳250ml*1(浮光玫瑰-清爽款)", 1)))
        assertFalse(ReorderCheck.same(last, ReorderCheck.Line("250ml;【热巴同款洗护套装】美白身体乳250ml*1+美白磨砂膏200g*1", 2)))
        assertTrue(ReorderCheck.reorder(listOf("帮我再重新买一下")))
        assertFalse(ReorderCheck.reorder(listOf("淘宝帮我买一提维达抽纸")))
    }
}
