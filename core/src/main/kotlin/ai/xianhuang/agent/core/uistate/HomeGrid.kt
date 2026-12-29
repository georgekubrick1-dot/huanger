package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 一屏上「最上层带名字的块」:前台 App 的应用窗口里,从上往下第一个带名字(或可点)的节点各算一块,块里面的不再单列
 * (桌面上就是每个图标、每个文件夹、每个小组件各一块)。坐标都是千分位(0–999)。纯函数。
 *
 * 桌面网格([HomeGrid])、拖动前后的布局对比([LayoutChange])、拖动按下处是什么([at])共用这一份,免得三处各认各的。
 */
object ScreenBoxes {
    /** [name] 为空:可点但读不到名字的块(只算占位,不参与按名字的对比)。 */
    data class Box(val name: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val centerX get() = (left + right) / 2
        val centerY get() = (top + bottom) / 2
        fun contains(x: Int, y: Int) = x in left..right && y in top..bottom
    }

    /** 页码指示(「第 2 屏,共 3 屏」「指示器第1页,共4页」「Page 2 of 3」);各家桌面的无障碍说明里实测到的写法。 */
    internal val PAGE = Regex("""第\s*(\d+)\s*[页屏頁]\s*[，,、]?\s*共\s*(\d+)\s*[页屏頁]|[Pp]age\s+(\d+)\s+of\s+(\d+)""")

    /** 盖住半屏以上的节点是页面容器,不算一块(三星的整页容器自己带着页码说明,vivo 的带着字面的 "null")。 */
    private const val HUGE_AREA = 500_000

    internal fun label(n: UiTreeNode): String? =
        (n.text?.trim()?.takeIf { it.isNotEmpty() } ?: n.description?.trim()?.takeIf { it.isNotEmpty() })?.takeIf { it != "null" }

    internal fun valid(b: List<Int>) = b.size == 4 && b[2] > b[0] && b[3] > b[1]

    private fun huge(b: List<Int>) = (b[2] - b[0]) * (b[3] - b[1]) > HUGE_AREA

    /** 前台 App 的应用窗口(系统层的侧边面板、状态栏不算)。 */
    internal fun appWindows(s: ScreenSnapshot): List<UiWindowTree> =
        s.windows.filter { it.type == "application" && it.packageName != null && it.packageName == s.packageName }

    fun of(s: ScreenSnapshot): List<Box> {
        val windows = appWindows(s)
        if (windows.isEmpty()) return fromElements(s)
        val out = ArrayList<Box>()
        fun visit(n: UiTreeNode, into: MutableList<Box>) {
            val b = n.bounds
            val name = label(n)
            val pager = name != null && PAGE.containsMatchIn(name)
            if (!valid(b) || huge(b)) { n.children.forEach { visit(it, into) }; return }
            // 页码指示(一排小圆点、一条滑块)不是桌面上的东西
            if (pager) return
            if (name != null) { into += Box(name, b[0], b[1], b[2], b[3]); return }
            if (!n.clickable) { n.children.forEach { visit(it, into) }; return }
            // 可点但没名字的壳:里面只有一块就是那一块的外框(小组件的壳),有好几块就是个容器(编辑态下缩小了的整页),没有就是个没名字的占位
            val inner = ArrayList<Box>()
            n.children.forEach { visit(it, inner) }
            when (inner.size) {
                0 -> into += Box("", b[0], b[1], b[2], b[3])
                1 -> into += Box(inner[0].name, b[0], b[1], b[2], b[3])
                else -> into += inner
            }
        }
        windows.forEach { w -> w.nodes.forEach { visit(it, out) } }
        return out
    }

    /** 没有窗口树(测试端口)时按元素表:带名字、不盖半屏、不在别的带名字元素里面的。 */
    private fun fromElements(s: ScreenSnapshot): List<Box> {
        val named = s.elements.filter { it.name.isNotBlank() && valid(it.bounds) && !huge(it.bounds) && !PAGE.containsMatchIn(it.name) }
        return named.filter { e ->
            named.none { o -> o !== e && o.bounds != e.bounds && o.bounds[0] <= e.bounds[0] && o.bounds[1] <= e.bounds[1] && o.bounds[2] >= e.bounds[2] && o.bounds[3] >= e.bounds[3] }
        }.map { Box(it.name.trim(), it.bounds[0], it.bounds[1], it.bounds[2], it.bounds[3]) }
    }

    /** 点 ([x],[y]) 落在哪一块上(有好几块取最小的);不在任何一块上为 null(空白)。 */
    fun at(boxes: List<Box>, x: Int, y: Int): Box? = boxes.filter { it.contains(x, y) }.minByOrNull { it.width * it.height }
}

/**
 * 桌面一页的网格(ADR 0081 修复:模型认不准哪格是空的)。从这一页上图标的边界推出列、行和每格中心,被图标、文件夹、小组件占住的格算占用,
 * 其余是空格;底栏单列;读得到页码指示就带上。全部千分位(0–999),可以直接当 phone_drag 的落点。纯函数。
 *
 * 只按这一屏读到的东西推,推不出来就不给(为 null),不猜:这一页一个图标都没有(只有小组件)时没有格子大小可依;
 * 既没有底栏也没有页码指示时多半不是桌面页(打开着的文件夹、小组件列表),也不给。
 * 四家实测桌面(三星、小米、vivo、荣耀)的真实节点见测试夹具 `home-grid/`。
 */
