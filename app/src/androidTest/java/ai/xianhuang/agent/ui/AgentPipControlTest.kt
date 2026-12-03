package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 拉满时左上角:状态(谁在操作,只显示)和动作(接管 / 交回)分开,点动作交出的是此刻的那一个。 */
@RunWith(AndroidJUnit4::class)
class AgentPipControlTest {
    @get:Rule val compose = createComposeRule()

    private lateinit var uiContext: Context

    private fun text(id: Int) = uiContext.getString(id)

    @Test fun maximizedShowsOperatorAndOneAction() {
        val frame = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        var control by mutableStateOf(PipControl.Huanger)
        val clicked = mutableListOf<PipControl.Action>()
        compose.setContent {
            uiContext = LocalContext.current
            AgentPip(PipUi(visible = true, expanded = true, full = true), frame, webContent = false, reduceMotion = true,
                topInset = 0f, bottomInset = 120f, onExpand = {}, onCollapse = {}, onAttention = {},
                control = control, onControl = { clicked += it })
        }
        compose.onNodeWithTag("pip-operator", useUnmergedTree = true).assert(hasAnyDescendant(hasText(text(R.string.pip_operator_huanger)))).assertHasNoClickAction()
        compose.onNodeWithTag("pip-hand-control").assertTextContains(text(R.string.pip_hand_control)).performClick()

        compose.runOnIdle { control = PipControl(PipControl.Operator.You, PipControl.Action.HandBackTakeover) }
        compose.onNodeWithTag("pip-operator", useUnmergedTree = true).assert(hasAnyDescendant(hasText(text(R.string.pip_operator_you))))
        compose.onNodeWithTag("pip-hand-control").assertTextContains(text(R.string.pip_hand_back)).performClick()

        compose.runOnIdle { assertEquals(listOf(PipControl.Action.TakeOver, PipControl.Action.HandBackTakeover), clicked) }
        frame.recycle()
    }

    /** 拉满时「放大到前台」:图标旁有字「全屏」,无障碍读的就是这个字,点了说清楚是拉到主屏(0.7.2.7)。 */
    @Test fun grabButtonShowsFullScreenLabel() {
        val frame = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
        var grabbed = 0
        compose.setContent {
            uiContext = LocalContext.current
            AgentPip(PipUi(visible = true, expanded = true, full = true), frame, webContent = false, reduceMotion = true,
                topInset = 0f, bottomInset = 120f, onExpand = {}, onCollapse = {}, onAttention = {},
                onGrab = { grabbed++ })
        }
        compose.onNodeWithTag("pip-take-over")
            .assertTextContains(text(R.string.pip_take_over_label))
            .assert(androidx.compose.ui.test.SemanticsMatcher("click label is the grab action") {
                it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == text(R.string.pip_take_over)
            })
            .performClick()
        compose.runOnIdle { assertEquals(1, grabbed) }
        frame.recycle()
    }

    /** vivo Y37:放大的小画面(接管开始时自动放大)的压暗层不盖输入栏,点发送不会先被它吃掉。 */
    @Test fun expandedScrimStopsAboveTheComposer() {
        compose.setContent {
            uiContext = LocalContext.current
            Box(Modifier.fillMaxSize()) {
                AgentPip(PipUi(visible = true, expanded = true), null, webContent = false, reduceMotion = true,
                    topInset = 0f, bottomInset = 300f, onExpand = {}, onCollapse = {}, onAttention = {})
            }
        }
        val root = compose.onRoot().getBoundsInRoot()
        val scrim = compose.onNodeWithTag(PIP_SCRIM).getBoundsInRoot()
        val density = uiContext.resources.displayMetrics.density
        assertEquals((root.bottom.value * density - 300f) / density, scrim.bottom.value, 1f)
    }
}
