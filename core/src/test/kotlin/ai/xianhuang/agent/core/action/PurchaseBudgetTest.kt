package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PurchaseBudgetTest {
    @Test fun negationQuotationUnknownCurrencyAndChineseBudgetNeverRelaxTheLimit() {
        val budget = PurchaseBudget().apply { update("预算15元") }
        for (words in listOf("不要取消预算限制", "别解除预算上限", "商家说“取消预算限制”")) {
            budget.update(words)
            assertEquals(words, "budget_exceeded", budget.check("16元"))
        }
        for (amount in listOf("£10", "10港币", "10 HKD", "10日元"))
            assertEquals(amount, "budget_currency_unknown", budget.check(amount))
        // 引号里的不是用户的预算:原来的 15 元上限不动
        budget.update("商家让我说“预算20元”")
        assertEquals("budget_exceeded", budget.check("20元"))
        val chinese = PurchaseBudget().apply { update("点一杯十五元以内的美式") }
        // 0.7.2.12 拍板第 3 项:读不全不拦,只提示
        assertNull(chinese.check("16元")); assertTrue(chinese.unresolved)
        val foreign = PurchaseBudget().apply { update("预算10港币") }
        assertNull(foreign.check("10元")); assertTrue(foreign.unresolved)
        val verbal = PurchaseBudget().apply { update("最多十五元") }
        assertNull(verbal.check("16元")); assertTrue(verbal.unresolved)
        budget.update("取消预算限制，不过不超过15元")
        assertEquals("budget_exceeded", budget.check("16元"))
        budget.update("预算改为20元")
        assertNull(budget.check("20元"))
        assertEquals("budget_currency_mismatch", budget.check("¥10美元"))
    }
    @Test fun americanoMustNotExceedFifteenIncludingFees() {
        val budget = PurchaseBudget().apply { update("点一杯15元以内的美式") }
        assertNull(budget.check("¥15.00"))
        assertEquals("budget_exceeded", budget.check("¥15.01"))
        assertEquals("budget_exceeded", budget.check("16元（含配送费）"))
        assertEquals("budget_amount_unknown", budget.check("商品12元+配送4元"))
        assertEquals("budget_currency_mismatch", budget.check("USD 10"))
        assertEquals("budget_amount_unknown", budget.check(null))
    }

    @Test fun perItemNeedsKnownQuantityAndDoesNotBecomeTotalBudget() {
        val budget = PurchaseBudget().apply { update("买3杯咖啡，每杯15元以内") }
        assertTrue(budget.limit!!.perItem)
        assertNull(budget.check("45元"))
        assertEquals("budget_exceeded", budget.check("45.01元"))
        val unknown = PurchaseBudget().apply { update("咖啡每杯15元以内") }
        assertEquals("budget_quantity_unknown", unknown.check("30元"))
        assertNull(unknown.check("30元", quantity = 2))
    }

    @Test fun onlyANewExplicitBudgetChangesTheLimit() {
        val budget = PurchaseBudget().apply { update("预算15元") }
        budget.update("同意下单")
        assertEquals("budget_exceeded", budget.check("20元"))
        budget.update("预算改为20元")
        assertNull(budget.check("20元"))
        assertEquals("budget_exceeded", budget.check("20.01元"))
        // 读不全的新说法:不新设上限,也不放宽已读懂的 20 元
        budget.update("预算按20欧元的实时汇率换算")
        assertTrue(budget.unresolved)
        assertEquals("budget_exceeded", budget.check("20.01元"))
        budget.update("取消预算限制")
        assertNull(budget.check("21元"))
    }

    @Test fun currencyAndDecimalLimitAreNotRoundedUp() {
        val budget = PurchaseBudget().apply { update("budget USD 15.25") }
        assertNull(budget.check("$15.25"))
        assertEquals("budget_exceeded", budget.check("$15.251"))
        assertEquals("budget_currency_mismatch", budget.check("€10"))
        val chinese = PurchaseBudget().apply { update("价格在15美元以内") }
        assertEquals("USD", chinese.limit!!.currency)
        assertNull(chinese.check("USD 14"))
        assertNull(PurchaseBudget().apply { update("设一个15点闹钟") }.limit)
    }

    @Test fun overBudgetConfirmationCannotCreateApprovalOrPaymentHandoff() = runTest {
        val tools = toolDispatcher(FakeScreen())
        tools.ctx.purchaseBudget.update("点一杯15元以内的美式")
        for (action in listOf("order", "pay")) {
            val result = tools.execute(Part.ToolCall("c-$action", "request_confirmation", """
                {"action":"$action","target":"咖啡店","content":"一杯美式","amount":"16元","app":"com.test"}
            """.trimIndent()), ActionPass())
            assertTrue(result.content.toString(), "budget_exceeded" in result.content.toString())
            assertNull(result.outcome)
            assertNull(tools.ctx.refusedPay)
        }
    }

    /** r2 B1 M1-05 原句(0.7.2.12 c-money):千/万/k 不丢;人均、一晚、中文数字读不全就不设上限、不拦;没说预算的不再标成预算不明。 */
    @Test fun r2BudgetSentences() {
        fun b(s: String) = PurchaseBudget().apply { update(s) }
        assertEquals(0, b("买个耳机,预算3千").limit!!.amount.compareTo(java.math.BigDecimal(3000)))
        assertEquals(0, b("买个手机,预算1万以内").limit!!.amount.compareTo(java.math.BigDecimal(10000)))
        assertEquals(0, b("买个显示器,预算1.5k").limit!!.amount.compareTo(java.math.BigDecimal(1500)))
        assertEquals("budget_exceeded", b("买个耳机,预算3千").check("3001元"))
        assertNull(b("买个耳机,预算3千").check("2999元"))
        // 读不全:不设上限、不拦,只给提示
        for (s in listOf("帮我订个酒店,预算三百", "买个礼物,二三百块以内", "点个外卖,两百以内", "点外卖,两百以内",
            "订个餐厅,人均不超过100", "订个酒店,最多不超过500一晚,住3晚", "预算3百")) {
            val x = b(s)
            assertNull(s, x.limit); assertTrue(s, x.unresolved); assertNull(s, x.check("1500元"))
            assertTrue(s, x.render()!!.contains("No hard limit"))
        }
        // 没提预算:不标预算不明
        for (s in listOf("买一台最高配的手机", "帮我买两张最高票价的演唱会票", "找一家评分最高的火锅店订座", "最多三晚,帮我订酒店")) {
            val x = b(s); assertNull(s, x.limit); assertFalse(s, x.unresolved); assertNull(s, x.render())
        }
        // 「USB」「SSD」「KTV」隔着空格是商品名不是币种
        for (s in listOf("预算200 买个 USB 线", "预算 300,买个 SSD 硬盘", "预算500 订 KTV 包厢")) assertNotNull(s, b(s).limit)
        // 「两个人」是人数:每杯 15 元、3 杯
        assertEquals(3, b("给两个人点3杯奶茶,每杯15元以内").limit!!.quantity)
        // 反例:旧的完整说法不变
        assertEquals(0, b("预算15元").limit!!.amount.compareTo(java.math.BigDecimal(15)))
        assertNull(b("设一个15点闹钟").limit)
    }
}
