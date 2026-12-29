package ai.xianhuang.agent.core.uistate

import kotlin.math.max

/**
 * 按屏上文字的框把点击点对准(0.7.3.10 淘宝买书):树读不到的页面上,模型要么按描述点(树里没有就找不到),
 * 要么看截图估坐标(数量「×2」这种小按钮常偏半行到一行)。屏上文字(OCR)本来带框,这里拿它来定位。坐标都是 0–999。
 *
 * - [described]:按描述点、树里对不上时,在此刻的屏上文字里找唯一对上的一行,按它的中心点。
 * - [snap]:坐标点击带了 target,target 里用「」引着的字在屏上有唯一一处、点击点就落在它旁边一点点(没落进框里)时,
 *   挪到那个框的中心。离得远的不动:模型可能是故意点字旁边的勾选框、图标。
 */
object TextAim {
    sealed interface Match {
        data class Found(val line: VisibleTextLine, val exact: Boolean) : Match
        data class Ambiguous(val lines: List<VisibleTextLine>) : Match
        data object None : Match
    }

    /** 和 [DescribedTarget] 同样从严到宽分层:完全相同 → 以描述开头 → 包含描述(描述至少两个字)。同一层不止一处为 [Match.Ambiguous]。 */
    fun described(lines: List<VisibleTextLine>, text: String): Match {
        val want = norm(text)
        if (want.isEmpty()) return Match.None
        val pool = lines.filter { it.bounds.size == 4 && norm(it.text).isNotEmpty() }
        val tiers: List<(String) -> Boolean> = listOf({ it == want }, { it.startsWith(want) }, { want.length >= 2 && want in it })
        for ((i, test) in tiers.withIndex()) {
            val hits = distinct(pool.filter { test(norm(it.text)) })
            if (hits.isEmpty()) continue
            return if (hits.size == 1) Match.Found(hits[0], exact = i == 0) else Match.Ambiguous(hits)
        }
        return Match.None
    }

    /** 挪过去的点和对上的那段字。 */
    data class Snap(val x: Int, val y: Int, val text: String)

    /**
     * 坐标点击的纠偏:[target] 里「」(或引号)引着的字,在屏上文字 [lines] 和元素 [elements] 里找名字相同的框;
     * 点击点已经在某个对上的框里、对上的不止一处、或离得比 [margin] 远时为 null(照模型给的点)。
     * [margin]:框的高度和 [MIN_MARGIN] 取大。
     */
    fun snap(x: Int, y: Int, target: String?, lines: List<VisibleTextLine>, elements: List<UiElement>): Snap? {
        val quoted = quotes(target ?: return null).map(::norm).filter { it.isNotEmpty() }
        if (quoted.isEmpty()) return null
        val boxes = lines.filter { it.bounds.size == 4 }.map { it.text to it.bounds } +
            elements.filter { it.bounds.size == 4 && it.name.isNotBlank() }.map { it.name to it.bounds }
        val hits = distinctBoxes(boxes.filter { (t, _) -> quoted.any { q -> same(norm(t), q) } })
        if (hits.isEmpty() || hits.any { (_, b) -> x in b[0]..b[2] && y in b[1]..b[3] }) return null
        val near = hits.filter { (_, b) -> gap(x, y, b) <= max(b[3] - b[1], MIN_MARGIN) }
        val (text, b) = near.singleOrNull() ?: return null
        return Snap((b[0] + b[2]) / 2, (b[1] + b[3]) / 2, text)
    }

    /**
     * 点 ([x], [y]) 落在屏上文字的哪一行里:正好一行时给它的字,不在任何一行里、或落在不止一处(两行的框叠着)为 null。
     * 两套识别模型认出的同一处只算一处(见 [distinct])。
     */
    fun under(x: Int, y: Int, lines: List<VisibleTextLine>): String? =
        distinct(lines.filter { l -> l.bounds.size == 4 && norm(l.text).isNotEmpty() && x in l.bounds[0]..l.bounds[2] && y in l.bounds[1]..l.bounds[3] })
            .singleOrNull()?.text?.trim()

    /** 点击点没落进框时允许偏出去的最小距离(0–999 网格,约半行字)。 */
    const val MIN_MARGIN = 20

    private val QUOTES = Regex("「([^」]+)」|“([^”]+)”|\"([^\"]+)\"")

    internal fun quotes(s: String): List<String> = QUOTES.findAll(s).mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }.toList()

    /** 字相同,或只差末尾一两个符号(「美丽新世界」和屏上的「美丽新世界>」)。 */
    private fun same(a: String, b: String): Boolean {
        if (a == b) return true
        val (short, long) = if (a.length <= b.length) a to b else b to a
        return short.length >= 2 && long.startsWith(short) && long.length - short.length <= 2 && long.drop(short.length).none(Char::isLetterOrDigit)
    }

    /** 点到框的距离(在框里为 0),按两个方向上较远的那个算。 */
    private fun gap(x: Int, y: Int, b: List<Int>): Int = max(max(b[0] - x, x - b[2]).coerceAtLeast(0), max(b[1] - y, y - b[3]).coerceAtLeast(0))

    /** 两套识别模型认出的同一处(框几乎重合)只算一处。 */
    private fun distinct(lines: List<VisibleTextLine>): List<VisibleTextLine> =
        lines.fold(mutableListOf()) { acc, l -> if (acc.none { overlaps(it.bounds, l.bounds) }) acc += l; acc }

    private fun distinctBoxes(boxes: List<Pair<String, List<Int>>>): List<Pair<String, List<Int>>> =
        boxes.fold(mutableListOf()) { acc, p -> if (acc.none { overlaps(it.second, p.second) }) acc += p; acc }

    private fun overlaps(a: List<Int>, b: List<Int>): Boolean {
        val w = (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0)
        val h = (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0)
        val small = minOf((a[2] - a[0]) * (a[3] - a[1]), (b[2] - b[0]) * (b[3] - b[1]))
        return small > 0 && w * h * 2 >= small
    }

    /** 去掉空白、不分大小写;乘号写成 x(「×2」和「x2」是同一个数量)。 */
    private fun norm(s: String) = s.filterNot(Char::isWhitespace).lowercase().replace('×', 'x')
}
