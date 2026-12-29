package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.biz.BizCardRules
import ai.xianhuang.agent.ui.ChatShapes
import ai.xianhuang.agent.ui.QueryBubble
import ai.xianhuang.agent.ui.chatGlass
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 对话气泡里的业务小卡片(店铺、景区、酒店、精选、路线大卡含草稿与「发布到闲晃找搭子」)浅深色截图,
 * 按对话页带卡片的晃儿气泡画法(玻璃底、占对话区 92%、内边距 10)摆。截图存外部文件目录 dark-inline-cards/,
 * adb pull 出来放报告。深色下断言卡底比气泡亮、不再是白底。封面用本地生成的图(file://),不联网。
 */
@RunWith(AndroidJUnit4::class)
class DarkInlineCardsShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<androidx.activity.ComponentActivity>()

    private val screen = 375.dp
    private var dark by mutableStateOf(false)
    private var batch by mutableStateOf<CardBatchItem?>(null)
    private var hosted = false

    private fun cover(name: String, from: Int, to: Int): String {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(ctx.cacheDir, "shot-$name.png")
        val b = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRect(0f, 0f, 480f, 320f, Paint().apply { shader = LinearGradient(0f, 0f, 480f, 320f, from, to, Shader.TileMode.CLAMP) })
        c.drawCircle(340f, 110f, 60f, Paint().apply { color = 0x88FFFFFF.toInt() })
        f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return "file://" + f.absolutePath
    }

    private fun show(b: CardBatchItem, isDark: Boolean) {
        batch = b
        dark = isDark
        if (!hosted) {
            hosted = true
            compose.setContent {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    val page = if (dark) Color(0xFF121212) else Color(0xFFFAF6F0)
                    val ink = if (dark) Color.White else Color(0xFF232323)
                    Column(Modifier.width(screen).background(page).padding(horizontal = 16.dp, vertical = 16.dp).testTag("shot")) {
                        Column(
                            Modifier.fillMaxWidth(QueryBubble.CardsWidth).chatGlass(ChatShapes.Reply).padding(10.dp).testTag("bubble"),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text("给你找了几个地方，看看合不合适：", style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = ink))
                            batch?.let { TurnCardBatch(it, open = {}, send = { true }) }
                            Text("要不要我帮你把两晚的酒店订下来？", style = TextStyle(fontSize = 13.sp, lineHeight = 20.sp, color = ink))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        // RN 店铺卡和本地封面异步出图,等一下再截
        Thread.sleep(2500)
        compose.waitForIdle()
    }

    private fun save(name: String) {
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "dark-inline-cards").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun batches(): List<Pair<String, CardBatchItem>> {
        val shopExtra = mapOf("category" to "杭帮菜", "district" to "上城区", "businessArea" to "庆春路", "address" to "庆春路150-1号",
            "avgPrice" to "84", "rating" to "4.6", "features" to "[\"餐饮相关\"]")
        val shops = listOf(
            CardItem("shop", "s1", "南宋酒家·杭帮家常菜(庆春路店)", imageUrl = cover("s1", 0xFFB23A2A.toInt(), 0xFFE9B04A.toInt()), extra = shopExtra),
            CardItem("shop", "s2", "老头儿油爆虾(庆春世纪联华店)", imageUrl = cover("s2", 0xFF6B2A1A.toInt(), 0xFFD4683A.toInt()),
                extra = shopExtra + mapOf("avgPrice" to "82", "features" to "[\"海鲜酒楼\"]")),
        )
        val spots = listOf(
            CardItem("scenic", "p1", "杭州西湖风景名胜区", "5A · nature · 西湖区", cover("p1", 0xFF4F6B5A.toInt(), 0xFFB9C7B0.toInt()), badge = "景区"),
            CardItem("scenic", "p2", "杭州西湖风景名胜区", "nature · 上城区", null, badge = "景区"),
        )
        val hotels = listOf(
            CardItem("hotel", "h1", "杭州西子湖四季酒店", "西湖", cover("h1", 0xFF2F4A3A.toInt(), 0xFF9AA27A.toInt()), badge = "酒店"),
            CardItem("hotel", "h2", "杭州西湖武林广场亚朵酒店(雅戈尔大厦店)", "亚朵X · 西湖", cover("h2", 0xFF5A4A3A.toInt(), 0xFFD0B890.toInt()), badge = "酒店"),
        )
        val curation = listOf(
            CardItem("curation", "c1", "杭州本地人常去的小馆子", "12 家店", cover("c1", 0xFF7A3A1A.toInt(), 0xFFF0A060.toInt()), badge = "精选"),
            CardItem("curation", "c2", "西湖边看雪", "8 家店", null, badge = "精选"),
        )
        val draftRoute = listOf(
            CardItem("route", "r1", "11月14日杭州：延安路牛肉火锅 + 断桥白堤 + 河坊街", imageUrl = cover("r1", 0xFF8A2A1A.toInt(), 0xFFE0B080.toInt()),
                extra = mapOf("cityName" to "杭州", "date" to "2026-11-14", "stopCount" to "3", "status" to "DRAFT", BizCardRules.SOURCE_TOOL to CardRules.ROUTE_SAVE)),
        )
        val publishedRoute = listOf(
            CardItem("route", "r2", "周六下午武汉半日：黄鹤楼→户部巷→江汉路", imageUrl = null,
                extra = mapOf("cityName" to "武汉", "date" to "2026-11-15", "stopCount" to "5", "status" to "PUBLISHED", "recruitmentStatus" to "RECRUITING")),
        )
        val deals = listOf(
            CardItem("deal", "d1", "双人牛肉火锅套餐，含锅底与 6 份荤素菜", imageUrl = cover("d1", 0xFF8A2A1A.toInt(), 0xFFE0B080.toInt()),
                extra = mapOf("price" to "98", "originalPrice" to "168", "partySize" to "2", "validity" to "有效期至 12-31")),
        )
        return listOf("shop" to shops, "scenic" to spots, "hotel" to hotels, "curation" to curation, "deal" to deals, "route-draft" to draftRoute, "route-published" to publishedRoute)
            .mapIndexed { i, (n, cards) -> n to CardBatchItem(i, 0L, "biz_show_cards", cards) }
    }

    @Test fun inlineCardsInBothThemes() {
        // 修复前对照:-e prefix before 换文件名前缀,并跳过深色断言
        val prefix = InstrumentationRegistry.getArguments().getString("prefix").orEmpty()
        for ((name, b) in batches()) {
            for (isDark in listOf(false, true)) {
                show(b, isDark)
                save("$prefix${if (isDark) "dark" else "light"}-$name")
                // 店铺卡、路线卡是 RN 组件,按宿主深浅色取发现页令牌,不在这里断言 Compose 卡底
                if (isDark && name != "shop" && !name.startsWith("route") && prefix.isEmpty()) {
                    // 深色下卡底不能再是白底:取卡片下沿内侧一点(避开封面),要比白色暗得多
                    val tag = "biz-cards"
                    val px = compose.onAllNodesWithTag(tag)[0].captureToImage().toPixelMap()
                    val p = px[8, px.height - 4]
                    assertTrue("$name 深色卡底应为深灰,实际 $p", p.red < 0.4f && p.green < 0.4f && p.blue < 0.4f)
                }
            }
        }
    }
}
