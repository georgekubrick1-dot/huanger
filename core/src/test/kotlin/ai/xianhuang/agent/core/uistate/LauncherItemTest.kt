package ai.xianhuang.agent.core.uistate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 桌面上删掉的东西按位置核对(复验3 vivo_c4b、honor_c4b、13r_c4b_2、vivo_del2:实际删成了,结尾却写「这一步没能确认」;
 * 13r 同一页两个同名小组件,按文字核不了),和确认卡上带位置的对象(13r_c4b)。夹具是真机桌面节点(见 [HomeFixture])。
 */
class LauncherItemTest {
    private fun page(name: String = "13r-p2") = HomeFixture.load(name)
    private fun icons(s: ScreenSnapshot) = HomeGrid.of(s)!!.cells.mapNotNull { it.occupant }.distinct()

    private fun same(n: UiTreeNode, b: ScreenBoxes.Box) = n.bounds == listOf(b.left, b.top, b.right, b.bottom)
    private fun inside(n: UiTreeNode, b: ScreenBoxes.Box) =
        n.bounds.size == 4 && n.bounds[0] >= b.left && n.bounds[1] >= b.top && n.bounds[2] <= b.right && n.bounds[3] <= b.bottom

    /** 去掉 [b] 那一块。 */
    private fun ScreenSnapshot.without(b: ScreenBoxes.Box): ScreenSnapshot {
        fun prune(n: UiTreeNode): UiTreeNode? = if (same(n, b)) null else n.copy(children = n.children.mapNotNull(::prune))
        return copy(windows = windows.map { w -> w.copy(nodes = w.nodes.mapNotNull(::prune)) })
    }

    /** 把 [b] 那一块改名。 */
    private fun ScreenSnapshot.renamed(b: ScreenBoxes.Box, name: String): ScreenSnapshot {
        fun re(n: UiTreeNode): UiTreeNode {
            val kids = n.children.map(::re)
            return if (inside(n, b) && ScreenBoxes.label(n) != null) n.copy(text = name, description = null, children = kids) else n.copy(children = kids)
        }
        return copy(windows = windows.map { w -> w.copy(nodes = w.nodes.map(::re)) })
    }

