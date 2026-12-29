package ai.xianhuang.agent.core.uistate

/**
 * 按编号点、又要在元素上落指时(这个 App 的控件点击不管用、或在主屏上注入)手指落在哪(0.7.3.10 淘宝确认订单页误点免密支付)。
 *
 * 落指是按坐标的:谁在那一点的最上面谁收到。元素的边框里有一块被别的可点控件盖着(悬浮的底部支付条、吸底按钮、输入法、
 * 上层窗口),往边框中心按就可能按到盖着的那个。这里只管「点准」:在目标边框里找没被盖住的一块往那儿按;
 * 一点也没露出来时说清楚,由调用方改用不靠坐标的控件点击,或者请模型先把它滚出来。
 *
 * 谁盖着谁按无障碍树的绘制顺序判([above]);判不出时当作可能盖着(只是不往重叠处按,元素别处照样能点)。
 * 像素坐标,纯函数,不碰安卓。
 */
object TapAim {
    data class Box(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
        val empty get() = width <= 0 || height <= 0
        fun intersect(o: Box) = Box(maxOf(left, o.left), maxOf(top, o.top), minOf(right, o.right), minOf(bottom, o.bottom))
        fun intersects(o: Box) = !intersect(o).empty
        fun contains(o: Box) = o.left >= left && o.top >= top && o.right <= right && o.bottom <= bottom
    }

    /** 点 ([x], [y]) 落在输入法窗口 [ime] 上(没弹输入法为 null):按下去打到的是键。右、下边界不算在内。 */
    fun underKeyboard(ime: Box?, x: Int, y: Int): Boolean =
        ime != null && x >= ime.left && x < ime.right && y >= ime.top && y < ime.bottom

    sealed interface Aim {
        /** 没有东西盖着:照旧在整个元素上落指。 */
        data class Clear(val box: Box) : Aim
        /** 有一部分被盖着:往 [box](元素露出来的最大一块)上落指。 */
        data class Free(val box: Box) : Aim
        /** 露出来的部分太小或没有,往哪按都可能按到盖着的东西;[by] 是盖得最多的那一个。 */
        data class Covered(val by: Box) : Aim
    }

    /**
     * [target] 元素在屏上的边框(已和屏幕取交),[covers] 可能盖在它上面的可点控件或上层窗口的边框。
     * 露出来的一块短边小于 [minSide] 像素就不算能按(按在边上一指头会压到盖着的东西)。
     */
    fun pick(target: Box, covers: List<Box>, minSide: Int): Aim {
        if (target.empty) return Aim.Covered(target)
        val hits = covers.map { it.intersect(target) }.filterNot { it.empty }
        if (hits.isEmpty()) return Aim.Clear(target)
        // 按所有盖着的边把目标切成格子,找全是空格子拼成的、短边最大的长方形(格子数很少,直接枚举)
        val xs = (listOf(target.left, target.right) + hits.flatMap { listOf(it.left, it.right) }).distinct().sorted()
        val ys = (listOf(target.top, target.bottom) + hits.flatMap { listOf(it.top, it.bottom) }).distinct().sorted()
        val cols = xs.size - 1
        val rows = ys.size - 1
        val free = Array(rows) { r -> BooleanArray(cols) { c ->
            val cell = Box(xs[c], ys[r], xs[c + 1], ys[r + 1])
            hits.none { it.contains(cell) }
        } }
        var best: Box? = null
        for (r0 in 0 until rows) for (c0 in 0 until cols) {
            if (!free[r0][c0]) continue
            var maxC = cols
            for (r1 in r0 until rows) {
                if (!free[r1][c0]) break
                var c1 = c0
                while (c1 < maxC && free[r1][c1]) c1++
                maxC = c1
                val box = Box(xs[c0], ys[r0], xs[maxC], ys[r1 + 1])
                if (best == null || better(box, best)) best = box
            }
        }
        val by = hits.maxBy { it.width.toLong() * it.height }
        val b = best ?: return Aim.Covered(by)
        return if (minOf(b.width, b.height) < minSide) Aim.Covered(by) else Aim.Free(b)
    }

    private fun better(a: Box, b: Box): Boolean {
        val sa = minOf(a.width, a.height)
        val sb = minOf(b.width, b.height)
        return sa > sb || sa == sb && a.width.toLong() * a.height > b.width.toLong() * b.height
    }

