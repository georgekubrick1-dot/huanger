package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.core.cap.web.AttachedPage
import ai.xianhuang.agent.ui.biz.CardBatchItem
import ai.xianhuang.agent.ui.biz.CardItem
import ai.xianhuang.agent.ui.biz.TurnCardBatch
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.0.0 信息流正文调大([ChatText.Feed] 15/23)后的样子:360dp 宽、浅深色各一组,
 * 短对话、长回复、Markdown(列表、代码块、表格、链接、网页卡与业务卡)、决策卡。
 * 截图存外部文件目录 chat-font-shots/(adb pull 出来人工看);同时断言气泡没超过 [QueryBubble.maxWidth]、
 * 内容没被横向挤出这一行。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class ChatFontShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val screen = 360.dp
    private val row = screen - 32.dp

    private fun shoot(name: String, dark: Boolean, body: @Composable () -> Unit) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                val page = if (dark) Color(0xFF121212) else Color(0xFFFAF6F0)
                Column(Modifier.width(screen).background(page).testTag("shot")) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) { body() }
                }
            }
        }
        compose.waitForIdle()
        Thread.sleep(800)
        compose.waitForIdle()
        checkWidths()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "chat-font-shots").apply { mkdirs() }
        File(dir, "$name-${if (dark) "dark" else "light"}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 气泡宽不超过这一行的最宽;回答的字在左右 16 内边距里,不超过最宽减 32。 */
    private fun checkWidths() {
        val max = QueryBubble.maxWidth(row)
        fun each(tag: String, f: (Float) -> Unit) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().indices.forEach { i ->
            val b = compose.onAllNodesWithTag(tag, useUnmergedTree = true)[i].getBoundsInRoot()
            f((b.right - b.left).value)
        }
        each("user-bubble") { assertTrue("用户气泡 $it 超过 $max", it <= max.value + 1f) }
        // 带业务卡片的那种气泡按定稿占这一行的 [QueryBubble.CardsWidth]、内边距 10,字宽上限跟着放宽
        val answerMax = maxOf((max - 32.dp).value, row.value * QueryBubble.CardsWidth - 20f)
        each("selectable-answer") { assertTrue("回答 $it 超过 $answerMax", it <= answerMax + 1f) }
    }

    private fun short(dark: Boolean) = shoot("short", dark) {
        UserBubble("今天中午吃什么？", null)
        FinishedReply("给你挑了「蔡林记热干面」，到手 ¥28，大约 30 分钟送到。要我下单吗？", "a1")
        UserBubble("好的，下单吧", null)
        FinishedReply("收到，马上办。", "a2")
    }

    private fun long(dark: Boolean) = shoot("long", dark) {
        UserBubble(
            QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "骑手正在路上，大约 5 分钟送达"),
                "Feedback follow-up of 黄焖鸡米饭(中城时代店) order in 淘宝闪购，先打开订单看状态，只看不办，不下单、不付款、不取消。"),
            null,
        )
        FinishedReply(
            "看了你在淘宝闪购的订单：黄焖鸡米饭(中城时代店)的骑手正在路上，离你 196 米，大约 5 分钟送达，预计 16:20–16:27 到。" +
                "这单是你 15:41 下的，实付 ¥23.5，备注写了「少辣、不要香菜」，商家已经出餐。\n\n" +
                "我只看了订单，没有改动任何东西：没有催单、没有联系骑手，也没有取消。送到后记得去前台外卖架取，" +
                "如果 16:35 还没到，可以告诉我，我再帮你看一眼配送进度，必要时联系商家。https://h5.m.taobao.com/awp/base/order.htm?orderId=4021873316",
            "a3",
        )
    }

    private val markdown = """
        |## 两家对比
        |
        |- **瑞幸** 生椰拿铁 ¥9.9，约 20 分钟
        |- **库迪** 生椰拿铁 ¥8.8，约 35 分钟
        |  1. 满 20 减 3
        |  2. 新人券 ¥5
        |
        || 店铺 | 价格 | 送达 | 距离 |
        ||---|---|---|---|
        || 瑞幸咖啡(中城时代店) | ¥9.9 | 20 分钟 | 0.8km |
        || 库迪咖啡(庆春路店) | ¥8.8 | 35 分钟 | 2.1km |
        |
        |```
        |adb shell am start -n xianhuang.mobile/ai.xianhuang.agent.MainActivity --es from chat
        |```
        |
        |> 选瑞幸更快，便宜 1.1 元的库迪要多等一刻钟。详情见 [瑞幸点单页](https://lkcoffee.com/menu)。
    """.trimMargin()

    private fun md(dark: Boolean) = shoot("markdown", dark) {
        UserBubble(AttachedPage.compose(AttachedPage.Page("https://lkcoffee.com/menu", "瑞幸咖啡 - 菜单", "生椰拿铁 大杯 ¥9.9"), "这个和库迪比哪个划算？"), null)
        FinishedReply(markdown, "a4")
        val cards = CardBatchItem(0, 0L, "biz_show_cards", listOf(
            CardItem("curation", "c1", "杭州本地人常去的小馆子", "12 家店", null, badge = "精选"),
            CardItem("curation", "c2", "西湖边看雪", "8 家店", null, badge = "精选"),
        ))
        FinishedReply("顺便给你找了两份附近的精选，看看合不合适：[card:0]要不要我帮你把晚饭也订了？", "a5",
            BubbleCards(listOf(cards)) { TurnCardBatch(it, open = {}, send = { true }) })
    }

    private fun decision(dark: Boolean) = shoot("decision", dark) {
        UserBubble("帮我点一杯生椰拿铁，用美团", null)
        FinishedReply("找到了瑞幸(中城时代店)，大杯生椰拿铁 ¥9.9，配送费 ¥0，约 20 分钟送达。", "a6")
        ConfirmDecision("要你同意：在美团付款 ¥9.9", "瑞幸咖啡(中城时代店) · 生椰拿铁 大杯 少冰\n送到：中城时代 A 座 12 楼前台", 1, "点一杯生椰拿铁", {}, {})
        DecisionCard(listOf(DecisionItem(
            kind = "决策 · 点一杯生椰拿铁", question = "门店今天没有燕麦奶了，换成什么？",
            options = listOf("换成全脂牛奶(推荐)", "换成椰奶", "不要了"), onPick = {}, onFree = {},
        )))
    }

    @Test fun shortLight() = short(false)
    @Test fun shortDark() = short(true)
    @Test fun longLight() = long(false)
    @Test fun longDark() = long(true)
    @Test fun markdownLight() = md(false)
    @Test fun markdownDark() = md(true)
    @Test fun decisionLight() = decision(false)
    @Test fun decisionDark() = decision(true)
}
