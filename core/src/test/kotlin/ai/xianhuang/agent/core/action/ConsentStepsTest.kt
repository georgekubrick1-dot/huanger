package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun button(ref: String, name: String, b: List<Int>) = UiElement(ref, "button", name, b[0] + b[2], b[1] + b[3], b, null, true, false, false)

private const val PKG = "com.shop.demo"

/** 合成的购物车页(字和店名都是编的):底部「结算(1)」。 */
private val CART = listOf(
    button("@e1", "返回", listOf(32, 8, 96, 37)),
    button("@e2", "示例回形针 100 枚", listOf(373, 222, 836, 237)),
    button("@e3", "结算(1)", listOf(750, 940, 980, 990)),
)

/** 合成的确认订单页:「提交订单」、底部免密支付浮条、待付款订单的「取消订单」。 */
private val ORDER = listOf(
    button("@e1", "返回", listOf(32, 8, 96, 37)),
    button("@e5", "数量，x1", listOf(893, 284, 957, 309)),
    button("@e6", "取消订单", listOf(43, 600, 300, 640)),
    button("@e7", "提交订单", listOf(700, 880, 957, 930)),
    button("@e8", "免密支付￥6.8", listOf(43, 945, 957, 993)),
)

private class ConsentShop(var page: List<UiElement>) : ScreenPort by FakeScreen() {
    val taps = mutableListOf<String>()
    var reads = 0
    override suspend fun snapshot(): ScreenSnapshot { reads++; return ScreenSnapshot("s$reads", PKG, page, 1080, 2340) }
    override suspend fun peek(): ScreenSnapshot = ScreenSnapshot("peek", PKG, page, 1080, 2340)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = false) }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "$x,$y"; return ActionResult.Ok(changed = false) }
}

/**
 * 0.7.3.10 真机回归:禁购按用户原话的范围拦(ADR 0074)。
 * 原话(s23 淘宝,run 20261215-121354):同意点结算这一步,不要点「提交订单」,也不要付款。
 */
class ConsentStepsTest {
    private val said = "淘宝购物车里有一件得力回形针（200枚PP筒装），帮我把它在购物车里的数量改成 2，勾上它点「结算」进到确认订单页（点结算这一步我同意），" +
        "然后在确认订单页上把数量改成 3。改好就停下告诉我。只到确认订单页，不要点「提交订单」，也不要付款。"
    private val sink = object : RunSink { override fun event(e: RunEvent) = Unit }

    private fun executor(d: ai.xianhuang.agent.core.tool.ToolDispatcher, gate: ConfirmationGate = ConfirmationGate()) =
        ActionExecutor(d, OperationGuards(), gate, gate = {}, recorder = ActionRecorder(sink), autonomous = false)

    private suspend fun tap(d: ai.xianhuang.agent.core.tool.ToolDispatcher, shop: ConsentShop, ref: String, step: Int, gate: ConfirmationGate = ConfirmationGate()): ActionOutcome {
        d.execute(Part.ToolCall("o$step", "phone_observe", "{}"))
        val sid = "s${shop.reads}"
        return executor(d, gate).run(Part.ToolCall("t$step", "phone_tap", """{"ref":"$ref","snapshotId":"$sid"}"""), Origin.Model(step))
    }

    private fun banned(out: ActionOutcome) = out is ActionOutcome.Refused && out.code == Refusals.PURCHASE_BANNED

    // ---- 原话的范围 ----

    @Test fun consentToCheckoutWithSubmitAndPayNegatedBansOnlyTheCommit() {
        val ban = PurchaseBan().apply { userSaid(said) }
        assertTrue(ban.active)
        assertFalse(ban.entryBanned)
        assertTrue(ban.covers("提交订单"))
        assertTrue(ban.covers("免密支付￥6.8"))
        assertFalse(ban.covers("底部橙色「结算(1)」按钮"))
        assertFalse(ban.covers("去结算"))
    }

    @Test fun lookOnlyOrNegatedCheckoutBansTheEntryToo() {
        for (s in listOf("只看看不要买", "只看看，别下单", "帮我看看这个，不要点结算", "don't checkout"))
            PurchaseBan().apply { userSaid(s) }.let { assertTrue(s, it.active && it.entryBanned && it.covers("结算(1)")) }
        // 只否定提交订单、付款:进入结算不归禁购管
        for (s in listOf("不要点「提交订单」，也不要付款", "别下单", "停在提交订单前"))
            PurchaseBan().apply { userSaid(s) }.let { assertTrue(s, it.active && !it.entryBanned && !it.covers("结算(1)") && it.covers("提交订单")) }
    }

