package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.biz.BizCardBatch
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.ride.RideCardPort
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.imageBoxes
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.visual.Recall
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 订单卡小图(真机 11-20 问题报告第 2 条):框吸附到真实图片、订单详情页商品图优先、规格面板/促销页不用、
 * 读不出图片位置时照框裁但大半空白不出图。用例取美团、拼多多那两次的现象。
 */
class OrderThumbTest {

    private class Port : RideCardPort {
        val imgs = mutableListOf<ByteArray>()
        val batches = mutableListOf<BizCardBatch>()
        override fun runId() = "turn-order-thumb"
        override fun saveMap(png: ByteArray): String { imgs += png; return "/imgs/${imgs.size}.png" }
        override fun publish(batch: BizCardBatch) { batches += batch }
    }

    private fun tools(port: Port): ToolDispatcher =
        toolDispatcher(FakeScreen(), conversationId = "c1", imageOps = JvmTestImageOps,
            runSpec = RunSpec(RunId("r"), "帮我买", "c1"), rideCards = port)

    private suspend fun call(t: ToolDispatcher, json: String) =
        t.execute(Part.ToolCall("x", DeliveryResult.TOOL, json), ActionPass()).content

    private val W = 1080
    private val H = 2400
    private fun px(n: Int, size: Int) = Math.round(n * (size - 1) / 999.0).toInt()

    /** 白底截图,[pics] 每个框里画上有纹理的「图」(不是单色)。 */
    private fun screen(vararg pics: IntArray): ByteArray = JvmTestImageOps.encode(W, H) { x, y ->
        if (pics.any { b -> x in px(b[0], W)..px(b[2], W) && y in px(b[1], H)..px(b[3], H) }) (x * 7 + y * 3) % 200 else 250
    }

    private fun size(img: ByteArray) = JvmTestImageOps.size(img)
    private fun boxSize(b: IntArray) = (px(b[2], W) - px(b[0], W) + 1) to (px(b[3], H) - px(b[1], H) + 1)

    // ---- 美团:团购券订单页,模型的框偏上一截(上面一大片空白、只框到半截饮品) ----

    private val mtThumb = intArrayOf(50, 500, 220, 600)
    private val mtModelBox = "[54,485,215,545]"
    private val mtOrderText = "当前 App:com.sankuai.meituan\n已帮你买好\n券码 1234 5678\n订单编号 9876\n实付 ¥3.33\n港式杨枝甘露"

