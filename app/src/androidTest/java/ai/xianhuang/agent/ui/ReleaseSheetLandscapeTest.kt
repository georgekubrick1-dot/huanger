package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.about.ReleaseInfo
import ai.xianhuang.agent.about.ReleaseSheet
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 0.7.2.1 问题 1(魅族 21 横屏):更新说明很长时「立即更新」被挤出屏幕。
 * 按横屏的高度(320–411dp)画浮层内容,说明给到 60 行:主按钮「立即更新」和「稍后」都在可见区域里、点得到。
 */
@RunWith(AndroidJUnit4::class)
class ReleaseSheetLandscapeTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private val notes = "### 新增\n" + (1..60).joinToString("\n") { "- 第 $it 条很长的更新说明，用来把说明框撑满" }
    private val release = ReleaseInfo("0.7.2.3", "闲晃 0.7.2.3", notes, "2026-11-22", "https://xianhuang.fun/huanger/releases/tag/v0.7.2.3", null)

    @Test fun landscape320() = check(320)
    @Test fun landscape360() = check(360)
    @Test fun landscape411Meizu21() = check(411)

    private fun check(h: Int) {
        run {
            var opened: String? = null
            var dismissed = 0
            compose.setContent {
                val landscape = android.content.res.Configuration(LocalConfiguration.current).apply {
                    screenHeightDp = h; screenWidthDp = 900; orientation = android.content.res.Configuration.ORIENTATION_LANDSCAPE
                }
                CompositionLocalProvider(LocalConfiguration provides landscape) {
                    HuangerTheme {
                        Box(Modifier.size(900.dp, h.dp)) {
                            Column(Modifier.fillMaxWidth()) {
                                ReleaseSheetBody(ReleaseSheet.Resolved(release.version, notes, release.date, force = false, action = ReleaseSheet.Action.Update(release)),
                                    current = "0.7.2.2", onDismiss = { dismissed++ }, onOpenUrl = { opened = it }, notificationsOff = false)
                            }
                        }
                    }
                }
            }
            val primary = compose.onNodeWithTag("release-primary")
            primary.assertIsDisplayed().assertIsEnabled()
            val b = primary.getUnclippedBoundsInRoot()
            assertTrue("h=$h bottom=${b.bottom}", b.bottom.value <= h + 0.5f)
            primary.performClick()
            compose.runOnIdle { assertEquals(release.pageUrl, opened) }
            compose.onNodeWithTag("release-later").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(1, dismissed) }
        }
    }
}
