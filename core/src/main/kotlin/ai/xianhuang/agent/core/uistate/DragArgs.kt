package ai.xianhuang.agent.core.uistate

import ai.xianhuang.agent.core.tool.ArgError
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * phone_drag 的 from / to / via 各点怎么写都认(76 次调用里 16 次因写法被拒,
 * 模型给过 `"385,488"`、`"[382, 542]"`、`{"x":..,"y":..}`、`@e87`、图标名):
 * - 坐标:`[x,y]`、`"x,y"`、`"[x, y]"`、`{"x":x,"y":y}`,都是千分位 0–999;
 * - 控件引用:`"@e87"`(同 phone_tap 的 ref,`e87` 也认)或 `{"ref":"@e87"}`,取那个控件此刻边界的中心;
 * - 控件的名字:屏上显示的字,此刻屏上正好一个对得上才用。
 * - 桌面的格子:`"r3c2"`(读屏结果 homeGrid 里的第 3 排第 2 格),取那一格的中心;
 * - `to` 另可写 `"empty"`:落在这一页(给了 toPage 就是目标页)第一个空格上,到了再看哪格空着。给了 toPage 而没写 `to` 等同 `"empty"`。
 * 途经点另可带停留:`[x,y,pauseMs]`、`{"x":..,"y":..,"pauseMs":..}`、`{"ref":..,"pauseMs":..}`;只有 `{"pauseMs":..}` 是在上一个点原地停。
 * 复验里被拒过的写法也认:顶层的 `fromX/fromY/toX/toY`(等同 from / to)。
 * `item`:按坐标拿东西时说明拿的是什么(也认写在 from 对象里的 name / element):工具按下前核对那一点上确实是它。
 * `folder`:放进的文件夹叫什么;没写 `to` 时落点就是这个文件夹。
 * `toPage`:落在哪一页——页码(桌面读得到页码时),或 `"next"` / `"previous"` / `"+2"` / `"-1"`(相对此刻这一页)。
 * 这里只解析(纯函数);引用和名字由执行入口对着此刻的一屏换成坐标(见 Interfaces.dragAims),之后的守卫、判定、执行只见 `[x,y]`。
 */
internal object DragArgs {
    sealed interface Aim {
        val pauseMs: Int?
        data class Point(val x: Int, val y: Int, override val pauseMs: Int? = null) : Aim
        data class Ref(val ref: String, override val pauseMs: Int? = null) : Aim
        data class Named(val name: String, override val pauseMs: Int? = null) : Aim
        /** 桌面的一格(homeGrid 的 r 排 c 列)。 */
        data class Cell(val row: Int, val column: Int, override val pauseMs: Int? = null) : Aim
        /** 第一个空格(只用于 to):到了那一页再看。 */
        data object Empty : Aim { override val pauseMs: Int? = null }
        /** 途经点只写了停留:在上一个点原地停。 */
        data class Stay(override val pauseMs: Int?) : Aim
    }

    /** 落在哪一页:[Absolute] 是页码,[Relative] 是相对此刻这一页挪几页(正数往后)。 */
    sealed interface Page {
        data class Absolute(val number: Int) : Page
        data class Relative(val delta: Int) : Page
    }

    class Parsed(
        val from: Aim, val to: Aim, val via: List<Aim>, val toPage: Page? = null,
        /** 按坐标拿东西时说的「拿的是什么」(`item`,或写在 from 对象里的名字):按下前核对那一点上确实是它。 */
        val item: String? = null,
        /** 放进的文件夹叫什么(`folder`):建成后改成这个名字;已有同名文件夹就是放进它。 */
        val folder: String? = null,
    ) {
        val all: List<Pair<String, Aim>> get() = listOf("from" to from) + via.mapIndexed { i, a -> "via[$i]" to a } + ("to" to to)
        val onlyPoints: Boolean get() = all.all { it.second is Aim.Point }
    }

    const val MAX_PAUSE_MS = 5_000
    const val MAX_VIA = 6
    private val REF = Regex("^@?(e[1-9]\\d*)$")
    private val LOCATED = Regex("^@?v[1-9]\\d*$")
    private val NUMBER = Regex("-?\\d+(?:\\.\\d+)?")
    /** 一串坐标的写法里除了数字还会有的字符:括号、分隔、x/y 的键名。别的字多半是控件名。 */
    private val COORD_NOISE = Regex("""^[\s\[\](){}<>,;:="'xXyY，、]*$""")

    private val CELL = Regex("^[rR](\\d{1,2})\\s*[cC](\\d{1,2})$")
    private val RELATIVE = Regex("^([+-])\\s*(\\d)$")
    const val MAX_PAGES = 6

    private val PAGE_KEYS = setOf("page", TO_PAGE)