    @Test
    fun `美团 框偏上 读得出图片位置时吸附到真实小图再裁`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.ctx.shots.remember(Recall(3, 5, "com.sankuai.meituan", screen(mtThumb), mtOrderText, listOf(mtThumb)))
        val r = call(t, """{"kind":"deal","status":"团购已出券","merchant":"美团 · 杨枝甘露","price":"¥3.33","screenshotId":3,"imageBox":$mtModelBox}""")
        assertEquals(JsonPrimitive(true), r["shown"])
        assertEquals(JsonPrimitive(true), r["image"])
        assertEquals(boxSize(mtThumb), size(port.imgs.single()))
        assertFalse(OrderThumb.mostlyBlank(JvmTestImageOps, port.imgs.single()))
    }

    @Test
    fun `美团 框偏上 读不出图片位置时照框裁 大半空白就不出图`() = runBlocking {
        val port = Port()
        val t = tools(port)
        // 这块框:上面 15 格是白的,只有下面 45 格是图(即报告里上空下半那张);框再偏高些,空白就过半
        val high = intArrayOf(54, 440, 215, 545)
        t.ctx.shots.remember(Recall(3, 5, "com.sankuai.meituan", screen(mtThumb), mtOrderText))
        val r = call(t, """{"kind":"deal","status":"团购已出券","merchant":"美团 · 杨枝甘露","price":"¥3.33","screenshotId":3,"imageBox":[${high.joinToString(",")}]}""")
        assertEquals(JsonPrimitive(true), r["shown"])
        assertEquals(JsonPrimitive(false), r["image"])
        assertEquals(JsonPrimitive(OrderThumb.NOTE_BLANK), r["imageNote"])
        assertTrue(port.imgs.isEmpty())
    }

    @Test
    fun `读不出图片位置时 框合适就照框裁`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.ctx.shots.remember(Recall(3, 5, "com.sankuai.meituan", screen(mtThumb), mtOrderText))
        val r = call(t, """{"kind":"deal","status":"团购已出券","merchant":"美团","price":"¥3.33","screenshotId":3,"imageBox":[52,505,218,595]}""")
        assertEquals(JsonPrimitive(true), r["image"])
        assertEquals(boxSize(intArrayOf(52, 505, 218, 595)), size(port.imgs.single()))
    }

    // ---- 拼多多:成功页没有图,模型挑了「已选 10包整箱 ¥8.6」的规格面板 ----

    private val pddMain = intArrayOf(0, 60, 999, 480)
    private val pddSpecPic = intArrayOf(4, 248, 265, 455)
    private val pddItemText = "当前 App:com.xunmeng.pinduoduo\n抽纸 原木 一包\n已售10万+件\n单独购买\n发起拼单"
    private val pddSpecText = "当前 App:com.xunmeng.pinduoduo\n已选：优惠装【10包整箱】\n¥8.6\n最多人选择\n一包 ¥1.45\n确定"
    private val pddDoneText = "当前 App:com.xunmeng.pinduoduo\n支付成功\n查看订单"

    private fun pddShots(t: ToolDispatcher) {
        t.ctx.shots.remember(Recall(2, 3, "com.xunmeng.pinduoduo", screen(pddMain), pddItemText, listOf(pddMain, intArrayOf(40, 900, 120, 940))))
        t.ctx.shots.remember(Recall(4, 7, "com.xunmeng.pinduoduo", screen(pddMain, pddSpecPic), pddSpecText, listOf(pddSpecPic)))
        t.ctx.shots.remember(Recall(6, 12, "com.xunmeng.pinduoduo", screen(), pddDoneText))
    }

    @Test
    fun `拼多多 模型挑了规格面板 改用商品页主图 不提醒`() = runBlocking {
        val port = Port()
        val t = tools(port)
        pddShots(t)
        val r = call(t, """{"kind":"shop","status":"支付成功","merchant":"拼多多","itemTitle":"抽纸 一包","price":"¥1.45","screenshotId":4,"imageBox":[4,248,265,455]}""")
        assertEquals(JsonPrimitive(true), r["shown"])
        assertEquals(JsonPrimitive(true), r["image"])
        assertEquals(boxSize(pddMain), size(port.imgs.single()))
    }

    @Test
    fun `拼多多 有订单详情页时 订单详情页商品图优先`() = runBlocking {
        val port = Port()
        val t = tools(port)
        pddShots(t)
        // 1080x2400 上 200x90 格 ≈ 216x216 px 的方形小图;下面那张是「猜你喜欢」的大图,不取
        val thumb = intArrayOf(30, 300, 230, 390)
        val guess = intArrayOf(0, 700, 495, 980)
        t.ctx.shots.remember(Recall(7, 14, "com.xunmeng.pinduoduo", screen(thumb, guess),
            "当前 App:com.xunmeng.pinduoduo\n待发货\n抽纸 一包\n实付 ¥1.45\n订单编号 2611201234\n猜你喜欢", listOf(thumb, guess)))
        // 模型挑的是商品页主图:仍以订单详情页的商品图为准
        val r = call(t, """{"kind":"shop","status":"待发货","merchant":"拼多多","itemTitle":"抽纸 一包","price":"¥1.45","screenshotId":2,"imageBox":[0,60,999,480]}""")
        assertEquals(JsonPrimitive(true), r["image"])
        assertEquals(boxSize(thumb), size(port.imgs.single()))
    }

    @Test
    fun `拼多多 只留着规格面板时提醒一次换屏 再调用不出图`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.ctx.shots.remember(Recall(4, 7, "com.xunmeng.pinduoduo", screen(pddMain, pddSpecPic), pddSpecText, listOf(pddSpecPic)))
        t.ctx.shots.remember(Recall(6, 12, "com.xunmeng.pinduoduo", screen(), pddDoneText))
        val json = """{"kind":"shop","status":"支付成功","merchant":"拼多多","itemTitle":"抽纸 一包","price":"¥1.45","screenshotId":4,"imageBox":[4,248,265,455]}"""
        val first = call(t, json)
        assertEquals(JsonPrimitive("image_invalid"), first["error"])
        assertTrue((first["message"] as JsonPrimitive).content.contains("spec-selection panel"))
        assertTrue(port.batches.isEmpty())
        val second = call(t, json)
        assertEquals(JsonPrimitive(true), second["shown"])
        assertEquals(JsonPrimitive(false), second["image"])
        assertEquals(JsonPrimitive(OrderThumb.NOTE_PAGE_REJECTED), second["imageNote"])
        assertTrue(port.imgs.isEmpty())
    }

    @Test
    fun `没带框时 认得出订单详情页商品图就直接带图出卡 不再提醒补图`() = runBlocking {
        val port = Port()
        val t = tools(port)
        t.ctx.shots.remember(Recall(3, 5, "com.sankuai.meituan", screen(mtThumb), mtOrderText, listOf(mtThumb)))
        val r = call(t, """{"kind":"deal","status":"团购已出券","merchant":"美团","price":"¥3.33"}""")
        assertEquals(JsonPrimitive(true), r["shown"])
        assertEquals(JsonPrimitive(true), r["image"])
        assertEquals(boxSize(mtThumb), size(port.imgs.single()))
    }

    // ---- 纯函数 ----

    @Test
    fun `页面类型 规格面板先认 确认订单页不算订单详情`() {
        assertEquals(OrderThumb.Page.SPEC, OrderThumb.page(pddSpecText + "\n加入购物车"))
        assertEquals(OrderThumb.Page.ORDER, OrderThumb.page(mtOrderText))
        assertEquals(OrderThumb.Page.OTHER, OrderThumb.page("确认订单\n实付 ¥36.8\n提交订单"))
        assertEquals(OrderThumb.Page.ITEM, OrderThumb.page(pddItemText))
        assertEquals(OrderThumb.Page.PROMO, OrderThumb.page("活动规则\n限时秒杀\n¥0.01"))
    }

    @Test
    fun `吸附 只吸到有实在重叠的图 选交并比最大的`() {
        val imgs = listOf(intArrayOf(50, 500, 220, 600), intArrayOf(240, 500, 410, 600), intArrayOf(0, 0, 999, 120))
        assertArrayEquals(imgs[0], OrderThumb.snap(intArrayOf(54, 485, 215, 545), imgs))
        assertNull(OrderThumb.snap(intArrayOf(600, 800, 900, 900), imgs))
        // 只擦到一个角的不吸
        assertNull(OrderThumb.snap(intArrayOf(200, 590, 400, 700), listOf(imgs[0])))
    }

    @Test
    fun `大半空白 上空下半算 白底居中商品图不算`() {
        val topBlank = JvmTestImageOps.encode(200, 200) { x, y -> if (y < 120) 250 else (x + y) % 200 }
        assertTrue(OrderThumb.mostlyBlank(JvmTestImageOps, topBlank))
        val bottle = JvmTestImageOps.encode(200, 200) { x, y -> if (x in 60..140 && y in 20..180) (x * 3 + y) % 200 else 250 }
        assertFalse(OrderThumb.mostlyBlank(JvmTestImageOps, bottle))
    }

    @Test
    fun `读屏图片边界 取窗口树里的图片控件 去掉按钮和铺满整屏的背景`() {
        val s = ScreenSnapshot("s", "com.sankuai.meituan", listOf(
            UiElement("@e1", "ImageView", "商品图", 0, 0, listOf(50, 500, 220, 600), null, false, false, false),
        ), 1080, 2400, windows = listOf(UiWindowTree(1, "application", 0, null, "com.sankuai.meituan", true, true, listOf(
            UiTreeNode("FrameLayout", listOf(0, 0, 999, 999), children = listOf(
                UiTreeNode("ImageView", listOf(0, 0, 999, 999)),
                UiTreeNode("ImageButton", listOf(10, 10, 80, 60)),
                UiTreeNode("Image", listOf(240, 500, 410, 600)),
                UiTreeNode("ImageView", listOf(50, 500, 220, 600)),
                UiTreeNode("ImageView", listOf(900, 30, 910, 40)),
            )),
        ))))
        val boxes = imageBoxes(s).map { it.toList() }
        assertEquals(listOf(listOf(240, 500, 410, 600), listOf(50, 500, 220, 600)), boxes)
    }
}