    // 复验4 honor_c4b_1 原句:phone_gesture {"durationMs":1200,"paths":[[[730,600],[730,601]]]} 是长按;滑动、多指、短按不是
    @Test fun gestureHeldInPlaceIsALongPress() {
        assertEquals(730 to 600, LauncherItem.stillPress(listOf(listOf(730 to 600, 730 to 601)), 1200))
        assertNull(LauncherItem.stillPress(listOf(listOf(730 to 600, 730 to 601)), 300))
        assertNull(LauncherItem.stillPress(listOf(listOf(730 to 600, 730 to 601)), null))
        assertNull(LauncherItem.stillPress(listOf(listOf(85 to 980, 500 to 600)), 1200))
        assertNull(LauncherItem.stillPress(listOf(listOf(300 to 500, 300 to 501), listOf(600 to 500, 600 to 501)), 1200))
        assertNull(LauncherItem.stillPress(emptyList(), 1200))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun heldItemKnowsItsPageAndCell() {
        val s = page()
        val grid = HomeGrid.of(s)!!
        val cell = grid.cells.first { it.occupant != null }
        val h = LauncherItem.held(s, cell.x, cell.y, step = 3)!!
        assertEquals(cell.occupant!!.name, h.name)
        assertEquals(cell.row, h.row)
        assertEquals(cell.column, h.column)
        assertEquals(grid.page, h.page)
        assertTrue(h.label!!, h.label!!.startsWith("第 ${grid.page!!.number} 页第 ${cell.row} 排第 ${cell.column} 列的「"))
        // 空白处、不是桌面、不是正常桌面页:不记
        val blank = grid.empty.first()
        assertNull(LauncherItem.held(s, blank.x, blank.y, 3))
        // 点的是没名字的壳、中心落在里面几段字之间:取壳里离中心最近的那一段,之后看的是那一段
        val o = cell.occupant!!
        val shell = listOf(o.left - 5, o.top - 5, blank.x.coerceAtLeast(o.right + 5), blank.y.coerceAtLeast(o.bottom + 5))
        val inShell = LauncherItem.held(s, blank.x, blank.y, 3, within = shell)
        if (ScreenBoxes.at(ScreenBoxes.of(s), blank.x, blank.y) == null && inShell != null) {
            assertTrue(ScreenBoxes.of(s).any { it.contains(inShell.x, inShell.y) })
            assertEquals(false, LauncherItem.gone(inShell, s))
        }
        assertNull(LauncherItem.held(s.copy(launcher = false), cell.x, cell.y, 3))
        assertNull(LauncherItem.held(page("13r-other"), 500, 400, 3))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun removedItemIsGoneAndAnUntouchedPageIsNot() {
        val s = page()
        val b = icons(s).first()
        val h = LauncherItem.held(s, b.centerX, b.centerY, 3)!!
        assertEquals(false, LauncherItem.gone(h, s))
        assertEquals(true, LauncherItem.gone(h, s.without(b)))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun twoItemsWithTheSameNameAreToldApartByPlace() {
        val s0 = page()
        val (a, b) = icons(s0).let { it[0] to it[1] }
        // 13r:同一页两个同名的「时钟」
        val s = s0.renamed(a, "时钟").renamed(b, "时钟")
        val h = LauncherItem.held(s, b.centerX, b.centerY, 3)!!
        assertEquals("时钟", h.name)
        // 删的是按下的那一个:另一个同名的还在,照样算删掉了
        assertEquals(true, LauncherItem.gone(h, s.without(b)))
        // 删成了另一个:按下的那一个还在原处
        assertEquals(false, LauncherItem.gone(h, s.without(a)))
        // 两张卡上的说法不一样
        val other = LauncherItem.held(s, a.centerX, a.centerY, 3)!!
        assertTrue(h.label != other.label)
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun anotherPageADialogOrAShrunkPageSaysNothing() {
        val s = page()
        val b = icons(s).first()
        val h = LauncherItem.held(s, b.centerX, b.centerY, 3)!!
        assertNull(LauncherItem.gone(h, null))
        assertNull(LauncherItem.gone(h, page("13r-p1")))
        assertNull(LauncherItem.gone(h, page("13r-p3")))
        assertNull(LauncherItem.gone(h, page("13r-other")))
        assertNull(LauncherItem.gone(h, s.without(b).copy(launcher = false)))
        assertNull(LauncherItem.gone(h, s.without(b).copy(packageName = "com.other")))
        // 确认框盖着:应用窗口里只剩框上的几个字(荣耀「是否移除“时钟”小工具?」)
        val dialog = s.copy(windows = s.windows.map { w -> w.copy(nodes = listOf(
            UiTreeNode("TextView", listOf(108, 727, 892, 760), text = "是否移除“时钟”小工具？"),
            UiTreeNode("Button", listOf(97, 875, 483, 928), text = "取消", clickable = true),
            UiTreeNode("Button", listOf(517, 875, 902, 928), text = "移除", clickable = true))) })
        assertNull(LauncherItem.gone(h, dialog))
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun otherLaunchersWorkTheSameWay() {
        for (name in listOf("s23-p2", "vivo-p2", "honor-a")) {
            val s = page(name)
            val b = icons(s).first()
            val h = assertNotNull(name, LauncherItem.held(s, b.centerX, b.centerY, 1)).let { LauncherItem.held(s, b.centerX, b.centerY, 1)!! }
            assertEquals(name, false, LauncherItem.gone(h, s))
            assertEquals(name, true, LauncherItem.gone(h, s.without(b)))
        }
    }

    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun cardTargetCarriesThePlaceAndNothingFromOtherWidgets() {
        val s0 = page()
        val (a, b) = icons(s0).let { it[0] to it[1] }
        val s = s0.renamed(a, "时钟").renamed(b, "时钟")
        val h = LauncherItem.held(s, b.centerX, b.centerY, step = 3)!!
        val said = "桌面上的时钟小组件（下排那个，13:45 / 12月19日 周六 / 小雪 2℃）"
        val card = LauncherItem.onCard(h, 4, h.app, said)
        assertEquals(h.label, card)
        assertTrue(card, "小雪" !in card && "13:45" !in card && "时钟" in card && "第" in card)
        // 隔久了、别的 App、没长按过:照模型写的
        assertEquals(said, LauncherItem.onCard(h, 3 + LauncherItem.STEPS + 1, h.app, said))
        assertEquals(said, LauncherItem.onCard(h, 4, "com.other", said))
        assertEquals(said, LauncherItem.onCard(null, 4, h.app, said))
        // 名字是会变的字(小组件上的时刻):不拿它当名字,位置加在模型写的前面
        val clock = LauncherItem.held(s0.renamed(b, "13:45"), b.centerX, b.centerY, 3)!!
        assertEquals("", clock.name)
        assertEquals("${clock.where}:$said", LauncherItem.onCard(clock, 4, clock.app, said))
    }
}
