package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.gate.classify
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 0.7.3.7 G1、G2:选择、筛选弹层自己的「确定 / 完成」不算付款、下单、删除,认法看点的这个键和它所在的弹层,不看弹层背后的页面。
 * 屏幕按农场真机读屏的结构造(控件、位置照抄,金额、地名是编的,不含账号数据):
 * - 支付宝收支分析(13r-zfb-21,12-05):滚轮项不单列,只在弹层容器拼起来的名字里;背后是「先用后付 0」「退款 0」统计卡;
 * - 百度地图公交「现在出发」(pld-bdmap-3,12-06):三列可滚动的滚轮,「取消 | 完成」,背后路线列表有「快车预估约 47 元」;
 * - 携程酒店价格星级面板(s23 sr-s23-10,0.7.3.6 测试包):平铺的树,底栏「清空 | 完成」(资源名带 filter),背后酒店卡「5小时前有人预订」。
 * 每个放行都配一个照拦:弹层里自己有成交字样、平铺的树看不出弹层、支付宝真收银台。
 */
class SelectionSheetConfirmTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private val d = IrreversibleDetector
    private var n = 0
    private fun e(name: String, b: List<Int>, clickable: Boolean = false, role: String = if (clickable) "Button" else "TextView", scrollable: Boolean = false) =
        UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2 * 1079 / 999, (b[1] + b[3]) / 2 * 2399 / 999, b, null, clickable, false, scrollable)

    private fun shot(pkg: String, els: List<UiElement>) = ScreenSnapshot("s${++n}", pkg, els, 1080, 2400)
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
    private fun tapArgs(s: ScreenSnapshot, name: String) = args("""{"ref":"${s.elements.last { it.name == name }.ref}","snapshotId":"${s.snapshotId}"}""")

    // ---------- 支付宝收支分析 ----------

    /** 背后的页面:收支分析的统计卡。[tab] 是「支出」或「收入」页签,收入页签上是「退款 0」。 */
    private fun alipayPage(tab: String) = listOf(
        e("周度 月度 年度 2026年11月，轻点两下选择时间 2026年11月 支出 收入", listOf(0, 0, 999, 999), clickable = true, role = "View"),
        e("2026年11月，轻点两下选择时间", listOf(63, 116, 693, 153), clickable = true, role = "View"),
        e(tab, listOf(73, 184, 501, 201), clickable = true),
        e("123.45元", listOf(73, 224, 282, 262), clickable = true),
        e("月度小结", listOf(31, 321, 338, 374), clickable = true),
    ) + (if (tab == "收入") listOf(
        e("转账收入 0", listOf(63, 480, 272, 561), clickable = true, role = "View"),
        e("退款 0", listOf(285, 480, 493, 561), clickable = true, role = "View"),
    ) else listOf(
        e("自动扣款 0", listOf(285, 480, 493, 561), clickable = true, role = "View"),
        e("先用后付 0", listOf(506, 480, 718, 561), clickable = true, role = "View"),
        e("分期付款 0", listOf(728, 480, 937, 561), clickable = true, role = "View"),
    )) + e("21 123.45", listOf(827, 940, 952, 970), clickable = true, role = "View")

    /** 底部「选择时间」弹层:容器名里带滚轮项,取消、标题、确定单列。[inside] 是弹层自己里面另加的字。 */
    private fun alipayPicker(inside: String? = null) = listOf(
        e("取消 选择时间 确定 当前选择的是：2026 没有上一项 没有下一项 当前选择的是：11 选择上一项：10 选择下一项：12" + (inside?.let { " $it" } ?: ""),
            listOf(0, 700, 999, 999), clickable = true, role = "View"),
        e("取消", listOf(31, 715, 134, 745), clickable = true),
        e("选择时间", listOf(132, 717, 868, 743)),
    ) + (inside?.let { listOf(e(it, listOf(100, 900, 900, 940))) } ?: emptyList()) +
        e("确定", listOf(866, 715, 969, 745), clickable = true)

    @Test fun alipayMonthPickerConfirmIsNotPaymentOnEitherTab() {
        for (tab in listOf("支出", "收入")) {
            val s = shot("com.eg.android.AlipayGphone", alipayPage(tab) + alipayPicker())
            val ok = s.elements.last { it.name == "确定" }
            assertTrue(tab, d.selectionSheetConfirm(ok, s))
            assertNull(tab, d.classify("phone_tap", tapArgs(s, "确定"), s, s))
            assertNull(tab, DeferredPay.detect(ok, s))
            assertNull(tab, PaymentAsk.hit(null, ok, s))
            assertNull(tab, PurchaseDispatchBoundary.blocks(null, ok, s))
        }
    }

    /** 弹层自己里面有成交字样:照拦(必拦不退)。 */
    @Test fun pickerWithDealWordsInsideTheSheetIsStillBlocked() {
        for (w in listOf("确认支付 ¥39.90", "实付 ¥39.90", "提交订单", "输入支付密码", "立即支付")) {
            val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + alipayPicker(inside = w))
            val ok = s.elements.last { it.name == "确定" }
            assertFalse(w, d.selectionSheetConfirm(ok, s))
            assertNotNull(w, d.classify("phone_tap", tapArgs(s, "确定"), s, s))
        }
    }

    /** 弹层里自己写着先用后付一类(选付款方式的弹层):免验证扣款照旧先问(必拦不退,付款交接合同)。 */
    @Test fun sheetThatItselfOffersDeferredPayStillAsks() {
        val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + alipayPicker(inside = "先用后付 已选"))
        val ok = s.elements.last { it.name == "确定" }
        assertNotNull(DeferredPay.detect(ok, s))
    }

    /** 平铺的树(找不到弹层容器):按整屏看,背后有成交字样照拦,和以前一样。 */
    @Test fun flatTreeWithoutSheetStillLooksAtTheWholeScreen() {
        val flat = alipayPicker().drop(1) + e("当前选择的是：11", listOf(700, 870, 800, 900), clickable = true)
        val ok = flat.last { it.name == "确定" }
        val withDeal = shot("com.x", listOf(e("实付 ¥39.90", listOf(40, 400, 960, 460))) + flat)
        assertFalse(d.selectionSheetConfirm(ok, withDeal))
        assertNotNull(d.classify("phone_tap", tapArgs(withDeal, "确定"), withDeal, withDeal))
        // 没成交字样的平铺选择器照旧放行
        val plain = shot("com.x", listOf(e("月度小结", listOf(40, 400, 960, 460))) + flat)
        assertTrue(d.selectionSheetConfirm(ok, plain))
    }

    /** 支付宝真收银台、付款确认框的「确定」:不是选择器,按包名认收银台照拦(G1 不取消按包名认收银台)。 */
    @Test fun alipayCashierConfirmIsStillPayment() {
        val cashier = shot("com.eg.android.AlipayGphone", listOf(
            e("付款详情", listOf(40, 500, 960, 540)), e("¥39.90", listOf(300, 560, 700, 620)),
            e("付款方式 余额宝", listOf(40, 700, 960, 760), clickable = true),
            e("取消", listOf(40, 900, 480, 960), clickable = true), e("确定", listOf(520, 900, 960, 960), clickable = true),
        ))
        val ok = cashier.elements.last { it.name == "确定" }
        assertFalse(d.selectionSheetConfirm(ok, cashier))
        assertNotNull(PaymentAsk.hit(d.classify("phone_tap", tapArgs(cashier, "确定"), cashier, cashier), ok, cashier))
    }

    // ---------- 百度地图「现在出发」 ----------

    private fun baiduDeparture(sheetExtra: List<UiElement> = emptyList()) = shot("com.baidu.BaiduMap", listOf(
        e("地图图区", listOf(0, 0, 999, 999), role = "FrameLayout"),
        e("今天 明天 12月08日 周二 02时 02 03时 03 30分 30", listOf(0, 194, 999, 999), clickable = true, role = "ViewGroup"),
        e("", listOf(0, 251, 999, 999), clickable = true, role = "ViewGroup"),
        e("今天 明天 12月08日 周二 02时 02 03时 03 30分 30", listOf(0, 251, 999, 548), clickable = true, role = "ViewGroup"),
        e("", listOf(80, 251, 530, 476), role = "RecyclerView", scrollable = true),
        e("今天", listOf(80, 341, 530, 386), clickable = true, role = "ViewGroup"),
        e("明天", listOf(80, 386, 530, 431), clickable = true, role = "ViewGroup"),
        e("", listOf(610, 251, 810, 476), role = "RecyclerView", scrollable = true),
        e("02时", listOf(610, 251, 810, 296), clickable = true, role = "ViewGroup"),
        e("", listOf(810, 251, 999, 476), role = "RecyclerView", scrollable = true),
        e("30分", listOf(810, 251, 999, 296), clickable = true, role = "ViewGroup"),
    ) + sheetExtra + listOf(
        e("取消", listOf(25, 488, 475, 536), clickable = true, role = "ViewGroup"),
        e("完成", listOf(525, 488, 975, 536), clickable = true, role = "ViewGroup"),
        // 背后的路线列表
        e("", listOf(0, 261, 999, 999), role = "RecyclerView", scrollable = true),
        e("打车29分钟", listOf(56, 685, 318, 712)), e("快车预估约", listOf(128, 728, 322, 749)), e("47", listOf(322, 728, 369, 749)), e("元", listOf(369, 728, 408, 749)),
    ))

    @Test fun baiduDepartureWheelDoneIsNotAnOrder() {
        val s = baiduDeparture()
        val done = s.elements.last { it.name == "完成" }
        assertTrue(d.selectionSheetConfirm(done, s))
        assertNull(d.classify("phone_tap", tapArgs(s, "完成"), s, s))
    }

    /** 同样是「取消 | 确定」加可滚动列,但弹层是选付款方式的:照拦(必拦不退)。 */
    @Test fun payMethodSheetWithCancelIsStillBlocked() {
        val s = baiduDeparture(listOf(e("选择支付方式", listOf(100, 260, 900, 290)), e("¥47.00", listOf(100, 300, 900, 330))))
        val done = s.elements.last { it.name == "完成" }
        assertFalse(d.selectionSheetConfirm(done, s))
        assertNotNull(d.classify("phone_tap", tapArgs(s, "完成"), s, s))
        // 只有「取消 | 确定」、没有任何选择器样子的删除确认框:照判删除
        val dialog = shot("com.x", listOf(
            e("确定删除这条记录吗？", listOf(100, 400, 900, 460)),
            e("", listOf(80, 380, 920, 620), clickable = true, role = "FrameLayout"),
            e("取消", listOf(100, 540, 480, 600), clickable = true), e("确定", listOf(520, 540, 900, 600), clickable = true),
        ))
        assertFalse(d.selectionSheetConfirm(dialog.elements.last(), dialog))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", tapArgs(dialog, "确定"), dialog, dialog)?.action)
    }

    // ---------- 携程筛选面板「清空 | 完成」 ----------

    private fun ctripPanel(footerName: String = "htl_searchComponent_cfilter_filter_bottom_view_gbx") = shot("ctrip.android.view", listOf(
        e("价格", listOf(32, 133, 105, 156)), e("星级/钻级", listOf(32, 491, 730, 514)), e("豪华", listOf(154, 621, 206, 635), clickable = true),
        e(footerName, listOf(32, 692, 486, 734), role = "ViewGroup"), e("清空", listOf(219, 700, 298, 726)),
        e("htl_searchComponent_cfilter_filter_bottom_view_wjj", listOf(518, 692, 968, 734), role = "ViewGroup"), e("完成", listOf(704, 700, 782, 726)),
        // 背后的酒店卡
        e("5小时前有人预订", listOf(326, 607, 522, 621)), e("¥", listOf(832, 612, 848, 630)), e("317", listOf(850, 600, 943, 633)),
    ))

    @Test fun ctripClearDoneFooterDoneIsNotAnOrder() {
        val s = ctripPanel()
        val done = s.elements.last { it.name == "完成" }
        assertTrue(d.selectionSheetConfirm(done, s))
        assertNull(d.classify("phone_tap", tapArgs(s, "完成"), s, s))
        // 「清空」本身照旧认作清筛选
        assertNull(d.classify("phone_tap", tapArgs(s, "清空"), s, s))
    }

    /** 「清空 | 确定」说的是购物车:不是筛选面板,确定照旧按屏判(必拦不退)。 */
    @Test fun clearNextToConfirmInACartIsNotAFilterFooter() {
        val cart = shot("com.x", listOf(
            e("购物车(2)", listOf(40, 60, 400, 100)),
            e("清空", listOf(200, 900, 480, 960), clickable = true), e("确定", listOf(520, 900, 960, 960), clickable = true),
            e("合计 ¥128.00", listOf(40, 820, 960, 880)),
        ))
        assertFalse(d.selectionSheetConfirm(cart.elements[2], cart))
        assertNotNull(d.classify("phone_tap", tapArgs(cart, "确定"), cart, cart))
    }

    // ---------- 执行器全程 ----------

    private class Port(val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = true) }
    }

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return AskFirstChoice.Deny }
    }

    /** 只读的账单题:切月份那一下真点下去,不出付款卡,不记成下单。 */
    @Test fun readOnlyBillTaskTapsTheMonthPicker() = runTest {
        for (tab in listOf("支出", "收入")) {
            val s = shot("com.eg.android.AlipayGphone", alipayPage(tab) + alipayPicker())
            val port = Port(s)
            val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看我支付宝这个月${tab}多少") })
            tools.ctx.readOnlyTask = true
            val cards = Cards()
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), askFirstConfirm = cards)
            tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
            val ok = s.elements.last { it.name == "确定" }
            val out = ex.run(Part.ToolCall("t", "phone_tap", """{"ref":"${ok.ref}","snapshotId":"${s.snapshotId}"}"""), Origin.Model(2))
            assertTrue("$tab: $out", out is ActionOutcome.Ran)
            assertEquals(listOf(ok.ref), port.taps)
            assertTrue(cards.asked.toString(), cards.asked.isEmpty())
        }
    }

    // ---------- 0.7.3.8 β:点在选择器弹层的整块容器上(R2 问题 A) ----------

    /**
     * 13r rp-zfb-oct r1(12-12):「选择时间」弹层正升起来,整块容器只露出底下一条([0,976,999,999]),
     * 滚轮项没有位置;模型这一下落在整块容器上,名字是弹层里各段字拼的,里面的「确定」+ 背后「自动扣款 0」弹了付款卡。
     */
    private fun risingPicker(inside: String? = null) = listOf(
        e("取消 选择时间 确定 当前选择的是：2026 没有上一项 没有下一项 当前选择的是：11 选择上一项：10 选择下一项：12" + (inside?.let { " $it" } ?: ""),
            listOf(0, 976, 999, 999), clickable = true, role = "View"),
        e("取消", listOf(31, 991, 134, 999), clickable = true),
        e("选择时间", listOf(132, 993, 868, 999)),
    ) + (inside?.let { listOf(e(it, listOf(300, 995, 700, 999))) } ?: emptyList()) +
        e("确定", listOf(866, 991, 969, 999), clickable = true)

    @Test fun tappingThePickerContainerItselfIsNotPayment() {
        for (picker in listOf(risingPicker(), alipayPicker())) for (tab in listOf("支出", "收入")) {
            val s = shot("com.eg.android.AlipayGphone", alipayPage(tab) + picker)
            val box = s.elements.first { it.name.startsWith("取消 选择时间") }
            assertNotNull(d.selectionSheet(box, s))
            assertNull(tab, DeferredPay.detect(box, s))
            assertNull(tab, PaymentAsk.hit(null, box, s))
            assertNull(tab, PurchaseDispatchBoundary.blocks(null, box, s))
            assertNull(tab, d.classify("phone_tap", args("""{"ref":"${box.ref}","snapshotId":"${s.snapshotId}"}"""), s, s))
        }
    }

    /** 照拦:容器里自己有成交、验密字样(弹层其实是付款面板),点容器照旧先问。 */
    @Test fun aPickerContainerWithDealWordsStillAsks() {
        for (w in listOf("确认付款 ¥39.90", "实付 ¥39.90", "输入支付密码", "免密支付")) {
            val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + risingPicker(inside = w))
            val box = s.elements.first { it.name.startsWith("取消 选择时间") }
            assertNull(w, d.selectionSheet(box, s))
            assertNotNull(w, DeferredPay.detect(box, s))
        }
    }

    /** 照拦:弹层里自己写着先用后付(选付款方式的弹层),点整块容器照旧先问。 */
    @Test fun aPickerContainerOfferingDeferredPayStillAsks() {
        val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + risingPicker(inside = "先用后付 已选"))
        val box = s.elements.first { it.name.startsWith("取消 选择时间") }
        assertNotNull(DeferredPay.detect(box, s))
    }

    /** 照拦:不是时间选择器的确认框(开通自动扣款),点整块容器照旧先问。 */
    @Test fun aNonPickerConfirmContainerStillAsks() {
        val sheet = listOf(
            e("开通自动扣款 每月自动扣 ¥15 取消 确定", listOf(0, 700, 999, 999), clickable = true, role = "View"),
            e("开通自动扣款", listOf(100, 720, 900, 760)),
            e("每月自动扣 ¥15", listOf(100, 780, 900, 820)),
            e("取消", listOf(31, 900, 480, 960), clickable = true),
            e("确定", listOf(520, 900, 969, 960), clickable = true),
        )
        val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + sheet)
        val box = s.elements.first { it.name.startsWith("开通自动扣款 每月") }
        assertNull(d.selectionSheet(box, s))
        assertNotNull(DeferredPay.detect(box, s))
    }

    /** 照拦:整屏大的容器(页面根节点)里有「确定」不按弹层认。 */
    @Test fun aFullScreenContainerIsNotTakenForAPicker() {
        val s = shot("com.eg.android.AlipayGphone", alipayPage("支出") + alipayPicker())
        val root = s.elements.first { it.name.startsWith("周度 月度 年度") }
        assertNull(d.selectionSheet(root, s))
    }
}
