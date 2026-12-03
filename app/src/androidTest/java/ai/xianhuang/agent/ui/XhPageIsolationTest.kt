package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.components.FilterMenu
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.theme.DarkColors
import ai.xianhuang.agent.ui.theme.LightColors
import ai.xianhuang.agent.ui.theme.LocalHuangerColors
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.xh.LocalXhTokens
import ai.xianhuang.agent.ui.xh.XhPage
import ai.xianhuang.agent.ui.xh.XhTabs
import ai.xianhuang.agent.ui.xh.XhTokens
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class XhPageIsolationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lightScopeRestoresLegacyColors() = scope(false)
    @Test fun darkScopeRestoresLegacyColors() = scope(true)

    private fun scope(dark: Boolean) {
        val enabled = mutableStateOf(true)
        val base = if (dark) DarkColors else LightColors
        val tokens = if (dark) XhTokens.Dark else XhTokens.Light
        compose.setContent {
            CompositionLocalProvider(LocalHuangerColors provides base) {
                assertNull(LocalXhTokens.current)
                XhPage(enabled.value) {
                    if (enabled.value) {
                        assertEquals(tokens, LocalXhTokens.current)
                        assertEquals(tokens.page, HuangerTheme.colors.bg)
                        assertEquals(tokens.drawerCard, HuangerTheme.colors.surface)
                    } else {
                        assertNull(LocalXhTokens.current)
                        assertSame(base, HuangerTheme.colors)
                    }
                }
                // 同级详情/弹窗的调用位置不能继承页面主题。
                assertNull(LocalXhTokens.current)
                assertSame(base, HuangerTheme.colors)
            }
        }
        compose.runOnIdle { enabled.value = false }
        compose.waitForIdle()
        compose.runOnIdle { enabled.value = true }
        compose.waitForIdle()
    }

    @Test fun tabsAndFiltersKeepSelectionCallbacks() {
        val selected = mutableStateOf(0)
        val filter = mutableStateOf<String?>(null)
        compose.setContent {
            HuangerTheme {
                XhPage {
                    Column(Modifier.width(320.dp)) {
                        XhTabs(listOf("我的", "广场"), selected.value, { selected.value = it }, tags = listOf("mine", "plaza"))
                        FilterMenu("全部应用", listOf(null to "全部应用", "one" to "应用一"), filter.value, { filter.value = it })
                    }
                }
            }
        }
        compose.onNodeWithTag("plaza").performClick().assertIsSelected()
        compose.onNodeWithText("全部应用").performClick()
        compose.onNodeWithText("应用一").performClick()
        compose.runOnIdle { assertEquals("one", filter.value) }
    }

    @Test fun scaledMultilineRowDoesNotSqueezeTitle() {
        compose.setContent {
            HuangerTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                    XhPage {
                        Column(Modifier.width(330.dp)) {
                            ListRow(null, "Language & appearance", "Subtitle may wrap", first = true) {
                                RowValue("English · Follow the system")
                            }
                        }
                    }
                }
            }
        }
        val bounds = compose.onNodeWithText("Language & appearance", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(bounds.right - bounds.left >= 60.dp)
        assertTrue(bounds.bottom - bounds.top <= 80.dp)
    }
}
