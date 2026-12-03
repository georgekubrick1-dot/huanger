package ai.xianhuang.agent.core.order

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 订单结果卡与比价结果卡数据:工具参数 → 卡片显示行、缺字段隐藏、价格原样、未成功态拦截。
 */
class OrderResultTest {

    private fun parse(vararg kv: Pair<String, String?>) = DeliveryResult.parse(mapOf(*kv)::get)

    @Test
    fun `外卖全字段 与 Figma 设计稿一致 价格原样保留`() {
        val food = parse(
            "kind" to "food",
            "status" to "已帮你下单",
            "merchant" to "老乡鸡",
            "distance" to "1.8 公里",
            "eta" to "约 30 分钟送达",
            "itemTitle" to "农家小炒肉套餐 + 鸡汤",
            "itemDetail" to "共 2 件 · 已用满减券省 8 元",
            "price" to "¥36.8",
            "address" to "光谷软件园 C3 栋 6 楼",
        )
        assertEquals("已帮你下单", food.statusLine)
        assertEquals("老乡鸡 · 距您 1.8 公里", food.subLine)
        assertEquals("约 30 分钟送达", food.badgeTag)
        assertEquals("农家小炒肉套餐 + 鸡汤", food.itemTitle)
        assertEquals("共 2 件 · 已用满减券省 8 元", food.detailLine)
        assertEquals("实付", food.priceLabel)
        assertEquals("¥36.8", food.priceValue)
        assertEquals("送至 光谷软件园 C3 栋 6 楼", food.addressLine)
        assertTrue(food.hasItemBlock(hasImage = false))
        assertTrue(food.hasFooter)
    }

    @Test
    fun `电商与团购 缺字段自动隐藏 尾号只留后四位`() {
        val shop = parse(
            "kind" to "shop",
            "merchant" to "拼多多 · 百亿补贴官方店",
            "eta" to "预计明天送达",
            "itemTitle" to "iPhone 16 128G 黑色",
            "itemDetail" to "黑色 128G × 1",
            "orderTail" to "订单号 2026111800009527",
            "price" to "实付 ¥4,799",
        )
        assertEquals("已帮你付款", shop.statusLine)
        assertEquals("拼多多 · 百亿补贴官方店", shop.subLine)
        assertEquals("预计明天送达", shop.badgeTag)
        assertEquals("黑色 128G × 1 · 尾号 9527", shop.detailLine)
        assertEquals("实付", shop.priceLabel)
        assertEquals("¥4,799", shop.priceValue)
        assertNull(shop.addressLine)

        val deal = parse(
            "kind" to "deal",
            "merchant" to "肥肥虾庄（江汉路店）",
            "eta" to "购买后 90 天内有效",
            "itemTitle" to "肥肥招牌双人餐",
            "orderTail" to "券码 1234 5678 9088",
            "price" to "¥272",
        )
        assertEquals("已帮你买好", deal.statusLine)
        assertEquals("券码尾号 9088", deal.detailLine)
        val back = deal.toCard("d1", "/img/1.png").let { DeliveryResult.of(it.entityType, it.extra) }
        assertEquals(deal, back)
    }

    @Test
    fun `标题按类型用助理口吻 订单页状态放到商品行`() {
        val food = parse(
            "kind" to "food", "status" to "商家已接单", "merchant" to "拾惠客24H超市",
            "itemTitle" to "雪花啤酒", "itemDetail" to "共 1 件", "rider" to "骑手正赶往商家",
        )
        assertEquals("已帮你下单", food.statusLine)
        assertEquals("商家已接单 · 共 1 件 · 骑手正赶往商家", food.detailLine)
        assertTrue(food.detailLine!!.startsWith("商家已接单"))
        assertEquals("已帮你下单", food.toCard("f1").title)
        // 状态原文和标题一样、或已经在 itemDetail / 骑手里出现时不重复
        assertEquals("共 1 件", parse("kind" to "food", "status" to "已帮你下单", "itemDetail" to "共 1 件").detailLine)
        assertEquals("骑手正在赶往商家", parse("kind" to "food", "status" to "骑手正在赶往商家", "rider" to "骑手正在赶往商家").detailLine)

        assertEquals("已帮你付款", parse("kind" to "shop", "status" to "已发货").statusLine)
        assertEquals("已发货", parse("kind" to "shop", "status" to "已发货").detailLine)
        assertEquals("已帮你买好", parse("kind" to "deal", "status" to "团购已出券").statusLine)
        assertEquals("已帮你订好", parse("kind" to "deal", "status" to "订座成功").statusLine)
        assertEquals("已帮你订好", parse("kind" to "deal", "status" to "已取号").statusLine)
        assertEquals("已帮你订好", parse("kind" to "travel", "status" to "已出票").statusLine)
        // 未成功态拦截仍按状态原文
        assertEquals("order_not_completed", DeliveryResult.unfinishedReason("商家已接单 · 待付款"))
    }

    @Test
    fun `只在成功态出卡 待付款 确认页 购物车 已取消全部拦截`() {
        for (bad in listOf("待付款", "等待买家付款", "等待支付", "确认订单", "提交订单", "购物车", "收银台", "已取消", "交易关闭")) {
            assertEquals("应拦截: $bad", "order_not_completed", DeliveryResult.unfinishedReason(bad))
        }
        for (good in listOf(null, "已帮你下单", "商家已接单", "骑手正在赶往商家", "已付款", "待发货", "团购已出券", "预订成功", "已出票")) {
            assertNull("应放行: $good", DeliveryResult.unfinishedReason(good))
        }
    }

    @Test
    fun `裁剪框校验 合法返回 四角越界夹紧 太小拒绝`() {
        assertArrayEquals(intArrayOf(40, 220, 260, 440), OrderImageBox.normalized(listOf(40, 220, 260, 440), 1080, 2400))
        assertNull(OrderImageBox.normalized(listOf(100, 100, 110, 110), 1080, 2400))
        assertNull(OrderImageBox.normalized(listOf(500, 500, 300, 300), 1080, 2400))
    }

    @Test
    fun `比价结果卡 序列化往返与下单话术`() {
        val cmp = PriceCompareResult(
            product = "iPhone 16 128G 黑色",
            rows = listOf(
                PriceCompareResult.Row("拼多多", "¥4,799", "百亿补贴"),
                PriceCompareResult.Row("京东", "¥4,999", "次日达"),
                PriceCompareResult.Row("淘宝", "¥5,099", "需领店铺券"),
            ),
            conclusion = "对比出来拼多多价格更优惠，需要我帮您下单吗？",
            showActions = true,
        )
        assertEquals("iPhone 16 128G 黑色 · 3 个平台", cmp.subLine)
        assertEquals("帮我在拼多多下单 iPhone 16 128G 黑色", cmp.orderRequestText)
        val card = cmp.toCard("c1")
        val decoded = PriceCompareResult.of(card.entityType, card.extra)
        assertNotNull(decoded)
        assertEquals(cmp, decoded)
    }
}
