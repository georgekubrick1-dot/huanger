package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 夹具 `home-grid/` 是四台真机(三星 S23、红米 13r、vivo、荣耀)上闲晃自己读到的桌面节点
 * 应用名已换成中性的「项 N」,页码说明原样保留。
 */
internal object HomeFixture {
    fun load(name: String): ScreenSnapshot {
        val text = requireNotNull(HomeFixture::class.java.getResourceAsStream("/home-grid/$name.json")) { name }.bufferedReader().readText()
        val o = Json.parseToJsonElement(text).jsonObject
        val pkg = o.getValue("packageName").jsonPrimitive.content
        fun node(e: JsonObject): UiTreeNode = UiTreeNode(
            role = "View",
            bounds = (e["b"] as? JsonArray)?.map { it.jsonPrimitive.content.toInt() } ?: emptyList(),
            text = (e["t"] as? JsonPrimitive)?.content,
            description = (e["d"] as? JsonPrimitive)?.content,
            clickable = e["c"] != null,
            selected = e["s"] != null,
            children = (e["k"] as? JsonArray)?.map { node(it.jsonObject) } ?: emptyList(),
        )
        val windows = o.getValue("windows").jsonArray.mapIndexed { i, w ->
            val wo = w.jsonObject
            UiWindowTree(i, wo.getValue("type").jsonPrimitive.content, 0, null, (wo["packageName"] as? JsonPrimitive)?.content,
                active = false, focused = false, nodes = wo.getValue("nodes").jsonArray.map { node(it.jsonObject) })
        }
        return ScreenSnapshot("p1", pkg, emptyList(), 1080, 2340, windows = windows, launcher = true)
    }
}

@org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)")
class HomeGridTest {
    private fun grid(name: String) = requireNotNull(HomeGrid.of(HomeFixture.load(name))) { name }
    private fun HomeGrid.Grid.emptyCells() = empty.map { "r${it.row}c${it.column}" }
    private fun HomeGrid.Grid.row(r: Int) = cells.filter { it.row == r }.map { it.occupant?.name }

    @Test fun samsungPageWithWidgetsListsFreeCellsAroundThem() {
        val g = grid("s23-p1")
        assertEquals(4 to 6, g.columns to g.rows)
        assertEquals(HomeGrid.Page(1, 4), g.page)
        // 天气小组件占第 3、4 排中间两列,搜索小组件占第 5 排整排,图标在第 6 排
        assertEquals(listOf("r1c1", "r1c2", "r1c3", "r1c4", "r2c1", "r2c2", "r2c3", "r2c4", "r3c1", "r3c4", "r4c1", "r4c4"), g.emptyCells())
        assertEquals(1, g.row(5).distinct().size)
        assertTrue(g.row(6).none { it == null })
        assertEquals(4, g.dock.size)
        // 每格中心可以直接当落点
        assertEquals(listOf(154, 385, 616, 848), g.cells.filter { it.row == 1 }.map { it.x })
        assertEquals(listOf(119, 245, 371, 497, 623, 749), g.cells.filter { it.column == 1 }.map { it.y })
    }

    /** 验证报告阻塞 1:三星第 2 页共 6 排,模型把第 5 排当成最下面一排;第 6 排整排是空的。 */
    @Test fun samsungFullPageShowsTheEmptyBottomRow() {
        val g = grid("s23-p2")
        assertEquals(listOf("r6c1", "r6c2", "r6c3", "r6c4"), g.emptyCells())
        assertEquals(HomeGrid.Page(2, 4), g.page)
    }

    @Test fun samsungTwoRowWidgetOccupiesItsCells() {
        val g = grid("s23-p3")
        assertEquals(g.row(3), g.row(4))
        assertEquals(1, g.row(3).distinct().size)
        assertEquals(listOf("r2c2", "r2c3", "r2c4", "r5c1", "r5c2", "r5c3", "r5c4", "r6c1", "r6c2", "r6c3", "r6c4"), g.emptyCells())
    }

    /** 小米:工作区容器铺满整屏,行数靠页码滑块和底栏卡住;时钟小组件占头两排,第 3、4 排空着(和截图一致)。 */
    @Test fun xiaomiRowsAreBoundedByThePagerAndDock() {
        val g = grid("13r-p1")
        assertEquals(4 to 7, g.columns to g.rows)
        assertEquals(HomeGrid.Page(1, 3), g.page)
        assertEquals(listOf("r3c1", "r3c2", "r3c3", "r3c4", "r4c1", "r4c2", "r4c3", "r4c4", "r5c1"), g.emptyCells())
        assertEquals(5, g.dock.size)
        assertEquals(listOf("r7c3", "r7c4"), grid("13r-p2").emptyCells())
    }

