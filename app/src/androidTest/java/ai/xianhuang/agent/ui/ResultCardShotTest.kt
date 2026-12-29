package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.order.DeliveryResult
import ai.xianhuang.agent.core.order.PriceCompareResult
import ai.xianhuang.agent.ui.biz.CardItem
import ai.xianhuang.agent.ui.biz.ChatDealCard
import ai.xianhuang.agent.ui.biz.DeliveryResultCard
import ai.xianhuang.agent.ui.biz.LocalXhCardColors
import ai.xianhuang.agent.ui.biz.PriceCompareCard
import ai.xianhuang.agent.ui.biz.xhCardColors
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 结果卡一族截图测试(绝不打开任何外部 App 下单,全部用合成测试数据与合成占位图):
 * - DeliveryResultCard(外卖 / 电商 / 团购):全字段、缺字段、无图、深色四种;
 * - PriceCompareCard(比价):3 行全字段、2 行缺说明/无按钮、深色、已点选只读态四种;
 * - ChatDealCard(买前团购推荐卡优化后):浅色与深色。
 * 存到外部文件目录 result-card-shots/,由 adb pull 拉回仓库 docs/qa/evidence/0702-result-cards/ 对照 Figma 定稿。
 */
@RunWith(AndroidJUnit4::class)
class ResultCardShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private class Scene(val dark: Boolean, val waitTag: String? = null, val body: @Composable () -> Unit)
    private var scene by mutableStateOf<Scene?>(null)
    private var hosted = false

    private fun capture(name: String, dark: Boolean, waitTag: String? = null, body: @Composable () -> Unit) {
        scene = Scene(dark, waitTag, body)
        if (!hosted) {
            hosted = true
            compose.setContent {
                scene?.let { s ->
                    HuangerTheme(dark = s.dark, reduceMotion = true) {
                        CompositionLocalProvider(LocalXhCardColors provides xhCardColors(HuangerTheme.colors)) {
                            val backdrop = if (s.dark) Color(0xFF1F1F1F) else Color(0xFFF6F2EC)
                            Box(Modifier.width(359.dp).background(backdrop).padding(8.dp).testTag("shot")) {
                                s.body()
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        if (waitTag != null) {
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(waitTag).fetchSemanticsNodes().isNotEmpty() }
        }
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "result-card-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun warmFoodThumb(fileName: String, c1: Int, c2: Int): File {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        return File(ctx.cacheDir, fileName).apply {
            val b = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(b)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, 192f, 192f, c1, c2, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, 192f, 192f, paint)
            outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** 1. 外卖结果卡 DeliveryResultCard:全字段(Figma 5409:15294 原文)、缺字段、无图、深色。 */
    @Test fun deliveryCardVariants() {
        val thumb = warmFoodThumb("food-thumb.png", 0xFFD97925.toInt(), 0xFF6B3A14.toInt())
        val full = DeliveryResult(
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
        capture("delivery-full-light", dark = false, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = false)
        }
        compose.onNodeWithText("已帮你下单").assertExists()
        compose.onNodeWithText("¥36.8").assertExists()

        capture("delivery-full-dark", dark = true, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = true)
        }

        capture("delivery-noimage-light", dark = false) {
            DeliveryResultCard(full, image = null, width = 343.dp, dark = false)
        }

        val partial = DeliveryResult(
            kind = DeliveryResult.KIND_FOOD,
            status = "商家已接单",
            merchant = "霸王茶姬",
            itemTitle = "伯牙绝弦（大杯·少冰·微糖）",
            rider = "骑手陈师傅正赶往商家",
            price = "¥16.9",
        )
        capture("delivery-partial-light", dark = false) {
            DeliveryResultCard(partial, image = null, width = 343.dp, dark = false)
        }
    }

    private fun assertTitleNotTruncated(expectedTitle: String) {
        val title = compose.onNodeWithText(expectedTitle).fetchSemanticsNode()
        val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
        title.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        org.junit.Assert.assertFalse("标题「$expectedTitle」被横向截断或省略", layout.didOverflowWidth || layout.isLineEllipsized(0))
        org.junit.Assert.assertTrue(
            "胶囊没限宽",
            compose.onNodeWithTag("delivery-eta").fetchSemanticsNode().size.width <= with(compose.density) { 108.dp.roundToPx() },
        )
    }

    /** 1b. 长送达时段 + 长有效期 + 282dp 真实聊天气泡宽度:右上角胶囊按 108dp 省略,全部 4 类 5 字标题完整无省略。 */
    @Test fun deliveryCardLongEta() {
        val long = DeliveryResult(
            kind = DeliveryResult.KIND_FOOD,
            status = "商家已接单",
            merchant = "淘宝闪购 · 拾惠客24H超市（光谷软件园店）",
            eta = "预计今天15:43-15:53送达",
            itemTitle = "雪花啤酒 勇闯天涯 500ml",
            itemDetail = "共 1 件",
            price = "¥11.9",
            address = "光谷软件园 C3 栋 6 楼",
        )
        capture("delivery-long-eta-light", dark = false) {
            DeliveryResultCard(long, image = null, width = 343.dp, dark = false)
        }
        assertTitleNotTruncated("已帮你下单")
        capture("delivery-long-eta-dark", dark = true) {
            DeliveryResultCard(long, image = null, width = 343.dp, dark = true)
        }
        assertTitleNotTruncated("已帮你下单")

        // 真实 360dp 屏幕聊天气泡内卡片宽度约 282dp:校验外卖、团购、电商、订座/酒旅 4 类长胶囊场景下 5 字标题 100% 不横向省略
        val thumb = warmFoodThumb("bubble-deal-thumb.png", 0xFFE53935.toInt(), 0xFF8E0000.toInt())
        capture("delivery-bubble-282-food-light", dark = false) {
            DeliveryResultCard(long, image = null, width = 282.dp, dark = false)
        }
        assertTitleNotTruncated("已帮你下单")

        val bubbleDeal = DeliveryResult(
            kind = DeliveryResult.KIND_DEAL,
            status = "购买成功",
            merchant = "蜜雪冰城（百联奥特莱斯店）",
            eta = "2026/12/04 23:59 到期",
            itemTitle = "雪王爆款8选1",
            orderTail = "9088",
            price = "¥5.5",
        )
        capture("deal-bubble-282-light", dark = false, waitTag = "delivery-item-image") {
            DeliveryResultCard(bubbleDeal, image = thumb, width = 282.dp, dark = false)
        }
        assertTitleNotTruncated("已帮你买好")
        capture("deal-bubble-282-dark", dark = true, waitTag = "delivery-item-image") {
            DeliveryResultCard(bubbleDeal, image = thumb, width = 282.dp, dark = true)
        }
        assertTitleNotTruncated("已帮你买好")

        val bubbleShop = DeliveryResult(
            kind = DeliveryResult.KIND_SHOP,
            status = "已发货",
            merchant = "拼多多 · 百亿补贴官方店",
            eta = "预计 11月22日 24:00 前送达",
            itemTitle = "维达抽纸整箱 24 包",
            price = "¥32.9",
        )
        capture("shop-bubble-282-light", dark = false) {
            DeliveryResultCard(bubbleShop, image = null, width = 282.dp, dark = false)
        }
        assertTitleNotTruncated("已帮你付款")

        val bubbleBooking = DeliveryResult(
            kind = DeliveryResult.KIND_TRAVEL,
            status = "预订成功",
            merchant = "携程 · 亚朵酒店（光谷店）",
            eta = "11月20日-11月22日 入住2晚",
            itemTitle = "高级大床房（含双早）",
            price = "¥698",
        )
        capture("travel-bubble-282-light", dark = false) {
            DeliveryResultCard(bubbleBooking, image = null, width = 282.dp, dark = false)
        }
        assertTitleNotTruncated("已帮你订好")
    }

    /** 2. 电商结果卡(复用 DeliveryResultCard 版式,kind=shop):全字段、缺字段、无图、深色。 */
    @Test fun shopOrderCardVariants() {
        val thumb = warmFoodThumb("shop-thumb.png", 0xFF3A414A.toInt(), 0xFF1D2024.toInt())
        val full = DeliveryResult(
            kind = DeliveryResult.KIND_SHOP,
            status = "已付款",
            merchant = "拼多多 · 百亿补贴官方店",
            eta = "预计明天送达",
            itemTitle = "iPhone 16 128G 黑色",
            itemDetail = "黑色 128G × 1",
            orderTail = "9527",
            price = "¥4,799",
            address = "光谷软件园 C3 栋 6 楼",
        )
        capture("shop-full-light", dark = false, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = false)
        }
        capture("shop-full-dark", dark = true, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = true)
        }
        capture("shop-noimage-light", dark = false) {
            DeliveryResultCard(full, image = null, width = 343.dp, dark = false)
        }
        val partial = DeliveryResult(
            kind = DeliveryResult.KIND_SHOP,
            merchant = "京东自营",
            itemTitle = "维达抽纸整箱 24 包",
            price = "¥32.9",
        )
        capture("shop-partial-light", dark = false) {
            DeliveryResultCard(partial, image = null, width = 343.dp, dark = false)
        }
    }

    /** 3. 到店团购结果卡(kind=deal) + 优化后的买前推荐卡 ChatDealCard。 */
    @Test fun dealCardVariants() {
        val thumb = warmFoodThumb("deal-thumb.png", 0xFFC84B1F.toInt(), 0xFF5A1E0C.toInt())
        val full = DeliveryResult(
            kind = DeliveryResult.KIND_DEAL,
            status = "团购已出券",
            merchant = "美团 · 肥肥虾庄（江汉路店）",
            eta = "购买后 90 天内有效",
            itemTitle = "肥肥招牌双人餐",
            itemDetail = "2 人餐 · 免预约",
            orderTail = "9088",
            price = "¥272",
            address = "江汉路步行街 118 号",
        )
        capture("deal-full-light", dark = false, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = false)
        }
        compose.onNodeWithText("已帮你买好").assertExists()
        capture("deal-full-dark", dark = true, waitTag = "delivery-item-image") {
            DeliveryResultCard(full, image = thumb, width = 343.dp, dark = true)
        }
        capture("deal-noimage-light", dark = false) {
            DeliveryResultCard(full, image = null, width = 343.dp, dark = false)
        }
        val partial = DeliveryResult(
            kind = DeliveryResult.KIND_DEAL,
            status = "已取号",
            merchant = "大众点评 · 海底捞（街道口店）",
            itemTitle = "小桌 A36 号（前面还有 4 桌）",
        )
        capture("deal-partial-light", dark = false) {
            DeliveryResultCard(partial, image = null, width = 343.dp, dark = false)
        }
        compose.onNodeWithText("已帮你订好").assertExists()

        val preBuy = CardItem(
            entityType = "deal",
            entityId = "d1",
            title = "肥肥招牌双人餐",
            extra = mapOf("price" to "272", "originalPrice" to "319", "validity" to "购买后 90 天内有效"),
        )
        capture("chat-deal-prebuy-light", dark = false) {
            ChatDealCard(preBuy, onClick = {}, width = 311.dp)
        }
        capture("chat-deal-prebuy-dark", dark = true) {
            ChatDealCard(preBuy, onClick = {}, width = 311.dp)
        }
    }

    /** 4. 比价结果卡 PriceCompareCard:Figma 3 行全字段浅色/深色、2 行无按钮(禁购/仅比价)、已选按钮只读态。 */
    @Test fun priceCompareCardVariants() {
        val figmaFull = PriceCompareResult(
            product = "iPhone 16 128G 黑色",
            rows = listOf(
                PriceCompareResult.Row("拼多多", "¥4,799", "百亿补贴"),
                PriceCompareResult.Row("京东", "¥4,999", "次日达"),
                PriceCompareResult.Row("淘宝", "¥5,099", "需领店铺券"),
            ),
            conclusion = "对比出来拼多多价格更优惠，需要我帮您下单吗？",
            showActions = true,
        )
        capture("compare-full-light", dark = false) {
            PriceCompareCard(figmaFull, width = 343.dp, dark = false, onThink = {}, onOrder = {})
        }
        compose.onNodeWithText("拼多多").assertExists()
        compose.onNodeWithText("帮我下单").assertExists()

        capture("compare-full-dark", dark = true) {
            PriceCompareCard(figmaFull, width = 343.dp, dark = true, onThink = {}, onOrder = {})
        }

        val partialNoActions = PriceCompareResult(
            product = "维达抽纸 24 包",
            rows = listOf(
                PriceCompareResult.Row("拼多多", "¥29.9"),
                PriceCompareResult.Row("淘宝", "¥33.9", "官方旗舰"),
            ),
            conclusion = "已将拼多多最低价款加入收藏（本次不下单）。",
            showActions = false,
        )
        capture("compare-partial-noactions-light", dark = false) {
            PriceCompareCard(partialNoActions, width = 343.dp, dark = false)
        }

        capture("compare-picked-readonly-light", dark = false) {
            PriceCompareCard(figmaFull, width = 343.dp, dark = false, picked = 1, onThink = {}, onOrder = {})
        }
    }
}
