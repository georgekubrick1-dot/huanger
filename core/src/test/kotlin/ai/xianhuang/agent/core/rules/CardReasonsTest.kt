package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.risk.IrrevAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 确认卡原因码(0732 追加):码只从检测结果推出,M2-05/06/07 各自分得开;选择计数只有码和次数。
 * 原句和反例都来自 r2 普查。
 */
class CardReasonsTest {
    private fun code(a: IrrevAction, m: String) = CardReasons.of(Irreversible(a, m))

    @Test fun m2_05_genericConfirmUpgradedOnAmountPage() {
        // 原句:酒店/选座/规格面板上点「确定」,同屏有价格 → 升级成下单
        assertEquals("ctx_amount_confirm", code(IrrevAction.order, "确定"))
        assertEquals("ctx_amount_confirm", code(IrrevAction.pay, "完成"))
        assertEquals("ctx_amount_confirm", code(IrrevAction.order, "OK"))
        // 反例:按钮自己就写着下单、付款,不是被上下文升级的
        assertEquals("order", code(IrrevAction.order, "提交订单"))
        assertEquals("pay", code(IrrevAction.pay, "立即支付"))
        // 反例:开票表单的「确定」判成 submit,不算 M2-05
        assertEquals("submit", code(IrrevAction.submit, "确定"))
    }

    @Test fun m2_06_enterTreatedAsSend() {
        // 原句:备注框里按回车 → 按发送
        assertEquals("enter_send", code(IrrevAction.send, "回车:备注"))
        assertEquals("enter_send", code(IrrevAction.send, "回车:焦点不明"))
        // 反例:点「发送」按钮是真发送,不是回车
        assertEquals("send", code(IrrevAction.send, "发送"))
        // 反例:开关行上回车是改设置
        assertEquals("key_toggle", code(IrrevAction.other, "回车:改设置:WLAN"))
    }

    @Test fun m2_07_swipeTreatedAsDelete() {
        assertEquals("swipe_delete", code(IrrevAction.delete, "swipe on 张三 昨天"))
        // 反例:点「删除」按钮
        assertEquals("delete", code(IrrevAction.delete, "删除"))
        assertEquals("cancel_order", code(IrrevAction.delete, "取消订单"))
    }

    @Test fun codesAlwaysPassTheKeyRegex() {
        for (a in IrrevAction.entries) assertTrue(LoopRuleControls.KEY.matches(CardReasons.key(code(a, "x"), CardReasons.Choice.Shown)))
        assertEquals("phone", CardReasons.clean("phone"))
        assertEquals("other", CardReasons.clean("Bad Code!"))
        assertEquals("card.other.cancel", CardReasons.key("", CardReasons.Choice.Cancel))
    }

    @Test fun shownThenAnsweredCountsUnderTheShownCode() {
        val t = RuleTally()
        RuleTally.using(t) {
            CardReasons.shown(CardReasons.ENTER_SEND)
            CardReasons.answered(CardReasons.Choice.Cancel, "send")
            CardReasons.answered(CardReasons.Choice.Timeout, "order") // 没先出卡:用申报的类别
            CardReasons.shown(CardReasons.SWIPE_DELETE)
            CardReasons.answered(CardReasons.Choice.Rephrase, "delete")
            CardReasons.payCard(charge = true, choice = AskFirstChoice.Once)
            CardReasons.payCard(charge = false, choice = null)
        }
        assertEquals(1, t.hits("card.enter_send.shown"))
        assertEquals(1, t.hits("card.enter_send.cancel"))
        assertEquals(1, t.hits("card.order.timeout"))
        assertEquals(1, t.hits("card.swipe_delete.rephrase"))
        assertEquals(1, t.hits("card.deferred_pay.continue"))
        assertEquals(1, t.hits("card.pay.timeout"))
        assertNull(t.pendingCard)
        // 进上报体的只有键和次数
        val d = LoopRuleStats.decode(t.encode())!!
        assertTrue(d.items.all { it.first.startsWith("card.") && LoopRuleControls.KEY.matches(it.first) })
    }

    @Test fun noTallyIsHarmless() {
        CardReasons.shown("pay"); CardReasons.answered(CardReasons.Choice.Continue, "pay")
    }
}
