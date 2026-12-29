package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** OCR 只补无障碍树没有的可见文字，不把图上的字误认为可点击控件。 */
internal object VisibleText {
    /** ML Kit 给了置信度、又低于这个值的行不要;没给的照留。 */
    private const val MIN_CONFIDENCE = 0.4f
    /** 以中文为主的屏上,不含中文、字母数字不超过这么多个的零碎串才可能是认错的。 */
    private const val FRAGMENT = 4
    /** 数量的写法(x2、×12):一行里单独切出来的数量按钮(见 OcrLineSplit),不算认错的零碎串。 */
    private val QUANTITY = Regex("[xX×]\\d{1,3}")
    /** 一行有这么多面积已经被别的行认过,就算同一处被认了两遍。 */
    private const val SAME_PLACE = 0.65

    /**
     * 去掉认错的行:置信度低的;一个字母或数字也没有的;符号比字还多的;以中文为主的屏上不含中文的零碎串
     * (单个字母,或 [FRAGMENT] 个以内、字母和数字或符号混在一起的,多半是头像、图标被认成了字)。纯数字(时间、数量)和完整的短词照留。
     *
     * 同一处被两套模型各认一遍的只留一行(见 [readTwice])。
     */
    fun legible(lines: List<VisibleTextLine>): List<VisibleTextLine> {
        val chinese = lines.filter { l -> l.text.any(::cjk) && !unsure(l) }
        val twice = lines.filterTo(HashSet()) { readTwice(it, chinese) }
        // 是不是以中文为主,不数乱码那几行:乱码全是字母,数进去中文屏会被当成西文屏
        val letters = lines.filter { it !in twice }.flatMap { line -> line.text.filter(Char::isLetter).toList() }
        val cjkScreen = letters.isNotEmpty() && letters.count(::cjk) * 2 >= letters.size
        return lines.filterNot { noise(it, cjkScreen) || cjkScreen && it in twice }
    }

    /**
     * 手机上两套识别模型认同一帧(见 PhoneOcr):只认西文的那套不认识中文,会把一行中文读成一串乱码
     * (「Superman美式BBQ低温慢烤(张江店)」又成了「supermanžtBBQ1E(3K>IJS)I」),两行字不一样,[missing] 对不上,
     * 同一家店就成了两条(s23-ele-15:8 家答成 9 家)。所以不比字,比地方:一行里没有中文、它占的地方多半已经读出中文的,就是那一行的乱码。
     */
    private fun readTwice(line: VisibleTextLine, chinese: List<VisibleTextLine>): Boolean =
        line.bounds.size == 4 && line.text.none(::cjk) && chinese.sumOf { overlap(line.bounds, it.bounds) } >= SAME_PLACE

    private fun unsure(line: VisibleTextLine) = line.confidence != null && line.confidence < MIN_CONFIDENCE

    private fun noise(line: VisibleTextLine, cjkScreen: Boolean): Boolean {
        if (unsure(line)) return true
        val text = line.text.filterNot(Char::isWhitespace)
        val word = text.filter(Char::isLetterOrDigit)
        if (word.isEmpty() || text.length - word.length > word.length) return true
        if (!cjkScreen || word.any(::cjk) || word.all(Char::isDigit) || QUANTITY.matches(text)) return false
        return word.length == 1 || word.length <= FRAGMENT && (word.any(Char::isDigit) || text.length > word.length)
    }

    private fun cjk(c: Char) = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
        else -> false
    }

    fun missing(screen: ScreenSnapshot, recognized: List<VisibleTextLine>): List<VisibleTextLine> {
        val secret = screen.elements.filter { it.secret }.map { it.bounds } +
            screen.windows.flatMap { window ->
                val out = mutableListOf<List<Int>>()
                fun visit(node: UiTreeNode) {
                    if (node.secret) out += node.bounds
                    node.children.forEach(::visit)
                }
                window.nodes.forEach(::visit)
                out
            }
        val known = screen.elements.filter { !it.secret && it.name.isNotBlank() }
        val unique = mutableListOf<VisibleTextLine>()
        for (line in recognized.sortedWith(compareBy({ it.bounds.getOrElse(1) { 0 } }, { it.bounds.getOrElse(0) { 0 } }))) {
            val value = key(line.text)
            if (value.isEmpty() || line.bounds.size != 4 || line.bounds[2] <= line.bounds[0] || line.bounds[3] <= line.bounds[1]) continue
            if (secret.any { overlap(line.bounds, it) >= 0.3 }) continue
            if (known.any { overlap(line.bounds, it.bounds) >= 0.5 && same(value, key(it.name)) }) continue
            val duplicate = unique.indexOfFirst { overlap(line.bounds, it.bounds) >= SAME_PLACE && same(value, key(it.text)) }
            if (duplicate >= 0) {
                if (value.length > key(unique[duplicate].text).length) unique[duplicate] = line
            } else unique += line
        }
        return unique
    }

    fun json(lines: List<VisibleTextLine>): JsonArray = buildJsonArray {
        for (line in lines) add(buildJsonObject {
            put("text", line.text)
            put("bounds", JsonArray(line.bounds.map(::JsonPrimitive)))
            // 和 tap 的 x/y 同一套 0–999 坐标,模型不用自己换算
            put("center", JsonArray(listOf(JsonPrimitive((line.bounds[0] + line.bounds[2]) / 2), JsonPrimitive((line.bounds[1] + line.bounds[3]) / 2))))
            put("source", "ocr")
        })
    }

    private fun key(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    private fun same(a: String, b: String) = a == b || a.length >= 3 && b.contains(a) || b.length >= 3 && a.contains(b)

    /** 交集占 OCR 行本身面积的比例；大容器节点不会靠面积相等掩盖行文字。 */
    private fun overlap(a: List<Int>, b: List<Int>): Double {
        if (b.size != 4) return 0.0
        val width = (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0)
        val height = (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0)
        val area = (a[2] - a[0]).toLong() * (a[3] - a[1])
        return if (area > 0) width.toLong() * height / area.toDouble() else 0.0
    }
}
