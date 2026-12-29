package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「相对任务开始时的变动」(复验:6 次报告说错)。屏用 [SimLauncher] 造。 */
class HomeLedgerTest {
    private fun pages() = mutableListOf(
        mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (3 to 3) to "丙", (4 to 1) to "子", (4 to 2) to "丑"),
        mutableMapOf((1 to 1) to "时钟", (1 to 2) to "丁", (2 to 1) to "戊", (4 to 4) to "己", (5 to 1) to "寅"),
        mutableMapOf((1 to 1) to "庚", (1 to 2) to "辛", (2 to 2) to "壬", (3 to 1) to "卯", (3 to 2) to "辰"),
    )
    private fun ledger() = HomeLedger(history = null)
    private fun SimLauncher.at(p: Int): ScreenSnapshot { page = p; return shown() }
    private fun list(o: JsonObject?, key: String) = (((o!![HomeLedger.SINCE] as JsonObject)[key]) as JsonArray).map { (it as JsonPrimitive).content }

    @Test fun nothingChangedSaysSo() {
        val sim = SimLauncher(pages()); val l = ledger()
        assertNull(l.json())
        l.note(sim.at(1)); l.note(sim.at(2)); l.note(sim.at(1))
        assertEquals(JsonPrimitive(HomeLedger.NONE), l.json()!![HomeLedger.SINCE])
        assertTrue(l.lines().isEmpty())
    }

    @Test fun reportsAMoveWithinAPageAndAcrossPages() {
        val sim = SimLauncher(pages()); val l = ledger()
        l.note(sim.at(1)); l.note(sim.at(2)); l.note(sim.at(3))
        sim.pages[1].remove(1 to 1); sim.pages[2][2 to 1] = "时钟"      // 第 2 页 → 第 3 页
        sim.pages[0].remove(3 to 3); sim.pages[0][6 to 4] = "丙"       // 同页换格
        l.note(sim.at(2)); l.note(sim.at(3)); l.note(sim.at(1))
        assertEquals(setOf("时钟: p2 r1c1 -> p3 r2c1", "丙: p1 r3c3 -> p1 r6c4"), list(l.json(), "moved").toSet())
        assertEquals(listOf("moved: 时钟: p2 r1c1 -> p3 r2c1", "moved: 丙: p1 r3c3 -> p1 r6c4").toSet(), l.lines().toSet())
    }

    /** 没重读原来那一页也不能说「既在原处又在新处」:跨页拖动后工具告诉账本带走了什么。 */
    @Test fun aCarriedItemLeavesItsOldPageWithoutARead() {
        val sim = SimLauncher(pages()); val l = ledger()
        l.note(sim.at(2))
        sim.pages[1].remove(1 to 1); sim.pages[2][2 to 1] = "时钟"
        l.carriedAway("时钟")
        l.note(sim.at(3))
        // 第 3 页是第一次读到:时钟是带过来的,不算它原有的
        assertEquals(listOf("时钟: p2 r1c1 -> p3 r2c1"), list(l.json(), "moved"))
    }

    /** 并成文件夹:两个都不见了,原处多了个文件夹——副作用要列出来(复验 S23:说「其它图标没动」,实际并了文件夹)。 */
    @Test fun aMergeShowsAsGoneAndNew() {
        val sim = SimLauncher(pages()); val l = ledger()
        l.note(sim.at(2))
        sim.pages[1].remove(1 to 1); sim.pages[1][1 to 2] = "文件夹"
        l.note(sim.at(2))
        val j = l.json()
        assertEquals(setOf("时钟 (was at p2 r1c1)", "丁 (was at p2 r1c2)"), list(j, "noLongerSeen").toSet())
        assertEquals(listOf("文件夹 at p2 r1c2 (where 丁 was)"), list(j, "new"))
    }

    @Test fun pageCountChangeAndSameNamedItems() {
        val p = pages(); p[0][5 to 1] = "时钟"
        val sim = SimLauncher(p); val l = ledger()
        l.note(sim.at(1)); l.note(sim.at(2))
        // 第 1 页的那个时钟没动,第 2 页的删了;又多出一页
        sim.pages[1].remove(1 to 1); sim.pages += mutableMapOf((1 to 1) to "新")
        l.note(sim.at(2)); l.note(sim.at(1))
        val j = l.json()
        assertEquals(listOf("时钟 (was at p2 r1c1)"), list(j, "noLongerSeen"))
        assertEquals(JsonPrimitive("3 -> 4"), (j!![HomeLedger.SINCE] as JsonObject)["pages"])
    }

    /** 荣耀读不到页码:按内容认页;挪走一个图标之后还认得出是同一页。 */
    @Test fun unnumberedPagesAreMatchedByContent() {
        val sim = SimLauncher(pages(), numbered = false); val l = ledger()
        l.note(sim.at(1)); l.note(sim.at(2)); l.note(sim.at(3))
        sim.pages[1].remove(4 to 4); sim.pages[2][5 to 5 - 1] = "己"
        l.note(sim.at(2)); l.note(sim.at(3))
        val moved = list(l.json(), "moved")
        assertEquals(1, moved.size)
        assertTrue(moved[0], moved[0].startsWith("己: page «时钟, 丁» r4c4 -> page «庚, 辛» r5c4"))
        assertFalse(l.unsure)
        // 读不到页码也说得出此刻在读过的哪一页上
        assertEquals(JsonPrimitive("page «庚, 辛»"), l.json()!!["pageShown"])
        l.note(sim.at(2))
        assertEquals(JsonPrimitive("page «时钟, 丁»"), l.json()!!["pageShown"])
    }

    /** 认不准是哪一页(和两页都半像):这一屏不记,并说明清单可能不全——不给错的。 */
    @Test fun anUnmatchablePageIsNotRecorded() {
        val sim = SimLauncher(pages(), numbered = false); val l = ledger()
        l.note(sim.at(1)); l.note(sim.at(2))
        val odd = SimLauncher(mutableListOf(mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (2 to 1) to "时钟", (2 to 2) to "丁", (3 to 1) to "丙", (3 to 2) to "戊")), numbered = false)
        l.note(odd.shown())
        assertTrue(l.unsure)
        assertEquals(JsonPrimitive(HomeLedger.NONE), l.json()!![HomeLedger.SINCE])
        assertTrue("note" in l.json()!!)
    }

    /** 开着的文件夹、别的 App 的屏不记。 */
    @Test fun onlySpreadOutHomePagesCount() {
        val sim = SimLauncher(pages(), page = 2, folder = mutableMapOf("提示" to (400 to 460), "钱包" to (600 to 460))); val l = ledger()
        l.note(sim.shown())
        assertFalse(l.started)
        l.note(SimLauncher(pages()).shown().copy(launcher = false))
        assertFalse(l.started)
    }

    /** 「把刚才加的小组件删掉」是另一个任务:上一个任务的变动带过来,过了时限的不带,自己的不算。 */
    @Test fun earlierTasksChangesAreCarriedOver() {
        val history = HomeHistory(); var now = 1_000_000L
        val sim = SimLauncher(pages())
        val first = HomeLedger(history) { now }
        first.note(sim.at(3))
        sim.pages[2][5 to 1] = "时钟 小组件"
        first.note(sim.at(3))
        assertNull(first.json()!![HomeLedger.EARLIER])
        now += 3 * 60_000
        val second = HomeLedger(history) { now }
        // 还没读到那一页:核对不了,不给
        assertNull(second.json())
        second.note(sim.at(3))
        val earlier = (second.json()!![HomeLedger.EARLIER] as JsonArray).map { (it as JsonPrimitive).content }
        assertEquals(listOf("3 min ago, new: 时钟 小组件 at p3 r5c1"), earlier)
        now += HomeHistory.KEEP_MS
        assertNull(HomeLedger(history) { now }.json())
    }

    /** 之前的任务留下的变动要和现状对得上才给(复验3:用 adb 还原过的挪动,后面的任务里仍被列出来)。 */
    @Test fun earlierChangesThatNoLongerHoldAreNotListed() {
        val history = HomeHistory(); var now = 1_000_000L
        val sim = SimLauncher(pages())
        val first = HomeLedger(history) { now }
        first.note(sim.at(2)); first.note(sim.at(3))
        sim.pages[1].remove(1 to 1); sim.pages[2][5 to 1] = "时钟"
        first.note(sim.at(2)); first.note(sim.at(3))
        // 中间有人把它挪回去了
        sim.pages[2].remove(5 to 1); sim.pages[1][1 to 1] = "时钟"
        now += 60_000
        val second = HomeLedger(history) { now }
        second.note(sim.at(2)); second.note(sim.at(3))
        assertNull(second.json()!![HomeLedger.EARLIER])
    }

    /**
     * 编辑态下整页缩小、两边露出邻页(荣耀):推出来的网格列数不一样,不是正常铺开的桌面页,不记——
     * 复验3 honor_c4a 十几个没动的图标被记成「挪了」、编辑菜单的按钮记成「新增」。
     */
    @Test fun aScreenWhoseGridDoesNotMatchTheNormalPageIsNotRecorded() {
        val sim = SimLauncher(pages()); val l = ledger()
        l.note(sim.at(1))
        val normal = sim.shown()
        // 同一页缩成 6 列宽的样子:每个图标缩到 2/3,整体右移,两边各多出一列邻页的东西,底栏换成编辑菜单
        fun squeeze(n: UiTreeNode) = n.copy(bounds = listOf(n.bounds[0] * 2 / 3 + 166, n.bounds[1] * 2 / 3 + 120, n.bounds[2] * 2 / 3 + 166, n.bounds[3] * 2 / 3 + 120))
        val nodes = normal.windows[0].nodes
        val grid = nodes.filter { it.bounds[1] < 780 }.map(::squeeze)
        val neighbours = listOf(UiTreeNode("View", listOf(0, 193, 160, 266), text = "邻页甲", clickable = true), UiTreeNode("View", listOf(834, 193, 994, 266), text = "邻页乙", clickable = true))
        val menu = listOf("壁纸", "窗口小工具", "桌面设置").mapIndexed { i, n -> UiTreeNode("View", listOf(i * 333 + 40, 860, i * 333 + 290, 960), text = n, clickable = true) }
        val edit = normal.copy(windows = listOf(normal.windows[0].copy(nodes = grid + neighbours + menu)))
        assertFalse(l.readable(edit))
        assertNull(l.note(edit))
        assertTrue(l.lines().isEmpty())
    }

    /** 同一个文件夹里面多了一个,读出来的字变了(vivo):还是它,不算「没了一个、多了一个」;核对过放进去的写「进了哪个文件夹」。 */
    @Test fun aFolderWhoseCountChangedIsTheSameFolderAndFiledItemsSaySo() {
        val p = pages(); p[1][3 to 3] = "文件夹-工具2个应用"
        val sim = SimLauncher(p); val l = ledger()
        l.note(sim.at(2))
        sim.pages[1].remove(1 to 2); sim.pages[1][3 to 3] = "文件夹-工具3个应用"
        l.filed("丁", "工具")
        l.note(sim.at(2))
        val d = l.diff()
        assertEquals(listOf("丁: p2 r1c2 -> folder 「工具」"), d.moved)
        assertTrue(d.gone.isEmpty() && d.added.isEmpty())
        assertEquals(listOf(HomeLedger.Kind.Filed), d.changes.map { it.kind })
        assertTrue(l.find("工具").single().name.startsWith("文件夹-工具"))
    }

    /** 任务开始时没有的文件夹是本任务里才出现的(里面个数变了还是它);开始就有的不是。 */
    @Test fun aFolderThatWasNotThereAtTheStartIsNewThisTask() {
        val p = pages(); p[1][3 to 3] = "文件夹-工具2个应用"
        val sim = SimLauncher(p); val l = ledger()
        assertFalse(l.newThisTask("文件夹-社交2个应用"))
        l.note(sim.at(2))
        assertFalse(l.newThisTask("文件夹-工具3个应用"))
        assertTrue(l.newThisTask("文件夹-社交2个应用"))
        sim.pages[1][1 to 2] = "文件夹-社交2个应用"
        l.note(sim.at(2))
        assertTrue(l.newThisTask("文件夹-社交3个应用"))
    }

    /** 一样东西读出同名的几块(13r 的文件夹:整格、图标、字):算一样;分开在两处的同名东西不算。 */
    @Test fun sameNamedBoxesStackedOnOneCellAreOneThing() {
        fun box(l: Int, t: Int, r: Int, b: Int) = ScreenBoxes.of(ScreenSnapshot("s", "x", emptyList(), 1000, 1000, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "x", active = true, focused = true, nodes = listOf(UiTreeNode("View", listOf(l, t, r, b), text = "效率办公", clickable = true)))))).single()
        val cell = box(260, 390, 500, 500); val icon = box(310, 400, 450, 470); val label = box(260, 480, 500, 510)
        assertEquals(cell, HomeNames.oneThing(listOf(icon, cell, label)))
        assertNull(HomeNames.oneThing(listOf(cell, box(510, 390, 750, 500))))
        assertNull(HomeNames.oneThing(listOf(cell)))
    }

    /** 小米的角标读进了名字、清单里的名字截短过:都认得出是同一样。 */
    @Test fun badgedAndTruncatedNamesAreTheSameItem() {
        assertEquals("效率办公", HomeNames.title("效率办公：3条消息未读"))
        assertTrue(HomeNames.same("效率办公：3条消息未读", "效率办公"))
        assertEquals(HomeNames.ident("效率办公：3条消息未读"), HomeNames.ident("效率办公：12条消息未读"))
        assertTrue(HomeNames.same("13500001111短信转发", HomeGrid.shown("13500001111短信转发")))
        assertFalse(HomeNames.same("13500001111短信转发", "短信"))
        assertEquals("工具", HomeNames.title("文件夹-工具10个应用"))
    }

    /** 逐页翻全之后,读不到页码的桌面也知道第几页、从哪页到哪页翻几下。 */
    @Test fun aCompleteSweepNumbersUnnumberedPages() {
        val sim = SimLauncher(pages(), numbered = false); val l = ledger()
        val keys = (1..3).map { l.note(sim.at(it))!! }
        assertNull(l.numberOf(keys[2]))
        l.swept(keys, complete = true)
        assertEquals(3, l.numberOf(keys[2]))
        assertEquals(-2, l.steps(keys[2], keys[0]))
        assertEquals("p2", l.shownPage(keys[1]))
        l.note(sim.at(2))
        assertEquals(JsonPrimitive("p2"), l.json()!!["pageShown"])
    }

    /** 三星的第 4 页一个图标都没有(真实节点):读过别的页之后认成空页、照记。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun aRealEmptySamsungPageIsRecorded() {
        val l = ledger()
        assertEquals("p3", l.note(HomeFixture.load("s23-p3")))
        assertEquals("p4", l.note(HomeFixture.load("s23-p4-empty")))
        assertTrue(l.on("p4").isEmpty())
        assertTrue(l.lines().toString(), l.lines().isEmpty())
        // 没读过正常页(不知道底栏是什么)时不认
        assertNull(ledger().note(HomeFixture.load("s23-p4-empty")))
    }
}
