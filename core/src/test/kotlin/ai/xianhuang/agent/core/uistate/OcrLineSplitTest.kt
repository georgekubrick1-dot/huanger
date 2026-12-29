package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.uistate.OcrLineSplit.Piece
import org.junit.Assert.assertEquals
import org.junit.Test

/** 一行字里隔得很开的几段各成一行(0.7.3.10:商品标题和右边的数量按钮被认成一行)。像素坐标,合成数据。 */
class OcrLineSplitTest {
    @Test fun titleAndQuantityChipAreSplit() {
        val title = listOf(Piece("当当网", 540, 760, 640, 800), Piece("示例书名甲", 660, 760, 1180, 800))
        val chip = Piece("x2", 1300, 765, 1340, 798)
        val groups = OcrLineSplit.split(title + chip)
        assertEquals(listOf(title, listOf(chip)), groups)
        assertEquals("当当网示例书名甲", OcrLineSplit.text(groups[0]))
        assertEquals("x2", OcrLineSplit.text(groups[1]))
    }

    @Test fun ordinaryWordGapsStayInOneLine() {
        val pieces = listOf(Piece("Free", 100, 10, 160, 40), Piece("shipping", 172, 10, 300, 40), Piece("¥22.5", 320, 10, 400, 40))
        assertEquals(listOf(pieces), OcrLineSplit.split(pieces))
        assertEquals("Free shipping¥22.5", OcrLineSplit.text(pieces))
    }

    @Test fun singlePieceIsKept() {
        val one = listOf(Piece("全选", 135, 959, 195, 972))
        assertEquals(listOf(one), OcrLineSplit.split(one))
    }
}
