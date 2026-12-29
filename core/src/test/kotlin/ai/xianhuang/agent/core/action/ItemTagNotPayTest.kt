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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.11 付款线 P4(0.7.3.10 真机):拼多多搜索结果里点一张带「先用后付」标签的商品卡,被当成先用后付扣款,弹了付款卡
 * (「要在拼多多付这笔钱吗」)。商品卡是内容项,付款方式只是它上面的标签:点它是打开这件商品。屏是合成的。
 */
class ItemTagNotPayTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val PDD = "com.xunmeng.pinduoduo"
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "ViewGroup" else "text", name, 250, y + 100, listOf(20, y, 480, y + 200), null, clickable, false, false)
    private fun screen(vararg els: UiElement) = ScreenSnapshot("s${++n}", PDD, els.toList(), 1080, 2400)

    private val card = "示例彩色回形针办公用品大桶装 先用后付 ¥ 1.0 本店已拼10万+"

    /** 搜索结果:几张商品卡,其中一张带先用后付标签。 */
    private fun results() = screen(
        el("综合", 60), el("销量", 60), el("价格", 60),
        el(card, 200), el("示例金属回形针100枚 ¥ 1.1 已拼5万+", 420), el("示例长尾夹套装 ¥ 2.9 已拼2万+", 640))

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }

    private suspend fun tap(s: ScreenSnapshot, label: String): Triple<String?, Int, Cards> {
        var taps = 0
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = s
            override suspend fun peek() = s
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps++; return ActionResult.Ok(changed = true) }
        }
        val said = "在拼多多帮我买一盒回形针,挑最便宜的,直接下单付款"
        val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = cards, paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val e = s.elements.first { it.name == label }
        val out = ex.run(Part.ToolCall("t", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${s.snapshotId}"}"""), Origin.Model(2))
        val code = when (out) {
            is ActionOutcome.Refused -> out.code
            else -> (out.execution().content["error"] as? JsonPrimitive)?.content
        }
        return Triple(code, taps, cards)
    }

    @Test fun tappingAProductCardWithAPayLaterTagOpensItWithoutAPayCard() = runTest {
        val (code, taps, cards) = tap(results(), card)
        assertNull(code)
        assertEquals(1, taps)
        assertTrue(cards.asked.toString(), cards.asked.isEmpty())
    }

    @Test fun aPayLaterButtonStillShowsThePayCard() = runTest {
        // 确认订单页上的先用后付按钮:照旧先弹付款卡
        val s = screen(el("确认订单", 60, false), el("合计 ¥1.0", 800, false), el("先用后付 确认下单", 1000))
        val (code, taps, cards) = tap(s, "先用后付 确认下单")
        assertEquals(Refusals.ASK_FIRST_DECLINED, code)
        assertEquals(0, taps)
        assertEquals(1, cards.asked.size)
    }

    @Test fun tagOnItemRules() {
        val s = results()
        assertNull(DeferredPay.detect(s.elements.first { it.name == card }, s))
        assertTrue(DeferredPay.tagOnItem(card))
        assertTrue(DeferredPay.tagOnItem("示例无线蓝牙耳机降噪长续航 免密支付 ¥ 59"))
        // 按钮、付款方式那一行:不是内容项
        for (button in listOf("先用后付", "先用后付 ¥19.9", "先用后付 确认下单", "免密支付 ¥6.8", "开通免密支付并付款", "确认使用美团月付",
            "先享后付 0元下单，确认收货后再付", "先用后付 确认收货后付款，逾期将自动扣款")) {
            assertTrue(button, !DeferredPay.tagOnItem(button))
        }
        // 长长一段但带动作词(开通、确认、支付):照按钮算,宁可多问
        assertTrue(!DeferredPay.tagOnItem("同意服务协议并开通先用后付，之后在本店购物可先收货再付款"))
        // 没有付款方式的字:和这条规则无关
        assertTrue(!DeferredPay.tagOnItem("示例金属回形针100枚 ¥ 1.1 已拼5万+"))
    }
}
