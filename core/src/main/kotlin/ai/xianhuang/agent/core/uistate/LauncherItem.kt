package ai.xianhuang.agent.core.uistate

/**
 * 桌面上被长按的那样东西(图标、文件夹、小组件),和它后来还在不在原处。纯函数,只读 [HomeGrid] / [ScreenBoxes]。
 *
 * 桌面编辑复验3(vivo_c4b、honor_c4b、13r_c4b_2、vivo_del2):删小组件实际删成了,账本那一笔的对象却取自「移除」按钮所在那一行的字
 * ——vivo 取到容器名「桌面编辑状态-第3页」(删完还在屏上)、荣耀确认框那一行只有问句(没有可读回的期望)、13r 取到另一个时钟小组件上的字,
 * 结尾都成了「这一步没能确认」。而且同一页上有两个同名小组件时(13r),删前删后观察文本一样,按文字本来就核不了。
 * 桌面上删的是长按的那一样:记下它在哪一页、哪个位置、周围有什么;删除那一下之后读到同一页的正常桌面、原来按下的位置上已经没有东西,
 * 就是删掉了。读到的不是那一页(还在确认框、编辑态缩小着、换了页)不下结论。
 *
 * 确认卡上的对象也用它(13r_c4b:卡上分不清上下两个同名小组件,模型写的对象里还带着另一个组件上的字):写成「第 1 页第 2 排第 1 列的「时钟」」。
 */
object LauncherItem {
    /**
     * [name] 是它的名字(读不到、或是会变的字——时钟小组件上的时刻——为空);[x]、[y] 是按下的点;[around] 是当时这一页上别的东西的名字;
     * [row]、[column] 是它左上角所在的格(不在格子里——底栏——为 null);[step] 是长按那一步。
     */
    data class Held(
        val name: String, val app: String, val x: Int, val y: Int, val page: HomeGrid.Page?, val row: Int?, val column: Int?,
        val around: Set<String>, val step: Int,
    ) {
        /** 「第 1 页第 2 排第 1 列」;页码、格子都读不到为 null。 */
        val where: String? get() = listOfNotNull(page?.let { "第 ${it.number} 页" }, row?.let { r -> "第 $r 排" + column?.let { "第 $it 列" }.orEmpty() })
            .joinToString("").takeIf { it.isNotEmpty() }

        /** 给人看的说法:「第 1 页第 2 排第 1 列的「时钟」」;位置读不到只写名字,名字也没有为 null。 */
        val label: String? get() = when {
            where != null && name.isNotEmpty() -> "${where}的「$name」"
            name.isNotEmpty() -> "「$name」"
            else -> where?.let { "${it}的那一样" }
        }
    }

    /** 长按之后这么多步内的删除、确认卡算在它头上。 */
    const val STEPS = 6
    /** 认「还是那一页」:当时周围的名字至少这么多成还在(时钟、天气小组件上的字会变,不要求全在)。 */
    private const val SAME_PAGE_TENTHS = 6

    /** 会自己变的字:时刻、日期、温度、百分比(时钟、天气、电量小组件上的)。 */
    private val CHANGING = Regex("""\d{1,2}\s*[:：]\s*\d{2}|\d+\s*月\s*\d+\s*日|\d+\s*[℃°%]""")
    private fun stable(name: String?): String? = name?.trim()?.takeIf { it.length >= 2 && !CHANGING.containsMatchIn(it) }

