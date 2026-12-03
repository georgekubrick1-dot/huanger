package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assertIsDisplayed
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机看登录页(0.6.18 重绘的标题图):不登出账号,直接把 [LoginScreen] 摆满屏,
 * 停 [HOLD_MS] 让 `adb shell screencap` 截图。
 */
@RunWith(AndroidJUnit4::class)
class LoginTitleShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun holdLoginScreenForScreencap() {
        compose.setContent { HuangerTheme(dark = false) { LoginScreen(onDone = {}) } }
        compose.onNodeWithContentDescription(LOGIN_TITLE).assertIsDisplayed()
        Thread.sleep(HOLD_MS)
    }

    private companion object { const val HOLD_MS = 15_000L }
}
