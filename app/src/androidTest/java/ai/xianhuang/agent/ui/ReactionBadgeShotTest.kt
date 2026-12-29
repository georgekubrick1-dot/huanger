package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.chat.ReactionBook
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 晃儿给用户的话点的表情角标(0.7.2.12)的界面自测:按对话页的摆法画几条用户气泡,有表情的左下角叠角标,还没挑出来的不画;
 * 截图到外部文件目录 reaction-shots/(adb pull 出来人工看)。
 */
@RunWith(AndroidJUnit4::class)
class ReactionBadgeShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "reaction-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val lines = listOf(
        "帮我点一份麦当劳外卖",
        "订明天早上去上海的机票，靠窗",
        "谢谢晃儿",
        "这句话很长很长，用来看看折成好几行以后角标还是只压在气泡左下角的外沿，不会盖住任何一个字",
        "好的",
        "这句还没挑出表情",
    )
    private val picked = mapOf(
        lines[0] to "😋", lines[1] to "✈️", lines[2] to "🙏", lines[3] to "🫡", lines[4] to "👌",
    ).mapKeys { ReactionBook.key(it.key) }

    private fun show(dark: Boolean) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                CompositionLocalProvider(LocalReactions provides picked) {
                    Column(Modifier.width(400.dp).testTag("shot").padding(16.dp)) {
                        lines.forEach { UserBubble(it, null) }
                    }
                }
            }
        }
    }

    @Test fun badgesOnlyWhereAReactionWasPicked() {
        show(dark = false)
        // 五条有表情,最后一条还没挑出来:不画
        assertEquals(5, compose.onAllNodesWithTag("user-bubble-reaction").fetchSemanticsNodes().size)
        save("reaction-light")
    }

    @Test fun darkTheme() {
        show(dark = true)
        assertEquals(5, compose.onAllNodesWithTag("user-bubble-reaction").fetchSemanticsNodes().size)
        save("reaction-dark")
    }
}
