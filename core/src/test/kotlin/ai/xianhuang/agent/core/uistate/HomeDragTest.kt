package ai.xianhuang.agent.core.uistate

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 一台假桌面(4 列 × 6 排,屏 1000×1000,像素就是千分位),照真机上量到的脾气做:
 * - 手指贴着左右边缘每满 [turnMs] 翻一页(一直贴着就一直翻,翻过最后一页会新建空白页)——S23、13r、vivo、荣耀都这样,只是快慢不同;
 * - [shrinks]:一拿起图标整页朝底部中间缩小(小米),读屏读到的是缩小后的位置,松手按缩小后的格子落;
 * - [numbered] 为 false:读不到页码(荣耀);
 * - 打开着的文件夹:手指移到面板外满 [closeMs] 才收起,露出桌面页;
 * - [folders]:桌面页上的文件夹(读出来和小米一样:一块带名字的,里面图标、名字各一块同名)。拿着东西在它上面停够 [opensMs] 它就自己打开,
 *   松手时东西不在它的格子里就回原处(13r 实测)。
 */
internal class SimLauncher(
    val pages: MutableList<MutableMap<Pair<Int, Int>, String>>,
    var page: Int = 1,
    private val turnMs: Long = 700,
    private val shrinks: Boolean = false,
    private val numbered: Boolean = true,
    private val edges: Boolean = true,
    /** 打开着的文件夹里的东西(名字 → 面板里的中心点);不是 null 时读屏读到的是文件夹面板。 */
    var folder: MutableMap<String, Pair<Int, Int>>? = null,
    private val closeMs: Long = 600,
    /** 文件夹面板自己带页码、图标排成几列(vivo):读屏推得出一张没有底栏的网格。 */
    private val folderPaged: Boolean = false,
    /** 荣耀的文件夹面板:铺满全屏,名字在最上面,最下面有一排推荐的图标,看着像底栏;手指移到名字那一行就收起(m2-honor-desk 之后 adb 实测)。 */
    private val folderAds: Boolean = false,
    /** 手指在左边等着的时候被挤到右边一格的那样东西(桌面给拖着的图标让位;手指一走就回去)。 */
    private val shoved: String? = null,
    /** 手指停在哪一片时 [shoved] 被挤开。 */
    private val shovedWhile: (Int, Int) -> Boolean = { x, _ -> x <= 300 },
    private val folders: Set<String> = emptySet(),
    /** 拿着东西停在文件夹上多久它自己打开(13r 桌面日志:到位后 870–888 毫秒)。 */
    private val opensMs: Long = 870,
    /** 读一次屏要多久(真机 300–900 毫秒):手指这段时间一直停在原处。 */
    private val lookMs: Long = 60,
    /** 按住之后手指要挪开多远才算拖起来、整页才缩(13r:只轻挪十几个像素读到的还是原样)。 */
    private val liftPx: Int = 0,
    /** 头几次松手桌面没收下,东西弹回原处。 */
    var refuses: Int = 0,
) : DragHand {
    companion object {
        const val COLS = 4; const val ROWS = 6
        const val W = 250; const val H = 110
        const val SCALE = 0.85; const val PIVOT_X = 500; const val PIVOT_Y = 850
        fun cx(c: Int) = (c - 1) * W + W / 2
        fun cy(r: Int) = 70 + (r - 1) * H + H / 2
        val PANEL = 300..620
        /** 自己打开的文件夹里第一样东西的正中。 */
        val PANEL_CELL = 250 to 450
    }

    private val titleTop = if (folderAds) 114 else PANEL.first
    private val inPanel = if (folderAds) 170..800 else PANEL
    var held: String? = null
    private var origin: Pair<Int, Int>? = null
    private var x = 0; private var y = 0
    private var edgeMs = 0L
    private var outsideMs = 0L
    var clock = 0L
    /** 在哪个文件夹上停久了、它自己打开了。 */
    var opened: String? = null
    /** 途中自己打开过的文件夹。 */
    val everOpened = ArrayList<String>()
    private var overMs = 0L
    val rests = ArrayList<Long>()
    var looks = 0
    var ups = 0
    /** 途中到过的页。 */
    val visited = ArrayList<Int>()

    private var pressedAt = 0 to 0
    private var lifted = false
    private val shrunk get() = shrinks && held != null && folder == null && (lifted || liftPx == 0)
    private fun sx(v: Int) = if (shrunk) (PIVOT_X + (v - PIVOT_X) * SCALE).toInt() else v
    private fun sy(v: Int) = if (shrunk) (PIVOT_Y + (v - PIVOT_Y) * SCALE).toInt() else v

    private fun node(name: String, l: Int, t: Int, r: Int, b: Int) = UiTreeNode("View", listOf(l, t, r, b), text = name, clickable = true)

    fun shown(): ScreenSnapshot {
        val nodes = ArrayList<UiTreeNode>()
        val f = folder
        val into = opened
        if (into != null) {
            // 停久了自己打开的文件夹:名字一行在上,里面的东西一格格在下
            // 小米拿着东西时屏幕顶上还有一条「卸载」(13r 实测)
            if (shrinks) nodes += node("卸载", 394, 71, 604, 111)
            nodes += node(into, 200, titleTop, 800, titleTop + 40)
            if (folderAds) listOf("里面的", "里面的二", "里面的三").forEachIndexed { i, n -> nodes += node(n, 155 + i * 230, 211, 385 + i * 230, 324) }
            else {
                nodes += node("里面的", PANEL_CELL.first - 60, PANEL_CELL.second - 50, PANEL_CELL.first + 60, PANEL_CELL.second + 50)
                nodes += node("里面的二", PANEL_CELL.first + 100, PANEL_CELL.second - 50, PANEL_CELL.first + 220, PANEL_CELL.second + 50)
            }
            if (folderAds) listOf("推荐一", "推荐二", "推荐三").forEachIndexed { i, n -> nodes += node(n, i * W + 25, 930, i * W + 225, 985) }
        } else if (f != null) {
            nodes += node("文件夹名", 400, titleTop, 600, titleTop + 40)
            f.forEach { (name, at) -> nodes += node(name, at.first - 60, at.second - 50, at.first + 60, at.second + 50) }
            if (folderAds) listOf("推荐一", "推荐二", "推荐三").forEachIndexed { i, n -> nodes += node(n, i * W + 25, 930, i * W + 225, 985) }
            if (folderPaged) nodes += UiTreeNode("SeekBar", listOf(0, 790, 999, 810), description = "第 1 页共 1 页")
        } else {
            for ((cell, name) in pages[page - 1]) {
                val col = if (name == shoved && held != null && shovedWhile(x, y)) cell.second + 1 else cell.second
                val l = (col - 1) * W; val t = 70 + (cell.first - 1) * H
                val inner = if (name in folders) listOf(node(name, sx(l + 40), sy(t + 8), sx(l + W - 40), sy(t + 70)), node(name, sx(l), sy(t + 78), sx(l + W), sy(t + H))) else emptyList()
                nodes += node(name, sx(l), sy(t), sx(l + W), sy(t + H)).copy(children = inner)
            }
            if (numbered) nodes += UiTreeNode("SeekBar", listOf(0, 790, 999, 810), description = "第 $page 页共 ${pages.size} 页")
            listOf("电话", "信息", "浏览器", "相机").forEachIndexed { i, n -> nodes += node(n, i * W + 25, 860, i * W + 225, 960) }
        }
        return ScreenSnapshot("s", "sim.launcher", emptyList(), 1000, 1000, launcher = true,
            windows = listOf(UiWindowTree(0, "application", 0, null, "sim.launcher", active = true, focused = true, nodes = nodes)))
    }

    private fun cellAt(px: Int, py: Int): Pair<Int, Int>? {
        // 松手按屏上此刻的格子(缩小着就是缩小后的)认
        for (r in 1..ROWS) for (c in 1..COLS) {
            val l = sx((c - 1) * W); val t = sy(70 + (r - 1) * H); val rr = sx(c * W); val b = sy(70 + r * H)
            if (px in l until rr && py in t until b) return r to c
        }
        return null
    }

    override suspend fun down(x: Int, y: Int) {
        this.x = x; this.y = y; pressedAt = x to y; lifted = false
        val f = folder
        if (f != null) {
            held = f.entries.firstOrNull { (_, at) -> kotlin.math.abs(at.first - x) <= 60 && kotlin.math.abs(at.second - y) <= 50 }?.key
        } else {
            val cell = cellAt(x, y)
            held = cell?.let { pages[page - 1][it] }
            origin = cell
            if (held != null) pages[page - 1].remove(cell)
        }
    }

    private fun atEdge() = edges && folder == null && held != null && (x >= 960 || x <= 40)

    private fun tick(ms: Long) {
        clock += ms
        val f = folder
        if (f == null && held != null && opened == null) {
            val over = cellAt(x, y)?.let { pages[page - 1][it] }?.takeIf { it in folders }
            overMs = if (over == null) 0 else overMs + ms
            if (over != null && overMs >= opensMs) { opened = over; everOpened += over }
        }
        if (opened != null && held != null) {
            // 小米的面板只比里面的格子多出一点边(13r:格子到 701,面板到 706)
            if (y !in (if (folderAds) inPanel else PANEL.first..510)) outsideMs += ms else outsideMs = 0
            if (outsideMs >= closeMs) { opened = null; overMs = 0; outsideMs = 0 }
            return
        }
        if (f != null && held != null) {
            if (y !in inPanel) outsideMs += ms else outsideMs = 0
            if (outsideMs >= closeMs) { f.remove(held); folder = null }
            return
        }
        if (!atEdge()) { edgeMs = 0; return }
        edgeMs += ms
        while (edgeMs >= turnMs) {
            edgeMs -= turnMs
            if (x >= 960) { if (page == pages.size) pages += mutableMapOf(); page++ } else if (page > 1) page--
            visited += page
        }
    }

    override suspend fun moveTo(x: Int, y: Int, ms: Long) {
        this.x = x; this.y = y; edgeMs = 0; overMs = 0; clock += ms
        if (kotlin.math.hypot((x - pressedAt.first).toDouble(), (y - pressedAt.second).toDouble()) >= liftPx) lifted = true
    }
    override suspend fun rest(ms: Long) { rests += ms; tick(ms) }
    override fun clock() = clock
    override suspend fun look(): ScreenSnapshot { looks++; tick(lookMs); return shown() }

    override suspend fun up() {
        ups++
        val name = held ?: return
        val f = folder
        if (f != null) { held = null; return }
        val cell = cellAt(x, y)
        val here = pages[page - 1]
        held = null
        val into = opened; opened = null
        when {
            refuses > 0 -> { refuses--; here[origin!!] = name }
            // 打开着:松在里面的格子上才放得进,松在标题、空处的弹回原处
            into != null -> if (x in 190..470 && y in 400..500) here.entries.first { it.value == into }.let { it.setValue("文件夹($into+$name)") } else here[origin!!] = name
            cell == null -> (origin ?: (1 to 1)).let { pages[0][it] = name }
            cell in here -> here[cell] = "文件夹(${here[cell]}+$name)"
            else -> here[cell] = name
        }
        // 拖动中临时多出来的空白页松手后消失
        while (pages.size > 1 && pages.last().isEmpty()) pages.removeAt(pages.size - 1)
        if (page > pages.size) page = pages.size
    }

    fun where(name: String): Pair<Int, Pair<Int, Int>>? {
        pages.forEachIndexed { i, p -> p.entries.firstOrNull { it.value == name }?.let { return (i + 1) to it.key } }
        return null
    }
}

