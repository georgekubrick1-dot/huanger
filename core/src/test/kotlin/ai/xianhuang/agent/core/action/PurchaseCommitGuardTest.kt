package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.*
import org.junit.Test

class PurchaseCommitGuardTest {
    private fun screen(vararg names: String) = ScreenSnapshot("s", "merchant",
        names.mapIndexed { i, n -> UiElement("@e$i", "text", n, 1, 1, listOf(0, 0, 10, 10), null, false, false, false) }, 100, 100)

    @Test fun unknownCommitCannotBeRetriedOrPaidBlindly() {
        val g = PurchaseCommitGuard()
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    @Test fun goalContinuationDoesNotGrantAnotherPurchase() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Pay)
        g.observeUser(listOf(UserUtterances.Event(1, "继续比较瑞幸和库迪")))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
    }

    @Test fun explicitRiskAcknowledgingUserEventGrantsExactlyOneAndReplayDoesNot() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Pay)
        val e = UserUtterances.Event(7, "我知道上一单可能已提交，仍要再买一单")
        g.observeUser(listOf(e))
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
        g.observeUser(listOf(e))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    @Test fun negationQuoteComparisonAndGenericAgainCannotGrant() {
        for (text in listOf("再买一单", "不要再买一单", "用户说‘我知道上一单可能已提交，仍要再买一单’", "继续比较再买一单是否便宜", "我知道上一单可能已提交，仍要再买一单？", "继续")) {
            val g = PurchaseCommitGuard()
            g.reserve(PurchaseCommitGuard.Kind.Pay)
            g.observeUser(listOf(UserUtterances.Event(1, text)))
            assertNull(text, g.reserve(PurchaseCommitGuard.Kind.Submit))
        }
    }

    @Test fun samePageOrderIdIsNotMerchantIdempotencyProof() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit)
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    @Test fun reliableNonDispatchReleasesOnlyThatAttempt() {
        val g = PurchaseCommitGuard()
        val a = g.reserve(PurchaseCommitGuard.Kind.Submit)!!
        g.notExecuted(a)
        val b = g.reserve(PurchaseCommitGuard.Kind.Submit)!!
        g.notExecuted(a)
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        g.notExecuted(b)
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
    }

    @Test fun classificationDistinguishesBrowseAndCombinedCommit() {
        // 商品页的「立即购买」「立即预订」只是打开确认订单页,不是一笔提交(ADR 0039)
        for (name in listOf("去结算", "收银台", "右下角红色「去结算」按钮", "立即购买", "立即预订")) {
            assertNull(name, PurchaseCommitGuard.kind(Irreversible(IrrevAction.order, name), screen()))
        }
        assertEquals(PurchaseCommitGuard.Kind.Submit, PurchaseCommitGuard.kind(Irreversible(IrrevAction.order, "提交订单"), screen()))
        for (name in listOf("确认并提交订单", "提交订单并支付")) assertEquals(PurchaseCommitGuard.Kind.Submit, PurchaseCommitGuard.kind(Irreversible(IrrevAction.pay, name), screen()))
        assertEquals(PurchaseCommitGuard.Kind.Pay, PurchaseCommitGuard.kind(Irreversible(IrrevAction.pay, "极速支付"), screen()))
        assertNull(PurchaseCommitGuard.kind(Irreversible(IrrevAction.order, "取消订单"), screen()))
    }

    @Test fun trustedInputSourceIsDeduplicatedAndNewTaskDoesNotReuseEvents() {
        val words = UserUtterances()
        words.add("再买一单", "steer:one")
        words.add("再买一单", "steer:one")
        assertEquals(1, words.events.size)
        val prior = words.events.single().id
        words.clear()
        words.add("新任务", "steer:one")
        assertTrue(words.events.single().id > prior)
        assertEquals(1, words.all.size)
    }

    @Test fun independentTasksDoNotShareState() {
        val a = PurchaseCommitGuard(); val b = PurchaseCommitGuard()
        assertNotNull(a.reserve(PurchaseCommitGuard.Kind.Pay))
        assertNotNull(b.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    // ---------- 0.7.1.2 问题 4:按点完后的页面判断是否真下了单 ----------

    private fun page(vararg pairs: Pair<String, Boolean>) = ScreenSnapshot("s", "merchant",
        pairs.mapIndexed { i, (n, click) -> UiElement("@e$i", if (click) "button" else "text", n, 1, 1, listOf(0, 0, 10, 10), null, click, false, false) }, 100, 100)

    @Test fun entryButtonsNeverTakeTheSlot() {
        for (name in listOf("领券购买", "直接购买", "立即购买", "¥3.33 直接购买", "直接购买¥3.33", "用券购买", "单独购买", "立即抢购")) {
            assertNull(name, PurchaseCommitGuard.kind(Irreversible(IrrevAction.order, name), screen()))
        }
    }

    @Test fun stillOnConfirmPageAfterTapReleasesTheSlot() {
        val g = PurchaseCommitGuard()
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60"))
        // 点完还停在确认订单页(还有「提交订单」按钮):那一下没下单,名额退回
        g.settle(page("确认订单" to false, "实付 ¥8.60" to false, "提交订单" to true))
        assertFalse(g.placed(null))
        assertNull(g.amount())
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
    }

    @Test fun specPanelAndProductPageAlsoRelease() {
        for (p in listOf(page("选择规格" to true, "领券购买" to true), page("加入购物车" to true, "立即购买" to true))) {
            val g = PurchaseCommitGuard()
            g.reserve(PurchaseCommitGuard.Kind.Submit)
            g.settle(p)
            assertFalse(g.placed(null))
        }
    }

    @Test fun cashierPaymentAuthSuccessAndOrderDetailCountAsPlacedButNotPaid() {
        val pages = listOf(
            page("收银台" to false, "确认支付 ¥8.60" to true),
            page("下单成功" to false, "查看订单" to true),
            page("订单详情" to false, "订单编号 123" to false),
            page("请输入支付密码" to false),
        )
        for (p in pages) {
            val g = PurchaseCommitGuard()
            g.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60")
            g.settle(p)
            assertTrue(p.elements.first().name, g.placed(null))
            assertFalse("下单或到收银台不等于已付款: ${p.elements.first().name}", g.paid())
            assertEquals("¥8.60", g.amount())
            assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
            // 已经确认下过单:之后回到确认订单页也不再退回名额
            g.settle(page("提交订单" to true))
            assertTrue(g.placed(null))
        }
    }

    @Test fun unknownPageKeepsTheSlotAsBefore() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit)
        g.settle(page("加载中" to false))
        assertTrue(g.placed(null))
    }

    @Test fun repeatApprovalGrantsExactlyOne() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Pay, "¥3.33")
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
        g.grantExtra()
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
        assertNull("同意只放这一次", g.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    @Test fun takeoverPaymentCountsAsPaidOnce() {
        val g = PurchaseCommitGuard()
        g.notePaid("¥3.33")
        assertTrue(g.placed(page("提交订单" to true)))
        assertTrue(g.paid())
        assertEquals("¥3.33", g.amount())
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Pay))
    }

    @Test fun submitThenSameOrderCashierPayIsNotASecondOrder() {
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60")
        val cashier = page("收银台" to false, "确认支付" to true)
        assertNotNull(g.payAtCashierPeek(cashier))
        assertNotNull(g.payAtCashier(cashier))
        assertNull("同一单只付一次", g.payAtCashier(cashier))
    }

    @Test fun submitThenUnpaidOrderPayEntryIsNotASecondOrder() {
        // 0.7.3.10 推进到付款:提交后落在待付款的订单详情页,点「去支付」进收银台,再在收银台确认支付,都算同一单
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit, "¥55.17")
        val unpaid = page("订单详情" to false, "等待买家付款" to false, "去支付" to true)
        assertTrue(g.placed(unpaid))
        assertNotNull(g.payEntryAfterSubmit(unpaid))
        assertNull("进收银台的入口只放一次", g.payEntryAfterSubmit(unpaid))
        val cashier = page("收银台" to false, "确认支付" to true)
        assertNotNull(g.payAtCashier(cashier))
        assertNull("同一单只付一次", g.payAtCashier(cashier))
    }

    @Test fun payEntryNeedsAnUnpaidOrderPageAfterASubmit() {
        // 没提交过、页面不是这一单的待付款页(商品页上的「立即支付」)、上一笔是付款不是提交、已在收银台付过的,都不放
        val none = PurchaseCommitGuard()
        assertNull(none.payEntryAfterSubmit(page("等待买家付款" to false, "去支付" to true)))
        val g = PurchaseCommitGuard()
        g.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60")
        g.placed(page("订单详情" to false, "去支付" to true))
        assertNull(g.payEntryAfterSubmit(page("商品详情" to false, "立即支付" to true)))
        val p = PurchaseCommitGuard()
        p.reserve(PurchaseCommitGuard.Kind.Pay, "¥8.60")
        val unpaid = page("订单详情" to false, "等待买家付款" to false, "去支付" to true)
        p.placed(unpaid)
        assertNull(p.payEntryAfterSubmit(unpaid))
        val paid = PurchaseCommitGuard()
        paid.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60")
        assertNotNull(paid.payAtCashier(page("收银台" to false, "确认支付" to true)))
        assertNull("收银台上已经付过一次", paid.payEntryAfterSubmit(unpaid))
        // 订单列表上的「待付款」筛选签(可点)不算这一单的待付款页
        val tab = PurchaseCommitGuard()
        tab.reserve(PurchaseCommitGuard.Kind.Submit, "¥8.60")
        val list = page("我的订单" to false, "待付款" to true, "待发货" to true, "订单号 1234" to false, "去支付" to true)
        tab.placed(list)
        assertNull(tab.payEntryAfterSubmit(list))
    }

    // ---------- 0.7.2.0 13R B1:树残缺的确认订单页,「立即支付」只在屏上文字里 ----------

    /** 13R 淘宝闪购确认订单页:无障碍树只有「返回」「更多」,点「立即支付 ¥28.4」后只弹出选地址(OCR 摘自 bug1-events-excerpt.jsonl step 39)。 */
    private val eleTree = ScreenSnapshot("s", "me.ele", listOf(
        UiElement("@e1", "ImageView", "返回", 1, 1, listOf(26, 58, 97, 89), null, true, false, false),
        UiElement("@e2", "FrameLayout", "更多", 1, 1, listOf(929, 49, 999, 98), null, true, false, false),
    ), 1080, 2460)
    private val eleConfirmOcr = listOf(
        "外卖到家", "到店自取", "這选择收货地址>", "根据你常用地址自动选择,请确认", "使用", "立即迭出", "预約配送", "选择时间>",
        "闪购 NOWWA挪瓦咖啡(东西湖客厅店) 蜂鸟全城达", "閱生椰拿 请选择收货地址", "优惠后¥8.66", "打包费", "配送费@惊喜优惠",
        "店鋪活动/券", "闪购红包", "已优惠¥14¥28.4", "合计©", "已选支付宝,去选优惠减045元", "共2件", "立即支付¥28.4",
    )

    @Test fun treeBlindConfirmPageWithPayButtonOnlyInOcrIsBeforeOrderAndReleasesTheSlot() {
        assertNull("光看树判不出", PurchaseCommitGuard.stage(eleTree))
        assertEquals(PurchaseCommitGuard.Companion.Stage.BeforeOrder, PurchaseCommitGuard.stage(eleTree, eleConfirmOcr))
        val g = PurchaseCommitGuard()
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Pay, "¥28.4"))
        assertTrue(g.unsettled())
        g.settle(eleTree, eleConfirmOcr)
        assertFalse("还停在确认订单页:那一下没下单,名额退回", g.placed(null))
        assertNull(g.amount())
        assertNotNull("再点「立即支付」照常放行", g.reserve(PurchaseCommitGuard.Kind.Pay, "¥28.4"))
    }

    @Test fun cashierAndPaymentPagesStillCountAsPlacedEvenWithOcrOnly() {
        val pages = listOf(
            // 树里就有收银台字样:照旧算已下单
            page("收银台" to false, "确认支付 ¥28.40" to true) to emptyList(),
            // 树残缺、只有屏上文字的收银台 / 付款验证 / 下单成功 / 订单详情
            eleTree to listOf("支付剩余时间 14:58", "¥28.40", "支付宝", "立即支付¥28.4"),
            eleTree to listOf("选择支付方式", "合计 ¥28.4", "立即支付¥28.4"),
            eleTree to listOf("请输入支付密码", "实付 ¥28.40"),
            eleTree to listOf("下单成功", "配送中", "立即支付¥28.4"),
            eleTree to listOf("订单详情", "订单编号 1234", "合计 ¥28.4"),
            // 只有一个付款方式行和付款按钮:像收银台,看不出就不放
            eleTree to listOf("支付宝", "立即支付¥28.4"),
        )
        for ((p, ocr) in pages) {
            val g = PurchaseCommitGuard()
            g.reserve(PurchaseCommitGuard.Kind.Pay, "¥28.4")
            g.settle(p, ocr)
            assertTrue("$ocr", g.placed(null))
            assertNull("判出或判不出都不放第二次付款: $ocr", g.reserve(PurchaseCommitGuard.Kind.Pay))
        }
        // 判出已下单的算确认过;看不出的不算(交给模型的说明不断言已下单)
        val placed = PurchaseCommitGuard().apply { reserve(PurchaseCommitGuard.Kind.Pay); settle(eleTree, listOf("收银台", "立即支付¥28.4")) }
        assertTrue(placed.confirmed())
        val unknown = PurchaseCommitGuard().apply { reserve(PurchaseCommitGuard.Kind.Pay); settle(eleTree, listOf("支付宝", "立即支付¥28.4")) }
        assertFalse(unknown.confirmed())
        assertTrue(unknown.unsettled())
    }

    @Test fun unconfirmedRefusalDoesNotClaimAnOrderOrTheCashier() {
        val msg = Refusals.purchaseCommitted("¥28.4", unattended = false, confirmed = false).toString()
        assertTrue(msg, Refusals.PURCHASE_COMMITTED in msg)
        assertTrue(msg, "may already have gone through" in msg)
        assertFalse(msg, "already placed an order" in msg)
        assertFalse(msg, "the page reached the cashier" in msg)
        assertFalse("没确认过的不当成已付金额", "paidAmount" in msg)
        val alone = Refusals.purchaseCommitted(null, unattended = true, confirmed = false).toString()
        assertFalse(alone, "already placed an order" in alone)
        // 确认过真下了单的照旧
        assertTrue("already placed an order" in Refusals.purchaseCommitted("¥28.4", unattended = false).toString())
    }
}

/** U-11:用户原话要多单(「瑞幸和喜茶各点一杯」),模型声明 orders=2 后放第二单;没声明照旧只放一单。 */
class PurchaseCommitMultiOrderTest {
    @Test fun declaredTwoOrdersAllowsSecondButNotThird() {
        val g = PurchaseCommitGuard()
        g.declareOrders(2)
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertEquals(2 to 2, g.orderCounts())
    }

    @Test fun undeclaredStaysOneOrder() {
        val g = PurchaseCommitGuard()
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
        assertEquals(1 to 1, g.orderCounts())
    }

    @Test fun declarationIsCappedAndNeverShrinks() {
        val g = PurchaseCommitGuard()
        g.declareOrders(99); g.declareOrders(1)
        assertEquals(PurchaseCommitGuard.MAX_ORDERS, g.orderCounts().first)
    }

    @Test fun notExecutedGivesTheSlotBack() {
        val g = PurchaseCommitGuard()
        val a = g.reserve(PurchaseCommitGuard.Kind.Submit)!!
        g.notExecuted(a)
        assertEquals(1 to 0, g.orderCounts())
        assertNotNull(g.reserve(PurchaseCommitGuard.Kind.Submit))
    }
}
