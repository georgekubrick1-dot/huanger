package ai.xianhuang.agent.core.uistate

import kotlin.math.abs

/**
 * 树读不出点的那一处、画面也几乎没动时，用落点那一行附近的屏上文字(OCR)核对有没有变化。
 * 0.7.0 上报 0cfd1094：淘宝闪购购物车里点「−」把 3 份减成 2 份，只变了一个数字和合计，画面差异 0.01、
 * 树读不到，被判成「看不出变化」第三次而叫停；屏上文字其实从「3」变成了「2」。
 *
 * 只看落点上下 [BAND] 内的行(坐标 0–999 网格)，整屏其他位置 OCR 的抖动不算；两边都没读到字时不下结论(null)。
 */
internal object OcrRowChange {
    /** 落点上下多远算「这一行」。 */
    const val BAND = 60

    fun changed(before: List<VisibleTextLine>, after: List<VisibleTextLine>, region: List<Int>?): Boolean? {
        if (region == null || region.size != 4) return null
        if (before.isEmpty() || after.isEmpty()) return null
        val cy = (region[1] + region[3]) / 2
        fun row(lines: List<VisibleTextLine>) = lines
            .filter { it.bounds.size == 4 && abs((it.bounds[1] + it.bounds[3]) / 2 - cy) <= BAND }
            .map { it.text.filterNot(Char::isWhitespace) }
            .filter { it.isNotEmpty() }
            .sorted()
        val a = row(before)
        val b = row(after)
        if (a.isEmpty() && b.isEmpty()) return null
        return a != b
    }
}