class HomeDragTest {
    private fun threePages() = mutableListOf(
        mutableMapOf((1 to 1) to "甲", (1 to 2) to "乙", (3 to 3) to "丙"),
        mutableMapOf((1 to 1) to "时钟", (1 to 2) to "丁", (2 to 1) to "戊", (4 to 4) to "己"),
        mutableMapOf((1 to 1) to "庚", (1 to 2) to "辛", (2 to 2) to "壬"),
    )

    private fun plan(
        sim: SimLauncher, from: Pair<Int, Int>, to: HomeDrag.Target, toPage: DragArgs.Page? = null, hoverMs: Long? = null,
        profile: LauncherProfile = LauncherProfile.DEFAULT, grid: HomeGrid.Grid? = null, knownShift: GridShift.Map? = null, ontoNamed: Boolean = false,
        pageNames: List<Set<String>> = emptyList(), throughPanel: Boolean = false,
    ): HomeDrag.Plan {
        val before = sim.shown()
        return HomeDrag.Plan(before, SimLauncher.cx(from.second) to SimLauncher.cy(from.first), emptyList(), to, toPage, 700, 500, hoverMs, profile,
            grid ?: HomeGrid.of(before), knownShift, ontoNamed, pageNames, throughPanel)
    }

    @Test fun samePageDropLandsOnTheNamedCell() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Cell(6, 1)))
        assertTrue(o.dropped)
        assertEquals(2 to (6 to 1), sim.where("时钟"))
        assertEquals(0, o.turns); assertNull(o.shift); assertNull(o.releasedOn)
        assertEquals(1, sim.ups)
    }

    /** 小米:一拿起整页缩小。落点给的是没缩小时的格子,不换算就落高一排(复验 13r:24 次里 15 次)。 */
    @Test fun shrinkingLauncherStillLandsOnTheAskedCell() = runTest {
        for (row in 1..6) {
            val sim = SimLauncher(threePages(), page = 2, shrinks = true)
            val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Cell(row, 3)))
            assertTrue(o.dropped)
            assertEquals("row $row", 2 to (row to 3), sim.where("时钟"))
            assertNotNull(o.shift)
        }
        // 给坐标(格子中心)也一样换算
        val sim = SimLauncher(threePages(), page = 2, shrinks = true)
        HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(2), SimLauncher.cy(5))))
        assertEquals(2 to (5 to 2), sim.where("时钟"))
    }

    /** 小米上建文件夹:落在另一个图标上,要按缩小后的位置悬停够久。 */
    @Test fun droppingOntoAnIconAimsAtItsShrunkSpotAndHoversAsThisLauncherNeeds() = runTest {
        val sim = SimLauncher(threePages(), page = 2, shrinks = true)
        val profile = LauncherProfile.of("com.miui.home")
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(4)), profile = profile, ontoNamed = true))
        assertEquals("己", o.releasedOn)
        assertEquals("文件夹(己+时钟)", sim.pages[1][4 to 4])
        assertEquals(profile.ontoHoverMs, sim.rests.last())
        // 模型给了悬停时长就用它的
        val sim2 = SimLauncher(threePages(), page = 2)
        HomeDrag.run(sim2, plan(sim2, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(4)), hoverMs = 2_000, ontoNamed = true))
        assertEquals(2_000L, sim2.rests.last())
    }

    /**
     * 小米(13r 复验4 归类的真实布局,少了几格):「快手」上一排同一列是文件夹「热门」,要放进已有的「社交沟通」「影音视听」。
     * 文件夹在手指底下停久了会自己打开,这时松手东西回原处。原来有两处停过了头:
     * - 拿起后朝落点挪一小段就停着读屏,往上挪时停的地方正好是缩小后的「热门」(读屏慢的那次它开了,「快手」进了「热门」);
     * - 到了要放的文件夹上照建文件夹的 1.6 秒悬停(落在头两排、末两排的 13 次一次没进)。
     */
    @Test fun droppingIntoAnExistingFolderLetsGoBeforeItOpens() = runTest {
        fun pages() = mutableListOf(mutableMapOf((1 to 1) to "影音视听", (1 to 2) to "小米运动健康", (1 to 4) to "天气", (2 to 1) to "热门", (2 to 2) to "推荐", (3 to 1) to "快手",
            (3 to 2) to "网易邮箱", (3 to 4) to "短信转发", (5 to 1) to "社交沟通", (5 to 2) to "京东", (5 to 4) to "汽水音乐"))
        val folders = setOf("影音视听", "热门", "推荐", "社交沟通")
        fun sim() = SimLauncher(pages(), shrinks = true, folders = folders, lookMs = 860, liftPx = 30)
        val miui = LauncherProfile.of("com.miui.home")
        for ((name, row) in listOf("社交沟通" to 5, "影音视听" to 1)) for (hover in listOf(null, 5_000L)) {
            val sim = sim()
            val o = HomeDrag.run(sim, plan(sim, 3 to 1, HomeDrag.Target.Point(SimLauncher.cx(1), SimLauncher.cy(row)), hoverMs = hover, profile = miui, ontoNamed = true))
            assertTrue(o.problem, o.dropped)
            assertEquals("「${sim.everOpened}」自己打开了", "文件夹($name+快手)", sim.pages[0][row to 1])
        }
        // 落在别的 App 上照旧停够:停得短小米不建文件夹,反而挤乱一排
        val app = sim()
        HomeDrag.run(app, plan(app, 3 to 1, HomeDrag.Target.Point(SimLauncher.cx(2), SimLauncher.cy(5)), profile = miui, ontoNamed = true))
        assertEquals(miui.ontoHoverMs, app.rests.last())
        // 翻页过去放进文件夹:到了还要再读一眼,那一眼也算在停留里
        val far = SimLauncher(mutableListOf(pages()[0], mutableMapOf((1 to 1) to "微信", (1 to 2) to "闲鱼", (1 to 4) to "淘宝", (3 to 3) to "飞猪")), page = 2, shrinks = true, folders = folders, lookMs = 500, liftPx = 30)
        val o = HomeDrag.run(far, plan(far, 1 to 1, HomeDrag.Target.Named("社交沟通"), DragArgs.Page.Absolute(1), profile = miui, ontoNamed = true))
        assertTrue(o.problem, o.dropped)
        assertEquals("「${far.everOpened}」自己打开了", "文件夹(社交沟通+微信)", far.pages[0][5 to 1])
    }

    /**
     * 0.7.3.20 真机 f7-13r-desk:大众点评 → 时尚购物(第 1 排)、哔哩哔哩 / 携程旅行 → 临时测试(第 6 排)。到位后 870 毫秒文件夹自己打开,
     * 停 950 毫秒才松手,每次都松在刚打开的面板上,一次没进。哪一排都要在它打开之前松手,一眼屏都不多看。
     */
    @Test fun anExistingFolderIsLetGoWellBeforeItOpensOnEveryRow() = runTest {
        val miui = LauncherProfile.of("com.miui.home")
        for (row in 1..SimLauncher.ROWS) {
            val from = if (row == 3) 4 to 2 else 3 to 2
            val sim = SimLauncher(mutableListOf(mutableMapOf(from to "携程旅行", (row to 4) to "临时测试", (3 to 1) to "快手", (5 to 1) to "滴滴", (4 to 3) to "天气")),
                shrinks = true, folders = setOf("临时测试"), lookMs = 400, liftPx = 30)
            val o = HomeDrag.run(sim, plan(sim, from, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(row)), profile = miui, ontoNamed = true))
            assertTrue(o.problem, o.dropped); assertTrue(o.ontoFolder)
            assertEquals("第 $row 排", "文件夹(临时测试+携程旅行)", sim.pages[0][row to 4])
            assertEquals(emptyList<String>(), sim.everOpened)
        }
    }

    /** 停在文件夹上等它打开的走法(前一次没放进去时用):读到面板打开了,到里面的格子上才松手;不会自己打开的桌面照旧松在图标上。 */
    @Test fun throughThePanelTheItemIsLetGoOnACellInside() = runTest {
        for (opens in listOf(870L, 60_000L)) for (row in listOf(1, 6)) {
            val sim = SimLauncher(mutableListOf(mutableMapOf((3 to 2) to "携程旅行", (row to 4) to "临时测试", (3 to 1) to "快手", (5 to 1) to "滴滴")),
                shrinks = true, folders = setOf("临时测试"), lookMs = 400, liftPx = 30, opensMs = opens)
            val p = plan(sim, 3 to 2, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(row)), profile = LauncherProfile.of("com.miui.home"), ontoNamed = true, throughPanel = true)
            assertTrue(HomeDrag.run(sim, p).dropped)
            assertEquals("第 $row 排", "文件夹(临时测试+携程旅行)", sim.pages[0][row to 4])
            assertEquals(if (opens < 1_000) listOf("临时测试") else emptyList(), sim.everOpened)
        }
    }

    /**
     * 会缩小的桌面上,拿起来先停在自己那一格里读屏(那一格空着,停多久都没事),不停在别人头上;每一格都是。
     * 靠近缩小中心的几格几乎不动,也要先挪开一小段桌面才肯进入拖动。
     */
    @Test fun waitingAfterThePickUpStaysInItsOwnCell() = runTest {
        for (r in 1..SimLauncher.ROWS) for (c in 1..SimLauncher.COLS) {
            val full = mutableMapOf<Pair<Int, Int>, String>()
            for (i in 1..SimLauncher.ROWS) for (j in 1..SimLauncher.COLS) full[i to j] = "物$i$j"
            val dest = if (r == 6) 1 to 1 else 6 to 4
            full.remove(dest)
            val sim = SimLauncher(mutableListOf(full), shrinks = true, folders = full.values.filterIndexed { i, _ -> i % 2 == 0 }.toSet() - "物$r$c", lookMs = 1_300, liftPx = 30)
            HomeDrag.run(sim, plan(sim, r to c, HomeDrag.Target.Cell(dest.first, dest.second), profile = LauncherProfile.of("com.miui.home")))
            assertEquals("r${r}c$c 停在了别人的文件夹上", emptyList<String>(), sim.everOpened)
            assertEquals(1 to dest, sim.where("物$r$c"))
        }
    }

    /** 没点名的落点上有东西(同页也一样):不并进去,放回原处并说那里是什么(复验3 S23:把「提示」丢到「应用商店」上并成了文件夹)。 */
    @Test fun anUnnamedPointOnAnotherIconIsPutBackNotMerged() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(4))))
        assertFalse(o.dropped)
        assertTrue(o.problem, "己" in o.problem!!)
        assertEquals(2 to (1 to 1), sim.where("时钟"))
        assertEquals("己", sim.pages[1][4 to 4])
    }

    /** 贴着格子边的坐标落在格子正中:最左一列的左边缘就是屏幕边,停在那儿会翻页(复验3 vivo:落点 x=61 翻回了上一页)。 */
    @Test fun aPointInAFreeCellDropsAtTheCellCentre() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Point(20, SimLauncher.cy(5) - 40)))
        assertTrue(o.problem, o.dropped)
        assertEquals(SimLauncher.cx(1) to SimLauncher.cy(5), o.releasedAt)
        assertEquals(2 to (5 to 1), sim.where("时钟"))
        assertEquals(listOf<Int>(), sim.visited)
    }

    /** 落点是别的页上叫这个名字的东西:带过去,到了按名字找它,落在它上面(并成文件夹)。 */
    @Test fun aNamedTargetOnAnotherPageIsFoundOnArrival() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Named("壬"), DragArgs.Page.Relative(1), ontoNamed = true))
        assertTrue(o.problem, o.dropped)
        assertEquals("壬", o.releasedOn)
        assertEquals("文件夹(壬+时钟)", sim.pages[2][2 to 2])
        // 到了那一页却没有它:带回原处
        val sim2 = SimLauncher(threePages(), page = 2)
        val o2 = HomeDrag.run(sim2, plan(sim2, 1 to 1, HomeDrag.Target.Named("不在"), DragArgs.Page.Relative(1), ontoNamed = true))
        assertFalse(o2.dropped)
        assertEquals(2 to (1 to 1), sim2.where("时钟"))
    }

    /**
     * 翻页后手指在边上等着读屏的那一阵,桌面把落点那样东西挤开了一格(r11 13r 实测:照读到的位置松手,落在了旁边);
     * 走到了再看一眼,它不在手指底下就按此刻的位置再走过去。
     */
    @Test fun aNamedTargetThatWasShovedAsideWhileWaitingIsAimedAgain() = runTest {
        val sim = SimLauncher(threePages(), page = 3, shoved = "丁")
        val o = HomeDrag.run(sim, plan(sim, 2 to 2, HomeDrag.Target.Named("丁"), DragArgs.Page.Relative(-1), ontoNamed = true))
        assertTrue(o.problem, o.dropped)
        assertEquals("文件夹(丁+壬)", sim.pages[1][1 to 2])
        assertNull(sim.pages[1][1 to 3])
        assertEquals(SimLauncher.cx(2) to SimLauncher.cy(1), o.releasedAt)
    }

    /** 整页缩小着的桌面上办不成、放回原处:原处也按缩小后的页面走(r12 13r 实测:没换算,放进了上一排的文件夹)。 */
    @Test fun puttingBackOnAShrunkPageReturnsToTheSameCell() = runTest {
        val sim = SimLauncher(threePages(), page = 2, shrinks = true)
        val o = HomeDrag.run(sim, plan(sim, 4 to 4, HomeDrag.Target.Cell(1, 2)))
        assertFalse(o.dropped)
        assertEquals(2 to (4 to 4), sim.where("己"))
        assertEquals("丁", sim.pages[1][1 to 2])
    }

    /**
     * 读不到页码的桌面,贴边那一下连翻了两页:只数「内容换了」会当成一页,再翻一下就过头了。记着各页内容时按内容认到了第几页。
     */
    @Test fun aDoubleTurnOnAnUnnumberedLauncherIsCountedByPageContents() = runTest {
        val names = threePages().map { it.values.toSet() }
        // 贴边 300ms、每 150ms 翻一页:第一下就从第 1 页到了第 3 页
        val sim = SimLauncher(threePages(), page = 1, numbered = false, turnMs = 150)
        val o = HomeDrag.run(sim, plan(sim, 3 to 3, HomeDrag.Target.Cell(6, 1), DragArgs.Page.Relative(2), pageNames = names))
        assertTrue(o.problem, o.dropped)
        assertEquals(3 to (6 to 1), sim.where("丙"))
        // 没有各页内容时数错(留着这条对照:说明上面靠的是内容)
        val blind = SimLauncher(threePages(), page = 1, numbered = false, turnMs = 150)
        HomeDrag.run(blind, plan(blind, 3 to 3, HomeDrag.Target.Cell(6, 1), DragArgs.Page.Relative(2)))
        assertTrue(blind.where("丙")?.first != 3)
    }

    @Test fun carriesToTheNextPageAndLeavesTheEdgeAsSoonAsItTurns() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Empty, DragArgs.Page.Absolute(3)))
        assertTrue(o.problem, o.dropped)
        // 贴边不读屏(读一次屏的工夫够连翻两页):离开之后才读
        assertEquals(listOf(3), sim.visited)
        assertEquals(1, o.turns)
        // 第 3 页第一个空格
        assertEquals(3 to (1 to 3), sim.where("时钟"))
        assertEquals(3, o.pageArrived!!.number); assertEquals(2, o.pageBefore!!.number)
        assertEquals(3, sim.pages.size)
    }

    @Test fun goesBackwardsAndSeveralPages() = runTest {
        val sim = SimLauncher(threePages(), page = 3)
        val o = HomeDrag.run(sim, plan(sim, 2 to 2, HomeDrag.Target.Cell(6, 4), DragArgs.Page.Absolute(1)))
        assertTrue(o.dropped)
        assertEquals(1 to (6 to 4), sim.where("壬"))
        assertEquals(2, o.turns)
    }

    /** 翻得快的桌面:贴边一次连翻了两页,翻过了要翻回来,下一次停短些。 */
    @Test fun anOvershootIsTurnedBack() = runTest {
        val sim = SimLauncher(threePages(), page = 1, turnMs = 250)
        val o = HomeDrag.run(sim, plan(sim, 3 to 3, HomeDrag.Target.Empty, DragArgs.Page.Absolute(2), profile = LauncherProfile(edgeDwellMs = 600)))
        assertTrue(sim.visited.toString(), 3 in sim.visited)
        assertTrue(o.problem, o.dropped)
        assertEquals(2, sim.where("丙")!!.first)
        assertEquals(3, sim.pages.size)
    }

    /** 荣耀读不到页码:按页面内容认翻没翻,目标页用相对的说法。 */
    @Test fun unnumberedPagesTurnByContent() = runTest {
        val sim = SimLauncher(threePages(), page = 2, numbered = false)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Cell(3, 1), DragArgs.Page.Relative(1)))
        assertTrue(o.problem, o.dropped)
        assertEquals(3 to (3 to 1), sim.where("时钟"))
        assertNull(o.pageArrived)
        // 说页码就办不了:放回原处,不乱放
        val sim2 = SimLauncher(threePages(), page = 2, numbered = false)
        val o2 = HomeDrag.run(sim2, plan(sim2, 1 to 1, HomeDrag.Target.Empty, DragArgs.Page.Absolute(3)))
        assertFalse(o2.dropped)
        assertEquals(2 to (1 to 1), sim2.where("时钟"))
    }

    @Test fun aPageThatWillNotTurnPutsTheItemBack() = runTest {
        val sim = SimLauncher(threePages(), page = 2, edges = false)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Empty, DragArgs.Page.Absolute(3)))
        assertFalse(o.dropped)
        assertTrue(o.problem!!.contains("did not turn"))
        assertEquals(2 to (1 to 1), sim.where("时钟"))
        assertEquals(1, sim.ups)
    }

    /** 目标页没有空格:带回原来那一页放回原处。 */
    @Test fun aFullPageSendsTheItemHome() = runTest {
        val pages = threePages()
        for (r in 1..SimLauncher.ROWS) for (c in 1..SimLauncher.COLS) pages[2][r to c] = "满$r$c"
        val sim = SimLauncher(pages, page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Empty, DragArgs.Page.Absolute(3)))
        assertFalse(o.dropped)
        assertTrue(o.problem!!.startsWith("no empty cell on page 3"))
        assertEquals(2 to (1 to 1), sim.where("时钟"))
    }

    /**
     * 荣耀 m4b-honor-desk n6 第 27 步:「荣耀运动健康」从第 3 页带去第 2 页,离开边缘后手指停在「日常应用」上,它自己打开了,面板(底下有一排推荐)
     * 被当成桌面页:说的那格「有东西」,往回翻时页数又算错,松在了第 2 页的文件夹里。
     */
    @Test fun aFolderThatOpensAfterAPageTurnIsLeftBeforeThePageIsRead() = runTest {
        // 假桌面的边缘比荣耀窄
        val honor = LauncherProfile.of("com.hihonor.android.launcher").copy(edgeInset = 14, turnClearOfIcons = false)
        fun pages() = threePages().also { it[1][2 to 1] = "日常应用" }
        fun sim() = SimLauncher(pages(), page = 3, turnMs = 500, numbered = false, folders = setOf("日常应用"), folderAds = true, opensMs = 300, lookMs = 110)
        val s1 = sim()
        val o1 = HomeDrag.run(s1, plan(s1, 1 to 2, HomeDrag.Target.Cell(6, 4), toPage = DragArgs.Page.Relative(-1), profile = honor))
        assertTrue(o1.problem, o1.dropped)
        assertEquals(listOf("日常应用"), s1.everOpened)
        assertEquals(2 to (6 to 4), s1.where("辛"))
        // 说的那格真有东西:带回原来那一页的原处
        val s2 = sim()
        val o2 = HomeDrag.run(s2, plan(s2, 1 to 2, HomeDrag.Target.Cell(4, 4), toPage = DragArgs.Page.Relative(-1), profile = honor))
        assertFalse(o2.dropped)
        assertTrue(o2.problem, "taken by 「己」" in o2.problem!!)
        assertEquals(3 to (1 to 2), s2.where("辛"))
    }

    /** 13r m7b-13r-desk b06 第 11 步:从「临时二」里拿出来放 r3c3,整页缩小着、却照没缩小的坐标松手,落到了 r2c3。头一次拖(会话里还没有换算)也要对。 */
    @Test fun anItemTakenOutOfAFolderLandsRightWhileThePageIsShrunk() = runTest {
        // 假桌面缩小的比例和 13r 的差一点
        val miui = LauncherProfile.of("com.miui.home").copy(heldShift = GridShift.Map(SimLauncher.SCALE, SimLauncher.PIVOT_X * (1 - SimLauncher.SCALE), SimLauncher.SCALE, SimLauncher.PIVOT_Y * (1 - SimLauncher.SCALE)))
        fun pages() = mutableListOf(mutableMapOf((1 to 1) to "淘宝闪购", (1 to 2) to "淘宝", (1 to 3) to "微信", (1 to 4) to "时尚购物", (3 to 2) to "闲晃", (3 to 4) to "临时二"))
        val grid = HomeGrid.of(SimLauncher(pages()).shown())!!
        for (cell in listOf(3 to 3, 2 to 1, 6 to 4)) {
            val s = SimLauncher(pages(), shrinks = true, folder = mutableMapOf("闲晃 Dev" to (500 to 460), "钉钉" to (250 to 460)))
            val o = HomeDrag.run(s, HomeDrag.Plan(s.shown(), 500 to 460, emptyList(), HomeDrag.Target.Cell(cell.first, cell.second), null, 700, 500, null, miui, grid))
            assertTrue(o.problem, o.dropped)
            assertEquals(1 to cell, s.where("闲晃 Dev"))
        }
    }

    /** 13r m9-13r-desk w3:「热门」的面板从 165 起,第一站停在 95,正压在顶上的「卸载」(71–111)上,文件夹一直不收;adb 实测直接到 130 就收。 */
    @Test fun leavingAPanelNeverStopsOnTheUninstallBar() {
        fun box(n: String, t: Int, b: Int) = ScreenBoxes.Box(n, 126, t, 873, b)
        assertEquals(500 to 130, HomeDrag.outside(listOf(box("热门", 165, 239), box("得物", 869, 959))).first())
        assertEquals(500 to 208, HomeDrag.outside(listOf(box("临时二", 278, 352), box("钉钉", 373, 476))).first())
        // 面板顶着屏幕上边(荣耀):上面没有地方,往下找
        assertTrue(HomeDrag.outside(listOf(box("热门推荐", 114, 180), box("千问", 211, 700))).all { it.second == 770 || it.second == 130 })
    }

    /** 荣耀 m5-honor-desk n0 第 41 步:翻到第 3 页后手指停在边上那一列的「米家」上,桌面把两样合成了新文件夹。翻完退到图标之间,不压着任何一个。 */
    @Test fun afterAPageTurnTheFingerWaitsBetweenIcons() = runTest {
        val honor = LauncherProfile.of("com.hihonor.android.launcher").copy(edgeInset = 14)
        fun pages() = threePages().also { p -> for (i in 0..2) { p[i][2 to 1] = "左$i"; p[i][2 to 4] = "右$i" } }
        val edges = (0..2).flatMap { listOf("左$it", "右$it") }.toSet()
        fun sim(page: Int) = SimLauncher(pages(), page = page, turnMs = 500, numbered = false, folders = edges, opensMs = 300, lookMs = 110)
        val s1 = sim(3)
        val o1 = HomeDrag.run(s1, plan(s1, 1 to 2, HomeDrag.Target.Cell(6, 4), toPage = DragArgs.Page.Relative(-1), profile = honor))
        assertTrue(o1.problem, o1.dropped); assertEquals(emptyList<String>(), s1.everOpened); assertEquals(2 to (6 to 4), s1.where("辛"))
        val s2 = sim(1)
        val from = pages()[0].entries.first { it.key.first == 1 }
        val o2 = HomeDrag.run(s2, plan(s2, from.key, HomeDrag.Target.Cell(6, 4), toPage = DragArgs.Page.Relative(1), profile = honor))
        assertTrue(o2.problem, o2.dropped); assertEquals(emptyList<String>(), s2.everOpened); assertEquals(2 to (6 to 4), s2.where(from.value))
    }

    /** 同一次改动的 m7-honor-desk n9 第 4 步:翻完停在第 5、6 排之间,第 6 排让位,「红果免费短剧」被挤到了空着的 r6c4,报「被占着」。 */
    @Test fun aCellARowMadeRoomIntoAfterAPageTurnIsStillFree() = runTest {
        val honor = LauncherProfile.of("com.hihonor.android.launcher").copy(edgeInset = 14)
        val s = SimLauncher(threePages().also { it[1].keys.removeAll { k -> k.first == 6 }; it[1][6 to 3] = "红果"; it[2][5 to 1] = "炫影" }, page = 3, turnMs = 500, numbered = false,
            shoved = "红果", shovedWhile = { x, y -> y in 560..790 && x < 700 }, lookMs = 110)
        val o = HomeDrag.run(s, plan(s, 5 to 1, HomeDrag.Target.Cell(6, 4), toPage = DragArgs.Page.Relative(-1), profile = honor))
        assertTrue(o.problem, o.dropped)
        assertEquals(2 to (6 to 4), s.where("炫影")); assertEquals(2 to (6 to 3), s.where("红果"))
    }

    /**
     * S23 m4-s23-back 第 7 步:从文件夹里拿出「提醒」放 r5c2,文件夹收起后手指停在桌面上,上一排的「健康」被挤到了 r5c2,报「被占着」;
     * 「放回」照面板上的坐标松手,落在桌面别的格上。挤过来的等它回去;真放不成就放回文件夹。
     */
    @Test fun aCellAnIconWasPushedIntoWhileTheFolderClosedIsStillFree() = runTest {
        fun pages() = threePages().also { it[1][5 to 3] = "临时测试" }
        val grid = HomeGrid.of(SimLauncher(pages(), page = 2).shown())!!
        fun sim() = SimLauncher(pages(), page = 2, folder = mutableMapOf("提醒" to (400 to 460), "临时测试里的" to (600 to 460)), folders = setOf("临时测试"),
            shoved = "丁", shovedWhile = { _, y -> y < 300 })
        val s1 = sim()
        val o1 = HomeDrag.run(s1, HomeDrag.Plan(s1.shown(), 400 to 460, emptyList(), HomeDrag.Target.Cell(1, 3), null, 700, 500, null, LauncherProfile.DEFAULT, grid))
        assertTrue(o1.problem, o1.dropped)
        assertEquals(2 to (1 to 3), s1.where("提醒"))
        assertEquals(2 to (1 to 2), s1.where("丁"))
    }

    /** 从打开的文件夹里往外拿:落点在面板底下(复验 S23:14 次图标没动),要先移到面板外等它收起。 */
    @Test fun takingAnItemOutOfAnOpenFolderWaitsForThePanelToClose() = runTest {
        val pages = threePages()
        val grid = HomeGrid.of(SimLauncher(pages, page = 2).shown())!!
        val sim = SimLauncher(pages, page = 2, folder = mutableMapOf("提示" to (400 to 460), "钱包" to (600 to 460)))
        val before = sim.shown()
        assertNull(HomeGrid.of(before))
        val o = HomeDrag.run(sim, HomeDrag.Plan(before, 400 to 460, emptyList(), HomeDrag.Target.Cell(4, 2), null, 700, 500, null, LauncherProfile.DEFAULT, grid))
        assertTrue(o.problem, o.dropped)
        assertNull(sim.folder)
        assertEquals(2 to (4 to 2), sim.where("提示"))
        // 在文件夹里面换位置(落点是面板里的另一个图标)不往外带
        val sim2 = SimLauncher(threePages(), page = 2, folder = mutableMapOf("提示" to (400 to 460), "钱包" to (600 to 460)))
        HomeDrag.run(sim2, HomeDrag.Plan(sim2.shown(), 400 to 460, emptyList(), HomeDrag.Target.Point(600, 460), null, 700, 500, null, LauncherProfile.DEFAULT, grid))
        assertNotNull(sim2.folder)
    }

    /**
     * 荣耀 0.7.3.20 m3-honor-desk n2、n6:「热门推荐」面板最下面一排推荐图标看着像底栏,面板被读成「缩小着的桌面页」,工具没等它收起就去认格子,
     * 说「r6c4 is taken by 添加」退了回来;再试落空格时算出来的空格也是面板上的。
     */
    @Test fun aFolderPanelWithARowOfSuggestedAppsIsStillAFolder() = runTest {
        val inFolder = mutableMapOf("炫影视频" to (270 to 400), "千问" to (500 to 400), "添加" to (730 to 550))
        val grid = HomeGrid.of(SimLauncher(threePages(), page = 2).shown())
        val sim = SimLauncher(threePages(), page = 2, numbered = false, folder = inFolder, folderAds = true)
        val before = sim.shown()
        assertEquals(true, HomeGrid.of(before)?.shrunk)
        val o = HomeDrag.run(sim, HomeDrag.Plan(before, 270 to 400, emptyList(), HomeDrag.Target.Cell(6, 4), null, 700, 500, null, LauncherProfile.DEFAULT, grid))
        assertTrue(o.problem, o.dropped)
        assertEquals(2 to (6 to 4), sim.where("炫影视频"))
    }

    /** vivo:打开着的文件夹自己有页码和成排的图标,读屏推得出网格——不能当成桌面页直接落(实测落在了文件夹标题上、又并进了别的图标)。 */
    @Test fun aFolderPanelWithItsOwnPageNumberIsStillAFolder() = runTest {
        val pages = threePages()
        val grid = HomeGrid.of(SimLauncher(pages, page = 2).shown())!!
        fun sim() = SimLauncher(pages, page = 2, folderPaged = true,
            folder = mutableMapOf("提示" to (200 to 460), "钱包" to (400 to 460), "相机" to (600 to 460), "备忘" to (800 to 460)))
        val s1 = sim(); val before = s1.shown()
        assertNotNull(HomeGrid.of(before))
        val o = HomeDrag.run(s1, HomeDrag.Plan(before, 200 to 460, emptyList(), HomeDrag.Target.Empty, null, 700, 500, null, LauncherProfile.DEFAULT, grid))
        assertTrue(o.problem, o.dropped)
        assertNull(s1.folder)
        assertEquals(2 to (1 to 3), s1.where("提示"))
        assertEquals(2, o.pageBefore!!.number)
    }

    /** 说的是格子、或到了别的页才看得到的坐标,那里却有东西:不并进去,放回原处并说那里是什么;点了名的照常落上去。 */
    @Test fun aCellThatTurnsOutTakenIsNotMergedInto() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Cell(1, 2), DragArgs.Page.Absolute(3)))
        assertFalse(o.dropped)
        assertTrue(o.problem, o.problem!!.startsWith("r1c2 on page 3 is taken by 「辛」"))
        assertEquals(2 to (1 to 1), sim.where("时钟"))
        assertEquals("辛", sim.pages[2][1 to 2])
        val sim2 = SimLauncher(threePages(), page = 2)
        val o2 = HomeDrag.run(sim2, plan(sim2, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(2), SimLauncher.cy(1)), DragArgs.Page.Absolute(3)))
        assertFalse(o2.dropped)
        // 同一页上的格子也一样
        val sim3 = SimLauncher(threePages(), page = 2)
        assertFalse(HomeDrag.run(sim3, plan(sim3, 1 to 1, HomeDrag.Target.Cell(4, 4))).dropped)
        // 点了名:就是要放到它上面
        val sim4 = SimLauncher(threePages(), page = 2)
        val o4 = HomeDrag.run(sim4, plan(sim4, 1 to 1, HomeDrag.Target.Point(SimLauncher.cx(4), SimLauncher.cy(4)), ontoNamed = true))
        assertTrue(o4.dropped)
        assertEquals("文件夹(己+时钟)", sim4.pages[1][4 to 4])
    }

    @Test fun emptyOnTheSamePageSkipsTheCellItCameFrom() = runTest {
        val sim = SimLauncher(threePages(), page = 2)
        val o = HomeDrag.run(sim, plan(sim, 1 to 1, HomeDrag.Target.Empty))
        assertTrue(o.dropped)
        assertEquals(2 to (1 to 3), sim.where("时钟"))
    }
}

