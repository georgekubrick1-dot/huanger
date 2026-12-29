package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrollSpanTest {
    /** vivo 设置首页(720×1612):列表从 y=320 才开始(上面是固定的标题和搜索栏),千分位约 198–999。 */
    private val vivoList = listOf(0, 198, 999, 999)

    @Test
    fun `scrolling up starts inside the list, not on the fixed header`() {
        // amount=20:想滑 650。原来按整屏排,手指从 175 起,压在搜索栏上
        val (from, to) = ScrollSpan.within(vivoList[1], vivoList[3], 650, forward = true)
        assertTrue("start $from must be inside the list with a margin", from > 198 + 40)
        assertTrue(to < 999 && to > from)
        assertTrue("still a long stroke: ${to - from}", to - from >= 600)
    }

    @Test
    fun `scrolling down is the same stroke reversed`() {
        val up = ScrollSpan.within(198, 999, 650, forward = true)
        val down = ScrollSpan.within(198, 999, 650, forward = false)
        assertEquals(up.first, down.second)
        assertEquals(up.second, down.first)
    }

    @Test
    fun `a short stroke stays centred`() {
        val (from, to) = ScrollSpan.within(0, 1000, 300, forward = true)
        assertEquals(350, from)
        assertEquals(650, to)
    }

    @Test
    fun `a stroke longer than the area stops at the margins`() {
        val (from, to) = ScrollSpan.within(400, 800, 650, forward = true)
        assertEquals(400 + 24, from)
        assertEquals(800 - 24, to)
    }

    /** 模型给了点(y=500)、幅度 20:原来 175→825,起点在搜索栏上;现在整笔挪进列表,长度不变。 */
    @Test
    fun `a stroke around a given point is shifted into the area, not shortened`() {
        val (from, to) = ScrollSpan.within(198, 999, 650, forward = true, center = 500)
        assertEquals(198 + 48, from)
        assertEquals(198 + 48 + 650, to)
    }

    private var n = 0
    private fun area(b: List<Int>, sideways: Boolean = false, behind: Boolean = false) =
        UiElement("@e${++n}", "ScrollView", "", 0, 0, b, null, clickable = false, editable = false, scrollable = true, scroll = ScrollFacts(sideways, behind))

    @Test
    fun `picks the largest scrollable long enough along the stroke`() {
        val strip = area(listOf(0, 100, 999, 180), sideways = true)      // 一行高的横滑条
        val list = area(vivoList)
        assertEquals(list, ScrollSpan.pick(listOf(strip, list), vertical = true))
        assertNull(ScrollSpan.pick(listOf(strip), vertical = true))
        assertEquals(strip, ScrollSpan.pick(listOf(strip), vertical = false))
        // 展开的下拉列表不够高:不管长短再挑一次时照样滚它
        val drop = area(listOf(300, 200, 700, 380))
        assertNull(ScrollSpan.pick(listOf(strip, drop), vertical = true))
        assertEquals(drop, ScrollSpan.pick(listOf(strip, drop), vertical = true, minShare = 0.0))
    }

    @Test
    fun `with a point only areas containing it count`() {
        val left = area(listOf(0, 200, 300, 999))
        val right = area(listOf(300, 200, 999, 999))
        assertEquals(left, ScrollSpan.pick(listOf(left, right), vertical = true, x = 100, y = 500))
        assertNull(ScrollSpan.pick(listOf(left, right), vertical = true, x = 500, y = 100))
    }

    @Test
    fun `broken bounds are ignored`() {
        assertNull(ScrollSpan.pick(listOf(area(emptyList()), area(listOf(0, 0, 0, 0))), vertical = true))
    }

    /** 红米闲鱼首页:整屏的翻页容器只能左右翻,和它一样大的列表在它里面;认不出是翻页容器时取里层的。 */
    @Test
    fun `the list inside a pager of the same size is picked`() {
        val list = area(listOf(0, 187, 999, 938))
        assertEquals(list, ScrollSpan.pick(listOf(area(listOf(22, 75, 867, 130), sideways = true), area(listOf(0, 187, 999, 938), sideways = true), list), vertical = true))
        assertEquals(list, ScrollSpan.pick(listOf(area(listOf(0, 187, 999, 938)), list), vertical = true))
    }

    // ---------- 弹层和后面的列表(vivo-huazhu-5,华住会「品牌价格」弹层,千分位) ----------

    private fun path(vararg s: Pair<Int, Int>) = s.map { (order, index) -> TapAim.Step(order, index) }
    private val sheet = listOf(44, 176, 956, 676)
    private val hotels = listOf(0, 213, 999, 999)

    /** 弹层在树里排在前面、画在上面(网页式框架按 zIndex 画),后面的筛选横条、酒店列表和列表里的横条都被它压着。 */
    private val huazhu = listOf(
        ScrollSpan.Layer(path(0 to 0, 5 to 0), sheet, sideways = false),
        ScrollSpan.Layer(path(0 to 0, 2 to 1), listOf(0, 164, 999, 213), sideways = true),
        ScrollSpan.Layer(path(0 to 0, 3 to 2), hotels, sideways = false),
        ScrollSpan.Layer(path(0 to 0, 3 to 2, 1 to 0), listOf(33, 421, 967, 650), sideways = true),
    )

    private fun elements(layers: List<ScrollSpan.Layer>) = ScrollSpan.behind(layers).let { b -> layers.mapIndexed { i, l -> area(l.bounds, l.sideways, i in b) } }

    @Test
    fun `the sheet in front is scrolled, not the larger list behind it`() {
        assertEquals(setOf(1, 2, 3), ScrollSpan.behind(huazhu))
        val all = elements(huazhu)
        assertEquals(sheet, ScrollSpan.pick(all, vertical = true)!!.bounds)
        assertEquals(sheet, ScrollSpan.pick(all, vertical = true, x = 500, y = 600)!!.bounds)
        // 幅度 5(想滑 500):原来按列表排,手指从 856 起,在弹层下面的灰罩上;现在两头都在弹层里
        val (from, to) = ScrollSpan.within(sheet[1], sheet[3], 500, forward = false)
        assertTrue("$from→$to", from in 176..676 && to in 176..676 && from - to >= 400)
        // 点在弹层外面时照给的点滚后面那块
        assertEquals(hotels, ScrollSpan.pick(all, vertical = true, x = 500, y = 850)!!.bounds)
    }

    @Test
    fun `a previous page under the current one is behind it`() {
        // 华住会选城市页:首页还在树里,绘制顺序没填时后面的画在上面
        val stack = listOf(
            ScrollSpan.Layer(path(0 to 0, 0 to 0), listOf(0, 0, 999, 940), sideways = false),
            ScrollSpan.Layer(path(0 to 0, 0 to 1), listOf(0, 175, 999, 956), sideways = false),
        )
        assertEquals(setOf(0), ScrollSpan.behind(stack))
        assertEquals(listOf(0, 175, 999, 956), ScrollSpan.pick(elements(stack), vertical = true)!!.bounds)
    }

    @Test
    fun `columns side by side, nested lists and small popups hide nothing`() {
        val page = path(0 to 0)
        assertTrue(ScrollSpan.behind(listOf(
            ScrollSpan.Layer(page + path(1 to 0), listOf(0, 100, 250, 999), sideways = false),
            ScrollSpan.Layer(page + path(2 to 1), listOf(250, 100, 999, 999), sideways = false),
        )).isEmpty())
        assertTrue(ScrollSpan.behind(listOf(
            ScrollSpan.Layer(page, listOf(0, 0, 999, 999), sideways = false),
            ScrollSpan.Layer(page + path(1 to 0), listOf(43, 97, 957, 999), sideways = false),
        )).isEmpty())
        assertTrue(ScrollSpan.behind(listOf(
            ScrollSpan.Layer(page + path(1 to 0), listOf(0, 100, 999, 999), sideways = false),
            ScrollSpan.Layer(page + path(2 to 1), listOf(300, 200, 700, 380), sideways = false),
        )).isEmpty())
    }

    @Test fun withoutAKnownAreaTheMiddleBandTheFingerSweepsIsWatched() {
        assertEquals("屏顶的轮播图不在里面", listOf(100, 250, 900, 750), ScrollSpan.swept(vertical = true))
        assertEquals(listOf(200, 650, 999, 999), ScrollSpan.swept(vertical = true, x = 600, y = 900))
        assertEquals("横滑只看那一行", listOf(250, 200, 750, 400), ScrollSpan.swept(vertical = false, x = 500, y = 300))
    }
}
