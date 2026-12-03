package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.xh.XhTokens
import org.junit.Assert.assertEquals
import org.junit.Test

/** 四页沿用既有局部映射，不修改全局颜色常量。 */
class Zx1119ScopeTest {
    @Test fun darkPageUsesFigmaSemanticColors() {
        val t = XhTokens.Dark
        assertEquals(0xFF232323.toInt(), t.page.toArgbValue())
        assertEquals(0xFF181717.toInt(), t.drawerCard.toArgbValue())
        assertEquals(0xFF8CDDA9.toInt(), t.successText.toArgbValue())
        assertEquals(0xFF193C2A.toInt(), t.successBg.toArgbValue())
    }
    @Test fun lightPageUsesFigmaSemanticColors() {
        assertEquals(0xFFFAF6F0.toInt(), XhTokens.Light.page.toArgbValue())
        assertEquals(0xFF23854E.toInt(), XhTokens.Light.successText.toArgbValue())
        assertEquals(0xFFE7F5EB.toInt(), XhTokens.Light.successBg.toArgbValue())
    }
    private fun androidx.compose.ui.graphics.Color.toArgbValue(): Int =
        ((alpha * 255 + .5f).toInt() shl 24) or ((red * 255 + .5f).toInt() shl 16) or
            ((green * 255 + .5f).toInt() shl 8) or (blue * 255 + .5f).toInt()
}
