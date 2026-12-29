package ai.xianhuang.agent.core.cap.phone.pagerule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** r2 B1 M1-12 原句(0.7.2.12 c-money):目的地、搜索词抽成整串时不给槽,引擎不接手。 */
class FlowIntentSlotR2Test {
    @Test fun wholeStringSlotsAreDropped() {
        for (s in listOf("打车去公司接上小王再去机场", "去机场之前先去趟银行,帮我打个车", "下班从公司到家开车怎么走不堵", "到了以后开车去趟医院"))
            assertNull(s, FlowIntent.slot("destination", s))
        assertNull(FlowIntent.slot("query", "帮我找找有没有便宜点的双人餐,不要海鲜"))
    }

    @Test fun plainSlotsStillWork() {
        assertEquals("上海虹桥火车站", FlowIntent.slot("destination", "打车到上海虹桥火车站,快车"))
        assertEquals("黄鹤楼", FlowIntent.slot("destination", "开车到黄鹤楼要多久"))
        assertEquals("黄焖鸡米饭", FlowIntent.slot("query", "搜一下黄焖鸡米饭"))
    }

    @Test fun destinationStripsPriceAndPickupTails() {
        for (s in listOf(
            "打车去武汉站大概多少钱，多久能接到",
            "打车去武汉站多少钱",
            "打车去武汉站大概需要多少钱",
            "打车去武汉站价格贵不贵",
            "打车去武汉站贵不贵",
            "打车去武汉站多久能接到",
            "打车去武汉站费用多少",
            "打车去武汉站预计几分钟能接到",
            "打车去武汉站大约要花多少",
        )) {
            assertEquals(s, "武汉站", FlowIntent.slot("destination", s))
        }
    }
}
