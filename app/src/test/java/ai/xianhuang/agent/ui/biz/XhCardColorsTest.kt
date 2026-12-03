package ai.xianhuang.agent.ui.biz

import ai.xianhuang.agent.ui.theme.DarkColors
import ai.xianhuang.agent.ui.theme.LightColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class XhCardColorsTest {
    /** 浅色就是改之前卡片里写死的值:外观不变。 */
    @Test fun lightKeepsOriginalValues() {
        val k = xhCardColors(LightColors)
        assertSame(XhCardColors.Light, k)
        assertEquals(XhShopCard.Background, k.surface)
        assertEquals(XhShopCard.BorderColor, k.border)
        assertEquals(XhShopCard.TextColor, k.title)
        assertEquals(XhShopCard.Secondary, k.meta)
        assertEquals(XhColors.Text2, k.note)
        assertEquals(XhShopCard.TagBackground, k.tagBackground)
        assertEquals(XhColors.Brand, k.tagText)
        assertEquals(XhColors.Brand, k.price)
        assertEquals(XhColors.AccentSoft, k.coverPlaceholder)
        assertEquals(XhColors.Text3, k.muted)
        assertEquals(XhRouteDetail.CardBorder, k.routeBorder)
        assertEquals(XhRouteDetail.CardBorder, k.divider)
        assertEquals(XhRouteDetail.Title.color, k.routeTitle)
        assertEquals(XhRouteDetail.MetricLabel.color, k.routeMeta)
        assertEquals(XhColors.AccentSoft, k.draftBadgeBackground)
        assertEquals(XhColors.BrandOnSoft, k.draftBadgeText)
        assertEquals(XhRouteDetail.TagBackground, k.statusBadgeBackground)
        assertEquals(XhRouteDetail.TagText, k.statusBadgeText)
        assertEquals(XhColors.BrandOnSoft, k.link)
        assertEquals(XhColors.AccentSoft, k.secondaryButton)
        assertEquals(Color.Transparent, k.secondaryButtonEdge)
        assertEquals(XhColors.BrandOnSoft, k.secondaryButtonText)
    }

    /** 深色:卡底是深灰面(比深色气泡 #1A1A1A 亮、远暗于白),价格保持品牌橙,文字读得清。 */
    @Test fun darkIsGreySurfaceWithReadableText() {
        val k = xhCardColors(DarkColors)
        assertSame(XhCardColors.Dark, k)
        assertTrue("深色卡底不能是浅色", k.surface.luminance() < 0.1f)
        assertTrue("深色卡底要比气泡亮一档", k.surface.luminance() > Color(0xFF1A1A1A).luminance())
        assertEquals(XhColors.Brand, k.price)
        for (fg in listOf(k.title, k.meta, k.note, k.routeTitle, k.routeMeta, k.secondaryButtonText)) {
            assertTrue("文字和卡底对比不够: $fg", contrast(fg, k.surface) >= 4.5f)
        }
        for ((fg, bg) in listOf(k.tagText to k.tagBackground, k.draftBadgeText to k.draftBadgeBackground,
            k.statusBadgeText to k.statusBadgeBackground, k.link to k.surface)) {
            assertTrue("标签 / 链接对比不够: $fg on $bg", contrast(fg, bg) >= 3f)
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
