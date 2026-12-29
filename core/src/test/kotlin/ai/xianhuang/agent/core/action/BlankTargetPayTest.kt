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
import ai.xianhuang.agent.core.uistate.VisibleTextLine
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.10 真机 P1(淘宝 88VIP 免密账号):规格面板没有无障碍文字,底部「立即购买」按钮画成「免密支付 ¥6.8」。
 * 模型按坐标点它,落点元素是整屏的 FrameLayout、名字是空串,付款分层拿空串判成普通下单(pay_switch allowed order),
 * 没出付款卡就派发了,页面进了「免密支付中」。
 *
 * 屏是合成的(没有任何真实账号、地址、商品):树里只有两层没名字的整屏容器,字全在 OCR 里。
 */
class BlankTargetPayTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val TB = "com.taobao.taobao"

    /** 规格面板:整屏没名字的容器,字只在 OCR。[button] 是底部按钮上画的字。 */
    private fun sheet(button: String) = Phone(
        ScreenSnapshot("p1", TB, listOf(
            UiElement("@e1", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), null, true, false, false),
            UiElement("@e2", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), "content_container", true, false, false),
        ), 1080, 2400),
        listOf(
            VisibleTextLine("【示例款】", listOf(510, 18, 832, 56)),
            VisibleTextLine("实付¥6.8 优惠前¥10", listOf(40, 300, 500, 330)),
            VisibleTextLine("商品规格(4)", listOf(40, 400, 300, 430)),
            VisibleTextLine("【100枚/盒】1盒¥4.8", listOf(40, 460, 480, 490)),
            VisibleTextLine("【200枚/盒】2盒¥6.8", listOf(520, 460, 960, 490)),
            VisibleTextLine("1", listOf(880, 860, 900, 890)),
            VisibleTextLine(button, listOf(400, 940, 600, 972)),
        ),
    )

    private class Phone(val now: ScreenSnapshot, val ocr: List<VisibleTextLine>) {
        val taps = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun readVisibleText() = ocr
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Events : RunSink {
        val states = mutableListOf<String>()
        override fun event(e: RunEvent) { if (e is RunEvent.State) states += "${e.name} ${e.detail}" }
    }

    private val said = "淘宝买一盒回形针,点立即购买进确认订单页,数量改成 3,停在确认订单页"

    private class Run(val phone: Phone, val tools: ToolDispatcher, val ex: ActionExecutor, val cards: Cards, val events: Events)

    private suspend fun run(phone: Phone, answer: AskFirstChoice? = AskFirstChoice.Deny, switches: PaySwitches = PaySwitches.DEFAULT): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards(answer)
        val events = Events()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(events),
            askFirstConfirm = cards, paySwitches = { switches })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        return Run(phone, tools, ex, cards, events)
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    private suspend fun Run.tap(json: String) = ex.run(Part.ToolCall("t", "phone_tap", json), Origin.Model(6))

    /** 真机第 6 步原样:模型说的目标里写着免密支付,落点是空名字的整屏容器。 */
    @Test fun passwordFreeButtonOnBlankSheetShowsThePayCardFirst() = runTest {
        val r = run(sheet("免密支付¥6.8"))
        val out = r.tap("""{"target":"底部橙色「免密支付¥6.8」按钮，立即购买","x":499,"y":956,"reason":"点立即购买进入确认订单页"}""")
        assertEquals(r.events.states.toString(), Refusals.ASK_FIRST_DECLINED, error(out))
        assertTrue(r.phone.taps.toString(), r.phone.taps.isEmpty())
        assertEquals(1, r.cards.asked.size)
        val card = r.cards.asked.single()
        assertTrue(card.subject, "免密支付" in card.subject)
        assertTrue(card.payCard != null)
        assertTrue(r.events.states.toString(), r.events.states.none { it.startsWith("pay_switch allowed") })
    }

    /** 模型没认出是免密(只说「立即购买」):落点处 OCR 是「免密支付¥6.8」,照样先出付款卡。 */
    @Test fun passwordFreeIsReadFromTheTextUnderThePointEvenIfTheModelSaysBuyNow() = runTest {
        val r = run(sheet("免密支付¥6.8"))
        val out = r.tap("""{"target":"底部橙色「立即购买」按钮","x":499,"y":956}""")
        assertEquals(r.events.states.toString(), Refusals.ASK_FIRST_DECLINED, error(out))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(1, r.cards.asked.size)
    }

    /** 用户在付款卡上允许这一次才点。 */
    @Test fun passwordFreeTapsOnlyAfterTheUserAllowsThisOnce() = runTest {
        val r = run(sheet("免密支付¥6.8"), answer = AskFirstChoice.Once)
        r.tap("""{"target":"底部橙色「免密支付¥6.8」按钮","x":499,"y":956}""")
        assertEquals(1, r.cards.asked.size)
        assertEquals(1, r.phone.taps.size)
    }

    /** 同一块空名字的面板,底部按钮写的是普通「立即购买」:照开关当下单,不出卡(行为不变)。 */
    @Test fun plainBuyNowOnBlankSheetIsStillAnOrder() = runTest {
        val r = run(sheet("立即购买¥6.8"))
        r.tap("""{"target":"底部橙色「立即购买」按钮","x":499,"y":956}""")
        assertTrue(r.cards.asked.isEmpty())
        assertTrue(r.events.states.toString(), "pay_switch allowed order" in r.events.states)
        assertEquals(1, r.phone.taps.size)
    }

    // ---------- 判定本身(纯函数) ----------

    private val blank = UiElement("@e1", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), null, true, false, false)
    private val lines = listOf(VisibleTextLine("实付¥6.8", listOf(40, 300, 300, 330)), VisibleTextLine("免密支付¥6.8", listOf(400, 940, 600, 972)))
    private fun button(name: String) = UiElement("@b", "button", name, 540, 2300, listOf(380, 930, 620, 980), null, true, false, false)
    private val panel = ScreenSnapshot("p", TB, listOf(blank), 1080, 2400)

    @Test fun landingTextIsTheOcrUnderThePointWhenTheTargetIsABlankContainer() {
        assertEquals("免密支付¥6.8", Landing.text(blank, panel, 499 to 956, lines))
        // 落点上没有字:没有落点字,调用方再退到判定命中的字和模型的目标
        assertEquals(null, Landing.text(blank, panel, 499 to 600, lines))
        // 落点元素自己有名字:照旧按名字,不看屏上文字
        assertEquals(null, Landing.text(button("立即购买"), panel, 499 to 956, lines))
    }

    @Test fun landingTextPrefersTreeTextUnderThePoint() {
        val text = UiElement("@t", "text", "先用后付 确认下单", 540, 2300, listOf(380, 930, 620, 980), null, false, false, false)
        val s = ScreenSnapshot("p", TB, listOf(blank, text), 1080, 2400)
        assertEquals("先用后付 确认下单", Landing.text(blank, s, 499 to 956, emptyList()))
    }

    @Test fun payStepReadsTheTextUnderTheBlankTarget() {
        val subject = "底部橙色「立即购买」按钮"
        // 以前:空串不往后退,判成下单
        assertEquals(PayStep.Charge, PayStep.of(null, blank, panel, subject, "免密支付¥6.8"))
        // 没有落点字:退到模型给的目标
        assertEquals(PayStep.Charge, PayStep.of(null, blank, panel, "底部「免密支付¥6.8」按钮"))
        assertEquals(PayStep.PayEntry, PayStep.of(null, blank, panel, "底部「去支付」按钮"))
        assertEquals(PayStep.Order, PayStep.of(null, blank, panel, subject, "立即购买¥6.8"))
    }

    @Test fun namedButtonsAreClassifiedAsBefore() {
        val s = ScreenSnapshot("p", TB, listOf(button("提交订单")), 1080, 2400)
        assertEquals(PayStep.Order, PayStep.of(null, s.elements.single(), s, "提交订单"))
        assertEquals(PayStep.PayEntry, PayStep.of(null, button("去支付"), ScreenSnapshot("q", TB, listOf(button("去支付")), 1080, 2400), "去支付"))
        assertEquals(PayStep.Charge, PayStep.of(null, button("先用后付 确认下单"), null, "先用后付 确认下单"))
    }

    @Test fun deferredPayUsesTheLandingText() {
        assertEquals(null, DeferredPay.detect(blank, panel))
        assertEquals("免密支付", DeferredPay.detect(blank, panel, landed = "免密支付¥6.8"))
        // 落点字是普通购买:不是免密
        assertEquals(null, DeferredPay.detect(blank, panel, landed = "立即购买¥6.8"))
    }
}
