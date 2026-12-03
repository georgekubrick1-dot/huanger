package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.IrrevAction
import org.junit.Assert.*
import org.junit.Test

class OrderCommitClassificationTest {
    @Test fun boundedOrderGrammarIncludesRealCompoundLabels() {
        for (name in listOf("提交订单", "确认提交订单", "确认并提交订单", "同意并提交订单")) {
            assertEquals(name, IrrevAction.order, IrreversibleDetector.matchName(name))
        }
        for (name in listOf("提交订单并支付", "确认并提交订单并付款", "同意并提交订单并确认支付", "下单并支付")) {
            assertEquals(name, IrrevAction.pay, IrreversibleDetector.matchName(name))
        }
    }
    @Test fun readAndCutleryAreNotPurchaseAndCancelRetainsOwnRisk() {
        for (name in listOf("查看订单", "确认餐具", "比较价格", "提交订单说明")) {
            assertNull(name, IrreversibleDetector.matchName(name))
        }
        val cancel = IrreversibleDetector.matchName("取消订单")
        assertNotEquals(IrrevAction.pay, cancel)
        // Cancellation classification is not a purchase dispatch grant.
        assertNull(PurchaseCommitGuard.kind(ai.xianhuang.agent.core.gate.Irreversible(IrrevAction.order, "取消订单"), null))
    }
}