    /**
     * [s] 这一屏的 ([x],[y]) 上长按的是什么。只认正常铺开的桌面页(前台是桌面程序、推得出网格、没缩小),点上要有东西;否则为 null。
     * [elementName] 是模型点的那个元素的名字(有的话优先用它:小组件里面的字常是时刻、日期)。
     * [within] 是那个元素的框:小组件的壳没有名字、里面是几段字时,壳的中心可能落在字与字之间;这时取壳里离中心最近的那一段,
     * 之后就看那一段还在不在。
     */
    fun held(s: ScreenSnapshot?, x: Int, y: Int, step: Int, elementName: String? = null, within: List<Int>? = null): Held? {
        if (s == null || !s.launcher) return null
        val app = s.packageName ?: return null
        val grid = HomeGrid.of(s)?.takeIf { !it.shrunk } ?: return null
        val boxes = ScreenBoxes.of(s)
        val box = ScreenBoxes.at(boxes, x, y) ?: within?.takeIf { it.size == 4 }?.let { w ->
            boxes.filter { it.left >= w[0] && it.top >= w[1] && it.right <= w[2] && it.bottom <= w[3] }
                .minByOrNull { kotlin.math.abs(it.centerX - x) + kotlin.math.abs(it.centerY - y) }
        } ?: return null
        if (!box.contains(x, y)) return held(s, box.centerX, box.centerY, step, elementName)
        val cell = grid.cellAt(box.left + grid.cellWidth / 2, box.top + grid.cellHeight / 2) ?: grid.cellAt(x, y)
        val around = boxes.filter { it !== box && it.name.isNotEmpty() && !it.contains(x, y) && stable(it.name) != null }.map { it.name }.toSet()
        return Held(stable(elementName) ?: stable(box.name) ?: "", app, x, y, grid.page, cell?.row, cell?.column, around, step)
    }

    /**
     * [after] 上 [h] 还在不在原处:true = 读到的是同一页的正常桌面,原来按下的位置上已经没有东西;false = 同一页上那个位置还有东西;
     * null = 说不准(不是桌面、不是那一页、确认框盖着、页缩小着),不下结论。
     */
    fun gone(h: Held, after: ScreenSnapshot?): Boolean? {
        if (after == null || !after.launcher || after.packageName != h.app) return null
        val grid = HomeGrid.of(after)?.takeIf { !it.shrunk } ?: return null
        val now = grid.page
        if (h.page != null && now != null && h.page.number != now.number) return null
        val boxes = ScreenBoxes.of(after)
        val names = boxes.map { it.name }.toSet()
        // 认页:读得到页码还要周围的东西大半还在(确认框、菜单盖住整页时不算读到了这一页);读不到页码只能靠周围的东西,太少就不认
        if (h.around.isEmpty()) { if (h.page == null || now == null) return null }
        else {
            if (h.around.count { it in names } * 10 < h.around.size * SAME_PAGE_TENTHS) return null
            if ((h.page == null || now == null) && h.around.size < 3) return null
        }
        return boxes.none { it.contains(h.x, h.y) }
    }

    /** 手势里按住不动算长按:至少按这么久、全程挪动不超过这么多。 */
    private const val PRESS_MS = 500L
    private const val PRESS_SLOP = 12

    /**
     * 一次手势是不是「在一个点上按住不动」(模型有时不用点按的 holdMs,而用手势按住来唤出桌面菜单;复验4 honor_c4b_1:
     * 这样长按之后程序不知道按的是哪一样,删除的对象退回去取按钮那一行的字,取到了整页的合并描述)。
     * 是的话返回按下的点;多指、挪动了、按得短为 null。
     */
    fun stillPress(paths: List<List<Pair<Int, Int>>>, durationMs: Long?): Pair<Int, Int>? {
        val path = paths.singleOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        if ((durationMs ?: 0) < PRESS_MS) return null
        val (x, y) = path.first()
        return (x to y).takeIf { path.all { (px, py) -> kotlin.math.abs(px - x) <= PRESS_SLOP && kotlin.math.abs(py - y) <= PRESS_SLOP } }
    }

    /**
     * 确认卡上的对象:[h] 是刚长按的那一样、这张卡问的是桌面上的删除时,写成带位置的说法(名字读不到时位置加在模型写的前面);
     * 其余照模型写的 [target]。
     */
    fun onCard(h: Held?, step: Int, app: String?, target: String): String {
        if (h == null || step - h.step !in 0..STEPS || (app != null && app != h.app)) return target
        val where = h.where ?: return target
        return if (h.name.isNotEmpty()) h.label!! else "$where:$target"
    }
}