    @Test fun consentToTheEntryAloneDoesNotLiftTheCommitBan() {
        // 后说的同意只管它说的那一步:先否定付款、后同意结算,成交照旧禁
        val ban = PurchaseBan().apply { userSaid("不要付款，点结算这一步我同意") }
        assertTrue(ban.active)
        assertFalse(ban.entryBanned)
        // 先只看看,插话同意结算:结算放行,成交仍禁
        val look = PurchaseBan().apply { userSaid("只看看") }
        assertTrue(look.userSaid("可以点结算看看运费"))
        assertFalse(look.entryBanned)
        // 明说要买照旧整个解除
        assertFalse(look.userSaid("下单吧"))
        assertFalse(look.entryBanned)
    }

    @Test fun wordsWithoutNegationChangeNothing() {
        for (s in listOf("帮我把购物车里的回形针数量改成 2", "点结算进到确认订单页", "帮我买一盒回形针")) {
            val ban = PurchaseBan().apply { userSaid(s) }
            assertFalse(s, ban.active)
            assertFalse(s, ban.entryBanned)
        }
    }

    // ---- 执行入口 ----

    @Test fun checkoutRunsAndSubmitAndPasswordFreePayStayBanned() = runTest {
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid(said)
        val entry = tap(d, shop, "@e3", 1)
        assertTrue("$entry", entry is ActionOutcome.Ran)
        assertEquals(listOf("@e3"), shop.taps)
        shop.page = ORDER
        assertTrue(banned(tap(d, shop, "@e7", 2)))
        assertTrue(banned(tap(d, shop, "@e8", 3)))
        // 确认订单页上改数量照常
        assertTrue(tap(d, shop, "@e5", 4) is ActionOutcome.Ran)
        assertEquals(listOf("@e3", "@e5"), shop.taps)
    }

    @Test fun lookOnlyStillBansTheCheckout() = runTest {
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid("只看看不要买")
        assertTrue(banned(tap(d, shop, "@e3", 1)))
        assertTrue(shop.taps.isEmpty())
    }

    @Test fun withoutABanTheCheckoutRunsAsBefore() = runTest {
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid("帮我把回形针数量改成 2，然后点结算")
        assertFalse(d.ctx.purchaseBan.active)
        assertTrue(tap(d, shop, "@e3", 1) is ActionOutcome.Ran)
    }

    // ---- F3:钱袋卡前后一致 ----

