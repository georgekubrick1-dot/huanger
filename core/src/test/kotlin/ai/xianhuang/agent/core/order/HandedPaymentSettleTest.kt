package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.action.IrreversibleEffect
import ai.xianhuang.agent.core.agent.Effect
import ai.xianhuang.agent.core.agent.EffectExpect
import ai.xianhuang.agent.core.agent.EffectGate
import ai.xianhuang.agent.core.agent.EffectKind
import ai.xianhuang.agent.core.agent.EffectStatus
import ai.xianhuang.agent.core.agent.EffectSwitches
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 交给用户付款之后的核对(0.7.3.8 线 α 第 1 条,用户上报的小米饿了么运行,事件序列已脱敏):
 * 第 44 步 hand_to_user(reason=payment) 记一笔交还付款(期望表达不了);用户付完交回(屏上没判到付款成功),
 * 第 45–51 步读到「下单成功,商家备餐中」「商家正在备餐」,第 52 步订单结果卡核对「商家正在备餐」,交回答前读回通过。
 * 修前:那笔交还付款一直未确认,回答末尾加「(这一步没能确认:付款 请你处理。)」,任务降成 unverified。
 * 修后:订单结果卡核实之后那笔记成已确认(证据写第 52 步那次核对),对账没有未确认,任务记 succeeded。
 */
class HandedPaymentSettleTest {
    @Before fun on() { Rules.overrides = { EffectSwitches.ALL.associateWith { Tier.On } } }
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private class Port : RideCardPort {
        override fun runId() = "turn-pay-1"
        override fun saveMap(png: ByteArray) = "/imgs/1.png"
        override fun publish(batch: BizCardBatch) {}
    }

    private val base = System.currentTimeMillis()
    private fun tools(): ToolDispatcher = toolDispatcher(FakeScreen(), conversationId = "c1",
        runSpec = RunSpec(RunId("r"), "帮我点一份外卖", "c1"), rideCards = Port())

    /** 读到的一屏:[id] 是证据账本里的编号,[sec] 是交出付款后过了几秒(都远超稳定期)。 */
    private fun read(id: Int, sec: Int, text: String, app: String = SHOP) =
        Observation(ObsKind.Read, text, place = Place.app(app), id = id, atMs = base + 60_000L + sec * 1000L)

