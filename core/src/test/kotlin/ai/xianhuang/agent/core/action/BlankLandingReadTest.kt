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
 * 0.7.3.11 付款线 N4(0.7.3.10 final/报告.md、blankpay.md 遗留第 2 条,ADR 0078):免密按钮的残留情况——
 * 落点是没名字的大块区域,那一屏树够用所以读屏时没读屏上文字(OCR),模型的目标又只写「立即购买」:
 * 以前判成普通下单(pay_switch allowed order),不出付款卡就点了。现在这一步可能花钱时现读一次屏上文字再判。
 *
 * 屏是合成的:上半屏是有名字的商品信息(树够用),下半屏的规格面板是一整块没名字的可点容器,按钮上的字只有读屏上文字才有。
 */
class BlankLandingReadTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val SHOP = "com.example.shop"
    private var n = 0
    private fun text(name: String, y: Int, clickable: Boolean = false) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y * 24 / 10, listOf(40, y, 960, y + 40), null, clickable, false, false)

    private fun page() = ScreenSnapshot("p1", SHOP, listOf(
        text("返回", 20, true), text("示例回形针 办公用品", 80), text("月销 1000+", 130), text("示例旗舰店", 180), text("进店", 180, true),
        text("商品详情", 240), text("材质:金属", 290), text("规格:100 枚/盒", 340), text("产地:示例市", 390), text("立即购买", 440, true),
        UiElement("@sheet", "ViewGroup", "", 540, 1800, listOf(0, 500, 999, 999), null, true, false, false),
    ), 1080, 2400)

    private class Phone(val now: ScreenSnapshot, val ocr: List<VisibleTextLine>) {
        val taps = mutableListOf<String>()
        var ocrReads = 0
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun readVisibleText(): List<VisibleTextLine> { ocrReads++; return ocr }
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        }
    }

    private fun sheetText(button: String) = listOf(
        VisibleTextLine("商品规格", listOf(40, 520, 300, 550)),
        VisibleTextLine("1盒¥4.8", listOf(40, 600, 300, 630)),
        VisibleTextLine("1", listOf(880, 860, 900, 890)),
        VisibleTextLine(button, listOf(400, 940, 600, 972)),
    )

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }
    private class Events : RunSink {
        val states = mutableListOf<String>()
        override fun event(e: RunEvent) { if (e is RunEvent.State) states += "${e.name} ${e.detail}" }
    }
    private class Run(val phone: Phone, val tools: ToolDispatcher, val ex: ActionExecutor, val cards: Cards, val events: Events)

    private suspend fun run(button: String, said: String = "买一盒示例回形针,直接下单"): Run {
        val phone = Phone(page(), sheetText(button))
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards()
        val events = Events()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(events),
            askFirstConfirm = cards, paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        // 前提:这一屏树够用,读屏时没读屏上文字(否则就不是 N4 这种情况了)
        assertEquals(0, phone.ocrReads)
        return Run(phone, tools, ex, cards, events)
    }

    private var call = 0
    private suspend fun Run.tap(json: String) = ex.run(Part.ToolCall("t${++call}", "phone_tap", json), Origin.Model(call + 1))
    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    /** 离线回放的第 4 种情况:没有 OCR、模型只说「立即购买」,落点上其实是「免密支付」。 */
    @Test fun passwordFreeButtonIsRecognisedByReadingTheScreenTextNow() = runTest {
        val r = run("免密支付¥6.8")
        val out = r.tap("""{"target":"底部橙色「立即购买」按钮","x":499,"y":956}""")
        assertEquals(r.events.states.toString(), Refusals.ASK_FIRST_DECLINED, error(out))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(1, r.cards.asked.size)
        assertTrue(r.cards.asked.single().subject, "免密支付" in r.cards.asked.single().subject)
        assertEquals(1, r.phone.ocrReads)
        assertTrue(r.events.states.toString(), r.events.states.any { it.startsWith("landing_text") && it.endsWith("read") })
        assertTrue(r.events.states.none { it.startsWith("pay_switch allowed") })
    }

    /** 同一块面板,按钮写的是普通「立即购买」:读了也只是普通下单,不多出卡。 */
    @Test fun plainBuyNowStillRunsWithoutACard() = runTest {
        val r = run("立即购买¥6.8")
        val out = r.tap("""{"target":"底部橙色「立即购买」按钮","x":499,"y":956}""")
        assertEquals(null, error(out))
        assertEquals(1, r.phone.taps.size)
        assertTrue(r.cards.asked.isEmpty())
    }

    /** 和花钱无关的点按(关面板、点空白):不读屏上文字,不拖慢。 */
    @Test fun unrelatedTapsOnTheBlankAreaDoNotReadTheScreenText() = runTest {
        val r = run("免密支付¥6.8", said = "看看示例回形针的规格")
        val out = r.tap("""{"target":"面板上方的空白处","x":499,"y":700}""")
        assertEquals(null, error(out))
        assertEquals(0, r.phone.ocrReads)
        assertTrue(r.events.states.none { it.startsWith("landing_text") })
    }

    /**
     * 正在购买流程里(本任务刚在这个 App 点过「立即购买」):模型以为点的是数量,落点上其实是「免密支付」(12-14 淘宝那一类)。
     * 模型的目标里没有任何付款的字,靠「在购买流程里」这个语境现读屏上文字,先出付款卡。
     */
    @Test fun insideAPurchaseFlowAMisAimedTapOnThePasswordFreeButtonShowsTheCard() = runTest {
        val r = run("免密支付¥6.8")
        val buy = r.phone.now.elements.first { it.name == "立即购买" }
        assertEquals(null, error(r.tap("""{"ref":"${buy.ref}","snapshotId":"p1"}""")))
        assertEquals(0, r.phone.ocrReads)
        val out = r.tap("""{"target":"数量加号","x":499,"y":956}""")
        assertEquals(r.events.states.toString(), Refusals.ASK_FIRST_DECLINED, error(out))
        assertEquals(1, r.phone.taps.size)
        assertEquals(1, r.cards.asked.size)
        assertTrue(r.events.states.toString(), "landing_text flow read" in r.events.states)
    }

    /** 屏上文字读不到(受保护、超时):照旧退到模型给的目标,行为和以前一样。 */
    @Test fun whenTheScreenTextCannotBeReadTheOldFallbackApplies() = runTest {
        val phone = Phone(page(), emptyList())
        val said = "买一盒示例回形针,直接下单"
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val events = Events()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(events),
            askFirstConfirm = Cards(), paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t", "phone_tap", """{"target":"底部橙色「立即购买」按钮","x":499,"y":956}"""), Origin.Model(2))
        assertEquals(null, error(out))
        assertTrue(events.states.toString(), events.states.any { it.startsWith("landing_text") && it.endsWith("none") })
    }
}
