package ai.xianhuang.agent.core.ride

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 打车结果卡数据:工具参数 → 卡片上每一行显示什么。
 * 平台名、价格都是测试数据里的原文,代码本身不认哪个打车 App(滴滴、高德只是举例数据)。
 */
class RideResultTest {

    private fun parse(vararg kv: Pair<String, String?>) = RideResult.parse(mapOf(*kv)::get)

    /** 滴滴一套:字段齐全(和 Figma 设计稿同一组字)。 */
    private val didi = parse(
        "status" to "司机已接单", "platform" to "滴滴出行", "eta" to "4分钟", "distance" to "1.2公里",
        "plate" to "鄂A·F7Q29", "pickup" to "三五酒店（奥特莱斯店）", "dropoff" to "新苗幼儿园",
        "price" to "约10.7元", "phoneTail" to "8109",
    )

    @Test
    fun `字段齐全 每一行都按原文显示`() {
        assertEquals("司机已接单", didi.statusLine)
        assertEquals("滴滴出行 · 距您 1.2公里", didi.subLine)
        assertEquals("4分钟到", didi.etaTag)
        assertEquals("鄂A·F7Q29", didi.plate)
        assertEquals("三五酒店（奥特莱斯店）", didi.pickup)
        assertEquals("新苗幼儿园", didi.dropoff)
        assertEquals("预估", didi.priceLabel)
        assertEquals("约10.7元", didi.price)
        assertEquals("乘车人手机尾号8109", didi.phoneLine)
        assertTrue(didi.hasStops)
    }

    @Test
    fun `高德一套 没尾号 一口价 平台原样显示 不补预估`() {
        val amap = parse(
            "status" to "司机正在赶来", "platform" to "高德打车", "eta" to "约3分钟到达", "distance" to "800米",
            "plate" to "鄂A·D12345", "pickup" to "光谷广场", "dropoff" to "武汉站", "price" to "一口价 23元", "phoneTail" to "",
        )
        assertEquals("司机正在赶来", amap.statusLine)
        assertEquals("高德打车 · 距您 800米", amap.subLine)
        assertEquals("约3分钟到达", amap.etaTag)
        assertNull("原文已带一口价,不再补「预估」", amap.priceLabel)
        assertEquals("一口价 23元", amap.price)
        assertNull(amap.phoneTail)
        assertEquals("上车后请报您的手机尾号", amap.phoneLine)
    }

    @Test
    fun `距离和几分钟到都空 不显示胶囊 只剩平台`() {
        val r = parse("platform" to "某某出行", "eta" to "  ", "distance" to null, "plate" to "京B·12345")
        assertNull(r.etaTag)
        assertNull(r.distance)
        assertEquals("某某出行", r.subLine)
        assertEquals("司机已接单", r.statusLine)
    }

    @Test
    fun `全部为空 卡片照样能出 尾号行不隐藏`() {
        val r = parse()
        assertEquals(RideResult.DEFAULT_STATUS, r.statusLine)
        assertNull(r.subLine); assertNull(r.etaTag); assertNull(r.priceLabel); assertNull(r.plate)
        assertFalse(r.hasStops)
        assertEquals(RideResult.PHONE_FALLBACK, r.phoneLine)
    }

    @Test
    fun `尾号各种写法`() {
        assertEquals("8109", parse("phoneTail" to "尾号8109").phoneTail)
        assertEquals("8109", parse("phoneTail" to " 8109 ").phoneTail)
        assertEquals("8109", parse("phoneTail" to "138****8109").phoneTail)
        assertNull("不足 4 位当没读到", parse("phoneTail" to "810").phoneTail)
        assertNull(parse("phoneTail" to "未知").phoneTail)
    }

    @Test
    fun `距离原文已带距字 不重复加`() {
        assertEquals("距您1公里", parse("distance" to "距您1公里").subLine)
    }

    @Test
    fun `卡片存进批次再读回来 字段不丢 没地图就没有地图路径`() {
        val card = didi.toCard("r1", null)
        assertEquals(RideResult.TYPE, card.entityType)
        assertFalse(card.extra.containsKey(RideResult.K_MAP))
        assertEquals(didi, RideResult.of(card.entityType, card.extra))
        val withMap = didi.toCard("r1", "/x/map.png")
        assertEquals("/x/map.png", withMap.extra[RideResult.K_MAP])
        assertNull("别的类型不当打车卡", RideResult.of("shop", card.extra))
    }

    @Test
    fun `地图框 0到999网格 合法框原样用`() {
        assertArrayEquals(intArrayOf(0, 120, 999, 520), RideMapBox.normalized(listOf(0, 120, 999, 520), 1080, 2400))
    }

    @Test
    fun `地图框 越界夹回 太小或反了或格式不对都不出地图`() {
        assertArrayEquals(intArrayOf(0, 0, 999, 999), RideMapBox.normalized(listOf(-50, -50, 5000, 5000), 1080, 2400))
        // 宽 50/1000*1080=54 像素,不到 80
        assertNull(RideMapBox.normalized(listOf(0, 0, 50, 500), 1080, 2400))
        assertNull(RideMapBox.normalized(listOf(500, 500, 100, 100), 1080, 2400))
        assertNull(RideMapBox.normalized(listOf(0, 0, 100), 1080, 2400))
        assertNull(RideMapBox.normalized(null, 1080, 2400))
        assertNull(RideMapBox.normalized(listOf(0, 0, 500, 500), 0, 0))
    }

    // 车牌显示按设计稿统一成「鄂A·F7Q29」;只改显示,原始数据不动
    @Test
    fun plateDisplayAddsDotLikeDesign() {
        val p = RideResult::displayPlate
        // 普通车牌、新能源 8 位车牌
        assertEquals("鄂A·F7Q29", p("鄂AF7Q29"))
        assertEquals("粤B·D12345", p("粤BD12345"))
        // 原文已经带点、带别的点、带空格的:统一成一个「·」,不重复加
        assertEquals("鄂A·F7Q29", p("鄂A·F7Q29"))
        assertEquals("鄂A·F7Q29", p("鄂A•F7Q29"))
        assertEquals("鄂A·F7Q29", p("鄂A.F7Q29"))
        assertEquals("鄂A·F7Q29", p("鄂A F7Q29"))
        assertEquals("鄂A·F7Q29", p(" 鄂A · F7Q29 "))
        assertEquals("粤B·D12345", p("粤B D12345"))
        // 打码的:字母后照样加一个点,星号原样
        assertEquals("鄂A·**Q29", p("鄂A**Q29"))
        assertEquals("鄂A·**Q29", p("鄂A·**Q29"))
        // 小写字母统一成大写,带挂/学尾字的也认
        assertEquals("沪C·12345", p("沪c12345"))
        assertEquals("苏E·1234学", p("苏E1234学"))
        // 认不出的:原样显示,不加点
        assertEquals("ABC-1234", p("ABC-1234"))
        assertEquals("尾号Q29", p("尾号Q29"))
        assertEquals("F7Q29", p("F7Q29"))
        assertEquals("鄂AF7", p("鄂AF7"))
        assertEquals("", p(""))
        assertEquals("  ", p("  "))
        // 卡片数据:原始车牌不改,只有显示用的 plateLine 加点;没有车牌就不显示
        val r = RideResult(plate = "鄂AF7Q29")
        assertEquals("鄂AF7Q29", r.plate)
        assertEquals("鄂A·F7Q29", r.plateLine)
        r.toCard("c", null).let { c -> assertEquals("鄂AF7Q29", RideResult.of(c.entityType, c.extra)?.plate) }
        assertNull(RideResult().plateLine)
    }
}
