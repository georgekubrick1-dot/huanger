package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.PipPhysics.Dock
import ai.xianhuang.agent.ui.PipPhysics.Side

/**
 * 小窗的三档大小(收起 / 放大 / 拉满),单位 dp。单屏和多屏的每块屏都按这一套算,外框紧贴画面:
 * 宽度先取这一档的基准,高度按画面的长宽比([aspect] = 高 / 宽)算,再加上玻璃框的内边距([inset]);
 * 放不下时按比例整体缩小,画面整张放得下、不裁、不留白边。
 */
object PipSizing {
    const val COLLAPSED = 96f
    const val EXPANDED = 220f
    const val LANDSCAPE_COLLAPSED = 220f
    const val LANDSCAPE_EXPANDED = 320f
    /** 可用区域四周合计留出的空白(两边各 12)。 */
    const val AREA_MARGIN = 24f

    /** 玻璃框比画面多出来的那一圈(两边合计):收起 6、放大 8(框的内边距 3 / 4)。 */
    fun inset(expanded: Boolean): Float = if (expanded) 8f else 6f

    /** 这一档的目标宽高(dp)。[availWidth]/[availHeight] 是区域减去 [AREA_MARGIN] 后能放小窗的空间。 */
    fun target(full: Boolean, expanded: Boolean, landscape: Boolean, aspect: Float, availWidth: Float, availHeight: Float): Pair<Float, Float> {
        val big = expanded || full
        val base = when {
            full -> availWidth
            landscape -> if (big) LANDSCAPE_EXPANDED else LANDSCAPE_COLLAPSED
            else -> if (big) EXPANDED else COLLAPSED
        }
        val inset = inset(big)
        val content = minOf(base - inset, (availWidth - inset).coerceAtLeast(1f), (availHeight - inset).coerceAtLeast(1f) / aspect)
        return content + inset to content * aspect + inset
    }
}

/**
 * 几个小窗同时在屏上(多屏并行)时怎么摆,单位像素,与界面无关以便测试。只有一个小窗时结果和单屏的
 * [PipPhysics.Bounds.position] 完全一样。规则:
 * 1. 每个小窗按自己的 [Dock] 贴左边或右边、竖向停在自己的比例上(和单屏一样各自拖、各自贴边);
 * 2. 贴在同一边的几个小窗按竖向位置排成一列,彼此留 [Area.gap],挤不下时往上 / 往下推开,互不压住;
 * 3. 放大的那一个独占它那一边,同一边的其他小窗临时排到对边(不改它们自己的贴边,收起后回原处);
 *    放大的窗宽度不超过「区域宽 − 对边那列的宽 − 三道边距」,两列并排不重叠;
 * 4. 一列竖着放不下时先把这一列的小窗等比缩小(最小到 [MIN_SCALE]),还放不下就把最靠下的挪到对边,
 *    最后仍放不下再继续等比缩小,保证不重叠;
 * 5. 拉满的那一个独占整块区域,其他小窗这时不显示(由调用方只传拉满的那一个)。
 */
object PipArrangement {
    const val MIN_SCALE = 0.67f

    /** 区域:[width]×[height],[top]/[bottom] 是要让开的顶栏和输入框,[margin] 离边距离,[gap] 窗与窗之间。 */
    data class Area(val width: Float, val height: Float, val margin: Float, val top: Float, val bottom: Float, val gap: Float = margin) {
        val upper get() = top + margin
        val limit get() = height - bottom - margin
    }

    /** 一个小窗:停的位置、当前宽高、画面长宽比(高 / 宽)和玻璃框内边距(像素,缩放时外框仍紧贴画面)、是否放大。 */
    data class Item(val dock: Dock, val w: Float, val h: Float, val aspect: Float, val inset: Float, val expanded: Boolean = false) {
        fun resized(width: Float): Item = copy(w = width, h = (width - inset) * aspect + inset)
    }

    /** 第一步的结果:这个小窗实际排在哪一边、目标宽高。 */
    data class Plan(val side: Side, val w: Float, val h: Float)

    data class Rect(val x: Float, val y: Float, val w: Float, val h: Float) {
        fun overlaps(o: Rect) = x < o.x + o.w && o.x < x + w && y < o.y + o.h && o.y < y + h
    }

    private fun Side.other() = if (this == Side.Start) Side.End else Side.Start

