package ai.xianhuang.agent.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.xianhuang.agent.ChineseUi
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppAccessScreenTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun appAccessLoadsWithoutModelAndRecommendedCanBeCancelled() {
        compose.setContent { ai.xianhuang.agent.ui.theme.HuangerTheme { AppAccessScreen(onBack = {}, classifyApps = false) } }
        compose.onNodeWithText("应用访问").assertIsDisplayed()
        compose.onNodeWithText("推荐禁用", substring = true).performScrollTo().performClick()
        compose.onNodeWithText("推荐禁用金融交易应用").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("全部允许").performScrollTo().assertIsDisplayed()
    }

    // 0.7.1:「按建议设置」先说清楚会改什么,点取消什么都不改
    @Test fun adviceExplainsBeforeChangingAnything() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<ai.xianhuang.agent.HuangerApp>()
        val before = app.appAccess.current()
        compose.setContent { ai.xianhuang.agent.ui.theme.HuangerTheme { AppAccessScreen(onBack = {}, classifyApps = false) } }
        compose.onNodeWithTag("appaccess-advice").performScrollTo().performClick()
        compose.onNodeWithText("微信设为每一步都确认", substring = true).assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(before.blocked, app.appAccess.current().blocked)
        org.junit.Assert.assertEquals(before.stepConfirm, app.appAccess.current().stepConfirm)
    }
}
