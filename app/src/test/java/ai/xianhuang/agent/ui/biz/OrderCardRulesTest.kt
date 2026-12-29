package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.core.order.DeliveryResult
import ai.xianhuang.agent.core.order.PriceCompareResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 对话里的订单结果卡与比价结果卡:只认对应工具发的批次;字段从 extra 完整读回。 */
class OrderCardRulesTest {
    private val food = DeliveryResult(
        kind = DeliveryResult.KIND_FOOD,
        status = "已帮你下单",
        merchant = "老乡鸡",
        distance = "1.8 公里",
        eta = "约 30 分钟送达",
        itemTitle = "农家小炒肉套餐 + 鸡汤",
        itemDetail = "共 2 件 · 已用满减券省 8 元",
        price = "¥36.8",
        address = "光谷软件园 C3 栋 6 楼",
    )

    private val compare = PriceCompareResult(
        product = "iPhone 16 128G 黑色",
        rows = listOf(
            PriceCompareResult.Row("拼多多", "¥4,799", "百亿补贴"),
            PriceCompareResult.Row("京东", "¥4,999", "次日达"),
            PriceCompareResult.Row("淘宝", "¥5,099", "需领店铺券"),
        ),
        conclusion = "对比出来拼多多价格更优惠，需要我帮您下单吗？",
        showActions = true,
    )

    private fun deliveryItem(img: String? = null) =
        food.toCard("order-1", img).let { CardItem(it.entityType, it.entityId, it.title, it.subtitle, extra = it.extra) }

    private fun compareItem() =
        compare.toCard("compare-1").let { CardItem(it.entityType, it.entityId, it.title, it.subtitle, extra = it.extra) }

    @Test
    fun `只认各自工具发的批次 别的工具冒充类型会被过滤`() {
        val shown = CardRules.forTurn(
            listOf(
                CardBatchItem(0, 1, "biz_show_cards", listOf(deliveryItem(), compareItem())),
                CardBatchItem(1, 2, DeliveryResult.TOOL, listOf(deliveryItem("/food.png"))),
                CardBatchItem(2, 3, PriceCompareResult.TOOL, listOf(compareItem())),
            ),
        )
        assertEquals(listOf(1, 2), shown.map { it.index })
        assertEquals(DeliveryResult.TYPE, shown[0].cards.single().entityType)
        assertEquals(PriceCompareResult.TYPE, shown[1].cards.single().entityType)
    }

    @Test
    fun `卡片 extra 往返一致且保留裁剪图路径与下单话术`() {
        val d = deliveryItem("/food.png")
        assertEquals(food, DeliveryResult.of(d.entityType, d.extra))
        assertTrue(d.extra[DeliveryResult.K_IMAGE] == "/food.png")

        val deal = DeliveryResult(
            kind = DeliveryResult.KIND_DEAL,
            status = "团购已出券",
            merchant = "蜜雪冰城（百联奥特莱斯店）",
            eta = "2026/12/04 23:59 到期",
            itemTitle = "雪王爆款8选1",
            price = "¥5.5",
        )
        val dealCard = deal.toCard("deal-1", "/deal.png")
        assertEquals("已帮你买好", dealCard.title)
        assertEquals(deal, DeliveryResult.of(dealCard.entityType, dealCard.extra))

        val c = compareItem()
        val parsed = PriceCompareResult.of(c.entityType, c.extra)
        assertEquals(compare, parsed)
        assertEquals("帮我在拼多多下单 iPhone 16 128G 黑色", parsed!!.orderRequestText)
    }
}