    private suspend fun handToUser(t: ToolDispatcher, step: Int = 44, amount: String? = "¥31.5") {
        val a = amount?.let { ""","amount":"$it"""" }.orEmpty()
        t.execute(Part.ToolCall("h$step", "hand_to_user",
            """{"reason":"payment","message":"已下好单,停在收银台,请输入支付密码完成付款","item":"示例套餐 1份"$a}"""), step)
    }

    private suspend fun orderCard(t: ToolDispatcher, status: String?, price: String? = "¥31.5", step: Int = 52) =
        t.execute(Part.ToolCall("o$step", DeliveryResult.TOOL, buildString {
            append("""{"kind":"food","merchant":"示例小吃店","itemTitle":"示例套餐","eta":"预计12:05-12:20送达"""")
            status?.let { append(""","status":"$it"""") }
            price?.let { append(""","price":"$it"""") }
            append("}")
        }), step).content

    private fun handed(t: ToolDispatcher): Effect = t.ctx.effects.all.single { it.tool == "hand_to_user" }

    /** 交出付款之前那几次点「去结算」「立即支付」(执行入口按不可逆点按记的,期望下单 / 付款后的状态词之一)。 */
    private fun tapsBefore(t: ToolDispatcher) {
        val words = EffectExpect.AnyOf(IrreversibleEffect.STATUS_WORDS)
        t.ctx.effects.record(37, "t37", "phone_tap", EffectKind.Order, "「去结算」按钮", words, EffectStatus.Dispatched, null, 20, atMs = base)
        for (s in listOf(39, 42, 43)) t.ctx.effects.record(s, "t$s", "phone_tap", EffectKind.Pay, "立即支付 ¥31.5", words, EffectStatus.Dispatched, null, 22, atMs = base)
    }

    /** 交回之后读订单页(第 45–51 步)。 */
    private fun readOrderPages(t: ToolDispatcher) {
        t.ctx.effects.noteRead(read(26, 4, "下单成功,商家备餐中\n查看订单\n恭喜获得下单奖励"))
        for ((i, id) in (27..32).withIndex()) t.ctx.effects.noteRead(read(id, 10 + i * 8, "商家正在备餐>\n承诺15分钟内出餐\n预计12:05-12:20\n取消订单"))
    }

    @Test fun laterOrderCardSettlesThePaymentHandedToTheUser() = runBlocking {
        val t = tools()
        tapsBefore(t)
        handToUser(t)
        t.noteTakeover("payment", HandBack(HandBackOutcome.complete, durationMs = 15_492))
        readOrderPages(t)
        assertEquals(JsonPrimitive(true), orderCard(t, "商家正在备餐")["shown"])
        val gate = EffectGate(t.ctx.effects, handback = { Tier.On }) { Tier.On }
        // 第 54 步交回答:订单结果卡那笔还没在交回答前读到,退回一次;交还付款期望表达不了,不退回
        val bounce = gate.beforeAnswer(32)
        assertTrue("$bounce", bounce is EffectGate.Before.Bounce && bounce.items.single().tool == DeliveryResult.TOOL)
        // 第 56 步交出前引擎读一次:订单页还是「商家正在备餐」
        gate.readBeforeHandOver { t.ctx.effects.noteRead(read(33, 90, "个商家正在备餐\n分享\n满50免配送费|30分钟")) }
        val answer = "已经下单了,你在支付宝付了 ¥31.5;商家正在备餐,预计 12:05-12:20 送到。"
        val a = gate.afterAnswer(answer, child = false)
        assertTrue(a.unconfirmed.toString(), a.unconfirmed.isEmpty())
        assertEquals("回答末尾不再加「这一步没能确认」", answer, a.answer)
        assertEquals("全部确认,收尾记 succeeded(settledByLedger 看的就是这个数)", 0, t.ctx.effects.openCount())
        val h = handed(t)
        assertEquals(EffectStatus.DoneVerified, h.status)
        assertEquals("later_order", h.evidence!!.by)
        assertTrue(h.evidence!!.text, h.evidence!!.text.startsWith("第52步 下单 示例小吃店 示例套餐") && "商家正在备餐" in h.evidence!!.text)
        assertEquals(33, h.evidence!!.obsId)
        // 交出付款那一笔是用户付的:账本里写成「交给你的付款 ¥31.5」,判分材料里标 by user
        assertEquals("第44步 交给你的付款 ¥31.5", h.label)
        assertTrue(h.record().byUser)
    }

    @Test fun withoutAnyLaterCheckThePaymentStaysUnconfirmedAndIsWordedAsTheUsers() = runBlocking {
        val t = tools()
        handToUser(t)
        t.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        // 反例:交回后只读到首页,没有任何订单核对
        t.ctx.effects.noteRead(read(26, 4, "首页\n猜你喜欢"))
        val gate = EffectGate(t.ctx.effects, handback = { Tier.On }) { Tier.On }
        gate.beforeAnswer(26)
        val a = gate.afterAnswer("付好了。", child = false)
        assertEquals(listOf("第44步 交给你的付款 ¥31.5"), a.unconfirmed)
        assertTrue(a.answer, a.answer.endsWith("(这一步没能确认:交给你的付款 ¥31.5。)"))
        assertFalse("不把交接说明「请你处理」当对象", "请你处理" in a.answer)
        assertEquals(EffectStatus.Unconfirmed, handed(t).status)
    }

    @Test fun unpaidOrFailedOrderPagesDoNotSettleIt() = runBlocking {
        for (status in listOf("待付款", "支付失败")) {
            val t = tools()
            handToUser(t)
            t.noteTakeover("payment", HandBack(HandBackOutcome.complete))
            t.ctx.effects.noteRead(read(26, 4, "订单详情\n$status\n¥31.5"))
            // 反例:订单页显示待付款 / 支付失败,订单结果卡本身就不出,账本里没有能说明已付款的核实
            assertEquals(JsonPrimitive("order_not_completed"), orderCard(t, status)["error"])
            t.ctx.effects.noteRead(read(27, 40, "订单详情\n$status\n¥31.5"))
            val gate = EffectGate(t.ctx.effects, handback = { Tier.On }) { Tier.On }
            gate.beforeAnswer(27)
            val a = gate.afterAnswer("下好单了。", child = false)
            assertEquals(status, listOf("第44步 交给你的付款 ¥31.5"), a.unconfirmed)
        }
    }

    @Test fun cardThatIsNotReadBackOrHasNoStatusOrAnotherAmountDoesNotSettleIt() = runBlocking {
        // 反例 1:出了卡,但订单页上读不到卡上写的状态(交回答前读到的是待付款)
        val t1 = tools()
        handToUser(t1); t1.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        orderCard(t1, "商家已接单")
        t1.ctx.effects.noteRead(read(40, 60, "订单详情\n待付款\n¥31.5"))
        assertEquals(EffectStatus.Dispatched, handed(t1).status)
        // 反例 2:卡上没写状态(期望退成商品名):读到商品名不说明付过款
        val t2 = tools()
        handToUser(t2); t2.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        orderCard(t2, null)
        t2.ctx.effects.noteRead(read(40, 60, "示例套餐\n¥31.5"))
        assertEquals(EffectStatus.DoneVerified, t2.ctx.effects.all.single { it.tool == DeliveryResult.TOOL }.status)
        assertEquals(EffectStatus.Dispatched, handed(t2).status)
        // 反例 3:卡上的实付和交给用户付的金额对不上:不是这一笔订单
        val t3 = tools()
        handToUser(t3); t3.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        orderCard(t3, "商家正在备餐", price = "¥99")
        t3.ctx.effects.noteRead(read(40, 60, "商家正在备餐\n实付¥99"))
        assertEquals(EffectStatus.Dispatched, handed(t3).status)
    }

    @Test fun twoHandoversWithoutAmountsOnlyTheOneBeforeTheCardIsSettled() = runBlocking {
        val t = tools()
        handToUser(t, step = 10, amount = null)
        t.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        handToUser(t, step = 20, amount = null)
        t.noteTakeover("payment", HandBack(HandBackOutcome.complete))
        orderCard(t, "商家已接单", price = null, step = 30)
        t.ctx.effects.noteRead(read(40, 60, "商家已接单"))
        val (first, second) = t.ctx.effects.all.filter { it.tool == "hand_to_user" }
        // 没有金额认不出是哪一单:只认紧挨着的那次交出(卡在第二次交出之后),第一次照旧未确认
        assertEquals("第10步 交给你的付款 示例套餐 1份", first.label)
        assertEquals(EffectStatus.Dispatched, first.status)
        assertEquals(EffectStatus.DoneVerified, second.status)
    }

    @Test fun paymentSeenOnScreenAtHandbackIsConfirmedWithoutAnotherRead() = runBlocking {
        val t = tools()
        handToUser(t)
        t.noteTakeover("payment", HandBack(HandBackOutcome.complete, paidAmount = "¥31.50", paidPhrase = "支付成功"))
        val h = handed(t)
        assertEquals(EffectStatus.DoneVerified, h.status)
        assertEquals("screen_after", h.evidence!!.by)
        assertEquals("支付成功 ¥31.50", h.evidence!!.text)
        val gate = EffectGate(t.ctx.effects, handback = { Tier.On }) { Tier.On }
        gate.beforeAnswer(0)
        val a = gate.afterAnswer("你付好了 ¥31.50。", child = false)
        assertTrue(a.unconfirmed.toString(), a.unconfirmed.isEmpty())
        // 反例:交回时屏上没判到(paidAmount 为空)的,不因为交回就算确认
        val u = tools()
        handToUser(u)
        u.noteTakeover("payment", HandBack(HandBackOutcome.complete, userFinished = true))
        assertNotNull(handed(u))
        assertEquals(EffectStatus.Dispatched, handed(u).status)
    }

    private companion object { const val SHOP = "me.ele" }
}
