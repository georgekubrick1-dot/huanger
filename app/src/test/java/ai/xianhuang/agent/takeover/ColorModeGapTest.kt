package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.takeover.ColorModeGap.Gamut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.1.2:换屏时色域不同、页面又没声明处理 colorMode,系统会重建页面(PLD110 / AGI-AN00 真机日志 not-handles={CONFIG_COLOR_MODE})。 */
class ColorModeGapTest {
    private val wide = Gamut(wide = true, hdr = false)
    private val wideHdr = Gamut(wide = true, hdr = true)
    private val plain = Gamut(wide = false, hdr = false)

    @Test
    fun relaunchesWhenGamutsDifferAndThePageDoesNotHandleColorMode() {
        // B 站 MainActivityV2 真机 handles=0xf87,不含 0x4000
        assertTrue(ColorModeGap.relaunches(wide, plain, 0xf87))
        assertTrue(ColorModeGap.relaunches(wideHdr, plain, 0))
        assertTrue(ColorModeGap.relaunches(wideHdr, wide, 0))
    }

    @Test
    fun noRelaunchWhenThePageHandlesColorModeOrGamutsMatch() {
        assertFalse(ColorModeGap.relaunches(wide, plain, 0xf87 or ColorModeGap.CONFIG_COLOR_MODE))
        assertFalse(ColorModeGap.relaunches(plain, plain, 0))
        assertFalse(ColorModeGap.relaunches(wide, wide, 0))
    }

    @Test
    fun unknownPageIsNotReported() {
        assertFalse(ColorModeGap.relaunches(wide, plain, null))
    }

    @Test
    fun pageKeyTrimsDedupsAndCaps() {
        val long = "长".repeat(50)
        val key = ColorModeGap.pageKey(listOf(" 推荐 ", "推荐", "a", "", long) + (1..20).map { "第${it}条" })
        assertEquals("推荐", key[0])
        assertEquals(ColorModeGap.PAGE_KEY_CHARS, key[1].length)
        assertEquals(ColorModeGap.PAGE_KEY_MAX, key.size)
    }
}
