package ai.xianhuang.agent.core.agent

import org.junit.Assert.assertEquals
import org.junit.Test

/** r2 B1 M1-11 原句(0.7.2.12 c-money):「不要再」「最后一班」「优先」不是先后词。 */
class TaskSegmentsR2Test {
    @Test fun falseSequenceWordsDoNotSplit() {
        assertEquals(listOf("把淘宝订单截图发到微信", "不要再发给老板了"), TaskSegments.clauses("把淘宝订单截图发到微信,不要再发给老板了"))
        assertEquals(listOf("在高德查一下最后一班地铁几点", "微信告诉小李"), TaskSegments.clauses("在高德查一下最后一班地铁几点,然后微信告诉小李"))
        assertEquals(listOf("在美团和大众点评上找评分高的火锅店", "优先选不用排队的"), TaskSegments.clauses("在美团和大众点评上找评分高的火锅店,优先选不用排队的"))
    }

    @Test fun realSequenceWordsStillSplit() {
        assertEquals(listOf("在淘宝查价格", "用京东查"), TaskSegments.clauses("先在淘宝查价格再用京东查"))
        assertEquals(listOf("在高德查路线", "告诉我"), TaskSegments.clauses("在高德查路线,最后告诉我"))
    }
}
