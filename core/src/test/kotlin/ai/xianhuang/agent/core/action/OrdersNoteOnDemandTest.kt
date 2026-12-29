package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.risk.IrrevAction
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * U-3 / U-11 的说明只放按需出现的地方(拦下单的说明、purchase_already_committed、卡被新消息顶掉的反馈),
 * 不进常驻的 request_confirmation 工具说明,常驻预算不涨。
 */
class OrdersNoteOnDemandTest {
    private fun message(action: IrrevAction) = Refusals.content("confirmation_required", RefusalStyle.Model, emptyList(),
        Irreversible(action, "提交订单"), null)["message"]!!.jsonPrimitive.content

    // 原句:「瑞幸和喜茶各点一杯」——下单被拦时,说明里告诉模型多单要声明 orders
    @Test fun orderRefusalExplainsOrders() {
        val m = message(IrrevAction.order)
        assertTrue(m, "orders" in m && "several separate orders" in m)
    }

    // 反例:发消息被拦时不带多单说明
    @Test fun sendRefusalDoesNotMentionOrders() {
        assertFalse(message(IrrevAction.send).contains("several separate orders"))
    }

    @Test fun alreadyCommittedTellsHowToPlaceTheNextOrder() {
        assertTrue(Feedback.format("purchase_already_committed", "amount" to "").contains("orders set to the total"))
        // 反例:没人在场时不引导再下一单
        assertFalse(Feedback.format("purchase_already_committed.unattended", "amount" to "").contains("orders"))
    }

    // U-3:卡挂着时用户另起一件事,模型先问一次再停,不自己停
    @Test fun supersededCardsAskBeforeStopping() {
        for (key in listOf("confirmation_superseded", "takeover_superseded"))
            assertTrue(key, Feedback[key].contains("ask the user once whether to stop this task first"))
        // 反例:提问卡被顶掉的反馈不变(由 decision_card_pending 管)
        assertFalse(Feedback["decision_card_superseded"].contains("ask the user once whether to stop"))
    }
}
