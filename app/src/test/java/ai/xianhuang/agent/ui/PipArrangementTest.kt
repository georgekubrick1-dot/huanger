package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.PipArrangement.Area
import ai.xianhuang.agent.ui.PipArrangement.Item
import ai.xianhuang.agent.ui.PipPhysics.Dock
import ai.xianhuang.agent.ui.PipPhysics.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PipArrangementTest {
    // 1080×2400 的屏,顶栏 300、输入框 250,边距 36、间距 24(像素,约 3 倍密度)
    private val area = Area(1080f, 2400f, margin = 36f, top = 300f, bottom = 250f, gap = 24f)
    private val aspect = 2.2f
    private val inset = 18f
    private fun collapsed(d: Dock = Dock.Default) = Item(d, 288f, (288f - inset) * aspect + inset, aspect, inset)
    private fun expanded(d: Dock = Dock.Default) = Item(d, 660f, (660f - 24f) * aspect + 24f, aspect, 24f, expanded = true)

    private fun assertInsideAndApart(r: List<PipArrangement.Rect>) {
        r.forEach {
            assertTrue("x $it", it.x >= area.margin - 0.5f && it.x + it.w <= area.width - area.margin + 0.5f)
            assertTrue("y $it", it.y >= area.upper - 0.5f && it.y + it.h <= area.limit + 0.5f)
        }
        for (i in r.indices) for (j in i + 1 until r.size) assertFalse("$i/$j ${r[i]} ${r[j]}", r[i].overlaps(r[j]))
    }

    @Test
    fun `只有一块时位置和单屏小窗完全一样`() {
        for (d in listOf(Dock.Default, Dock(Side.Start, 0f), Dock(Side.End, 0.4f))) {
            val it = collapsed(d)
            val r = PipArrangement.layout(listOf(it), area).single()
            val b = PipPhysics.Bounds(area.width, area.height, it.w, it.h, area.margin, area.top, area.bottom)
            val (x, y) = b.position(d)
            assertEquals(x, r.x, 0.01f)
            assertEquals(y, r.y, 0.01f)
            assertEquals(it.w, r.w, 0.01f)
        }
    }

    @Test
    fun `两块三块都贴在默认位置时同一边排开不重叠`() {
        for (n in 2..3) {
            val r = PipArrangement.layout(List(n) { collapsed() }, area)
            assertInsideAndApart(r)
            // 收起时都还在右边(默认贴边),竖着排
            assertTrue(r.all { it.x > area.width / 2 })
        }
    }

    @Test
    fun `一列放不下时缩小到最小档还不够就挪到对边`() {
        // 4 块缩到最小档还放得下:都留在原来那一边,只是变小
        val four = PipArrangement.layout(List(4) { collapsed() }, area)
        assertInsideAndApart(four)
        assertTrue(four.all { it.x > area.width / 2 })
        assertTrue(four.all { it.w >= collapsed().w * PipArrangement.MIN_SCALE - 1f })
        // 5 块最小档也放不下:最靠下的挪到对边
        val r = PipArrangement.layout(List(5) { collapsed() }, area)
        assertInsideAndApart(r)
        assertTrue("some moved to the other side", r.any { it.x < area.width / 2 })
    }

    @Test
    fun `放大的那块独占它那一边_同边的临时排到对边且不压住`() {
        val items = listOf(expanded(), collapsed(), collapsed())
        val plan = PipArrangement.plan(items, area)
        assertEquals(Side.End, plan[0].side)
        assertEquals(Side.Start, plan[1].side)
        assertEquals(Side.Start, plan[2].side)
        assertInsideAndApart(PipArrangement.layout(items, area))
    }

    @Test
    fun `外框按画面比例缩放_缩小后仍紧贴画面`() {
        val r = PipArrangement.layout(List(3) { collapsed() }, area)
        val items = List(3) { collapsed() }
        val plan = PipArrangement.plan(items, area)
        plan.forEach { p -> assertEquals((p.w - inset) * aspect + inset, p.h, 0.5f) }
        assertEquals(3, r.size)
    }

    @Test
    fun `各自贴边_左右分开的互不影响`() {
        val items = listOf(collapsed(Dock(Side.Start, 0.3f)), collapsed(Dock(Side.End, 0.3f)))
        val r = PipArrangement.layout(items, area)
        assertInsideAndApart(r)
        assertEquals(area.margin, r[0].x, 0.01f)
        assertEquals(r[0].y, r[1].y, 0.01f)
        // 各自停在单屏同样的高度
        val b = PipPhysics.Bounds(area.width, area.height, items[0].w, items[0].h, area.margin, area.top, area.bottom)
        assertEquals(b.position(Dock(Side.Start, 0.3f)).second, r[0].y, 0.01f)
    }

    @Test
    fun `同边两块想停在同一高度时往下推开`() {
        val items = listOf(collapsed(Dock(Side.End, 0f)), collapsed(Dock(Side.End, 0f)))
        val r = PipArrangement.layout(items, area)
        assertInsideAndApart(r)
        assertEquals(area.upper, r[0].y, 0.01f)
        assertEquals(r[0].y + r[0].h + area.gap, r[1].y, 0.01f)
    }

    @Test
    fun `键盘弹出区域很矮时也不重叠`() {
        val short = area.copy(bottom = 1300f)
        for (n in 2..3) {
            val r = PipArrangement.layout(List(n) { collapsed() } , short)
            for (i in r.indices) for (j in i + 1 until r.size) assertFalse(r[i].overlaps(r[j]))
            r.forEach { assertTrue(it.y >= short.upper - 0.5f) }
        }
    }

    @Test
    fun `放大的宽度不压到对边那一列`() {
        val wide = Item(Dock.Default, 1000f, (1000f - 24f) * aspect + 24f, aspect, 24f, expanded = true)
        val r = PipArrangement.layout(listOf(wide, collapsed()), area)
        assertInsideAndApart(r)
        assertNotEquals(r[0].x, r[1].x)
    }

    @Test
    fun `三档大小和单屏一样_收起放大拉满`() {
        val (cw, ch) = PipSizing.target(full = false, expanded = false, landscape = false, aspect = 2f, availWidth = 380f, availHeight = 600f)
        assertEquals(96f, cw, 0.01f)
        assertEquals((96f - 6f) * 2f + 6f, ch, 0.01f)
        val (ew, _) = PipSizing.target(false, true, false, 2f, 380f, 600f)
        assertEquals(220f, ew, 0.01f)
        // 拉满:按可用空间取放得下的最大,外框仍紧贴画面
        val (fw, fh) = PipSizing.target(true, true, false, 2f, 380f, 600f)
        assertTrue(fh <= 600f + 0.01f && fw <= 380f + 0.01f)
        assertEquals((fw - 8f) * 2f + 8f, fh, 0.01f)
        // 横向画面
        assertEquals(220f, PipSizing.target(false, false, true, 0.6f, 380f, 600f).first, 0.01f)
    }
}
