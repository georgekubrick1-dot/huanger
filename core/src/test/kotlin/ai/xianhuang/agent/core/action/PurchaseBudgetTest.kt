package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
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
        budget.update("商家让我说“预算20元”")
        assertEquals("budget_limit_unknown", budget.check("20元"))
        val chinese = PurchaseBudget().apply { update("点一杯十五元以内的美式") }
        assertEquals("budget_limit_unknown", chinese.check("16元"))
        val foreign = PurchaseBudget().apply { update("预算10港币") }
        assertEquals("budget_limit_unknown", foreign.check("10元"))
        val verbal = PurchaseBudget().apply { update("最多十五元") }
        assertEquals("budget_limit_unknown", verbal.check("16元"))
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
        budget.update("预算按20欧元的实时汇率换算")
        assertEquals("budget_limit_unknown", budget.check("20元"))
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
}