object HomeGrid {
    data class Page(val number: Int, val total: Int)

    /** [occupant] 为 null 是空格;[x]、[y] 是这一格的中心。 */
    data class Cell(val row: Int, val column: Int, val x: Int, val y: Int, val occupant: ScreenBoxes.Box?)

    /** [cells] 按行、行内按列;[dock] 是底栏从左到右的名字。 */
    data class Grid(
        val columns: Int, val rows: Int, val cells: List<Cell>, val dock: List<ScreenBoxes.Box>, val page: Page?,
        val cellWidth: Int, val cellHeight: Int,
        /** 整页缩小着(编辑态、拖动中):只列了有图标的那几排,上下可能还有空排。 */
        val shrunk: Boolean = false,
    ) {
        val empty: List<Cell> get() = cells.filter { it.occupant == null }

        /** 点落在哪一格里;不在任何一格里(底栏、格子外)为 null。 */
        fun cellAt(x: Int, y: Int): Cell? = cells.minByOrNull { abs(it.x - x) + abs(it.y - y) }
            ?.takeIf { abs(it.x - x) * 2 <= cellWidth && abs(it.y - y) * 2 <= cellHeight }

        /** 一个点的说法:在格子里写「r3c2 [x,y]」,在底栏写「dock [x,y]」,其余只写坐标。 */
        fun where(x: Int, y: Int): String {
            val cell = cellAt(x, y)
            return when {
                cell != null -> "r${cell.row}c${cell.column} [$x,$y]"
                dock.any { it.contains(x, y) } -> "dock [$x,$y]"
                else -> "[$x,$y]"
            }
        }
    }

    /** 没有页码指示时,底栏从这条线往下(四家实测:工作区最后一排到 812 为止,底栏从 858 起)。 */
    private const val DOCK_LINE = 830
    private const val EDGE_TOL = 6
    private const val PAGER_MAX_HEIGHT = 120
    private const val BAND_TOL = 12
    /** 图标格子的大小范围(千分位):3–8 列、4–10 行。 */
    private val ICON_W = 110..400
    private val ICON_H = 60..260

    /**
     * 页码指示的那些节点(一排小圆点、一条滑块):带页码说法、不高的。整页容器上的页码说法不算——
     * 荣耀桌面的滚动容器一直写着「第 1 屏,共 3 屏」,翻到哪页都不变(验证报告里 25 屏全是这一句),信它就是猜。
     */
    private class Pager(val page: Page, val selected: Boolean, val top: Int)

    private fun pagers(s: ScreenSnapshot): List<Pager> {
        val out = ArrayList<Pager>()
        fun visit(n: UiTreeNode) {
            val b = n.bounds
            if (ScreenBoxes.valid(b) && b[3] - b[1] < PAGER_MAX_HEIGHT) ScreenBoxes.label(n)?.let(ScreenBoxes.PAGE::find)?.let { m ->
                val g = m.groupValues
                val number = (g[1].ifEmpty { g[3] }).toIntOrNull()
                val total = (g[2].ifEmpty { g[4] }).toIntOrNull()
                if (number != null && total != null && number in 1..total) out += Pager(Page(number, total), n.selected, b[1])
            }
            n.children.forEach(::visit)
        }
        ScreenBoxes.appWindows(s).forEach { w -> w.nodes.forEach(::visit) }
        return out
    }

    /** 这一屏读到的页码;几处说法不一样(三星每个圆点各说各的页)时取标着选中的那一个,还是定不下来为 null。 */
    fun page(s: ScreenSnapshot): Page? {
        val hits = pagers(s)
        hits.map { it.page }.distinct().singleOrNull()?.let { return it }
        return hits.filter { it.selected }.map { it.page }.distinct().singleOrNull()
    }

    /** 页码指示那一条的上边(在屏幕下半);没有为 null。 */
    private fun pagerTop(s: ScreenSnapshot): Int? = pagers(s).filter { it.top > 500 }.minOfOrNull { it.top }

    /** 状态栏的下边:系统界面窗口里贴着屏幕顶的那些节点;读不到为 0。 */
    private fun statusBottom(s: ScreenSnapshot): Int =
        s.windows.filter { it.packageName == "com.android.systemui" }.flatMap { it.nodes }
            .filter { ScreenBoxes.valid(it.bounds) && it.bounds[3] <= 80 }.maxOfOrNull { it.bounds[3] } ?: 0

    /** 把相近的数并成一组,返回各组的平均值(升序)。 */
    private fun clusters(values: List<Int>, tol: Int): List<Double> {
        val out = ArrayList<MutableList<Int>>()
        for (v in values.sorted()) {
            if (out.isNotEmpty() && v - out.last().last() <= tol) out.last() += v else out += mutableListOf(v)
        }
        return out.map { it.average() }
    }