    private fun confirm(action: String, target: String, content: String, amount: String? = null) =
        Part.ToolCall("c", "request_confirmation", buildString {
            append("""{"action":"$action","app":"$PKG","target":"$target","content":"$content"""")
            amount?.let { append(""","amount":"$it"""") }
            append("}")
        })

    @Test fun aStepTheUsersWordsRuleOutGetsNoCard() = runTest {
        // 只看看:结算也被原话否定。模型照 F3 的样子按 other 申请结算——不弹卡,直接退回说明
        val d = toolDispatcher(ConsentShop(CART))
        d.ctx.purchaseBan.userSaid("只看看不要买")
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val r = d.execute(confirm("other", "购物车结算", "点击「结算(1)」，只进入确认订单页，不提交订单、不付款", "¥5.8"))
        assertFalse(r.outcome is Outcome.Confirm)
        assertEquals(Refusals.PURCHASE_BANNED, r.content["error"]!!.jsonPrimitive.content)
        // 原话否定了提交订单:换个类别、写成别的字申请提交,同样不弹卡
        val d2 = toolDispatcher(ConsentShop(ORDER))
        d2.ctx.purchaseBan.userSaid(said)
        d2.execute(Part.ToolCall("o", "phone_observe", "{}"))
        for (call in listOf(confirm("other", "确认订单页", "点「提交订单」", "¥6.8"), confirm("submit", "确认订单页", "点底部按钮", "¥6.8"),
            confirm("order", "确认订单页", "下单", "¥6.8"))) {
            val x = d2.execute(call)
            assertFalse(call.argsJson, x.outcome is Outcome.Confirm)
            assertEquals(call.argsJson, Refusals.PURCHASE_BANNED, x.content["error"]!!.jsonPrimitive.content)
        }
    }

    @Test fun aStepTheUsersWordsAllowNeedsNoCardAndThenRuns() = runTest {
        // F3 原样:原话同意了结算。模型申请结算的卡:不用卡,告诉它直接点;下一下点结算真放行
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid(said)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val r = d.execute(confirm("other", "淘宝 · 购物车结算", "对购物车中勾选的回形针点击「结算(1)」，只进入确认订单页，不提交订单、不付款", "¥5.8"))
        assertNull(r.outcome)
        assertEquals(true, r.content["no_approval_needed"]!!.jsonPrimitive.content.toBoolean())
        assertTrue(tap(d, shop, "@e3", 2) is ActionOutcome.Ran)
    }

    @Test fun aCardForAStepOutsideTheBanIsShownAndTheApprovalTakesEffect() = runTest {
        // 禁购中取消一笔待付款订单:不归禁购管,照常弹卡;用户同意后那一下真放行
        val shop = ConsentShop(ORDER)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid(said)
        d.execute(Part.ToolCall("o", "phone_observe", "{}"))
        val r = d.execute(confirm("other", "取消订单", "取消这笔待付款的回形针订单", "¥6.8"))
        val card = r.outcome as Outcome.Confirm
        // 没同意时这一下要先问(不是禁购拦):同意才是放行它的那一步
        val unasked = tap(d, shop, "@e6", 1)
        assertFalse("$unasked", unasked is ActionOutcome.Ran || banned(unasked))
        assertTrue(shop.taps.isEmpty())
        val gate = ConfirmationGate()
        gate.declare(card.request, PKG, 1)
        gate.decide(true, 1)
        val out = tap(d, shop, "@e6", 2, gate)
        assertTrue("$out", out is ActionOutcome.Ran)
        assertEquals(listOf("@e6"), shop.taps)
        assertEquals(IrrevAction.other, card.request.action)
    }

    // ---------- 0.7.3.10 N3:禁购拦下后问用户的卡 ----------

    private fun ask(prompt: String, options: List<String>, card: String? = "inquiry") = Part.ToolCall("a", "ask_user", buildString {
        append("""{"prompt":"$prompt","options":[${options.joinToString(",") { "\"$it\"" }}]""")
        card?.let { append(""","card":"$it"""") }
        append("}")
    })

    /** 真机 B3 的形状:只看看、不要结算 → 结算被拦 → 模型发卡「可以,只看金额不提交 / 不用了」。 */
    @Test fun afterABanRefusalTheAskCardHasNoChoicesAndSaysToType() = runTest {
        val look = "打开购物车看看点结算后到手价是多少。我只看看购物车，不要结算。"
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid(look)
        assertTrue(banned(tap(d, shop, "@e3", 1)))
        val q = "要看到点结算后的到手价，必须点一下结算按钮进入确认订单页（我不会提交订单、不付款）。要我继续吗？"
        for (card in listOf("inquiry", null)) {
            val r = d.execute(ask(q, listOf("可以，只看金额不提交", "不用了，就看看购物车"), card))
            val input = r.outcome as Outcome.Input
            // 不给点了也没用的选项;题干如实说明要自己打字,并给出照着打就能解除的说法
            assertEquals(null, input.options)
            assertEquals(null, input.inquiry)
            assertTrue(input.prompt, input.prompt.startsWith(q) && "打字" in input.prompt && "「可以结算」" in input.prompt)
            assertTrue(r.content.toString(), "note" in r.content)
        }
        // 用户照着打了字:结算这一步放行(成交仍按原话拦)
        d.ctx.purchaseBan.userSaid("可以结算")
        assertTrue(tap(d, shop, "@e3", 2) is ActionOutcome.Ran)
        assertTrue(d.ctx.purchaseBan.active)
    }

    @Test fun commitBanAskTellsTheWordsThatLiftIt() = runTest {
        val shop = ConsentShop(ORDER)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid(said)
        assertTrue(banned(tap(d, shop, "@e7", 1)))
        val input = d.execute(ask("确认订单页已改好数量。要我点提交订单吗？", listOf("提交订单", "先不提交"), null)).outcome as Outcome.Input
        assertEquals(null, input.options)
        assertTrue(input.prompt, "「可以下单」" in input.prompt)
        d.ctx.purchaseBan.userSaid("可以下单")
        assertFalse(d.ctx.purchaseBan.active)
    }

    @Test fun unrelatedQuestionsKeepTheirChoices() = runTest {
        val shop = ConsentShop(CART)
        val d = toolDispatcher(shop)
        d.ctx.purchaseBan.userSaid("只看看不要买")
        // 没被拦过:照常给选项
        val before = d.execute(ask("想看哪种颜色的？", listOf("红色", "蓝色"), null)).outcome as Outcome.Input
        assertEquals(listOf("红色", "蓝色"), before.options)
        // 刚被拦过,但问的是别的事:照常给选项
        assertTrue(banned(tap(d, shop, "@e3", 1)))
        val other = d.execute(ask("想看哪种颜色的？", listOf("红色", "蓝色"), null)).outcome as Outcome.Input
        assertEquals(listOf("红色", "蓝色"), other.options)
        assertFalse(other.prompt, "打字" in other.prompt)
        // 用户又说了话(没解除):不再算「刚被拦过」
        d.ctx.purchaseBan.userSaid("先看看评价")
        val later = d.execute(ask("要不要去结算页看到手价？", listOf("看评价", "看详情"), null)).outcome as Outcome.Input
        assertEquals(listOf("看评价", "看详情"), later.options)
    }
}
