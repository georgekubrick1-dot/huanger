package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.settings.AppGrantList
import ai.xianhuang.agent.settings.AskFirstStore
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

/** 0.7.2.2:安全中心 › 应用权限 一页铺开:智能授权总开关默认开、能关能开;应用授权列表三类;旧入口直接落到「应用访问」。 */
class AppPermissionsScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    private val apps = listOf(
        AppGrantList.App("com.autonavi.minimap", "高德地图", setOf("location")),
        AppGrantList.App("com.tencent.mm", "微信", setOf("camera")),
    )

    @Test fun onePageWithSmartSwitchOnByDefault() {
        val store = AskFirstStore(File(ctx.cacheDir, "appperm-${System.nanoTime()}.json"))
        compose.setContent { HuangerTheme { AppPermissionsScreen(onBack = {}, store = store, classifyApps = false, loadApps = { apps }) } }
        compose.onNodeWithTag("app-perm-menu").assertIsDisplayed()
        compose.onNodeWithText("允许晃儿智能授权").assertIsDisplayed()
        compose.onNodeWithText("允许晃儿根据App的场景判断进行最小化授权", substring = true).assertIsDisplayed()
        for (t in listOf("应用授权列表", "应用访问")) compose.onNodeWithText(t).assertIsDisplayed()
        // 没有旧的两个子页
        compose.onAllNodesWithText("应用系统授权").assertCountEquals(0)
        compose.onNodeWithTag("app-perm-smart-switch").assertIsOn()
        compose.onNodeWithTag("app-perm-smart-switch").performClick()
        compose.runOnIdle { assertFalse(store.smartGrant()) }
        compose.onNodeWithTag("app-perm-smart-switch").assertIsOff()
        compose.onNodeWithTag("app-perm-smart-switch").performClick()
        compose.runOnIdle { assertTrue(store.smartGrant()) }
    }

    @Test fun grantListShowsThreeKinds() {
        val store = AskFirstStore(File(ctx.cacheDir, "appperm-${System.nanoTime()}.json"))
        store.recordSystemGrant("高德地图", "location", AskFirst.GrantScope.WhileUsing, "smart")
        compose.setContent { HuangerTheme { AppPermissionsScreen(onBack = {}, store = store, classifyApps = false, loadApps = { apps }) } }
        compose.onNodeWithTag("app-perm-menu-List").performClick()
        compose.onNodeWithTag("app-perm-list").assertIsDisplayed()
        compose.onNodeWithTag("app-perm-app-com.autonavi.minimap").assertExists()
        compose.onAllNodesWithText("已授权").assertCountEquals(2)
        compose.onAllNodesWithText("晃儿授权的").assertCountEquals(2)
        compose.onAllNodesWithText("以后允许智能授权的").assertCountEquals(2)
        compose.onNodeWithText("晃儿：智能授权", substring = true).assertExists()
    }

    @Test fun oldEntryLandsOnAppAccess() {
        compose.setContent { HuangerTheme { AppPermissionsScreen(onBack = {}, start = AppPermPage.Access, classifyApps = false) } }
        compose.onNodeWithText("应用访问").assertIsDisplayed()
        compose.onNodeWithText("选择晃儿能读取和操作的应用。").assertIsDisplayed()
    }
}
