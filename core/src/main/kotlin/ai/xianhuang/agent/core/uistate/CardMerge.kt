package ai.xianhuang.agent.core.uistate

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 新屏瘦身(screenSlim)时电商长列表的商品卡片合成一条:一个可点的节点下面有价格和几段文字的,就是一张卡片,
 * 给模型的只有「标题前 [TITLE_CHARS] 个字 + 价格 + 点按编号」,卡片里零碎的小控件(销量、标签、店名、小按钮)不再单列。
 * 这是让一屏少占字,不是限制看几件商品:列表有多少张卡片就给多少条。
 */
object CardMerge {
    const val TITLE_CHARS = 24
    private val PRICE = Regex("[¥￥]\\s*\\d+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?\\s*元")
    private const val MIN_TEXTS = 3

    data class Card(val ref: String, val title: String, val price: String, val bounds: List<Int>)

    /** 这块屏上的卡片(最外层的那一张;卡片里套的卡片不再算)。 */
    fun cards(s: ScreenSnapshot): List<Card> {
        val out = mutableListOf<Card>()
        fun walk(n: UiTreeNode) {
            card(n)?.let { out += it; return }
            n.children.forEach(::walk)
        }
        s.windows.forEach { w -> w.nodes.forEach(::walk) }
        return out
    }

    private fun card(n: UiTreeNode): Card? {
        if (!n.clickable || n.bounds.size != 4) return null
        val texts = mutableListOf<String>()
        val refs = mutableListOf<String>()
        fun collect(x: UiTreeNode) {
            listOfNotNull(x.text, x.description).map { it.trim() }.filter { it.isNotEmpty() }.forEach { if (it !in texts) texts += it }
            x.ref?.let(refs::add)
            x.children.forEach(::collect)
        }
        collect(n)
        if (texts.size < MIN_TEXTS) return null
        // 输入框、开关在卡片里时不是商品卡片(表单行),不合并
        if (hasControl(n)) return null
        val price = texts.firstNotNullOfOrNull { PRICE.find(it)?.value?.filterNot(Char::isWhitespace) } ?: return null
        val ref = n.ref ?: refs.firstOrNull() ?: return null
        val title = texts.filterNot { PRICE.containsMatchIn(it) && it.length <= 12 }.maxByOrNull { it.length } ?: return null
        return Card(ref, title.replace('\n', ' ').take(TITLE_CHARS), price, n.bounds)
    }

    private fun hasControl(n: UiTreeNode): Boolean = n.editable || n.checkable || n.wheel || n.children.any(::hasControl)

    /** 落在某张卡片里(中心在卡片范围内)但不是那张卡片的点按编号的元素:瘦身时不单列。 */
    fun hidden(cards: List<Card>, e: UiElement): Boolean = cards.any { c ->
        e.ref != c.ref && e.centerX >= c.bounds[0] && e.centerX <= c.bounds[2] && e.centerY >= c.bounds[1] && e.centerY <= c.bounds[3]
    }

    /** 窗口树里把卡片节点换成一条 `{"role":"card","ref":..,"text":"标题 价格"}`,子节点不再展开。 */
    fun replaceInTree(tree: JsonArray, s: ScreenSnapshot, cards: List<Card>): JsonArray {
        if (cards.isEmpty()) return tree
        val byBounds = cards.associateBy { it.bounds }
        fun swap(raw: UiTreeNode, json: JsonElement): JsonElement {
            byBounds[raw.bounds]?.takeIf { raw.clickable }?.let { c ->
                return buildJsonObject { put("role", "card"); put("ref", c.ref); put("text", c.title + " " + c.price) }
            }
            val o = json as? JsonObject ?: return json
            val kids = o["children"]?.jsonArray ?: return json
            return JsonObject(o + ("children" to JsonArray(raw.children.zip(kids).map { (r, j) -> swap(r, j) })))
        }
        return JsonArray(s.windows.zip(tree).map { (w, j) ->
            val o = j.jsonObject
            val nodes = o["nodes"]?.jsonArray ?: return@map j
            JsonObject(o + ("nodes" to JsonArray(w.nodes.zip(nodes).map { (r, n) -> swap(r, n) })))
        })
    }

    /** 一屏发给模型的字数上限(约):超过时只发屏上看得见的部分,并告诉模型下面还有、可以下滑。 */
    const val SCREEN_CHAR_CAP = 8_000
    const val MORE_BELOW = "This screen was too long to send whole; only the visible part is shown. There is more below: scroll down to see it."

    /** 屏幕的正文超过 [SCREEN_CHAR_CAP] 时用的元素表:按屏上顺序留到字数够了为止(读屏本来只收看得见的控件)。 */
    fun capElements(elements: JsonArray, budget: Int): JsonArray {
        val kept = mutableListOf<JsonElement>()
        var used = 0
        for (e in elements) {
            val len = e.toString().length + 1
            if (used + len > budget) break
            kept += e; used += len
        }
        return JsonArray(kept)
    }

    internal fun price(text: String): String? = PRICE.find(text)?.value
}
