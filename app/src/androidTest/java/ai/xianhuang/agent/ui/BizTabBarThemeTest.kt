package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.BizTabBar
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 底部 Tab 栏按 HuangerTheme 的深浅上色:深色下整条(含导航栏那一段)是深底,浅色下是浅底。 */
@RunWith(AndroidJUnit4::class)
class BizTabBarThemeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun darkBarIsDark() = check(dark = true) { it < 0.1f }

    @Test fun lightBarIsLight() = check(dark = false) { it > 0.9f }

    private fun check(dark: Boolean, ok: (Float) -> Boolean) {
        compose.setContent { HuangerTheme(dark = dark) { BizTabBar(BizTab.Discover, unread = 3) {} } }
        val px = compose.onNodeWithTag("biz-tabs").captureToImage().toPixelMap()
        // 两个 Tab 之间的空白和最底下一行(导航栏那一段)都取底色
        val samples = listOf(px[px.width / 5, 2], px[px.width * 3 / 5, px.height - 2], px[2, px.height / 2])
        samples.forEach { assertTrue("底色 $it 不对(dark=$dark)", ok(it.luminance())) }
    }
}
