package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 右侧历史抽屉：标题栏新对话入口、禁用语义、末行不被挡和浅深色大字体截图。 */
@RunWith(AndroidJUnit4::class)
class HistoryPanelTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun bottomNewChatAndLastRowAtLargeFonts() {
        var dark by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        var canSwitch by mutableStateOf(true)
        var newChats = 0
        var opened: TopicRow? = null
        val rows = (0 until 30).map {
            TopicRow("history-$it", 0, "历史对话第${it + 1}行：周末去哪儿吃早茶", 0L, false, false, false)
        }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    Box(Modifier.fillMaxSize().testTag("history-shot")) {
                        HistoryPanel(rows, canSwitch, { newChats++ }, { opened = it }, { _, _ -> })
                    }
                }
            }
        }
        val button = compose.onNodeWithTag("history-new")
        button.assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(1, newChats); canSwitch = false }
        button.assertIsNotEnabled().performClick()
        compose.runOnIdle { assertEquals(1, newChats); canSwitch = true }
        for (scale in listOf(1f, 1.5f, 2f)) {
            for (night in listOf(false, true)) {
                compose.runOnIdle { fontScale = scale; dark = night }
                compose.onNode(hasScrollAction()).performScrollToIndex(rows.size)
                val last = compose.onNodeWithText(rows.last().title)
                last.assertIsDisplayed()
                compose.waitForIdle()
                val lastBounds = last.fetchSemanticsNode().boundsInRoot
                val buttonBounds = button.fetchSemanticsNode().boundsInRoot
                assertTrue("末行不能被新对话按钮遮住：$lastBounds / $buttonBounds", !lastBounds.overlaps(buttonBounds))
                last.performClick()
                compose.runOnIdle { assertEquals(rows.last(), opened) }
                val image = compose.onNodeWithTag("history-shot").captureToImage().asAndroidBitmap()
                val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "newchatbtn-shots").apply { mkdirs() }
                File(dir, "font-${(scale * 100).toInt()}-${if (night) "dark" else "light"}.png").outputStream().use {
                    image.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
            }
        }
    }
}
