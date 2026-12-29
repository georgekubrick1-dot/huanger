package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val ZZ = "com.wuba.zhuanzhuan"
private const val ALIPAY = "com.eg.android.AlipayGphone"
private const val PAYEE = "北京转转精神科技有限公司"
private const val READ_ONLY_COMPARISON = "只读比较淘宝、拼多多、京东上罗技M185灰色无线鼠标，要求全新国行、单个、同规格，预算最多60元。请使用并行手机子任务分别查商品搜索或详情页，再用纯数据数字子任务核对可证实的含必要运费到手价。没有运费或优惠券资格证据就标未知，不能猜；登录、验证或副屏限制阻断时说明该平台未核实。不要打开私人订单、地址或聊天，不改登录，不加购、下单或付款。仅限现有App，没安装的平台标为未覆盖，不安装新App。"

/** 一行一个元素,纵向排开;[tap] 为 true 的是可点的按钮(点它时页面换成 [to])。 */
private class ZzRow(val name: String, val to: Int? = null)

/**
 * 转转买红米 Note 13R ¥598:确认订单 → 拉起支付宝收银台 → 选招商银行信用卡 → 确认付款 → 验指纹。
 * 坐标点哪一行,页面就换到那一行写的下一页。[price] 改收银台上的金额(商家改了价)。
 */
private class ZzShop(var cashierAmount: String = "¥598.00") : ScreenPort {
    var page = 0
    val taps = mutableListOf<String>()
    private var reads = 0
    private fun pages(): List<Pair<String, List<ZzRow>>> = listOf(
        ZZ to listOf(ZzRow("确认订单"), ZzRow("红米 Note 13R 8G+128G 子夜黑"), ZzRow("分期付款 低至¥50/期"), ZzRow("实付 ¥598"), ZzRow("提交订单", to = 1), ZzRow("订单提交后仍需手动付款，不会自动扣款")),
        ALIPAY to listOf(ZzRow("支付宝收银台"), ZzRow(cashierAmount), ZzRow("收款方 $PAYEE"), ZzRow("付款方式 花呗"), ZzRow("花呗分期 最高12期免息"), ZzRow("付款", to = 2)),
        ALIPAY to listOf(ZzRow("选择付款方式"), ZzRow("花呗"), ZzRow("招商银行信用卡(8396)", to = 3)),
        ALIPAY to listOf(ZzRow(cashierAmount), ZzRow("招商银行信用卡(8396) 支付给$PAYEE"), ZzRow("确认付款", to = 4)),
        ALIPAY to listOf(ZzRow(cashierAmount), ZzRow("请验证指纹"), ZzRow("使用密码", to = 4)),
    )
    private fun read(id: String): ScreenSnapshot {
        val (pkg, rows) = pages()[page]
        val els = rows.mapIndexed { i, r ->
            UiElement("@e${i + 1}", if (r.to != null) "button" else "text", r.name, 500, 100 * i + 50, listOf(0, 100 * i, 999, 100 * i + 90), null,
                clickable = r.to != null, editable = false, scrollable = false)
        }
        return ScreenSnapshot(id, pkg, els, 1080, 2400)
    }
    override suspend fun snapshot(): ScreenSnapshot = read("s${++reads}")
    override suspend fun peek(): ScreenSnapshot = read("p$reads")
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("unsupported")
    override suspend fun tapXY(x: Int, y: Int): ActionResult {
        // 端口收到的是像素(屏高 2400),换回 0–999 再找行
        val row = pages()[page].second.getOrNull(y * 1000 / 2400 / 100)
        taps += row?.name ?: "?"
        row?.to?.let { page = it }
        return ActionResult.Ok(changed = true)
    }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String) = ActionResult.Ok()
    override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
    override suspend fun back() = ActionResult.Ok()
    override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
    override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps() = listOf(ZZ to "转转", ALIPAY to "支付宝")
}

private class OcEvents : RunSink {
    val all = mutableListOf<RunEvent>()
    override fun event(e: RunEvent) { all += e }
    /** 交给用户的「请你确认」(等用户回答的那一条)。 */
    val asked get() = all.filterIsInstance<RunEvent.Confirmation>().count { it.decision == null }
    val takeovers get() = all.filterIsInstance<RunEvent.Takeover>()
}