    fun parse(args: JsonObject): Parsed {
        // 目标页写在 to 里面的({"page":3,"x":386,"y":230},vivo 实测 1 次:页被忽略,落在了当前页的图标上并成了文件夹):等同 toPage
        val inTo = (args["to"] as? JsonObject)?.let { o -> PAGE_KEYS.firstNotNullOfOrNull { k -> o[k]?.takeUnless { it is JsonNull } } }
        val toPage = page(args[TO_PAGE]) ?: page(inTo)
        // 顶层 fromX/fromY、toX/toY(复验 13r、荣耀各 1 次):等同 from / to
        fun flat(key: String): JsonElement? = args[key] ?: run {
            val x = args["${key}X"]; val y = args["${key}Y"]
            if (x != null && y != null) JsonArray(listOf(x, y)) else null
        }
        // from 里带着页的({"page":4,"name":"抖音"},复验3 vivo_c7):东西在哪一页由工具自己找,页不用
        val fromRaw = flat("from")?.let { f -> if (f is JsonObject) JsonObject(f - PAGE_KEYS).takeIf { it.isNotEmpty() } ?: f else f }
        val from = aim(fromRaw, "from", pause = false)
        fun text(e: JsonElement?) = (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() && it.length <= 80 }
        val item = text(args[ITEM]) ?: (fromRaw as? JsonObject)?.let { o -> NAME_KEYS.firstNotNullOfOrNull { text(o[it]) } }
        val folder = text(args[FOLDER])
        val toRaw = flat("to")?.let { t -> if (t is JsonObject && inTo != null) JsonObject(t - PAGE_KEYS).takeIf { it.isNotEmpty() } else t }
        val to = when {
            // 只说了放进哪个文件夹:落点就是那个文件夹
            (toRaw == null || toRaw is JsonNull) && folder != null -> Aim.Named(folder)
            (toRaw == null || toRaw is JsonNull) && toPage != null -> Aim.Empty
            (toRaw == null || toRaw is JsonNull) -> throw ArgError("to", "required: a homeGrid cell like \"r3c2\", \"empty\", the name of the item or folder to drop onto, or [x,y]. (Turning pages is phone_swipe, not a drag.)")
            else -> aim(toRaw, "to", pause = false, end = true)
        }
        val via = viaItems(args["via"]).mapIndexed { i, e -> aim(e, "via[$i]", pause = true) }
        if (via.size > MAX_VIA) throw ArgError("via", "at most $MAX_VIA points")
        return Parsed(from, to, via, toPage, item, folder)
    }

    const val ITEM = "item"
    const val FOLDER = "folder"
    private val NAME_KEYS = listOf("item", "name", "element")

    /** toPage 的写法:3、"3"、"p3"、"page 3"、"next"、"previous"、"+1"、"-2";没写为 null。 */
    fun page(e: JsonElement?): Page? {
        if (e == null || e is JsonNull) return null
        // 多套了一层引号的("\"next\"",复验3 荣耀)照认
        val s = (e as? JsonPrimitive)?.content?.trim()?.trim('"', '\'', '“', '”', ' ')?.lowercase() ?: throw ArgError(TO_PAGE, PAGE_WANTED)
        if (s.isEmpty()) return null
        RELATIVE.matchEntire(s)?.let { m ->
            val n = m.groupValues[2].toInt()
            if (n !in 1..MAX_PAGES) throw ArgError(TO_PAGE, PAGE_WANTED)
            return Page.Relative(if (m.groupValues[1] == "-") -n else n)
        }
        return when (s) {
            "next", "right" -> Page.Relative(1)
            "previous", "prev", "left" -> Page.Relative(-1)
            else -> s.removePrefix("page").removePrefix("p").trim().toIntOrNull()?.takeIf { it in 1..99 }?.let { Page.Absolute(it) }
                ?: throw ArgError(TO_PAGE, PAGE_WANTED)
        }
    }

    const val TO_PAGE = "toPage"
    const val EMPTY = "empty"
    private const val PAGE_WANTED = "must be a page number like 3, or \"next\" / \"previous\" / \"+2\" / \"-1\""

    /** via:点的数组;整个写成字符串的 JSON 也认;只有一个点时直接写 `[x,y]` 也认。 */
    private fun viaItems(e: JsonElement?): List<JsonElement> = when {
        e == null || e is JsonNull -> emptyList()
        e is JsonArray -> if (e.size in 2..3 && e.all { number(it) != null }) listOf(e) else e
        e is JsonPrimitive && e.isString && e.content.isBlank() -> emptyList()
        e is JsonPrimitive && e.isString -> runCatching { Json.parseToJsonElement(e.content) }.getOrNull()
            ?.takeIf { it is JsonArray }?.let(::viaItems) ?: listOf(e)
        else -> listOf(e)
    }

