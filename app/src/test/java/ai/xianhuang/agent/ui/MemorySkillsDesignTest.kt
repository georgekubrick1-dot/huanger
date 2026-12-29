package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.xh.MemorySkillsGlyph
import ai.xianhuang.agent.ui.xh.XhTokens
import ai.xianhuang.agent.ui.xh.XhType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Test

/** Design contracts, not a substitute for full-page device screenshots. */
class MemorySkillsDesignTest {
    @Test fun auditedDarkPalette() {
        val t = XhTokens.Dark
        assertEquals(Color(0xFF232323), t.page)
        assertEquals(Color(0xFF181717), t.drawerCard)
        assertEquals(Color(0xFFE5E5E5), t.textPrimary)
        assertEquals(Color(0xFFC0C0C0), t.textSecondary)
        assertEquals(Color(0xFFFD6715), t.brand)
        assertEquals(Color(0xFFFF3026), t.badgeRed)
    }

    @Test fun lightPaletteAndTextHierarchy() {
        assertEquals(Color(0xFFFAF6F0), XhTokens.Light.page)
        assertEquals(Color.White, XhTokens.Light.drawerCard)
        assertEquals(14.sp, XhType.Body14.fontSize)
        assertEquals(12.sp, XhType.Body12.fontSize)
        assertEquals(12.sp, XhType.Section.fontSize)
        assertEquals(FontWeight.Bold, XhType.Section.fontWeight)
        assertEquals(14.sp, XhType.Title14.fontSize)
        assertEquals(11.sp, XhType.Body11.fontSize)
    }

    @Test fun latestIconNodesIncludePreviouslyMissingClose() {
        assertEquals("5567:15193", MemorySkillsGlyph.Close.lightNode)
        assertEquals("5567:15196", MemorySkillsGlyph.Close.darkNode)
        assertEquals("4460:2704", MemorySkillsGlyph.Plus.lightNode)
        assertEquals("4541:6227", MemorySkillsGlyph.Chevron.darkNode)
    }
}