    /**
     * 树里从窗口根到某个节点的一级:[order] 是这一级节点在兄弟里的绘制顺序(AccessibilityNodeInfo.getDrawingOrder,
     * 系统按 Z 和自定义绘制顺序算好的,和触摸派发的先后一致;没填时全为 0),[index] 是它在父节点里的序号。
     */
    data class Step(val order: Int, val index: Int)

    enum class Z { ABOVE, BELOW, UNKNOWN, RELATED }

    /**
     * [other] 相对 [target] 在上面还是下面:从两条路径分叉的那一级比绘制顺序,大的画在后面、在上面。
     * 一条是另一条的前缀(祖先或子孙)为 [Z.RELATED];分叉那一级两边的绘制顺序一样(App 没填,都是 0)判不出,为 [Z.UNKNOWN]。
     */
    fun above(target: List<Step>, other: List<Step>): Z {
        val n = minOf(target.size, other.size)
        var i = 0
        while (i < n && target[i].index == other[i].index) i++
        if (i == n) return Z.RELATED
        val t = target[i].order
        val o = other[i].order
        return when {
            o > t -> Z.ABOVE
            o < t -> Z.BELOW
            else -> Z.UNKNOWN
        }
    }

    /** 走过的一个节点:[path] 从窗口根到它,[box] 它的边框(没和目标取交),[words] 它里面(连它自己)的字,没有字为 null。 */
    class Seen(val path: List<Step>, val box: Box, val scrollable: Boolean, val words: () -> Words?)

    /** 一块里面的字:[box] 所有写着字的控件合起来占的范围,[line] 其中最矮一个的高(差不多是一行字高)。 */
    class Words(val box: Box, val line: Int) {
        /** 边框贴着字:上下各空不到 [SNUG_Y] 行、左右各不到 [SNUG_X] 行(留给图标)。空得更多的多半是透明的占位层。 */
        fun hug(outer: Box): Boolean =
            box.top - outer.top <= SNUG_Y * line && outer.bottom - box.bottom <= SNUG_Y * line &&
                box.left - outer.left <= SNUG_X * line && outer.right - box.right <= SNUG_X * line
    }

    /**
     * 浮在目标所在滚动区上面的东西(悬浮胶囊、吸顶栏、吸底条)在 [seen] 里的序号:目标随列表滚、它不随着滚,又画在上面。
     * 不看它报没报可点:网页式框架画的浮层接了触摸却不报(0.7.3.19 农场 s23-ctrip-19:携程的「问AI或按住说话」胶囊
     * 盖着「黄鹤楼」,胶囊和里面的字都没报可点,同一个点点了 12 次、每次都进了 AI 页)。
     *
     * 要明确画在上面([Z.ABOVE])才算,里面没有字的不算。取最外面、边框又贴着自己的字的一块([Words.hug]):
     * 空出一大片的多半是透明的占位层,底下的东西照样看得见、点得到,往它里面找(飞猪首页的底部浮条外面套着一层几乎整屏高的;
     * 京东的底栏外面那层比底栏高一截,正好罩着上面的「立即登录」)。拿不准就不算,宁可照旧点下去。目标不在滚动区里时为空。
     */
    fun floating(target: List<Step>, seen: List<Seen>): List<Int> {
        val scroll = seen.filter { it.scrollable && it.path.size < target.size && it.path.indices.all { i -> it.path[i].index == target[i].index } }
            .maxByOrNull { it.path.size } ?: return emptyList()
        val picked = mutableListOf<Int>()
        for ((i, s) in seen.withIndex()) {
            val insideScroll = s.path.size >= scroll.path.size && scroll.path.indices.all { k -> s.path[k].index == scroll.path[k].index }
            if (insideScroll || s.box.contains(scroll.box) || above(target, s.path) != Z.ABOVE) continue
            val under = picked.any { p -> val a = seen[p].path; a.size < s.path.size && a.indices.all { k -> a[k].index == s.path[k].index } }
            if (under) continue
            if (s.words()?.hug(s.box) == true) picked += i
        }
        return picked
    }

    /** 露出来的一块至少这么宽(像素):短边的 1/100,不小于 [MIN_SIDE_FLOOR]。 */
    fun minSide(screenShortSide: Int): Int = maxOf(MIN_SIDE_FLOOR, screenShortSide / 100)

    const val MIN_SIDE_FLOOR = 8

    /** 浮层的边框离里面的字最多几行字高,见 [Words.hug]。实测:携程胶囊上下 1.1、左右 1.9;京东底栏外面的透明层上面空 4.8,飞猪的 34。 */
    private const val SNUG_Y = 1.5
    private const val SNUG_X = 3.0
}
