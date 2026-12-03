package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.task.ComparisonScreen
import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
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
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 小窗放大时点小窗外面的对话区就缩回小档(单屏、多屏同一套,见 [PipOutsideTap]):
 * 单屏放大点对话区缩;多屏同时放大点对话区全部缩;点小窗里面不缩;接管中不缩;点到的按钮照常生效;滑动不缩。
 * 浅色、深色各截一张点之前 / 之后的图。
 */
@RunWith(AndroidJUnit4::class)
class PipOutsideTapShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val top = 140f
    private val bottom = 260f
    private var chatClicks = 0

    private fun frame(color: Int): Bitmap = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(color) }

    /** 对话区:一个按钮(点到要照常生效)和一块空白。小窗盖在它上面,和 ChatScreen 里的层级一样。 */
    @Composable
    private fun Chat() {
        // 最上面一条对话(顶栏高度以内,小窗都排在它下面):几块小窗同时放大占满左右两列时也点得到小窗外面
        Box(Modifier.fillMaxWidth().height(48.dp).testTag("chat-top").clickable { chatClicks++ })
        // 放在两列小窗中间那条缝里(左列收起的小窗到 108dp,右边放大的小窗从 168dp 起),点它不会落到小窗上
        Column(Modifier.padding(start = 114.dp, top = 76.dp)) {
            Text("按钮", Modifier.testTag("chat-button").clickable { chatClicks++ }.background(HuangerTheme.colors.accentSoft).padding(12.dp),
                color = HuangerTheme.colors.ink)
            Box(Modifier.width(48.dp).height(200.dp).testTag("chat-blank"))
        }
    }

    private fun host(dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg).testTag("shot")) {
                    Chat()
                    content()
                }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String) {
        compose.waitForIdle()
        val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "multiscreen-shots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun width(tag: String) = compose.onNodeWithTag(tag).getBoundsInRoot().let { it.right - it.left }

    /** 单屏:用 ViewModel 同样的做法记大小档(onExpand / onCollapse 改 PipUi)。 */
    private fun single(dark: Boolean = false, handControl: Boolean = false): () -> PipUi {
        var pip by mutableStateOf(PipUi(visible = true, expanded = true))
        val f = frame(Color.rgb(255, 80, 0))
        host(dark) {
            AgentPip(pip, f, webContent = false, reduceMotion = true, topInset = top, bottomInset = bottom,
                onExpand = { pip = pip.copy(expanded = true) }, onCollapse = { pip = pip.copy(expanded = false, full = false) },
                onAttention = {}, handControl = handControl)
        }
        return { pip }
    }

    @Test fun singleExpandedCollapsesOnChatTapAndChatStillGetsTheTap() {
        val pip = single()
        val big = width("pip-window")
        compose.onNodeWithTag("chat-button").performClick()
        compose.waitForIdle()
        assertTrue(!pip().expanded)
        assertTrue(width("pip-window") < big / 1.5f)
        assertEquals(1, chatClicks)
    }

    @Test fun tapInsidePipDoesNotCollapse() {
        val pip = single()
        compose.onNodeWithTag("pip-window").performClick()
        compose.waitForIdle()
        assertTrue(pip().expanded)
        assertEquals(0, chatClicks)
    }

    @Test fun handControlDoesNotCollapse() {
        val pip = single(handControl = true)
        compose.onNodeWithTag("chat-blank").performClick()
        compose.waitForIdle()
        assertTrue(pip().expanded)
    }

    @Test fun scrollingChatDoesNotCollapse() {
        val pip = single()
        compose.onNodeWithTag("chat-blank").performTouchInput { swipeUp() }
        compose.waitForIdle()
        assertTrue(pip().expanded)
    }

    private fun screens(n: Int, hand: Int? = null) = List(n) { i ->
        ComparisonScreen(listOf("淘宝", "京东", "拼多多")[i], 100 + i, MutableStateFlow(frame(listOf(Color.rgb(255, 80, 0), Color.rgb(225, 37, 27), Color.rgb(230, 0, 18))[i])),
            MutableStateFlow(ComparisonStatus.Running), handControl = MutableStateFlow(hand == i))
    }

    @Test fun multiExpandedAllCollapseOnChatTap() {
        // 两块都放大着(一块放大、一块拉满之外的另一档也放大)
        host { ComparisonPips(screens(3), top, bottom, reduceMotion = true,
            initial = mapOf(100 to PipUi(expanded = true), 102 to PipUi(expanded = true))) }
        val before = listOf(width("comparison-pip-0"), width("comparison-pip-2"))
        compose.onNodeWithTag("chat-top").performClick()
        compose.waitForIdle()
        assertTrue("${width("comparison-pip-0")} < ${before[0]}", width("comparison-pip-0") < before[0] / 1.5f)
        assertTrue(width("comparison-pip-2") < before[1] / 1.5f)
        assertEquals(width("comparison-pip-1").value, width("comparison-pip-0").value, 1f)
        assertEquals(1, chatClicks)
    }

    @Test fun multiTapInsideAndHandControlDoNotCollapse() {
        host { ComparisonPips(screens(2, hand = 1), top, bottom, reduceMotion = true,
            initial = mapOf(101 to PipUi(expanded = true))) }
        val big = width("comparison-pip-1")
        compose.onNodeWithTag("comparison-pip-1").performClick()
        compose.waitForIdle()
        assertEquals(big.value, width("comparison-pip-1").value, 1f)
        // 接管中的那块:点对话区也不缩
        compose.onNodeWithTag("chat-blank").performClick()
        compose.waitForIdle()
        assertEquals(big.value, width("comparison-pip-1").value, 1f)
    }

    @Test fun shotsBeforeAfter() {
        // 一个用例只能 setContent 一次:深浅色和重来放在状态里
        var dark by mutableStateOf(false)
        var round by mutableStateOf(0)
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg).testTag("shot")) {
                    Chat()
                    androidx.compose.runtime.key(round) {
                        ComparisonPips(screens(2), top, bottom, reduceMotion = true, initial = mapOf(100 to PipUi(expanded = true), 101 to PipUi(expanded = true)))
                    }
                }
            }
        }
        for (d in listOf(false, true)) {
            val m = if (d) "dark" else "light"
            compose.runOnIdle { dark = d; round++ }
            compose.waitForIdle()
            save("outside-tap-dual-before-$m")
            val big = width("comparison-pip-0")
            compose.onNodeWithTag("chat-top").performClick()
            save("outside-tap-dual-after-$m")
            assertTrue(width("comparison-pip-0") < big / 1.5f)
        }
    }
}
