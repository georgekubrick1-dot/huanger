package ai.xianhuang.agent.ui.biz

import org.junit.Assert.*
import org.junit.Test

class ChatShopCardTest {
    @Test fun listCardReceivesOriginalStructuredFields() {
        val shop = CardItem("shop", "s1", "测试店", subtitle = "不要从这里猜价格", imageUrl = "cover", extra = mapOf(
            "avgPrice" to "88", "rating" to "4.8", "distanceM" to "900", "businessArea" to "江汉路",
            "features" to "[\"湘菜\",\"可订座\"]", "dealSummary" to "双人餐", "note" to "已确认",
        )).asShop()
        assertEquals("s1", shop.id)
        assertEquals(88.0, shop.avgPrice)
        assertEquals(4.8, shop.rating)
        assertEquals(listOf("湘菜", "可订座"), shop.features)
        assertEquals("cover", shop.coverUrl)
        assertEquals("双人餐", shop.dealSummary)
        assertEquals("已确认", shop.note)
    }

    @Test fun oldCardsDoNotInventFieldsFromSubtitle() {
        val shop = CardItem("shop", "old", "旧卡", subtitle = "¥99/人").asShop()
        assertNull(shop.avgPrice)
        assertTrue(shop.features.isEmpty())
    }
}
