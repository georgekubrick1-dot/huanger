package ai.xianhuang.agent.core.uistate

/**
 * 盖在 App 窗口上面、会把按压吃掉的别家浮层(别的包的悬浮球一类)。纯函数。
 *
 * 读屏的窗口树不含无障碍浮层(闲晃自己的胶囊也是这一类,读进去会被当成界面内容),所以按下处被别家悬浮球盖着时,
 * 结果里的 pressedOn 仍写下面那个图标的名字,而这一下其实按在球上(3 次都按在正式包的球上,
 * pressedOn 都写「计算器」)。系统给无障碍服务的窗口列表里有这些浮层的位置(类型是无障碍浮层,没有标题;vivo、13r 实测),
 * 端口把它们单列出来([Cover]),这里只管判一个点落没落在上面、怎么跟模型说。
 *
 * 闲晃自己的浮层不算:主屏上注入触摸期间它们不接触摸(见 app 的 ScreenAccessibility.pastOverlays)。别家的管不了,只做到换个没盖住的地方按([clear])、盖严实了就如实说。
 */
object ScreenCover {
    /** 一块浮层:边界是千分位(0–999,和元素的 bounds 同一单位);[owner] 是它的包名或窗口标题,读不到为 null。 */
    data class Cover(val left: Int, val top: Int, val right: Int, val bottom: Int, val owner: String?) {
        fun contains(x: Int, y: Int) = x in left..right && y in top..bottom
    }

    /** 系统窗口列表里的一个窗口(像素):[overlay] 是无障碍浮层;[packageName] 取自它的根节点,读不到为 null。 */
    data class Win(val overlay: Boolean, val left: Int, val top: Int, val right: Int, val bottom: Int, val packageName: String?, val title: String?)

    /**
     * 从窗口列表里挑出别家的浮层,换成千分位。闲晃自己的([own])不算;没有大小的(收起来的窗口)不算;
     * 盖住大半屏的不算(那是整屏的遮罩,不是一颗球,读屏另有说法)。
     */
    fun covers(windows: List<Win>, own: String, width: Int, height: Int): List<Cover> {
        if (width <= 0 || height <= 0) return emptyList()
        return windows.filter { it.overlay && it.packageName != own && it.right > it.left && it.bottom > it.top }
            .filter { (it.right - it.left).toLong() * (it.bottom - it.top) * 2 < width.toLong() * height }
            .map { w ->
                fun nx(v: Int) = (v.toLong() * 1000 / width).toInt().coerceIn(0, 999)
                fun ny(v: Int) = (v.toLong() * 1000 / height).toInt().coerceIn(0, 999)
                Cover(nx(w.left), ny(w.top), nx(w.right), ny(w.bottom), w.packageName ?: w.title?.trim()?.ifEmpty { null })
            }
    }

    /** 点 ([x],[y])(千分位)落在哪块浮层上(有好几块取最小的);没有为 null。 */
    fun at(covers: List<Cover>, x: Int, y: Int): Cover? =
        covers.filter { it.contains(x, y) }.minByOrNull { (it.right - it.left) * (it.bottom - it.top) }

    /**
     * 要按的那一块([left]…[bottom],千分位)里没被浮层盖着的一点:中心没被盖就是中心,被盖了取离中心最近、离浮层还留一点空的那一处
     * (13r 复验4:「计算器」的中心压着正式包的悬浮球,按名字拿了 6 次都按在球上,而这一格左边一半露着)。整块都盖住了为 null。
     */
    fun clear(covers: List<Cover>, left: Int, top: Int, right: Int, bottom: Int): Pair<Int, Int>? {
        val cx = (left + right) / 2; val cy = (top + bottom) / 2
        if (at(covers, cx, cy) == null) return cx to cy
        val near = covers.map { it.copy(left = it.left - GAP, top = it.top - GAP, right = it.right + GAP, bottom = it.bottom + GAP) }
        fun along(a: Int, b: Int) = SPOTS.map { a + (b - a) * it / 8 }
        return along(left, right).flatMap { x -> along(top, bottom).map { y -> x to y } }.filter { (x, y) -> at(near, x, y) == null }
            .minByOrNull { (x, y) -> (x - cx) * (x - cx) + (y - cy) * (y - cy) }
    }

    private const val GAP = 8
    private val SPOTS = listOf(4, 3, 5, 2, 6, 1, 7)

    /** 给模型的说法(写进 pressedOn / releasedOn);[under] 是它下面那个控件的名字(已带引号),没有为 null。 */
    fun describe(cover: Cover, under: String?): String {
        val who = cover.owner?.let { "another app's floating window ($it)" } ?: "another app's floating window"
        return if (under != null) "$who, covering $under: the press lands on the floating window, not on what is under it"
        else "$who: the press lands on the floating window"
    }
}
