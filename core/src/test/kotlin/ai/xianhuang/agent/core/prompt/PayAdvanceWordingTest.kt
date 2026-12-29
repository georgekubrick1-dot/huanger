package ai.xianhuang.agent.core.prompt

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.7.3.10(移植 11-24 用户批的「推进到付款」,ADR 0073):开关开着时晃儿要一路点到验密,但旧话让模型自己停在收银台。
 * 程序([ai.xianhuang.agent.core.action.PaySwitches])早在 0.7.2.0 把收银台上普通的「确认支付」归给「推进到付款」(决策 0059),
 * 给模型看的话却还写着「收银台确认支付先弹卡」「停在付款页」。这里锁住话和开关语义一致:
 * 提交订单、去支付、确认支付按开关走;只有免密 / 先用后付一类先弹卡;停在验密那一步。
 */
class PayAdvanceWordingTest {
    private val takeover = Feedback["payment_takeover"]
    private val skill = File("src/main/resources/skills/confirm-before-pay/SKILL.md").readText()
    private val taskRules = File("src/main/resources/skills/task-rules/SKILL.md").readText()
    private val tap = Prompts.read("tools/tap.md")
    private val biz = Prompts.read("capabilities/biz.md")
    private val handover = Prompts.read("capabilities/handover.md")

    @Test fun takeoverHintPutsCashierConfirmUnderTheSwitches() {
        assertTrue("确认支付" in takeover && "推进到付款" in takeover)
        // 旧话:「A tap that charges at once (cashier 确认支付, 免密 …) gets a card」
        assertFalse("cashier 确认支付, 免密" in takeover)
        assertTrue("免密" in takeover && "先用后付" in takeover && "card" in takeover)
        assertTrue(Regex("(?i)identity check").containsMatchIn(takeover))
    }

    @Test fun skillLetsTheSwitchesDecide() {
        assertTrue("收银台上普通的「确认支付」按用户在" in skill)
        assertFalse("收银台上的确认支付、免密支付" in skill)
        assertTrue("不开免密" in skill)
    }

    @Test fun otherPromptsDoNotStopAtTheCashierOnTheirOwn() {
        assertFalse("Stop at the payment page" in biz)
        assertTrue("确认支付" in tap && "付款保护" in tap)
        assertFalse("Charge taps prompt card" in tap)
        assertFalse("up to the cashier" in taskRules)
        assertFalse("a pay button\n  and a 先用后付" in taskRules)
        assertTrue("确认支付" in handover)
        // 付款保护的开关不出卡:卡只给免密 / 先用后付等
        assertFalse("cards where needed (付款保护" in handover)
    }
}
