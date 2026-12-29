package ai.xianhuang.agent.core.uistate

/**
 * 用手指滑动代替滚动时,这一笔从哪到哪:起点、终点都落在那块可滚动内容里面。纯函数,单位随调用方(千分位或像素)。
 *
 * 为什么要收进去:原来按整屏排(屏幕中点上下各半个幅度),幅度大时起点跑到可滚动内容外面。vivo 设置首页的标题和搜索栏是固定的,
 * 列表从屏高 20% 才开始;往上滚(手指往下划)的起点在 17.5%,压在搜索栏上,列表一动不动(两次
 * 运行往上滚 10 次都没动;adb 同一起点 4 次不动,起点挪进列表一次到顶)。往下滚的起点在屏幕下部,本来就在列表里,所以只有往上坏。
 */
object ScrollSpan {
    /** 起点终点离可滚动内容的边至少留这么多(占这块内容在滑动方向上长度的比例):贴着边起手容易按到相邻的栏。 */
    const val MARGIN = 0.06
    /** 这块内容在滑动方向上短于整屏的这个比例就不认(一行高的横滑条、小选择器):照整屏排。 */
    const val MIN_SHARE = 0.25

    /**
     * 一条轴上的一笔:[low]..[high] 是可滚动内容在这条轴上的范围,[want] 是想滑的距离(正数),[forward] 为 true 时手指往坐标大的方向走。
     * 返回 (起点, 终点):以 [center](不给就是内容中点)为中心、两端收在留边之内;一头顶到留边时整笔往里挪,放不下 [want] 就滑到两头留边为止。
     */
    fun within(low: Int, high: Int, want: Int, forward: Boolean, center: Int? = null): Pair<Int, Int> {
        val margin = ((high - low) * MARGIN).toInt()
        val a = low + margin
        val b = high - margin
        val length = want.coerceAtMost(b - a).coerceAtLeast(0)
        val start = ((center ?: ((low + high) / 2)) - length / 2).coerceIn(a, b - length)
        val end = start + length
        return if (forward) start to end else end to start
    }

    /**
     * 这一屏上要滚的是哪一块:先在没被压着的里挑([ScrollFacts.behind]),再取在滑动方向上够长的里面最大的,一样大的取里层的
     * (翻页容器和它里面的列表常常一样大)。上下滚不挑只能左右滚的。给了点 ([x],[y]) 的只看包住它的。
     * 没有够长的为 null;[minShare] 给 0 时不管长短。
     *
     * 只比大小会滚到弹层后面去:华住会「品牌价格」弹层占屏高 18%–68%,后面的酒店列表占 21%–100%,更大;
     * 往下滚 17 次有 14 次起点落在弹层下面的灰罩上,弹层没动(0.7.3.19 农场 vivo-huazhu-5)。
     */
    fun pick(elements: List<UiElement>, vertical: Boolean, x: Int? = null, y: Int? = null, minShare: Double = MIN_SHARE): UiElement? {
        val able = elements.filter { e ->
            e.scrollable && e.bounds.size == 4 && e.bounds[2] > e.bounds[0] && e.bounds[3] > e.bounds[1] &&
                (if (vertical) e.bounds[3] - e.bounds[1] else e.bounds[2] - e.bounds[0]) >= 1000 * minShare &&
                !(vertical && e.scroll?.sideways == true) &&
                (x == null || y == null || (x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3]))
        }
        val front = able.filter { it.scroll?.behind != true }.ifEmpty { able }
        return front.withIndex().maxWithOrNull(compareBy<IndexedValue<UiElement>> { size(it.value.bounds) }.thenBy { it.index })?.value
    }

    /**
     * 认不出可滚动区时,手指划过的那一片(千分位 [left, top, right, bottom];没给点按屏幕中间)。比整屏小,好分清是内容滚了还是别处在动:
     * 飞猪的「价格/星级」面板控件树是空的、本身也不能滚,往下滚时只有屏顶的轮播图换了一张(12-25 红米实测)。
     */
    fun swept(vertical: Boolean, x: Int? = null, y: Int? = null): List<Int> {
        val cx = x ?: 500; val cy = y ?: 500
        val (w, h) = if (vertical) SWEPT_ACROSS to SWEPT_ALONG else SWEPT_ALONG to SWEPT_ACROSS / 4
        return listOf((cx - w).coerceAtLeast(0), (cy - h).coerceAtLeast(0), (cx + w).coerceAtMost(999), (cy + h).coerceAtMost(999))
    }

    /** 读屏时走到的一块可滚动区:[path] 从窗口到它的每一级(见 [TapAim.Step]),[bounds] 千分位。 */
    class Layer(val path: List<TapAim.Step>, val bounds: List<Int>, val sideways: Boolean)

    /**
     * [layers] 里被另一块压着的(序号):另一块不是它的里层或外层,画在它上面,能上下滚、够高([MIN_SHARE]),
     * 而且两块重叠的部分占小的那块一半以上。左右并排的两列、列表里的横条都不算。
     */
    fun behind(layers: List<Layer>): Set<Int> = layers.indices.filter { i ->
        layers.indices.any { j ->
            val under = layers[i]; val over = layers[j]
            i != j && !over.sideways && over.bounds[3] - over.bounds[1] >= 1000 * MIN_SHARE && above(under.path, over.path) &&
                2 * overlap(under.bounds, over.bounds) >= minOf(size(under.bounds), size(over.bounds))
        }
    }.toSet()

    /** 绘制顺序一样(没填)时按安卓默认的先后:同级里后面的画在上面。 */
    private fun above(under: List<TapAim.Step>, over: List<TapAim.Step>): Boolean = when (TapAim.above(under, over)) {
        TapAim.Z.ABOVE -> true
        TapAim.Z.UNKNOWN -> under.zip(over).first { (a, b) -> a.index != b.index }.let { (a, b) -> b.index > a.index }
        else -> false
    }

    /** [swept] 离中心多远:滑的方向上按中等一滚的距离,横过来的方向上几乎到两边(竖滑时整行字都动)。 */
    private const val SWEPT_ALONG = 250
    private const val SWEPT_ACROSS = 400

    private fun size(b: List<Int>) = (b[2] - b[0]).toLong() * (b[3] - b[1])
    private fun overlap(a: List<Int>, b: List<Int>): Long =
        (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0).toLong() * (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0)
}
