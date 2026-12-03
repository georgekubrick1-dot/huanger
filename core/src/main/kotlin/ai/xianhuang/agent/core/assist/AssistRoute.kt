package ai.xianhuang.agent.core.assist

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 四步法(0723 测试版)的精简路书:从第 2 步通过的卡片里「精简路径」导入(tools/accel-farm/s4/card2route.py)。
 * 和 [ai.xianhuang.agent.core.replay.Route](本机原样录的点按序列)不同:每步带「到了哪一页」的页面特征和变量标记,
 * 默认只当提示给模型;[followable] 为真(第 2 步后半引擎照着点 3 次过 2 次)才允许模型调 route_follow 让引擎照着点。
 */
@Serializable
data class AssistRoute(
    val id: String,
    /** 这条路径办成的那句原话(卡片题目)。 */
    val template: String,
    val packageName: String,
    val steps: List<AssistStep>,
    val followable: Boolean = false,
    /** 卡片里的题 id(s4-ctrip-2 之类),只作记录。 */
    val cardId: String? = null,
)

/**
 * 一步。[action]:launch(打开 [AssistRoute.packageName])、tap(点名字是 [target] 的控件)、type(在 [target] 输入框里输 [text])、
 * back、scroll([text] 写方向 up/down,默认 down)、wait。
 * [page]:做完这一步到的那一页上认得出的文字(标题、关键控件),任一出现即算到了;空表示不核。
 * [vars]:这一步里哪些是变量(变量名 → 卡片里那次的值,如 目的地 → 天河机场)。[text]/[target] 里写 `{变量名}` 的由模型给值。
 *
 * 精确定位(可选,导出时从第 2 步录到的界面树里取;旧路书没有这些字段照旧按 [target] 认):
 * [name] 控件在界面树里的真实名字(text 或 desc,整段相等);[resourceId]、[role] 同界面树;
 * [index] 按这些特征在那一屏里同名的第几个(从 0 起,按界面树先后);[near] 旁边一个认得出的锚点文字(取离它最近的那个);
 * [bounds] 录的时候的位置(0–999),只用来核 [index] 选中的那个没挪远。
 * [searchBox] 为真:[target] 是搜索框里的占位词/滚动提示词(会换),这一步按「点搜索框」处理。
 */
@Serializable
data class AssistStep(
    val action: String,
    val target: String? = null,
    val text: String? = null,
    val page: List<String> = emptyList(),
    val vars: Map<String, String> = emptyMap(),
    val note: String? = null,
    val name: String? = null,
    val resourceId: String? = null,
    val role: String? = null,
    val index: Int? = null,
    val near: String? = null,
    val bounds: List<Int>? = null,
    val searchBox: Boolean = false,
)

object AssistRoutes {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    val ACTIONS = setOf("launch", "tap", "type", "back", "scroll", "wait")
    private val VAR = Regex("\\{([^{}]+)\\}")

    fun parse(text: String): AssistRoute = json.decodeFromString(AssistRoute.serializer(), text).also { r ->
        require(r.id.isNotBlank() && r.packageName.isNotBlank() && r.steps.isNotEmpty()) { "route ${r.id}: id/packageName/steps required" }
        r.steps.forEachIndexed { i, s -> require(s.action in ACTIONS) { "route ${r.id} step ${i + 1}: unknown action ${s.action}" } }
    }

    fun encode(r: AssistRoute): String = json.encodeToString(AssistRoute.serializer(), r)

    /** 路线里用到的变量名(按出现先后)。 */
    fun variables(r: AssistRoute): List<String> =
        r.steps.flatMap { s -> s.vars.keys + listOfNotNull(s.text, s.target, s.name).flatMap { t -> VAR.findAll(t).map { it.groupValues[1] } } }.distinct()

    /** 把 `{变量名}` 换成 [values] 里的值;缺值返回 null。 */
    fun fill(s: String?, values: Map<String, String>): String? {
        if (s == null) return null
        var bad = false
        val out = VAR.replace(s) { m -> values[m.groupValues[1]]?.takeIf { it.isNotBlank() } ?: run { bad = true; "" } }
        return out.takeUnless { bad }
    }

    /**
     * 给这句原话挑一条:App 对得上(原话点名的包在 [packages] 里,没给包时不限),字面相似度(二元组 Jaccard)最高且不低于 [MIN_SIM]。
     * 原题(第 3 步)几乎一字不差;换变量的题(第 4 步)只差变量那几个字。
     */
    fun match(task: String, routes: List<AssistRoute>, packages: Collection<String>): Pair<AssistRoute, Double>? {
        val g = bigrams(task)
        return routes.filter { packages.isEmpty() || it.packageName in packages }
            .map { it to jaccard(g, bigrams(VAR.replace(it.template, "\u0000"))) }
            .filter { it.second >= MIN_SIM }
            .maxByOrNull { it.second }
    }

    const val MIN_SIM = 0.3

    internal fun bigrams(s: String): Set<String> = s.lowercase().filterNot { it.isWhitespace() }.windowed(2).filter { '\u0000' !in it }.toSet()
    internal fun jaccard(a: Set<String>, b: Set<String>): Double = if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size

    /** 给模型的提示:每步「做什么、到哪一页、哪些是变量」。 */
    fun hint(r: AssistRoute, withFollow: Boolean): String = buildString {
        append("A verified short path for a similar request (「${r.template}」, app ${r.packageName}). It is a hint, not an order: check every step against the current screen.\n")
        r.steps.forEachIndexed { i, s ->
            append("${i + 1}. ")
            append(when (s.action) {
                "launch" -> "open the app ${r.packageName}"
                "tap" -> if (s.searchBox) "tap the search box (「${s.target}」 was only its placeholder)" else "tap 「${s.name ?: s.target}」"
                "type" -> "type 「${s.text}」" + (s.target?.let { " into 「$it」" } ?: "")
                "back" -> "go back"
                "scroll" -> "scroll ${s.text ?: "down"}"
                else -> "wait for the page"
            })
            if (s.page.isNotEmpty()) append(" → page shows ${s.page.joinToString(" / ") { "「$it」" }}")
            if (s.vars.isNotEmpty()) append(" (variables: ${s.vars.entries.joinToString(", ") { "${it.key}, last time 「${it.value}」" }})")
            s.note?.let { append(" — $it") }
            append('\n')
        }
        val vars = variables(r)
        if (vars.isNotEmpty()) append("Variables must take this request's values, never last time's: ${vars.joinToString(", ")}.\n")
        if (withFollow && r.followable) append("This path is marked followable: you may call ${AssistTools.FOLLOW} to let the engine tap it for you (give the variable values); it hands back at the first mismatch or at the end.\n")
        else append("Walk it yourself with the normal phone tools.\n")
    }
}
