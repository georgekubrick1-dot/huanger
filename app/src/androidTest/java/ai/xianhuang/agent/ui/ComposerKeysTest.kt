package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.R
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.ui.theme.HuangerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #32:任务在跑时输入栏右边的停止键和发送键位置固定。以前字一清空发送键就消失,停止键右移到发送原来的位置,
 * 连点两下发送(或脚本补点)第二下就点中了停止。两个键在无障碍树里也要读得到(content-desc「停止」「发送」),
 * 每秒跳的用时不进无障碍树(否则界面一直不空闲,uiautomator dump 失败、读到旧的控件树)。
 */
@RunWith(AndroidJUnit4::class)
class ComposerKeysTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var text by mutableStateOf("")
    private var mode by mutableStateOf(ComposerMode.Busy)
    private var sends = 0
    private var stops = 0

    private fun composer() = compose.setContent {
        HuangerTheme {
            Box(Modifier.fillMaxSize()) {
                Composer(
                    Modifier, text, { text = it }, mode, hasHistory = true,
                    onSend = { sends++; text = "" }, onStop = { stops++ },
                )
            }
        }
    }

    private fun str(id: Int) = compose.activity.getString(id)

    @Test fun sendKeyStaysInPlaceWhileBusy() {
        text = "触摸振动关掉"
        composer()
        val send = compose.onNodeWithTag(COMPOSER_SEND)
        val stop = compose.onNodeWithTag(COMPOSER_STOP)
        send.assertIsDisplayed().assertIsEnabled()
        val sendAt = send.getBoundsInRoot()
        val stopAt = stop.getBoundsInRoot()

        // 发出去、输入框清空:发送键还在原处,只是灰了点不了;停止键不动
        send.performClick()
        compose.waitForIdle()
        assertEquals(1, sends)
        assertEquals("", text)
        send.assertIsDisplayed().assertIsNotEnabled()
        assertEquals(sendAt, send.getBoundsInRoot())
        assertEquals(stopAt, stop.getBoundsInRoot())

        // 再点一下发送的位置(连点第二下):什么也不发生,更不会停掉任务
        send.performClick()
        compose.waitForIdle()
        assertEquals(1, sends)
        assertEquals(0, stops)
    }

    @Test fun keysAreReadableByAccessibility() {
        composer()
        // 合并后的无障碍节点上就是「停止」「发送」,是按钮;停止可点,发送(没字)不可点
        compose.onNodeWithContentDescription(str(R.string.chat_stop))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).assertIsEnabled()
        compose.onNodeWithContentDescription(str(R.string.chat_send))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).assertIsNotEnabled()
        compose.onNodeWithContentDescription(str(R.string.chat_stop)).performClick()
        assertEquals(1, stops)
    }

    @Test fun idleShowsOnlySend() {
        mode = ComposerMode.Idle
        composer()
        compose.onNodeWithTag(COMPOSER_SEND).assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText(str(R.string.chat_stop)).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithTag(COMPOSER_STOP).fetchSemanticsNodes().size)
    }

    /** 每秒跳的用时只画,不进无障碍树。 */
    @Test fun elapsedClockIsNotInTheAccessibilityTree() {
        compose.setContent { HuangerTheme { ElapsedClock(65_000L) } }
        assertEquals(0, compose.onAllNodesWithText("1:05", useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /**
     * 工作进度那一行的转圈:转的时候节点在屏幕上的框不变。以前用图层旋转,外接框每一帧都变,无障碍每秒发
     * 十来次内容变化,任务跑着 uiautomator dump 一直拿不到空闲(联想平板铺量把跑完的任务记成超时)。
     */
    @Test fun spinnerBoundsStayStillWhileSpinning() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            HuangerTheme {
                Spinner(
                    Modifier.size(16.dp).testTag("spin"), spinning = true,
                    track = androidx.compose.ui.graphics.Color.Gray, head = androidx.compose.ui.graphics.Color.Blue,
                )
            }
        }
        val node = compose.onNodeWithTag("spin")
        val first = node.getBoundsInRoot()
        listOf(110L, 230L, 340L).forEach { step ->
            compose.mainClock.advanceTimeBy(step)
            assertEquals(first, node.getBoundsInRoot())
        }
    }
}
