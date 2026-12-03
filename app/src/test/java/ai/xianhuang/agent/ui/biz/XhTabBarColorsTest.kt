package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.theme.DarkColors
import ai.xianhuang.agent.ui.theme.LightColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XhTabBarColorsTest {
    /** 浅色和改之前一模一样:小程序令牌的卡片底、暖阴影、三档文字、品牌橙,没有顶边线。 */
    @Test fun lightKeepsMiniProgramTokens() {
        val c = xhTabBarColors(LightColors)
        assertEquals(Color(0xFFFFFEFC), c.surface)
        assertEquals(XhColors.ShadowWarm, c.shadow)
        assertEquals(Color.Transparent, c.hair)
        assertEquals(XhColors.Brand, c.selected)
        assertEquals(XhColors.Text3, c.unselected)
        assertEquals(XhColors.Brand, c.badge)
        assertEquals(Color.White, c.onBadge)
    }

    /** 深色取深色令牌:深底、不投阴影改顶边细线,未选中 ink3,选中和角标品牌橙。 */
    @Test fun darkFollowsHuangerTheme() {
        val c = xhTabBarColors(DarkColors)
        assertEquals(DarkColors.surface, c.surface)
        assertTrue("底栏深色下不能是亮条", c.surface.luminance() < 0.1f)
        assertEquals(Color.Transparent, c.shadow)
        assertEquals(DarkColors.hair, c.hair)
        assertNotEquals(c.surface, c.hair)
        assertEquals(DarkColors.ink3, c.unselected)
        assertEquals(DarkColors.accent, c.selected)
        assertEquals(DarkColors.accent, c.badge)
        assertEquals(DarkColors.onAccent, c.onBadge)
    }

    /** 两种模式下选中、未选中、角标字都和底栏底色拉得开。 */
    @Test fun readableInBothModes() {
        for (theme in listOf(LightColors, DarkColors)) {
            val c = xhTabBarColors(theme)
            assertTrue(contrast(c.unselected, c.surface) >= 3f)
            // 品牌橙在浅底上本来就只有 2.9 左右(选中还加粗、带图标),只要求不比它差
            assertTrue(contrast(c.selected, c.surface) >= 2.5f)
            assertTrue(contrast(c.onBadge, c.badge) >= 2.5f)
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
