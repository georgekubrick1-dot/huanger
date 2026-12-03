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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * 只在付款交回(ADR 0039,0.6.16.2):选商品、加购、去结算全程不弹卡、不交回,到收银台 / 支付页才交给用户本人。
 * 0.6.18.1 XIAN-438(ADR 0043):「提交订单」可能当场免密扣款,点之前出一次付款先问卡(这里用户选允许这一次),别的步骤照旧不弹卡。
 * 用户说了先别下单、费用异常照各自的规则停;免密 / 先用后付点下去就扣钱,先问(这里用户允许后才派发)。
 *
 * 每个场景按真实界面一屏一屏走:点下去的按钮把屏换到下一屏;[Flow.taps] 是真的派发出去的点击。
 * 走的是询问模式(有确认关卡、用户原话里说了要买),和闲晃 App 默认一样。
 */
class PayOnlyHandoffTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)

    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    /** 一个 App 的几屏:点 [moves] 里的按钮就换到下一屏。 */
    private class Flow(start: ScreenSnapshot, val moves: Map<String, ScreenSnapshot>) {
        var now = start
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = tapped()
            override suspend fun tapXY(x: Int, y: Int): ActionResult = tapped()
        }
        private fun tapped(): ActionResult {
            val label = aiming!!
            taps += label
            moves[label]?.let { now = it }
            return ActionResult.Ok(changed = true)
        }
    }

    private class Cards : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        /** 提交订单一类允许这一次;收银台上的付款按钮选不允许(付款由本人做)。 */
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? {
            asked += hit
            return if (Regex("提交订单|^确认$").containsMatchIn(hit.subject)) AskFirstChoice.Once else AskFirstChoice.Deny
        }
    }

    private class Run(val flow: Flow, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher)

    private fun run(flow: Flow, said: String): Run {
        val words = UserUtterances().apply { add(said) }
        val tools = toolDispatcher(flow.port, conversationId = "c", utterances = words)
        tools.ctx.purchaseBan.userSaid(said)
        val cards = Cards()
        val executor = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = cards)
        return Run(flow, executor, cards, tools)
    }

    private var call = 0
    /** 和模型一样:先读这一屏,再按这次读屏的编号点(判定按真实读屏走,不是按找不到元素放行)。 */
    private suspend fun Run.tap(label: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = flow.now.elements.first { it.name == label }
        flow.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${flow.now.snapshotId}"}"""), Origin.Model(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    /**
     * 下单路上的每一步都真的点了、没有卡、没有被拒;最后一下是收银台上普通的付款(0.7.2.0 归「推进到付款」,默认开):
     * 由晃儿点,不弹卡(之后的输密码 / 指纹页由 PaymentAuth 拦下交本人,见 PayCardTest)。
     */
    private suspend fun Run.walksToCashier(steps: List<String>, pay: String) {
        for (s in steps) {
            val out = tap(s)
            assertNull("$s: ${(out as? ActionOutcome.Refused)?.content}", error(out))
            assertTrue("$s should be dispatched", out is ActionOutcome.Ran)
        }
        assertEquals(steps, flow.taps)
        // 只有可能扣款的提交 / 确认那一下出过付款先问卡(XIAN-438),加购、去结算、选座都不弹
        assertTrue("only charge steps ask: ${cards.asked}", cards.asked.all { it.kind == AskFirst.Kind.Payment })
        val asked = cards.asked.size
        val out = tap(pay)
        assertNull(error(out), error(out))
        assertEquals("plain cashier pay is tapped with 推进到付款 on", steps + pay, flow.taps)
        assertEquals("no card for a plain cashier pay", asked, cards.asked.size)
    }

    // ---------- 外卖 ----------

    private fun eleme(): Flow {
        val cashier = screen("me.ele", el("收银台", 100, false), el("¥35.80", 200, false), el("微信支付", 400), el("支付宝", 480), el("确认支付 ¥35.80", 900))
        val order = screen("me.ele", el("确认订单", 100, false), el("送达 北京市朝阳区望京SOHO T1", 200, false), el("红包 -¥3", 300),
            el("实付 ¥35.80", 900, false), el("提交订单", 940))
        val cart = screen("me.ele", el("肯德基香辣鸡腿堡 ×1", 300, false), el("合计 ¥35.8", 900, false), el("去结算(1)", 940))
        val shop = screen("me.ele", el("肯德基香辣鸡腿堡 ¥32.8", 300, false), el("加入购物车", 360))
        return Flow(shop, mapOf("加入购物车" to cart, "去结算(1)" to order, "红包 -¥3" to order, "提交订单" to cashier, "微信支付" to cashier))
    }

    @Test fun deliveryCartCheckoutSubmitThenHandOverAtCashier() = runTest {
        run(eleme(), "帮我在饿了么点一份肯德基香辣鸡腿堡").walksToCashier(listOf("加入购物车", "去结算(1)", "红包 -¥3", "提交订单", "微信支付"), "确认支付 ¥35.80")
    }

    // ---------- 淘宝、京东 ----------

    @Test fun taobaoCartCheckoutSubmitThenHandOverAtAlipay() = runTest {
        val alipay = screen("com.eg.android.AlipayGphone", el("付款详情", 100, false), el("¥59.00", 200, false), el("花呗", 400), el("立即付款", 900))
        val order = screen("com.taobao.taobao", el("确认订单", 100, false), el("收货地址 张三 138****0000", 200, false), el("合计 ¥59.00", 900, false), el("提交订单", 940))
        val cart = screen("com.taobao.taobao", el("维达抽纸 3层 24包", 300, false), el("合计 ¥59.00", 900, false), el("结算(1)", 940))
        val item = screen("com.taobao.taobao", el("维达抽纸 ¥59", 300, false), el("加入购物车", 940))
        val flow = Flow(item, mapOf("加入购物车" to cart, "结算(1)" to order, "提交订单" to alipay))
        run(flow, "淘宝帮我买一提维达抽纸").walksToCashier(listOf("加入购物车", "结算(1)", "提交订单"), "立即付款")
    }

    @Test fun jdBuyNowSubmitThenHandOverAtCashier() = runTest {
        val cashier = screen("com.jingdong.app.mall", el("京东收银台", 100, false), el("微信支付", 400), el("立即支付¥88.00", 900))
        val order = screen("com.jingdong.app.mall", el("填写订单", 100, false), el("应付总额 ¥88.00", 900, false), el("提交订单", 940))
        val cart = screen("com.jingdong.app.mall", el("合计 ¥88.00", 900, false), el("去结算(1)", 940))
        val item = screen("com.jingdong.app.mall", el("农夫山泉 ¥88", 300, false), el("加入购物车", 940))
        val flow = Flow(item, mapOf("加入购物车" to cart, "去结算(1)" to order, "提交订单" to cashier))
        run(flow, "京东下单一箱农夫山泉").walksToCashier(listOf("加入购物车", "去结算(1)", "提交订单"), "立即支付¥88.00")
        // 「立即购买」进填写订单页,同样不停
        val direct = Flow(screen("com.jingdong.app.mall", el("农夫山泉 ¥88", 300, false), el("立即购买", 940)), mapOf("立即购买" to order, "提交订单" to cashier))
        run(direct, "京东下单一箱农夫山泉").walksToCashier(listOf("立即购买", "提交订单"), "立即支付¥88.00")
    }

    // ---------- 免密支付 / 先用后付 ----------

    @Test fun passwordFreeSubmitChargesAtOnceSoItIsThePaymentStep() = runTest {
        val order = screen("com.sankuai.meituan", el("确认订单", 100, false), el("已开通免密支付，提交后自动扣款", 600, false),
            el("实付 ¥28.00", 900, false), el("提交订单", 940))
        val cart = screen("com.sankuai.meituan", el("合计 ¥28", 900, false), el("去结算", 940))
        val r = run(Flow(cart, mapOf("去结算" to order)), "美团点一杯奶茶")
        assertNull(error(r.tap("去结算")))
        // 免密提交:先问;这里卡片对「提交订单」选了允许这一次,才派发
        assertNull(error(r.tap("提交订单")))
        assertEquals(listOf("去结算", "提交订单"), r.flow.taps)
        assertEquals(AskFirst.Kind.Payment, r.cards.asked.single().kind)
        val later = screen("com.ss.android.ugc.aweme", el("实付 ¥19.90", 900, false), el("先用后付", 940))
        // 先用后付点下去就扣钱:先弹付款卡,这里卡上选了不付,不派发(0.7.2.0)
        val l = run(Flow(later, emptyMap()), "抖音买这个")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(l.tap("先用后付")))
        assertTrue(l.flow.taps.isEmpty())
        assertTrue(l.cards.asked.single().payCard != null)
    }

    // ---------- 用户说先别下单 ----------

    @Test fun userSaidDoNotOrderStopsBeforeSubmit() = runTest {
        val r = run(eleme().also { it.now = it.moves.getValue("去结算(1)") }, "看看肯德基外卖多少钱,先别下单")
        assertTrue("ban must be active", r.tools.ctx.purchaseBan.active)
        val out = r.tap("提交订单")
        assertEquals((out as? ActionOutcome.Refused)?.content.toString() + " taps=" + r.flow.taps, Refusals.PURCHASE_BANNED, error(out))
        assertTrue(r.flow.taps.isEmpty())
    }

    // ---------- 费用异常 ----------

    @Test fun unexpectedFeeStillWarnsBeforeSubmit() = runTest {
        val order = screen("me.ele", el("确认订单", 100, false), el("商品价格变动，需补差价 ¥12.00", 500, false), el("实付 ¥47.80", 900, false), el("提交订单", 940))
        val r = run(Flow(order, emptyMap()), "帮我在饿了么点一份肯德基")
        val out = r.tap("提交订单")
        assertEquals(Refusals.NEW_FEE, error(out))
        assertTrue(r.flow.taps.isEmpty())
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 12306 ----------

    @Test fun railwaySeatSubmitThenHandOverAtPaymentPage() = runTest {
        val pay = screen("com.MobileTicket", el("订单待支付", 100, false), el("请在10分钟内完成支付", 160, false), el("¥553.0", 200, false), el("立即支付", 940))
        val check = screen("com.MobileTicket", el("请核对以下信息", 300, false), el("G101 北京南-上海虹桥 二等座 张三", 360, false), el("票价 ¥553.0", 420, false), el("确认", 600))
        val passenger = screen("com.MobileTicket", el("张三", 300), el("F", 500), el("票价 ¥553.0", 880, false), el("提交订单", 940))
        val list = screen("com.MobileTicket", el("G101 07:00-11:39 二等座 有", 300, false), el("预订", 300))
        val flow = Flow(list, mapOf("预订" to passenger, "提交订单" to check, "确认" to pay))
        run(flow, "12306 帮我买明天北京到上海的 G101 二等座,靠窗").walksToCashier(listOf("预订", "张三", "F", "提交订单", "确认"), "立即支付")
    }
}
