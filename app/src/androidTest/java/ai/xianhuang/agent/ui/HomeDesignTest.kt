package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.BizTabBar
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 独立组件截图，不能替代登录后整页验收。 */
@RunWith(AndroidJUnit4::class)
class HomeDesignTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    private var dark by mutableStateOf(false)
    private var shown by mutableStateOf(false)
    private var fontScale by mutableFloatStateOf(1f)
    @Test fun lightDarkWithAndWithoutTabs() {
        compose.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, fontScale)) {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.width(375.dp).height(812.dp).testTag("home-shot")) {
                    HomeBackground {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 88.dp)) { HomeEmptyState(null) {} }
                        if (shown) Box(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
                            BizTabBar(BizTab.Huanger, onSelect = {})
                        }
                    }
                }
            }
            }
        }
        for (scale in listOf(1f, 1.5f, 2f)) for (isDark in listOf(false, true)) for (tab in listOf(false, true)) {
            compose.runOnIdle { dark = isDark; shown = tab; fontScale = scale }
            compose.waitForIdle()
            val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "homefigma-shots").apply { mkdirs() }
            val bitmap = compose.onNodeWithTag("home-shot").captureToImage().asAndroidBitmap()
            File(dir, "component-${if (isDark) "dark" else "light"}-${if (tab) "tab" else "no-tab"}-font$scale.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (tab) compose.onNodeWithTag("biz-tabs").assertIsDisplayed()
        }
    }
}