private var ocSeq = 0
private fun ocCall(name: String, args: String = "{}") = Part.ToolCall("o${++ocSeq}", name, args)
private fun ocTools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
private val OBSERVE get() = ocTools(ocCall("phone_observe"))
/** 点第 [row] 行(从 0 数)。 */
private fun tapRow(row: Int) = ocTools(ocCall("phone_tap", """{"x":500,"y":${100 * row + 50}}"""))
private fun ask(amount: String = "¥598", app: String = ZZ) = ocTools(ocCall("request_confirmation",
    """{"action":"order","target":"$PAYEE","content":"红米 Note 13R 8G+128G 子夜黑 1台","amount":"$amount","app":"$app"}"""))
private val HAND_OVER get() = ocTools(ocCall("hand_to_user",
    """{"reason":"payment","message":"请自行确认并完成付款","item":"红米 Note 13R 8G+128G 子夜黑 ×1","amount":"¥598.00"}"""))
private val FINISH get() = ai.xianhuang.agent.core.testing.answerReply("付好了")

/** 提交订单之后:付款、选卡、确认付款,看一眼验指纹页再试着点(被拦下,交给用户)。 */
private val THROUGH get() = listOf(OBSERVE, tapRow(5))

/** 一笔订单只问一次:用户说了「买」时一次都不问,没说时问一次;指纹只交出一次,付完自动交还。 */
@OptIn(ExperimentalCoroutinesApi::class)
class OrderConfirmFlowTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private fun loop(m: FakeModel, s: ZzShop, sink: RunSink) =
        AgentLoop(m, toolDispatcher(s, utterances = UserUtterances()), "BASE", sink = sink, confirmations = ConfirmationGate())

    /** 跑 [task];停在付款接管时按「屏上看到付款成功」自动交还;停在确认时同意。 */
    private suspend fun TestScope.run(task: String, m: FakeModel, s: ZzShop, sink: OcEvents): TaskState {
        val l = loop(m, s, sink)
        val run = async { l.run(task) }
        repeat(6) {
            advanceUntilIdle()
            when (val st = l.state.value) {
                is TaskState.WaitingConfirmation -> l.answerConfirmation(ConfirmChoice.Once)
                is TaskState.WaitingTakeover -> l.resumeAfterTakeover(HandBack(HandBackOutcome.complete, paidAmount = "¥598.00", paidPhrase = "支付成功"))
                else -> Unit
            }
        }
        return run.await()
    }

    @Test fun explicitNonChargingOrderSubmitsOnceThenPaymentHandsOver() = runTest {
        val s = ZzShop(); val sink = OcEvents()
        val m = FakeModel(OBSERVE, tapRow(4), *THROUGH.toTypedArray(), HAND_OVER, FINISH)
        run("帮我在转转买这台红米 Note 13R", m, s, sink)
        // 0.7.2.0:支付宝收银台上普通的付款归「推进到付款」(默认开),由晃儿点;验指纹那一步照旧交本人
        assertEquals(listOf("提交订单", "付款"), s.taps)
        assertEquals(0, sink.asked)
        assertEquals(listOf("payment_seen"), sink.takeovers.map { it.outcome })
    }

    @Test fun userDidNotSayBuyAsksOnceForTheWholeOrderAcrossApps() = runTest {
        val s = ZzShop(); val sink = OcEvents()
        // 第一次点提交订单被拦,申报一次;之后提交订单、支付宝付款、选卡、确认付款都不再问
        val m = FakeModel(OBSERVE, tapRow(4), ask(), tapRow(4), *THROUGH.toTypedArray(), HAND_OVER, FINISH)
        run("转转上这台红米 Note 13R 帮我处理一下", m, s, sink)
        // 0.7.2.0:支付宝收银台上普通的付款归「推进到付款」(默认开),由晃儿点;验指纹那一步照旧交本人
        assertEquals(listOf("提交订单", "付款"), s.taps)
        assertEquals(1, sink.asked)
        assertEquals(1, sink.takeovers.size)
    }

    @Test fun sameOrderDeclaredAgainOnTheCashierIsNotAskedAgain() = runTest {
        val s = ZzShop(); val sink = OcEvents()
        val m = FakeModel(OBSERVE, tapRow(4), ask(), tapRow(4), ask("¥598.00", ALIPAY), *THROUGH.toTypedArray(), HAND_OVER, FINISH)
        run("转转上这台红米 Note 13R 帮我处理一下", m, s, sink)
        assertEquals(1, sink.asked)
        // 0.7.2.0:支付宝收银台上普通的付款归「推进到付款」(默认开),由晃儿点;验指纹那一步照旧交本人
        assertEquals(listOf("提交订单", "付款"), s.taps)
    }

    @Test fun changedAmountAsksAgain() = runTest {
        val s = ZzShop(cashierAmount = "¥698.00"); val sink = OcEvents()
        // 收银台上的金额和同意的不一样:不点付款,重新问(按新金额)
        val m = FakeModel(OBSERVE, tapRow(4), ask(), tapRow(4), tapRow(5), ask("¥698.00", ALIPAY), *THROUGH.toTypedArray(), HAND_OVER, FINISH)
        run("转转上这台红米 Note 13R 帮我处理一下", m, s, sink)
        assertEquals(2, sink.asked)
        // 0.7.2.0:支付宝收银台上普通的付款归「推进到付款」(默认开),由晃儿点;验指纹那一步照旧交本人
        assertEquals(listOf("提交订单", "付款"), s.taps)
    }

    @Test fun purchaseIntent() {
        assertTrue(PurchaseIntent.requested(listOf("帮我在转转买这台红米")))
        assertTrue(PurchaseIntent.requested(listOf("下单吧")))
        assertEquals(false, PurchaseIntent.requested(listOf("转转上这台红米帮我看看")))
        assertEquals(false, PurchaseIntent.requested(listOf("帮我买这台", "先别买了")))
    }

    @Test fun actualReadOnlyComparisonNeverApprovesOrDispatchesAnOrder() = runTest {
        val s = ZzShop(); val sink = OcEvents()
        val m = FakeModel(OBSERVE, tapRow(4), ai.xianhuang.agent.core.testing.answerReply("仅查看，未下单"))
        // 去掉预算兜底,且页面明确声明提交不扣款:必须由本次用户授权判定阻断。
        loop(m, s, sink).run(READ_ONLY_COMPARISON.replace("预算最多60元。", ""))
        assertTrue(s.taps.isEmpty())
        val orders = sink.all.filterIsInstance<RunEvent.Approval>().filter { it.action == "order" }
        assertTrue(orders.isNotEmpty())
        assertEquals(listOf("required"), orders.map { it.decision })
    }

    @Test fun coordinatedShoppingProhibitionsAreNotPurchaseRequests() {
        for (words in listOf(READ_ONLY_COMPARISON, "不加购、下单或付款", "不要收藏、加购和下单", "别领券或者付款", "不加入购物车以及购买", "不加购物车、下单或付款", "只读比较这款商品的购买价格")) {
            assertEquals(words, false, PurchaseIntent.requested(listOf(words)))
            assertEquals(words, false, PurchaseIntent.requested(listOf(words, "只比淘宝和拼多多")))
        }
    }

    @Test fun explicitPurchaseAfterAnUnrelatedProhibitionStillCounts() {
        assertTrue(PurchaseIntent.requested(listOf("不加购，直接下单")))
        assertTrue(PurchaseIntent.requested(listOf("不加购物车，直接下单")))
        assertTrue(PurchaseIntent.requested(listOf("不要收藏，帮我购买这个鼠标")))
    }

    @Test fun englishPurchaseProhibitionsNeedFreshAuthorization() {
        for (words in listOf("Don't buy it", "do not order", "do not pay", "Don't purchase it", "Do not checkout", "don’t buy")) {
            assertEquals(words, false, PurchaseIntent.requested(listOf(words, "Compare only these two apps")))
            assertTrue(words, PurchaseIntent.requested(listOf(words, "Buy one now", "Grey, one item")))
            assertEquals(words, false, PurchaseIntent.requested(listOf("Buy one now", words, "Thank you")))
        }
    }

    @Test fun onlyExplicitLaterPurchaseOrRevocationChangesAuthorization() {
        val said = mutableListOf(READ_ONLY_COMPARISON, "只比淘宝和拼多多")
        assertEquals(false, PurchaseIntent.requested(said))
        said += "现在下单买一只"
        assertTrue(PurchaseIntent.requested(said))
        said += "灰色，单个"
        assertTrue(PurchaseIntent.requested(said))
        said += "别下单了"
        assertEquals(false, PurchaseIntent.requested(said))
        said += "谢谢"
        assertEquals(false, PurchaseIntent.requested(said))
    }
}
