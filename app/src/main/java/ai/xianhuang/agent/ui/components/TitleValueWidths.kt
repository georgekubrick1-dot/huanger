package ai.xianhuang.agent.ui.components

/**
 * 「标题 + 右侧值」一行里两边怎么分宽度(纯计算,JVM 单测覆盖)。
 *
 * 0.6.14 RC0 vivo X60:英文下「语言与外观」右边的值「English · Follow the system」先量、占满,
 * 左边标题「Language & appearance」只剩一两个字母宽,被挤成竖排。规则改成:
 * - 放得下就各取所需,标题拿剩下的全部;
 * - 放不下时标题至少保留 min(自身单行宽, 可用宽 × [TITLE_MIN_FRACTION]),右边只拿余下的,
 *   值在自己的宽度里换行 / 省略号截断;
 * - 右边有几块(值、胶囊、箭头)时,先压最宽的那块,箭头这类小图标不被挤掉。
 */
object TitleValueWidths {
    /** 放不下时标题至少占可用宽度的这一比例(自身更短时按自身)。 */
    const val TITLE_MIN_FRACTION = 0.4f

    /** 一行的分配结果:标题宽、右边每一块的宽。 */
    data class Split(val title: Int, val trailing: List<Int>) {
        val trailingTotal: Int get() = trailing.sum()
    }

    /**
     * [available] 可用总宽;[titleNatural] 标题单行时的宽;[trailingNatural] 右边各块单行时的宽;
     * [gap] 块与块(含标题与右边)之间的间距。单位随意,同一套就行(布局里是像素)。
     */
    fun split(available: Int, titleNatural: Int, trailingNatural: List<Int>, gap: Int): Split {
        val avail = available.coerceAtLeast(0)
        val parts = trailingNatural.map { it.coerceAtLeast(0) }
        if (parts.isEmpty()) return Split(avail, emptyList())
        // 标题与右边之间一个间距,右边各块之间 n-1 个
        val gaps = gap * parts.size
        val want = parts.sum()
        val titleReserve = minOf(titleNatural.coerceAtLeast(0), (avail * TITLE_MIN_FRACTION).toInt())
        val budget = minOf(want, (avail - gaps - titleReserve).coerceAtLeast(0))
        val widths = shrinkWidest(parts, budget)
        val title = (avail - gaps - widths.sum()).coerceAtLeast(0)
        return Split(title, widths)
    }

    /** 各块总宽超过 [budget] 时,从最宽的那块开始压,直到放得下;压到 0 还不够才动下一块。 */
    fun shrinkWidest(natural: List<Int>, budget: Int): List<Int> {
        val out = natural.map { it.coerceAtLeast(0) }.toMutableList()
        var excess = out.sum() - budget.coerceAtLeast(0)
        if (excess <= 0) return out
        // 按宽度从大到小:第一块先压到和第二块一样宽(或压完多余),再一起压……这里取简单可预期的做法:
        // 最宽的一块单独让出;它让到 0 仍超出才轮到次宽的。
        for (i in out.indices.sortedByDescending { out[it] }) {
            if (excess <= 0) break
            val give = minOf(out[i], excess)
            out[i] -= give
            excess -= give
        }
        return out
    }
}
