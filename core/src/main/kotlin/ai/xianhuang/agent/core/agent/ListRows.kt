package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.uistate.DevNames
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.math.abs

/**
 * 一份读屏结果里的列表,一行(一张卡片)一条(0.7.3.20):车次、航班、酒店、订单这类列表,出发时刻、车次、票价要在一条里才对得上;
 * 拆成单个值再按值去重,两班车同价时后一班就没了价。[ValueLedger] 压缩时按它把读过的行留下。
 *
 * 只看结构,不认是哪家 App、哪类内容:
 * - 有界面树:一个节点下面有 [MIN_ROWS] 个以上同宽、占屏宽 [WIDE] 以上、各有几段文字且带数字的子节点,就是一个列表,一个子节点一行;
 * - 树残缺、靠识字读的屏:同一水平线上的几段字算一行。
 */
internal object ListRows {
    private const val MIN_ROWS = 3
    /** 千分位;窄的(日期条、筛选标签)不算列表行。 */
    private const val WIDE = 400
    private const val SAME_WIDTH = 15
    /** 一行最多多少字;长标题、长描述截断。 */
    const val ROW_CHARS = 110
    /** 一段字最多多少字(商品标题留前面这些就认得出是哪件)。 */
    private const val PIECE_CHARS = 32
    /** 图标字体的字、占位字符:画面上是图标,读出来是乱码。 */
    private val ICON = Regex("[\\p{Co}\\uFFFC\\u200B]")
    private val WS = Regex("\\s+")
    private val DIGIT = Regex("\\d")
    private val LETTER = Regex("\\p{L}")

    /** [bounds] 是千分位的 [左, 上, 右, 下]。 */
    private class Node(val label: String?, val bounds: List<Int>, val children: List<Node>) {
        val width get() = if (bounds.size == 4) bounds[2] - bounds[0] else 0
        /** 这个节点下面(含自己)的文字,按先后;下面已有几段字时,自己那段太长的说明是把它们合起来念的,不重复取。 */
        val texts: List<String> by lazy {
            val below = children.flatMap { it.texts }
            if (label == null || label in below || (below.size > 1 && label.length > PIECE_CHARS)) below else listOf(label) + below
        }
        val isRow get() = width >= WIDE && texts.size >= 2 && texts.any(DIGIT::containsMatchIn)
    }

    /** 列表的各行和这些行里用到的各段字(别处不再单列);[fromTree]:从界面树里认出来的(识字读的那份是同一屏的重复)。 */
    class Rows(val lines: List<String>, val used: Set<String>, val fromTree: Boolean)

    /** [screen]:工具结果里的那份屏幕(observe 的顶层,或动作结果的 `screen`)。没有列表为空。 */
    fun of(screen: JsonObject): Rows {
        val tree = tree(screen)
        val rows = tree.ifEmpty { if ("treeQuality" in screen) bands(screen) else emptyList() }
        return Rows(rows.mapNotNull(::join), rows.flatten().toSet(), tree.isNotEmpty())
    }

    private fun tree(screen: JsonObject): List<List<String>> {
        val roots = (screen["tree"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap(::children).map(::node)
        val lists = ArrayList<Pair<Node, List<Node>>>()
        fun walk(n: Node) {
            n.children.filter { it.isRow }.groupBy { (it.width + SAME_WIDTH / 2) / SAME_WIDTH }.values.maxByOrNull { it.size }
                ?.takeIf { it.size >= MIN_ROWS }?.let { lists += n to it }
            n.children.forEach(::walk)
        }
        // 一个窗口的各个根节点也可能就是各行
        roots.let { r -> walk(Node(null, listOf(0, 0, 1000, 1000), r)) }
        // 套着的列表只取行数多的那层(列表里一张卡片下面的几个规格不另算),一样多取外层
        val chosen = ArrayList<Pair<Node, List<Node>>>()
        for (l in lists.sortedByDescending { it.second.size }) if (chosen.none { inside(l.first, it.first) || inside(it.first, l.first) }) chosen += l
        return lists.filter { it in chosen }.flatMap { it.second }.map { it.texts }
    }

    /** 识字读出的行([visibleText],带位置):竖直方向重叠一半以上的算同一行,从左到右连起来。 */
    private fun bands(screen: JsonObject): List<List<String>> {
        val lines = (screen["visibleText"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val b = bounds(o); val t = text(o, "text") ?: return@mapNotNull null
            if (b.size == 4 && b[3] > b[1]) t to b else null
        }.sortedBy { (_, b) -> b[1] + b[3] }
        val bands = ArrayList<MutableList<Pair<String, List<Int>>>>()
        for (l in lines) {
            val last = bands.lastOrNull()?.first()?.second
            val b = l.second
            if (last != null && abs((last[1] + last[3]) - (b[1] + b[3])) <= minOf(last[3] - last[1], b[3] - b[1])) bands.last() += l
            else bands += mutableListOf(l)
        }
        return bands.map { band -> band.sortedBy { it.second[0] }.map { it.first }.distinct() }
            .filter { it.size >= 2 && it.any(DIGIT::containsMatchIn) && it.any(LETTER::containsMatchIn) }
    }

    /** 太长时先去掉开头两段(多半是名字)之后不带数字的说明,从后往前去:酒店卡片的价格在十来个设施标签后面,不能先被截掉。 */
    private fun join(texts: List<String>): String? {
        val pieces = texts.mapTo(ArrayList()) { if (it.length <= PIECE_CHARS) it else it.take(PIECE_CHARS) + "…" }
        while (pieces.sumOf { it.length + 1 } > ROW_CHARS + 1) {
            val at = pieces.indices.lastOrNull { it >= 2 && !DIGIT.containsMatchIn(pieces[it]) } ?: pieces.lastIndex
            pieces.removeAt(at)
        }
        return pieces.joinToString(" ").takeIf(DIGIT::containsMatchIn)
    }

    private fun inside(a: Node, b: Node): Boolean = b.children.any { it === a || inside(a, it) }

    private fun node(o: JsonObject): Node =
        Node(text(o, "text") ?: text(o, "description")?.takeUnless { it == "image" }, bounds(o), children(o).map(::node))

    private fun children(o: JsonObject): List<JsonObject> =
        listOf("nodes", "children").flatMap { (o[it] as? JsonArray).orEmpty() }.mapNotNull { it as? JsonObject }

    /** 去掉图标字、把连着的空白并成一个。 */
    fun clean(text: String): String = WS.replace(ICON.replace(text, ""), " ").trim()

    private fun text(o: JsonObject, key: String): String? = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        ?.let(::clean)?.takeUnless { it.isEmpty() || DevNames.matches(it) || ValueLedger.isDevName(it) }

    private fun bounds(o: JsonObject): List<Int> = (o["bounds"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.intOrNull }.orEmpty()
}
