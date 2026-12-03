package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.QuoteMessage
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 对话气泡的宽(照微信,见 [QueryBubble.maxWidth]):按对话页的摆法(两侧各 16 边距)画用户和晃儿的气泡,
 * 量宽度并截图到外部文件目录 bubble-width-shots/(adb pull 出来人工看)。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class BubbleWidthShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val screen = 360.dp
    private val row = screen - 32.dp
    private var body by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var hosted = false

    private fun show(content: @Composable () -> Unit) {
        body = content
        if (hosted) return
        hosted = true
        compose.setContent {
            HuangerTheme(reduceMotion = true) {
                Column(Modifier.width(screen).testTag("shot")) {
                    Column(Modifier.padding(horizontal = 16.dp)) { body?.invoke() }
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "bubble-width-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun widths(tag: String): List<Dp> = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().indices.map { i ->
        compose.onAllNodesWithTag(tag, useUnmergedTree = true)[i].getBoundsInRoot().let { it.right - it.left }
    }

    private val max get() = QueryBubble.maxWidth(row)
    private fun assertFull(w: Dp) = assertEquals("撑到最宽 $max,实际 $w", max.value, w.value, 1f)
    /** 回答的标签在玻璃底的内边距(左右各 16)里面,量到的是字的宽。 */
    private fun assertFullAnswer(w: Dp) = assertEquals("回答撑到最宽 $max(字宽 ${max - 32.dp}),实际 $w", (max - 32.dp).value, w.value, 1f)
    private fun assertShort(w: Dp) = assertTrue("短消息按内容宽,实际 $w", w < max - 80.dp)

    @Test fun shortMessagesFitTheirContent() {
        show {
            UserBubble("好的", null)
            FinishedReply("收到，马上办。", "a1")
            UserBubble(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "骑手正在路上，大约 5 分钟送达"), "谢谢"), null)
        }
        widths("user-bubble").forEach(::assertShort)
        widths("selectable-answer").forEach(::assertShort)
        save("short")
    }

    @Test fun longMessagesStretchToMaxBeforeWrapping() {
        val long = "Feedback follow-up of 黄焖鸡米饭(中城时代店) order in 淘宝闪购，先打开订单看状态，只看不办，不下单、不付款、不取消。"
        show {
            UserBubble(long, null)
            FinishedReply("你的黄焖鸡米饭(中城时代店)骑手正在路上，离你 196 米，大约 5 分钟送达，预计 16:20–16:27 到，记得去前台外卖架取。", "a2")
        }
        widths("user-bubble").forEach(::assertFull)
        widths("selectable-answer").forEach(::assertFullAnswer)
        save("long")
    }

    @Test fun multilineMarkdownAndCardsStretchToMax() {
        val md = "## 两家对比\n\n- **瑞幸** 生椰拿铁 ¥9.9，约 20 分钟\n- **库迪** 生椰拿铁 ¥8.8，约 35 分钟\n\n> 选瑞幸更快，便宜 1.1 元的库迪要多等一刻钟。"
        show {
            UserBubble(QuoteMessage.compose(QuoteMessage.Quote(QuoteMessage.From.Huanger, "选瑞幸更快"), "那就点瑞幸，\n少冰，\n不要吸管"), null)
            FinishedReply(md, "a3")
            UserBubble("短的\n两行", null)
        }
        val users = widths("user-bubble")
        assertShort(users[0]); assertShort(users[1])
        widths("selectable-answer").forEach(::assertFullAnswer)
        save("multiline")
    }
}
