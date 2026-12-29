package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 按屏上文字的框把点对准(0.7.3.10),坐标 0–999,合成的购物车页。 */
class TextAimTest {
    private val lines = listOf(
        VisibleTextLine("当当网 示例书名甲", listOf(376, 235, 880, 249)),
        VisibleTextLine("x2", listOf(903, 233, 930, 250)),
        VisibleTextLine("示例书名乙", listOf(376, 347, 880, 361)),
        VisibleTextLine("x1", listOf(905, 345, 930, 362)),
        VisibleTextLine("全选", listOf(135, 959, 195, 972)),
        VisibleTextLine("结算(2)", listOf(750, 957, 875, 974)),
    )

    @Test fun pointJustAboveTheQuantityChipMovesOntoIt() {
        // 模型想点「×2」,估的点在按钮上沿外面一点(12-14 那次 #113)
        val s = TextAim.snap(916, 229, "第一行右侧数量「×2」", lines, emptyList())
        assertEquals(TextAim.Snap(916, 241, "x2"), s)
    }

    @Test fun pointInsideTheBoxOrFarAwayIsLeftAlone() {
        assertNull(TextAim.snap(916, 241, "数量「×2」", lines, emptyList()))
        // 离得远:可能就是要点字旁边的东西(全选左边的勾选框)
        assertNull(TextAim.snap(49, 965, "底部「全选」左边的勾选框", lines, emptyList()))
        // 没有引号说清是哪段字:不猜
        assertNull(TextAim.snap(916, 229, "第一行右侧的数量按钮", lines, emptyList()))
    }

    @Test fun sameTextTwiceNearbyIsNotGuessed() {
        val twice = lines + VisibleTextLine("x2", listOf(903, 205, 930, 222))
        assertNull(TextAim.snap(916, 227, "「x2」", twice, emptyList()))
    }

    @Test fun elementBoxesCountToo() {
        val el = UiElement("@e1", "button", "加入购物车", 0, 0, listOf(300, 940, 700, 990), null, true, false, false)
        assertEquals(TextAim.Snap(500, 965, "加入购物车"), TextAim.snap(500, 995, "底部「加入购物车」按钮", emptyList(), listOf(el)))
    }

    @Test fun describedTextFindsTheOnlyLine() {
        val m = TextAim.described(lines, "结算")
        assertTrue("$m", m is TextAim.Match.Found && m.line.text == "结算(2)" && !m.exact)
        assertTrue(TextAim.described(lines, "全选") is TextAim.Match.Found)
        assertTrue(TextAim.described(lines, "书名") is TextAim.Match.Ambiguous)
        assertEquals(TextAim.Match.None, TextAim.described(lines, "去付款"))
    }
}
