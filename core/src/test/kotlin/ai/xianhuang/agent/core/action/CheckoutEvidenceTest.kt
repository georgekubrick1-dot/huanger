package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.*
import org.junit.Test

class CheckoutEvidenceTest {
    private fun page(vararg texts: String) = ScreenSnapshot("s", "merchant", texts.mapIndexed { i, t ->
        UiElement("@e$i", "text", t, 0, 0, listOf(0, i * 30, 900, i * 30 + 20), null, false, false, false)
    }, 1000, 1000)
    @Test fun onlyOneExplicitTotalCanPassBudget() {
        val evidence = CheckoutEvidence.from(page("商品单价 ¥9", "实付 ¥25.20", "共2份"))
        assertEquals("¥25.20", evidence.amount)
        assertEquals(2, evidence.quantity)
        val budget = PurchaseBudget().apply { update("预算最多25元") }
        assertEquals("budget_exceeded", budget.check(evidence.amount, evidence.quantity))
        assertNull(CheckoutEvidence.from(page("¥12", "起价 ¥9")).amount)
        assertNull(CheckoutEvidence.from(page("实付 ¥25", "合计 ¥30")).amount)
        assertNull(CheckoutEvidence.from(page("实付 ¥10-20")).amount)
    }
}