    /** 从出现过的起点推一条轴上所有格子的起点:步长按相邻起点的间距(隔着空列、空行时按格子大小折算),再往两头补到放不下为止。 */
    private fun axis(starts: List<Double>, size: Int, low: Int, high: Int, extend: Boolean = true): List<Double> {
        var steps = 0
        for (i in 1 until starts.size) steps += ((starts[i] - starts[i - 1]) / size).roundToInt().coerceAtLeast(1)
        val pitch = if (steps > 0) (starts.last() - starts.first()) / steps else size.toDouble()
        var first = starts.first()
        while (extend && first - pitch >= low - EDGE_TOL) first -= pitch
        val out = ArrayList<Double>()
        var v = first
        while ((extend && v + size <= high + EDGE_TOL) || v <= starts.last() + EDGE_TOL) { out += v; v += pitch }
        return out
    }

    fun of(s: ScreenSnapshot): Grid? {
        if (ScreenBoxes.appWindows(s).isEmpty()) return null
        val boxes = ScreenBoxes.of(s)
        val page = page(s)
        val pager = pagerTop(s)
        val split = pager ?: DOCK_LINE
        val dock = boxes.filter { it.name.isNotEmpty() && it.top >= split - BAND_TOL && it.height >= 50 && it.width >= 100 }.sortedBy { it.left }
        // 既没有底栏也没有页码:多半不是桌面页
        if (dock.isEmpty() && page == null && pager == null) return null
        val area = boxes.filter { it.bottom <= split + BAND_TOL }
        val candidates = area.filter { it.name.isNotEmpty() && it.width in ICON_W && it.height in ICON_H }
        fun alike(a: ScreenBoxes.Box, b: ScreenBoxes.Box) = abs(a.width - b.width) * 10 <= a.width && abs(a.height - b.height) * 10 <= a.height
        val model = candidates.maxByOrNull { c -> candidates.count { alike(c, it) } } ?: return null
        val icons = candidates.filter { alike(model, it) }
        val w = icons.map { it.width }.sorted()[icons.size / 2]
        val h = icons.map { it.height }.sorted()[icons.size / 2]
        val xs = axis(clusters(icons.map { it.left }, EDGE_TOL), w, 0, 999)
        if (xs.size !in 2..10) return null
        // 整页被缩小了(编辑态、拖动中):格子没铺满屏宽,上下还有几排就没有依据了,只列有图标的那几排之间的,不往外补
        val shrunk = (xs.last() - xs.first()) + w < FULL_WIDTH
        val ys = axis(clusters(icons.map { it.top }, EDGE_TOL), h, statusBottom(s), split + BAND_TOL - EDGE_TOL, extend = !shrunk)
        if (ys.size !in 1..12) return null
        val cells = ys.flatMapIndexed { r, y ->
            xs.mapIndexed { c, x ->
                val cx = (x + w / 2.0).roundToInt()
                val cy = (y + h / 2.0).roundToInt()
                Cell(r + 1, c + 1, cx, cy, ScreenBoxes.at(area, cx, cy))
            }
        }
        return Grid(xs.size, ys.size, cells, dock, page, w, h, shrunk)
    }

    /** 给模型看的那一份;[grid] 为 null 而读得到页码时只给页码。都没有为 null。 */
    fun json(s: ScreenSnapshot): JsonObject? {
        val grid = of(s)
        val page = grid?.page ?: page(s)
        if (grid == null && page == null) return null
        return buildJsonObject {
            page?.let { put("page", "${it.number}/${it.total}") }
            if (grid == null) return@buildJsonObject
            put("columns", grid.columns)
            put("rows", grid.rows)
            if (grid.shrunk) put("note", SHRUNK_NOTE)
            put("x", JsonArray(grid.cells.filter { it.row == 1 }.map { JsonPrimitive(it.x) }))
            put("y", JsonArray(grid.cells.filter { it.column == 1 }.map { JsonPrimitive(it.y) }))
            put("layout", JsonArray((1..grid.rows).map { r ->
                JsonPrimitive("r$r: " + grid.cells.filter { it.row == r }.joinToString(" | ") { c -> c.occupant?.let { shown(it.name) } ?: EMPTY })
            }))
            put("empty", JsonArray(grid.empty.map { JsonPrimitive("r${it.row}c${it.column} [${it.x},${it.y}]") }))
            if (grid.dock.isNotEmpty()) put("dock", JsonArray(grid.dock.map { JsonPrimitive(shown(it.name)) }))
        }
    }

    internal fun shown(name: String) = name.ifEmpty { "(unnamed)" }.replace('|', ' ').take(NAME_MAX)

    const val EMPTY = "(empty)"
    private const val SHRUNK_NOTE = "The page is shrunk (edit or drag mode): only the rows between the icons are listed; there may be more empty rows above or below."
    /** 正常铺开的一页,格子从最左一列到最右一列至少这么宽(四家实测 912–940);窄于它就是缩小着。 */
    private const val FULL_WIDTH = 870
    private const val NAME_MAX = 14
    /** 读屏结果里放网格的字段名。 */
    const val FIELD = "homeGrid"
}
