package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.16 右侧历史抽屉「新对话」重做:三种摆法([NewChatLook])浅色深色各截 可点 / 按下 / 不能切换(灰掉) 三张,
 * 存到 App 外部目录 newchat0616/。
 * 顺带核对:读屏是按钮、文案「新对话」,点按区域不小于 44,多选时不在,按下不松手不触发。
 */
@RunWith(AndroidJUnit4::class)
class HistoryNewChatShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private var canSwitch by mutableStateOf(true)
    private var selected by mutableStateOf<Set<String>?>(null)
    private var look by mutableStateOf(NewChatLook.Header)
    private var newChats = 0

    private val rows = listOf(
        TopicRow("c0", 0, "帮我订周六去杭州的高铁票", 0L, pinned = false, running = true, current = true),
        TopicRow("c1", 0, "周末去哪儿吃早茶", 0L, pinned = true, running = false, current = false),
    ) + (2 until 14).map { TopicRow("c$it", 0, "历史对话第${it + 1}行：看看附近的咖啡店", 0L, false, false, false) }

    private fun host() {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(320.dp).height(640.dp).testTag("shot")) {
                    HistoryPanel(rows, canSwitch, { newChats++ }, {}, { _, _ -> }, selected = selected, newChatLook = look)
                }
            }
        }
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "newchat0616").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun threeLooksLightAndDark() {
        host()
        for (l in NewChatLook.entries) {
            for (night in listOf(false, true)) {
                val mode = "${l.name.lowercase()}-${if (night) "dark" else "light"}"
                compose.runOnIdle { look = l; dark = night; canSwitch = true }
                val button = compose.onNodeWithTag("history-new")
                button.assertIsDisplayed().assertIsEnabled().assertHeightIsAtLeast(44.dp)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                save(mode)
                // 按住不松:缩小、压暗;松手在按钮外不算点击
                button.performTouchInput { down(center) }
                save("$mode-pressed")
                button.performTouchInput { cancel() }
                compose.runOnIdle { canSwitch = false }
                button.assertIsNotEnabled()
                save("$mode-disabled")
            }
        }
        compose.runOnIdle { assertEquals(0, newChats) }
    }

    /** 行为不变:读屏读「新对话」、多选时不在、退出多选回来。 */
    @Test fun labelAndMultiSelect() {
        host()
        compose.onNodeWithText("新对话").assertIsDisplayed()
        compose.onNodeWithTag("history-new").assertIsDisplayed()
        compose.runOnIdle { selected = emptySet() }
        compose.onNodeWithTag("history-new").assertDoesNotExist()
        compose.runOnIdle { selected = null }
        compose.onNodeWithTag("history-new").assertIsDisplayed()
    }
}
