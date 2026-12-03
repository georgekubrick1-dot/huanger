package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 0.7.0 上报 0cfd1094:购物车里点「−」3 份变 2 份,画面差 0.01、树读不到;落点那一行的屏上文字变了就不算「没效果」。 */
class OcrRowChangeTest {
    private fun line(t: String, top: Int) = VisibleTextLine(t, listOf(800, top, 980, top + 20))
    private val minus = listOf(790, 705, 830, 735)

    @Test fun quantityChangeInTappedRowCounts() {
        val before = listOf(line("爆款双拼", 680), line("3", 712), line("¥161", 950))
        val after = listOf(line("爆款双拼", 680), line("2", 712), line("¥127", 950))
        assertEquals(true, OcrRowChange.changed(before, after, minus))
    }

    @Test fun changeFarFromTapIsIgnored() {
        val before = listOf(line("3", 712), line("广告A", 300))
        val after = listOf(line("3", 712), line("广告B", 300))
        assertEquals(false, OcrRowChange.changed(before, after, minus))
    }

    @Test fun noTextOrNoRegionGivesNoVerdict() {
        assertNull(OcrRowChange.changed(emptyList(), listOf(line("2", 712)), minus))
        assertNull(OcrRowChange.changed(listOf(line("3", 712)), listOf(line("2", 712)), null))
        assertNull(OcrRowChange.changed(listOf(line("x", 100)), listOf(line("y", 100)), minus))
    }
}