    /** 第一步:分边、定大小(用目标大小算,结果交给界面做大小动画)。 */
    fun plan(items: List<Item>, area: Area): List<Plan> {
        if (items.isEmpty()) return emptyList()
        val avail = (area.limit - area.upper).coerceAtLeast(1f)
        val sides = items.map { it.dock.side }.toMutableList()
        val sized = items.toMutableList()
        val bigIndex = items.indexOfFirst { it.expanded }
        val bigSide = if (bigIndex >= 0) items[bigIndex].dock.side else null
        // 3. 放大的独占一边
        if (bigSide != null) items.indices.forEach { i -> if (i != bigIndex && sides[i] == bigSide) sides[i] = bigSide.other() }
        fun column(side: Side) = items.indices.filter { sides[it] == side && it != bigIndex }
            .sortedWith(compareBy({ items[it].dock.fraction }, { it }))
        fun needed(idx: List<Int>, scale: Float) = idx.sumOf { (sized[it].resized(sized[it].w * scale).h).toDouble() }.toFloat() + area.gap * (idx.size - 1).coerceAtLeast(0)
        // 4. 最小缩放也放不下:最靠下的挪到对边(对边不是放大那一边时)
        for (side in Side.entries) {
            val other = side.other()
            if (other == bigSide) continue
            var col = column(side)
            while (col.size > 1 && needed(col, MIN_SCALE) > avail && needed(column(other) + col.last(), MIN_SCALE) <= avail) {
                sides[col.last()] = other
                col = column(side)
            }
        }
        // 每一列各自等比缩小到放得下
        for (side in Side.entries) {
            val col = column(side)
            if (col.isEmpty()) continue
            val total = col.sumOf { sized[it].h.toDouble() }.toFloat()
            val room = avail - area.gap * (col.size - 1)
            if (total > room) {
                // 外框按画面比例缩:内边距不缩,解出宽度
                val s = (room / total).coerceAtLeast(0.05f)
                col.forEach { sized[it] = sized[it].resized(sized[it].w * s) }
                // 内边距不缩会让总高略超:按剩余超出再修一次
                var over = needed(col, 1f) - avail
                var guard = 0
                while (over > 0.5f && guard++ < 8) {
                    val k = (1f - over / needed(col, 1f)).coerceIn(0.05f, 1f)
                    col.forEach { sized[it] = sized[it].resized(sized[it].w * k) }
                    over = needed(col, 1f) - avail
                }
            }
        }
        // 放大的宽度不压到对边那一列
        if (bigIndex >= 0 && bigSide != null) {
            val otherCol = column(bigSide.other())
            if (otherCol.isNotEmpty()) {
                val colW = otherCol.maxOf { sized[it].w }
                val cap = area.width - colW - area.margin * 3
                if (sized[bigIndex].w > cap) sized[bigIndex] = sized[bigIndex].resized(cap.coerceAtLeast(1f))
            }
        }
        return items.indices.map { Plan(sides[it], sized[it].w, sized[it].h) }
    }

    /**
     * 第二步:按 [sides](第一步分好的边)和小窗此刻的大小([items] 里的 w/h,可以是动画途中的)摆位置,返回每个小窗的左上角。
     * 同一边的按竖向排开不重叠。
     */
    fun positions(items: List<Item>, sides: List<Side>, area: Area): List<Pair<Float, Float>> {
        val ys = FloatArray(items.size)
        for (side in Side.entries) {
            val col = items.indices.filter { sides[it] == side }
            if (col.isEmpty()) continue
            // 每个窗自己想停的高度(和单屏一样按比例落在它自己的可停范围里)
            val want = col.associateWith { i ->
                val it = items[i]
                val lower = maxOf(area.upper, area.height - it.h - area.bottom - area.margin)
                area.upper + (lower - area.upper) * it.dock.fraction.coerceIn(0f, 1f)
            }
            val order = col.sortedWith(compareBy({ want.getValue(it) }, { it }))
            // 往下推开
            var floor = Float.NEGATIVE_INFINITY
            for (i in order) { ys[i] = maxOf(want.getValue(i), floor); floor = ys[i] + items[i].h + area.gap }
            // 底下越界的往上推
            var ceil = area.limit
            for (i in order.asReversed()) { ys[i] = minOf(ys[i], ceil - items[i].h); ceil = ys[i] - area.gap }
            // 顶上不钻进顶栏(地方实在不够时宁可靠上,和单屏一样)
            floor = area.upper
            for (i in order) { ys[i] = maxOf(ys[i], floor); floor = ys[i] + items[i].h + area.gap }
        }
        return items.indices.map { i ->
            val x = if (sides[i] == Side.Start) area.margin else maxOf(area.margin, area.width - items[i].w - area.margin)
            x to ys[i]
        }
    }

    /** 两步合起来(测试和一次性摆放用):返回每个小窗最终的矩形。 */
    fun layout(items: List<Item>, area: Area): List<Rect> {
        val plan = plan(items, area)
        val sized = items.mapIndexed { i, it -> it.copy(w = plan[i].w, h = plan[i].h) }
        return positions(sized, plan.map { it.side }, area).mapIndexed { i, (x, y) -> Rect(x, y, sized[i].w, sized[i].h) }
    }
}
