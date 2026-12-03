package ai.xianhuang.agent.capsule

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** B3 对照:胶囊放大卡在「等你接手」时的样子,浅色、深色各一张,截到外部文件目录 b3-shots/。不登录、不联网。 */
@RunWith(AndroidJUnit4::class)
class B3TakeoverShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val actions = object : CardActions {
        override fun collapse() {}
        override fun stop(runKey: String) {}
        override fun takeOver(runKey: String) {}
        override fun handControl(runKey: String, on: Boolean) {}
        override fun resume(runKey: String) {}
        override fun answer(runKey: String, text: String) {}
        override fun approve(runKey: String, requestKey: Int) {}
        override fun decline(runKey: String, requestKey: Int) {}
        override fun openHuanger(conversationId: String?) {}
        override fun zoom(on: Boolean) {}
        override fun openInput() {}
        override fun draft(text: String) {}
        override fun send() {}
        override fun freshChat(fresh: Boolean) {}
        override fun loadEarlier() {}
        override fun captureScreen() {}
        override fun dropScreen() {}
    }

    private fun shoot(dark: Boolean, name: String) {
        val r = CardRun(
            CapsuleRun("a", "c-a", TaskState.WaitingTakeover("payment", "请输入支付密码"), goal = "买两支牙膏"),
            CapsuleKind.NeedTakeover, "需要你：付款", System.currentTimeMillis() - 83_000L,
        )
        val card = CardView.Detail(r, CapsuleCards.content(r))
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).background(if (dark) Color(0xFF101010) else Color(0xFFE9E6E1)).testTag("shot")) {
                    CapsuleCard(card, null, false, actions, { if (it == null) null else "1:23" }, height = 520.dp)
                }
            }
        }
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "b3-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun light() { shoot(false, "takeover-light"); assertButtonsWhole() }
    @Test fun dark() { shoot(true, "takeover-dark"); assertButtonsWhole() }

    /** 对话页的接管卡在 360dp 屏宽上(两侧各 16 边距):按钮文案也完整。 */
    @Test fun chatPageAt360() {
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(360.dp).padding(horizontal = 16.dp).testTag("shot")) {
                    ai.xianhuang.agent.ui.AgentTakeoverCard("需要你：付款", "请输入支付密码", ai.xianhuang.agent.ui.TakeoverCardModel.Phase.Waiting)
                }
            }
        }
        assertButtonsWhole()
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "b3-shots").apply { mkdirs() }
        File(dir, "chat-360-light.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** 「我来操作」「已完成，交回」「跳过」都在、一个字没截掉。 */
    private fun assertButtonsWhole() {
        listOf("我来操作", "已完成，交回", "跳过").forEach { label ->
            val node = compose.onNodeWithText(label).fetchSemanticsNode()
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[androidx.compose.ui.semantics.SemanticsActions.GetTextLayoutResult].action?.invoke(results)
            val r = results.first()
            assertFalse("「$label」被截成省略号", r.isLineEllipsized(0) || r.lineCount > 1)
        }
    }
}