class GridShiftTest {
    private fun box(name: String, l: Int, t: Int, r: Int, b: Int) = ScreenBoxes.Box(name, l, t, r, b)

    /** 红米 13r 实测(1080×2460,换成千分位):拿起「笔记」后整页朝 (540, 2100) 缩到 0.878。 */
    @Test fun fitsTheMeasuredMiuiShrink() {
        fun k(px: Int, size: Int) = px * 1000 / size
        fun b(name: String, l: Int, t: Int, r: Int, bt: Int) = box(name, k(l, 1080), k(t, 2460), k(r, 1080), k(bt, 2460))
        val before = listOf(b("日历", 286, 1206, 540, 1463), b("相册", 540, 1206, 794, 1463), b("设置", 794, 1206, 1048, 1463), b("米家", 32, 1463, 286, 1720),
            b("笔记", 286, 1463, 540, 1720), b("手机管家", 540, 1463, 794, 1720), b("小米商城", 32, 1720, 286, 1977), b("游戏中心", 794, 1720, 1048, 1977))
        val during = listOf(b("日历", 317, 1315, 540, 1541), b("相册", 540, 1315, 763, 1541), b("设置", 763, 1315, 986, 1541), b("米家", 94, 1541, 317, 1766),
            b("手机管家", 540, 1541, 763, 1766), b("小米商城", 94, 1766, 317, 1992), b("游戏中心", 763, 1766, 986, 1992))
        val m = GridShift.fit(before, during, "笔记")!!
        assertFalse(m.identity)
        assertEquals(0.878, m.ax, 0.02); assertEquals(0.878, m.ay, 0.02)
        // 第 4 排中心(没缩小时 y=1077 像素)缩小后在 1202 像素:不换算就落到第 3 排
        assertEquals(k(1202, 2460).toDouble(), m.y(k(1077, 2460)).toDouble(), 4.0)
        // 第 1 列中心 159 -> 205
        assertEquals(k(205, 1080).toDouble(), m.x(k(159, 1080)).toDouble(), 4.0)
    }

    @Test fun unchangedPagesNeedNoConversionAndDifferentPagesGiveNone() {
        val page = listOf(box("甲", 0, 70, 250, 180), box("乙", 250, 70, 500, 180), box("丙", 500, 290, 750, 400))
        assertTrue(GridShift.fit(page, page)!!.identity)
        // 配不上两对:不知道
        assertNull(GridShift.fit(page, listOf(box("甲", 0, 70, 250, 180), box("丁", 250, 70, 500, 180))))
        // 同名的东西位置各不相干(不是整页挪动):不换算
        val shuffled = listOf(box("甲", 500, 400, 750, 510), box("乙", 0, 70, 250, 180), box("丙", 250, 620, 500, 730))
        assertNull(GridShift.fit(page, shuffled))
    }
}