    /** 小米编辑态:整页缩小,上下还有几排没有依据,只列有图标的那几排,并说明。 */
    @Test fun shrunkPageListsOnlyTheRowsBetweenIcons() {
        val g = grid("13r-p3")
        assertTrue(g.shrunk)
        assertEquals(4 to 3, g.columns to g.rows)
        assertTrue("note" in HomeGrid.json(HomeFixture.load("13r-p3"))!!)
        assertTrue(!grid("13r-p1").shrunk && !grid("s23-p1").shrunk && !grid("vivo-p1").shrunk && !grid("honor-a").shrunk)
    }

    /** vivo:图标的框比格子窄(列距 228、框宽 200),列距按相邻图标的间距算;只有右边两列有图标时也补得出左边两列。 */
    @Test fun vivoColumnsComeFromIconSpacing() {
        val g = grid("vivo-p1")
        assertEquals(4 to 7, g.columns to g.rows)
        assertEquals(listOf(158, 386, 614, 842), g.cells.filter { it.row == 1 }.map { it.x })
        assertTrue(g.empty.isEmpty())
        assertEquals(HomeGrid.Page(1, 4), g.page)
        // 和截图一致:第 5 排第 1 格、第 6 排第 3 格空着
        assertEquals(listOf("r5c1", "r6c3"), grid("vivo-p2").emptyCells())
        assertEquals(20, grid("vivo-p3").empty.size)
        assertEquals(HomeGrid.Page(4, 4), grid("vivo-p4").page)
    }

    /** 荣耀:滚动容器上的「第 1 屏,共 3 屏」翻到哪页都不变,不当页码用;网格照给。 */
    @Test fun honorStalePageLabelIsNotTrusted() {
        for (name in listOf("honor-a", "honor-b", "honor-c")) {
            val g = grid(name)
            assertNull(name, g.page)
            assertEquals(name, 4 to 6, g.columns to g.rows)
            assertTrue(name, "page" !in HomeGrid.json(HomeFixture.load(name))!!)
        }
        assertEquals(listOf("r4c4", "r6c1", "r6c2", "r6c3", "r6c4"), grid("honor-a").emptyCells())
        assertTrue(grid("honor-b").empty.isEmpty())
    }

    /** 不是桌面页(打开着的文件夹、小组件列表、长按菜单)时不给网格,不猜。 */
    @Test fun nonHomePagesGiveNoGrid() {
        for (name in listOf("s23-other", "13r-other", "vivo-other", "honor-open")) assertNull(name, HomeGrid.of(HomeFixture.load(name)))
    }

    @Test fun jsonListsLayoutEmptyCellsAndDock() {
        val j = HomeGrid.json(HomeFixture.load("13r-p2"))!!
        assertEquals("\"2/3\"", j["page"].toString())
        assertEquals("[\"r7c3 [618,751]\",\"r7c4 [853,751]\"]", j["empty"].toString())
        assertEquals(7, (j["layout"] as JsonArray).size)
        assertTrue((j["layout"] as JsonArray).last().toString().endsWith("| (empty) | (empty)\""))
        assertEquals(5, (j["dock"] as JsonArray).size)
    }

    @Test fun cellAtNamesTheCellUnderAPoint() {
        val g = grid("s23-p2")
        assertEquals("r6c1 [154,749]", g.where(154, 749))
        assertEquals("r1c1 [150,120]", g.where(150, 120))
        assertTrue(g.where(g.dock[0].centerX, g.dock[0].centerY).startsWith("dock "))
    }

    @Test fun screenBoxesTellWhatIsUnderAPoint() {
        val s = HomeFixture.load("s23-p1")
        val boxes = ScreenBoxes.of(s)
        val g = grid("s23-p1")
        // 空格上没有东西;图标格上是那个图标;小组件里是小组件(不是它里面的字)
        assertNull(ScreenBoxes.at(boxes, 154, 119))
        assertEquals(g.row(6)[0], ScreenBoxes.at(boxes, 154, 749)?.name)
        assertEquals(g.row(3)[1], ScreenBoxes.at(boxes, 500, 430)?.name)
    }
}
