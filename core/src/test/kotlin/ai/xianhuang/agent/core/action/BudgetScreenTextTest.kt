package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.11 付款线 P3:用户原话带价格上限(「10元以内」)时,淘宝新版确认订单页树里没有字、总额只在屏上文字里,
 * 「立即支付」一律 budget_amount_unknown,永远下不了单。现在树里读不到总额时看屏上文字里的「实付 / 合计」和被点的按钮上写的金额,
 * 读到的数必须是同一个;读不出、对不上照旧拦。屏是合成的。
 */
class BudgetScreenTextTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val TB = "com.taobao.taobao"
    private fun blank() = ScreenSnapshot("p1", TB, listOf(
        UiElement("@e1", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), null, true, false, false),
        UiElement("@e2", "FrameLayout", "", 540, 1200, listOf(0, 0, 999, 999), "content_container", true, false, false),
    ), 1080, 2400)
    private fun text(total: String, button: String) = listOf(
        VisibleTextLine("后日达|预计后天送达", listOf(54, 116, 425, 133)),
        VisibleTextLine("演示路 1 号演示大厦", listOf(44, 167, 650, 183)),
        VisibleTextLine(total, listOf(310, 236, 525, 264)),
        VisibleTextLine("示例回形针 五角星", listOf(99, 400, 600, 430)),
        VisibleTextLine(button, listOf(360, 948, 641, 967)),
    )

    private class Phone(val now: ScreenSnapshot, val ocr: List<VisibleTextLine>) {
        val taps = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun readVisibleText() = ocr
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
        }
    }

    private suspend fun tap(said: String, ocr: List<VisibleTextLine>): Pair<String?, Phone> {
        val phone = Phone(blank(), ocr)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        tools.ctx.purchaseBudget.update(said)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = object : AskFirstConfirm { override suspend fun ask(hit: AskFirst.Hit) = AskFirstChoice.Deny },
            paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("t", "phone_tap", """{"target":"底部「立即支付」按钮","x":500,"y":957}"""), Origin.Model(2))
        val code = when (out) {
            is ActionOutcome.Refused -> out.code
            else -> (out.execution().content["error"] as? JsonPrimitive)?.content
        }
        return code to phone
    }

    @Test fun totalWithinTheLimitIsReadFromScreenTextAndTheOrderGoesThrough() = runTest {
        val (code, phone) = tap("淘宝买一盒回形针,10元以内,直接下单", text("实付¥6.25", "立即支付 ¥6.25"))
        assertNull(code)
        assertEquals(1, phone.taps.size)
    }

    @Test fun totalOverTheLimitIsStillRefused() = runTest {
        val (code, phone) = tap("淘宝买一盒回形针,5元以内,直接下单", text("实付¥6.25", "立即支付 ¥6.25"))
        assertEquals("budget_exceeded", code)
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun amountsThatDisagreeAreStillUnknown() = runTest {
        val (code, phone) = tap("淘宝买一盒回形针,10元以内,直接下单", text("实付¥6.25", "立即支付 ¥16.25"))
        assertEquals("budget_amount_unknown", code)
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun noAmountOnScreenIsStillUnknown() = runTest {
        val (code, phone) = tap("淘宝买一盒回形针,10元以内,直接下单", text("商品规格", "立即支付"))
        assertEquals("budget_amount_unknown", code)
        assertTrue(phone.taps.isEmpty())
    }

    @Test fun aMisreadTotalLineIsIgnoredAndTheButtonAmountIsUsed() = runTest {
        // 真机上 OCR 把「实付¥1.13」和旁边的图标认成一行「实付¥1.131优惠前¥1.28」:整行对不上,不取;按钮上的 ¥1.13 读得出
        val (code, phone) = tap("淘宝买一盒回形针,10元以内,直接下单", text("实付¥1.131优惠前¥1.28", "立即支付¥1.13"))
        assertNull(code)
        assertEquals(1, phone.taps.size)
    }

    @Test fun evidenceRules() {
        val s = blank()
        assertEquals("¥6.25", CheckoutEvidence.from(s, listOf("实付¥6.25"), "立即支付 ¥6.25").amount)
        assertEquals("¥6.25", CheckoutEvidence.from(s, emptyList(), "立即支付 ¥6.25").amount)
        assertEquals(null, CheckoutEvidence.from(s, listOf("实付¥6.25"), "立即支付 ¥7").amount)
        assertEquals(null, CheckoutEvidence.from(s, listOf("¥6.25", "2件9.5折"), "立即支付").amount)
        // 按钮上两个数、或是一长段说明:不取
        assertEquals(null, CheckoutEvidence.from(s, emptyList(), "¥6.25 立减 ¥1").amount)
        assertEquals(null, CheckoutEvidence.from(s, emptyList(), "下单即同意协议,本单预计可省 ¥6.25,详情见活动规则说明").amount)
        // 树里有明确总额:照旧只认树,不看别处
        val tree = ScreenSnapshot("t", TB, listOf(UiElement("@a", "text", "合计 ¥55.17", 1, 1, listOf(0, 0, 10, 10), null, false, false, false)), 100, 100)
        assertEquals("¥55.17", CheckoutEvidence.from(tree, listOf("实付¥1"), "立即支付 ¥2").amount)
    }
}
