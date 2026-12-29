package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** r2 B1 M1-18 原句(0.7.2.12 c-money):否定或多个序数时不算选中。 */
class DecisionCardsR2Test {
    private val addr = DecisionCard("c1", "送到哪?", listOf("送到公司", "送到家里", "换个地址"), at = 0)
    private val pay = DecisionCard("c2", "怎么付?", listOf("微信支付", "支付宝", "先不付"), at = 0)

    @Test fun negationAndMultipleOrdinalsDoNotChoose() {
        assertNull(DecisionRules.matchedOption(addr, "不要送到公司"))
        assertNull(DecisionRules.matchedOption(pay, "第二个不行,用第一个"))
        assertNotEquals(CardAction.Choose, DecisionRules.suggest(addr, "不要送到公司").action)
    }

    @Test fun plainChoicesStillChoose() {
        assertEquals("送到公司", DecisionRules.matchedOption(addr, "送到公司"))
        assertEquals("支付宝", DecisionRules.matchedOption(pay, "第二个"))
        assertEquals("送到家里", DecisionRules.matchedOption(addr, "就送到家里吧"))
    }
}
