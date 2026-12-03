package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.HuangerPoints
import ai.xianhuang.agent.browser.FavoriteSite
import ai.xianhuang.agent.browser.SiteLooks
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.PhoneSetupFlow
import ai.xianhuang.agent.core.shell.SetupInputs
import ai.xianhuang.agent.ui.components.PageScaffold
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.xh.XhPage
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** 离线 fixture 驱动真实内容组件；不登录、不下单、不建虚拟屏、不配对。 */
class Zx1119PageTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    @get:Rule(order = Int.MIN_VALUE) val noCapsule = ai.xianhuang.agent.NoCapsuleOverlay()
    private fun show(dark: Boolean, content: @Composable () -> Unit) {
        compose.setContent { HuangerTheme(dark = dark, reduceMotion = true) { content() } }
        compose.waitForIdle()
    }
    private fun browser(dark: Boolean) {
        var opened = ""
        show(dark) { BrowserStart(listOf(FavoriteSite("example.org", false)), emptyList(),
            { SiteLooks.faceOf(it, emptyMap()) { null } }, {}, {}, {}, { opened = it.host }, {}, {}, {}) }
        compose.onNodeWithTag("browser-search").assertIsDisplayed()
        compose.onNodeWithText("example").performClick()
        assertEquals("example.org", opened)
        compose.onNodeWithTag("browser-search").performTextInput("example")
        compose.onNodeWithTag("browser-suggestions").assertExists()
        compose.onNodeWithTag("browser-search").performTextClearance()
        compose.onNodeWithText("整理").performClick()
        compose.onNodeWithTag("browser-site-remove").assertExists()
    }
    @Test fun browserLight() = browser(false)
    @Test fun browserDark() = browser(true)
    private fun screens(dark: Boolean, busy: Boolean) {
        var opened = ""
        val rows = if (busy) listOf(ScreenRow("fixture", "conversation", "查看电池（测试数据）", 12, TaskState.Running(1, "查看"), foreground = "设置")) else emptyList()
        show(dark) { ScreensContent(rows, {}, { opened = it }, max = 2) }
        compose.onNodeWithTag("screens-free-0").assertExists()
        if (busy) {
            compose.onNodeWithText("占用中 · 正在用设置").performClick()
            assertEquals("conversation", opened)
            compose.onNodeWithTag("screens-preview-fixture").performClick()
            compose.onNodeWithText(ScreensCopy.HIDE_PREVIEW).assertExists()
        }
    }
    @Test fun screensBusyLight() = screens(false, true)
    @Test fun screensBusyDark() = screens(true, true)
    @Test fun screensEmptyLight() = screens(false, false)
    @Test fun screensEmptyDark() = screens(true, false)
    private fun phone(dark: Boolean, success: Boolean) {
        var closed = false
        val inputs = SetupInputs(true, true, if (success) BuiltinShellStatus.Running else BuiltinShellStatus.NotPaired)
        show(dark) { PhoneSetupContent(PhoneSetupFlow.view(inputs), {}, {}, {}, {}, { _, _ -> }, { closed = true }) }
        compose.onNodeWithTag(if (success) "setup-done" else "setup-later").assertIsDisplayed().performClick()
        assertEquals(true, closed)
    }
    @Test fun phoneSuccessLight() = phone(false, true)
    @Test fun phoneSuccessDark() = phone(true, true)
    @Test fun phoneGuideLight() = phone(false, false)
    @Test fun phoneGuideDark() = phone(true, false)
    private fun phoneFailure(dark: Boolean) {
        val inputs = SetupInputs(true, true, BuiltinShellStatus.Failed(ai.xianhuang.agent.core.shell.BuiltinShellFailure.ConnectFailed))
        show(dark) { PhoneSetupContent(PhoneSetupFlow.view(inputs), {}, {}, {}, {}, { _, _ -> }, {}) }
        compose.onNodeWithTag("setup-later").assertIsDisplayed()
    }
    @Test fun phoneFailureLight() = phoneFailure(false)
    @Test fun phoneFailureDark() = phoneFailure(true)
    private fun account(dark: Boolean, member: Boolean) {
        val p = HuangerPoints(0.0, 0.0, 500.0, memberUntil = if (member) System.currentTimeMillis() + 86400000L else null)
        show(dark) {
            XhPage { PageScaffold("账号与会员 · 离线会员区测试", {}) { MemberStatusCard(p) } }
        }
        compose.onNodeWithText(if (member) "已开通" else "未开通").assertIsDisplayed()
    }
    @Test fun accountMemberLight() = account(false, true)
    @Test fun accountMemberDark() = account(true, true)
    @Test fun accountFreeLight() = account(false, false)
    @Test fun accountFreeDark() = account(true, false)
    private fun accountDevice(dark: Boolean) {
        show(dark) { AccountScreen({}) }
        compose.onNodeWithText("登录的手机号").assertExists()
    }
    @Test fun accountDeviceLight() = accountDevice(false)
    @Test fun accountDeviceDark() = accountDevice(true)
}
