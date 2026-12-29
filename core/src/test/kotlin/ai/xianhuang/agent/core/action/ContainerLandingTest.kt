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
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.20:支付宝账单页点底部的「分析」被当成付款(农场 12-24 13r-zfb-1-s3r30a1 第 6 步、13r-zfb-11-s3r30a3 第 7、8 步、13r-zfb-25-s3r30a2 第 39 步)。
 * 「分析」没进无障碍树,落点上最小的可点元素是整页那一块,它的名字是全页的字拼的,里面有「转账」「退款」「缴费」这些筛选项。
 * 屏上的元素、位置和屏上文字取自 13r-zfb-11-s3r30a3 第 12 屏。
 */
class ContainerLandingTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, b: List<Int>, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "View" else "TextView", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false)

    private val BILLS = "搜索交易记录 贴纸 全部 支出 转账 退款 订单 线下消费 充值缴费 网购 二维码收款 筛选 没有找到近一年的相关记录 找找其他的吧 查看更早的账单"

    private fun bills(page: String = BILLS) = ScreenSnapshot("s${++n}", "com.eg.android.AlipayGphone", listOf(
        el(page, listOf(0, 0, 999, 999)),
        el("搜索交易记录", listOf(106, 56, 643, 96)), el("贴纸", listOf(656, 56, 866, 96)),
        el("全部", listOf(31, 112, 173, 147)), el("支出", listOf(191, 112, 333, 147)), el("转账", listOf(351, 112, 493, 147)), el("退款", listOf(511, 112, 652, 147)),
        el("没有找到近一年的相关记录", listOf(31, 529, 969, 563), false), el("找找其他的吧", listOf(31, 572, 969, 594), false),
        el("查看更早的账单", listOf(326, 593, 677, 628)), el("返回", listOf(20, 51, 82, 100)),
    ), 1080, 2460)

    /** 在 [s] 上按坐标点一下,返回错误码;[ocr] 是那一屏的屏上文字,[card] 是付款卡、确认卡上的回答。 */
    private suspend fun tap(s: ScreenSnapshot, x: Int, y: Int, ocr: List<VisibleTextLine>, target: String? = null): String? {
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = s
            override suspend fun peek() = s
            override suspend fun readVisibleText() = ocr
            override suspend fun tapXY(x: Int, y: Int) = ActionResult.Ok(changed = true)
        }
        val said = "看看上个月的账单分析"
        val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = object : AskFirstConfirm { override suspend fun ask(hit: AskFirst.Hit) = AskFirstChoice.Deny },
            paySwitches = { PaySwitches.DEFAULT })
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val said2 = target?.let { ""","target":"$it"""" }.orEmpty()
        return when (val out = ex.run(Part.ToolCall("t", "phone_tap", """{"x":$x,"y":$y$said2}"""), Origin.Model(2))) {
            is ActionOutcome.Refused -> out.code
            else -> (out.execution().content["error"] as? JsonPrimitive)?.content
        }
    }

    private val bar = listOf(
        VisibleTextLine("列表", listOf(140, 935, 210, 955)), VisibleTextLine("(C分析", listOf(440, 930, 570, 956)), VisibleTextLine("记账", listOf(780, 935, 850, 955)),
    )

    @Test fun theAnalysisTabOnTheBillPageOpens() = runTest {
        assertNull(tap(bills(), 510, 945, bar))
        assertNull(tap(bills(), 510, 945, bar, "底部中间「分析」按钮（带饼图图标，在「列表」和「记账」之间）"))
    }

    /** 落点上读到的就是付款的字:照旧先问。 */
    @Test fun aPayButtonDrawnInsideTheSameContainerStillAsks() = runTest {
        for (w in listOf("转账", "立即支付", "确认付款 ¥38.50"))
            assertEquals(w, "confirmation_required", tap(bills(), 510, 945, listOf(VisibleTextLine(w, listOf(440, 930, 570, 956)))))
    }

    /** 落点上读不出字,或整页写着成交按钮:不放过。 */
    @Test fun anUnreadableSpotOrADealPageStillAsks() = runTest {
        assertEquals("confirmation_required", tap(bills(), 510, 945, emptyList()))
        assertEquals("confirmation_required", tap(bills("确认订单 示例商品 合计 ¥38.50 转账 提交订单"), 510, 945, bar))
    }
}
