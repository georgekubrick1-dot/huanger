package ai.xianhuang.agent.core.order

import org.junit.Assert.*
import org.junit.Test

/** 订单结果卡兜底(用户 11-19:外卖下单成功只出了文字列表;0.7.1.2 问题 3:改看事实,不看回答怎么说)。 */
class OrderCardCheckTest {
    @Test fun anyOrderFactWithoutCardIsNudged() {
        // 点过下单或付款、确认卡同意过付款、用户接手付了款:任一项就提醒(回答写「购买成功」「买好了」这类说法也照样提醒)
        for (fact in listOf(OrderCardCheck.TAP, OrderCardCheck.APPROVED, OrderCardCheck.TAKEOVER_PAID)) {
            assertTrue(fact, OrderCardCheck.shouldNudge(setOf(fact), cardShown = false))
        }
    }

    @Test fun noFactOrCardShownIsNotNudged() {
        // 回答里说「已下单」但这次什么都没发生过(没点、没同意、没接手付款):不提醒
        assertFalse(OrderCardCheck.shouldNudge(emptySet(), cardShown = false))
        assertFalse(OrderCardCheck.shouldNudge(setOf(OrderCardCheck.TAP), cardShown = true))
    }

    @Test fun orderSkillsPreloadTheCard() {
        assertTrue(OrderCardCheck.preload(listOf("food-delivery")))
        assertFalse(OrderCardCheck.preload(listOf("news-brief")))
        for (s in listOf("hotel-booking", "flight-ticket", "train-ticket", "tickets-attraction", "show-ticket", "car-rental", "flight-change", "train-rebook")) {
            assertTrue(s, OrderCardCheck.preload(listOf(s)))
        }
        assertFalse(OrderCardCheck.preload(listOf("hotel-change")))
        assertFalse(OrderCardCheck.preload(listOf("checkin-seat")))
    }
}
