package ai.xianhuang.agent.core.uistate

/**
 * 识别模型给的一行字里,隔得很开的几段是不是分开的几样东西(0.7.3.10 淘宝购物车:商品标题和右边的数量「×2」被认成一行,
 * 那一行的框从标题一直拉到数量,模型拿不到「×2」自己的位置,只能看图估,点偏了一行)。
 *
 * 同一行里相邻两段之间的空白比这一行的字高还宽([GAP_FACTOR] 倍以上),就从那里断开,各自成一行、各带自己的框;
 * 字间、词间的正常空白远小于字高,不会断开。只按几何切,不看字是什么。像素坐标,纯函数。
 */
object OcrLineSplit {
    /** 一行里的一段(识别模型的 element):字和它在图上的框。 */
    data class Piece(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** 空白宽过这一行字高的这么多倍才断开。 */
    const val GAP_FACTOR = 1.0

    /** 按大空白切开的几组(每组按从左到右);不用切时只有一组,就是原来那些段。 */
    fun split(pieces: List<Piece>): List<List<Piece>> {
        val valid = pieces.filter { it.right > it.left && it.bottom > it.top && it.text.isNotBlank() }
        if (valid.size < 2) return listOf(pieces)
        val sorted = valid.sortedBy { it.left }
        val heights = sorted.map { it.bottom - it.top }.sorted()
        val h = heights[heights.size / 2]
        val groups = mutableListOf(mutableListOf(sorted[0]))
        for (p in sorted.drop(1)) {
            val prev = groups.last()
            val gap = p.left - prev.maxOf { it.right }
            if (gap > h * GAP_FACTOR) groups += mutableListOf(p) else prev += p
        }
        return if (groups.size == 1) listOf(pieces) else groups
    }

    /** 一组的字:相邻两段都是拉丁字母或数字时中间留一个空格,其余直接接上(中文词间本来就没有空格)。 */
    fun text(group: List<Piece>): String = buildString {
        for (p in group) {
            val t = p.text.trim()
            if (isNotEmpty() && t.isNotEmpty() && last().isAsciiWord() && t.first().isAsciiWord()) append(' ')
            append(t)
        }
    }

    private fun Char.isAsciiWord() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
