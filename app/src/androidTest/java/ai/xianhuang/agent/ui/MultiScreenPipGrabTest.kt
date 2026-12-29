package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.task.ComparisonScreen
import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** B4:多屏比价时京东那块屏黑屏(登录页禁止截屏):那块小窗有说明和「拉到主屏」,点了只拉那一块;已经拉了一块时别的黑屏不再给按钮。 */
@RunWith(AndroidJUnit4::class)
class MultiScreenPipGrabTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun black(): Bitmap = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.BLACK) }
    private fun white(): Bitmap = Bitmap.createBitmap(360, 780, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.WHITE) }

    @Test fun blackScreenShowsNoteAndGrabOnlyThatOne() {
        val main = MutableStateFlow(false)
        val grabbed = mutableListOf<Int>()
        val screens = listOf(
            ComparisonScreen("淘宝", 100, MutableStateFlow(white()), MutableStateFlow(ComparisonStatus.Running)),
            ComparisonScreen("京东", 101, MutableStateFlow(black()), MutableStateFlow(ComparisonStatus.Running),
                secureApp = MutableStateFlow("京东"), onMain = main),
        )
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg)) {
                    ComparisonPips(screens, 140f, 260f, reduceMotion = true, onGrab = { grabbed += it },
                        initial = mapOf(101 to PipUi(expanded = true, full = true)))
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("pip-secure-note", useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithTag("pip-take-over").performClick()
        compose.runOnIdle { assertEquals(listOf(101), grabbed) }
        // 拉过去了:按钮撤掉(一次只拉一个),说明改成在主屏上
        compose.runOnIdle { main.value = true }
        compose.waitForIdle()
        compose.onAllNodesWithTag("pip-take-over").assertCountEquals(0)
        compose.onAllNodesWithTag("pip-secure-note", useUnmergedTree = true).assertCountEquals(1)
    }

    /** XIAN-451:普通画面(不黑屏)的小窗拉满后也有「拉到主屏」,没有黑屏提示;点了只拉那一块。 */
    @Test fun normalScreenAlsoGrabbable() {
        val grabbed = mutableListOf<Int>()
        val screens = listOf(
            ComparisonScreen("淘宝", 100, MutableStateFlow(white()), MutableStateFlow(ComparisonStatus.Running)),
            ComparisonScreen("京东", 101, MutableStateFlow(white()), MutableStateFlow(ComparisonStatus.Running)),
        )
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                Box(Modifier.width(400.dp).height(820.dp).background(HuangerTheme.colors.bg)) {
                    ComparisonPips(screens, 140f, 260f, reduceMotion = true, onGrab = { grabbed += it },
                        initial = mapOf(100 to PipUi(expanded = true, full = true)))
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag("pip-secure-note", useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithTag("pip-take-over").performClick()
        compose.runOnIdle { assertEquals(listOf(100), grabbed) }
    }
}