    fun aim(e: JsonElement?, key: String, pause: Boolean, end: Boolean = false): Aim {
        val wanted = if (pause) "[x,y], [x,y,pauseMs], or an element ref like \"@e12\"" else "[x,y], a homeGrid cell like \"r3c2\", or an element ref like \"@e12\""
        return when (e) {
            null, is JsonNull -> throw ArgError(key, "required: $wanted")
            is JsonArray -> point(e.map { number(it) ?: throw ArgError(key, "must be $wanted") }, key, pause, wanted)
            is JsonObject -> {
                val rest = (e["pauseMs"] ?: e["pause"])?.let { number(it) ?: throw ArgError(key, "pauseMs must be a number") }
                if (rest != null && !pause) throw ArgError(key, "pauseMs only applies to via points")
                val ref = (e["ref"] as? JsonPrimitive)?.content
                val x = e["x"]?.let(::number)
                val y = e["y"]?.let(::number)
                val cell = ((e["cell"] ?: e["to"]) as? JsonPrimitive)?.content?.trim()?.let(CELL::matchEntire)
                val named = ((e["element"] ?: e["name"]) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
                val row = e["row"]?.let(::number)
                val col = (e["col"] ?: e["column"])?.let(::number)
                when {
                    ref != null -> ref(ref, key, wanted).let { Aim.Ref(it, rest?.let { p -> pauseOf(p, key) }) }
                    // 落点既写了名字又写了坐标:按名字(工具取它此刻的中心;坐标是模型目测的,复验3 vivo 一次落在屏幕边上翻了页)
                    end && named != null && rest == null -> aim(JsonPrimitive(named), key, pause, end)
                    x != null && y != null -> point(listOfNotNull(x, y, rest), key, pause, wanted)
                    cell != null -> Aim.Cell(cell.groupValues[1].toInt(), cell.groupValues[2].toInt(), rest?.let { p -> pauseOf(p, key) })
                    // 格子拆开写的({"row":2,"col":2},vivo 实测 1 次)
                    row != null && col != null && row in 1.0..20.0 && col in 1.0..20.0 && row == Math.floor(row) && col == Math.floor(col) ->
                        Aim.Cell(row.toInt(), col.toInt(), rest?.let { p -> pauseOf(p, key) })
                    // 名字包在对象里的({"element":"手机管家"},13r 实测 1 次):当成直接写名字
                    rest == null && named != null -> aim(JsonPrimitive(named), key, pause, end)
                    // 途经点只写了停留(复验 S23:via:[{"pauseMs":400}]):在上一个点原地停
                    rest != null && pause -> Aim.Stay(pauseOf(rest, key))
                    else -> throw ArgError(key, "must be $wanted")
                }
            }
            is JsonPrimitive -> {
                if (!e.isString) throw ArgError(key, "must be $wanted")
                val s = e.content.trim()
                REF.matchEntire(s)?.let { return Aim.Ref("@" + it.groupValues[1]) }
                CELL.matchEntire(s)?.let { return Aim.Cell(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
                if (end && s.lowercase() in EMPTY_WORDS) return Aim.Empty
                if (LOCATED.matches(s)) throw ArgError(key, "@vN points cannot be dragged; use an @eN ref from a screen read or [x,y]")
                val numbers = NUMBER.findAll(s).map { it.value.toDouble() }.toList()
                // 两个数(途经点可以三个)、其余只有括号和分隔符的才是坐标;别的(「12306」「植物大战僵尸2」)是控件名
                if ((numbers.size == 2 || (pause && numbers.size == 3)) && COORD_NOISE.matches(NUMBER.replace(s, ""))) return point(numbers, key, pause, wanted)
                if (s.isEmpty() || s.length > 80) throw ArgError(key, "must be $wanted")
                Aim.Named(s)
            }
        }
    }

    private val EMPTY_WORDS = setOf(EMPTY, "empty cell", "first empty", "any empty", "free", "free cell")

    private fun ref(raw: String, key: String, wanted: String): String =
        REF.matchEntire(raw.trim())?.let { "@" + it.groupValues[1] } ?: throw ArgError(key, "must be $wanted")

    private fun point(n: List<Double>, key: String, pause: Boolean, wanted: String): Aim.Point {
        if (n.size != 2 && !(pause && n.size == 3)) throw ArgError(key, "must be $wanted")
        val x = n[0]; val y = n[1]
        if (x != Math.floor(x) || y != Math.floor(y) || x !in 0.0..999.0 || y !in 0.0..999.0) throw ArgError(key, "coordinates must be whole numbers 0-999")
        return Aim.Point(x.toInt(), y.toInt(), n.getOrNull(2)?.let { pauseOf(it, key) })
    }

    private fun pauseOf(p: Double, key: String): Int =
        p.takeIf { it == Math.floor(it) && it in 0.0..MAX_PAUSE_MS.toDouble() }?.toInt() ?: throw ArgError(key, "pauseMs must be 0-$MAX_PAUSE_MS")

    private fun number(e: JsonElement): Double? = (e as? JsonPrimitive)?.content?.trim()?.toDoubleOrNull()

    /** 一个点写回参数里的样子:`[x,y]`,带停留的 `[x,y,pauseMs]`。 */
    fun json(x: Int, y: Int, pauseMs: Int? = null): JsonArray =
        JsonArray(listOfNotNull(JsonPrimitive(x), JsonPrimitive(y), pauseMs?.let(::JsonPrimitive)))
}
