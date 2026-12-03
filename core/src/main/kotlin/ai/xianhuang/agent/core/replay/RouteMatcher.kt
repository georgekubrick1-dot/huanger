package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.decision.ClosedJudgment
import ai.xianhuang.agent.core.decision.Decider
import ai.xianhuang.agent.core.decision.DecisionPrompts
import ai.xianhuang.agent.core.prompt.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** 选中的路线和本次原话里的槽值(按 `{1}`、`{2}` 的顺序)。 */
data class RouteChoice(val route: Route, val slots: List<String>)

/**
 * 任务开始时找一条以往成功的路线:先按 App 与字面相似度取候选,再用一次模型调用(没有候选就不调)选定并抽出槽值。
 * 代码再核一遍:槽值个数要对,且每个都是本次原话里逐字出现的一段。[store] 也供循环更新路线计数。
 */
class RouteMatcher(
    private val model: ChatModel,
    val store: RouteStore,
    private val knowledge: KnowledgeStore?,
    /** 这条路线放不放行回放(按包放行,见 [ReplayPolicy.allowsRoute]);不放行的不当候选。默认全放行。 */
    private val allow: (Route) -> Boolean = { true },
) {

    /**
     * [packages] 不为 null 时(路书分段取:只给这一段的 App 挑)只留全部步骤都在这些 App 里的路线。
     * 同样像的几条按 [PREFERENCE] 排:开头就是直达链接的、步数少的、以前完整走通次数多的在前(s45:同一句原话有两条路线时
     * 常选到了绕首页的那条)。
     */
    fun candidates(goal: String, limit: Int = 5, packages: Collection<String>? = null): List<Route> {
        val apps = packages?.toSet() ?: knowledge?.matchTask(goal, Int.MAX_VALUE)?.flatMap { it.packages }?.toSet().orEmpty()
        val g = bigrams(goal)
        return store.all().filter { !it.disabled && allow(it) }
            .filter { r -> packages == null || (r.packages.isNotEmpty() && r.packages.all(apps::contains)) }
            .map { it to jaccard(g, bigrams(SLOT.replace(it.template, "\u0000"))) }
            .filter { (r, sim) -> sim >= MIN_SIMILARITY || r.packages.any(apps::contains) }
            .sortedWith(compareByDescending<Pair<Route, Double>> { it.second }.thenComparator { a, b -> PREFERENCE.compare(a.first, b.first) })
            .take(limit)
            .map { it.first }
    }

    /**
     * 选路线。[decider] 按模式接决策模型(见 [ClosedJudgment]):
     * - 先由代码按模板从原话里抽槽值([TemplateSlots.bind]),只有能唯一抽出、过了 [parse] 复核的路线才交给决策模型,
     *   state 里连同抽好的槽值和路线用到的工具一起给它看;它只挑路线,不抽槽值。
     * - 一条都抽不出(对不上、切法不唯一)就不问决策模型,直接问大模型——不白花一次决策调用。
     * - 启用档有把握时直接用;没把握、出错时回落到大模型;关着时只问大模型,和以前一样。
     */
    suspend fun choose(goal: String, decider: Decider = Decider.NONE, packages: Collection<String>? = null): RouteChoice? {
        val list = candidates(goal, packages = packages)
        if (list.isEmpty()) return null
        // 都能从原话唯一抽出槽值的几条说的是同一件事:按 [PREFERENCE] 排,决策模型和大模型都先看到更好的那条
        val bound = bindable(list, goal).sortedWith { a, b -> PREFERENCE.compare(a.route, b.route) }
        if (bound.isEmpty()) return askModel(goal, list)
        return ClosedJudgment.judge(
            decider, ROLE,
            state = { state(goal, bound) },
            questions = { mapOf(QUESTION to DecisionPrompts.candidates(ROLE, bound.indices.map { i -> option(i) to mapOf("option" to option(i)) })) },
            adopt = ClosedJudgment.single(QUESTION) { c -> adopt(c, bound) },
            label = { picked -> label(picked, bound) },
        ) { askModel(goal, list) }
    }

    private suspend fun askModel(goal: String, list: List<Route>): RouteChoice? {
        val text = list.withIndex().joinToString("\n", "用户原话:$goal\n\n路线模板:\n") { (i, r) -> "${i + 1}. ${r.template}" }
        val reply = try {
            withTimeoutOrNull(TIMEOUT_MS) { model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(text)), Author.Huanger)), emptyList()) } ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return null
        }
        return parse(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }, list, goal)
    }

    companion object {
        const val MIN_SIMILARITY = 0.3

        /** 开头就是直达链接(open_link)的路线:不经开屏和首页。 */
        internal fun startsWithLink(r: Route): Boolean = r.steps.firstOrNull()?.tool?.endsWith("open_link") == true

        /**
         * 同样对得上原话的路线谁先:开头是直达链接 → 步数少 → 完整走通次数多 → 最近用过。
         * 只用来排序,不改哪些路线算候选。
         */
        val PREFERENCE: Comparator<Route> = compareByDescending<Route> { startsWithLink(it) }
            .thenBy { it.steps.size }
            .thenByDescending { it.successes }
            .thenByDescending { it.lastUsedMs }
        const val TIMEOUT_MS = 20_000L
        private val SLOT = Regex("\\{\\d+\\}")
        private val SLOT_N = Regex("\\{(\\d+)\\}")

        private fun squash(s: String) = s.filterNot { it.isWhitespace() }

        private fun occurrences(s: String, v: String): Int {
            var n = 0; var i = s.indexOf(v)
            while (i >= 0) { n++; i = s.indexOf(v, i + 1) }
            return n
        }

        val PROMPT: String by lazy { Prompts.role("route_match") }

        /** 决策模型的调用场景与问题文件(prompts/decision/route_match.md)。 */
        const val ROLE = "route_match"
        const val QUESTION = "route"
        /** 不选任何模板的选项。 */
        const val NONE = "none"

        /** 第 [i] 个候选(0 起)的选项名,也是 state 里 routes 的键(r1、r2…)。 */
        fun option(i: Int) = "r${i + 1}"

        /** 大模型选了一条没交给决策模型的路线(槽值代码抽不出)时,记录里写的结论;和任何选项都不一致。 */
        const val UNBOUND = "unbound"
        /** state 里每条路线最多列这么多个工具(按第一次出现的先后、去重)。 */
        const val MAX_TOOLS = 12

        /** 代码能从原话里唯一抽出槽值、并过了 [parse] 复核的候选,按原来的先后。 */
        internal fun bindable(list: List<Route>, goal: String): List<RouteChoice> = list.mapNotNull { r ->
            val slots = (TemplateSlots.bind(r.template, goal) as? TemplateSlots.Binding.Unique)?.values ?: return@mapNotNull null
            val json = buildJsonObject { put("route", 1); putJsonArray("slots") { slots.forEach { add(it) } } }
            parse(json.toString(), listOf(r), goal)
        }

        /** 决策模型的 state:scenario、request、routes(r1… → 模板、抽好的槽值、用到的工具)。 */
        internal fun state(goal: String, bound: List<RouteChoice>): JsonObject = DecisionPrompts.state(ROLE, buildJsonObject {
            put("request", goal)
            putJsonObject("routes") {
                bound.forEachIndexed { i, c ->
                    putJsonObject(option(i)) {
                        put("template", c.route.template)
                        putJsonArray("slots") { c.slots.forEach { add(it) } }
                        putJsonArray("tools") { c.route.steps.map { it.tool }.distinct().take(MAX_TOOLS).forEach { add(it) } }
                    }
                }
            }
        })

        /** 决策模型选的选项换成结论:none 采用「不选」;选了路线就用代码已经抽好、复核过的槽值。认不出的选项名回落。 */
        internal fun adopt(choice: String, bound: List<RouteChoice>): ClosedJudgment.Adopted<RouteChoice?>? {
            if (choice == NONE) return ClosedJudgment.Adopted(null)
            val idx = bound.indices.firstOrNull { option(it) == choice } ?: return null
            return ClosedJudgment.Adopted(bound[idx])
        }

        /** 大模型的结论写成选项名:不选是 none;选的路线在候选里是它的 rN,不在(槽值代码抽不出)是 [UNBOUND]。 */
        internal fun label(picked: RouteChoice?, bound: List<RouteChoice>): String =
            picked?.let { p -> bound.indexOfFirst { it.route.id == p.route.id }.takeIf { it >= 0 }?.let(::option) ?: UNBOUND } ?: NONE

        internal fun parse(text: String, list: List<Route>, goal: String): RouteChoice? {
            val start = text.indexOf('{'); val end = text.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val o = try { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject } catch (e: Exception) { null } ?: return null
            val pick = o["route"]
            if (pick == null || pick is JsonNull) return null
            val idx = (pick as? JsonPrimitive)?.intOrNull ?: return null
            val route = list.getOrNull(idx - 1) ?: return null
            val slots = (o["slots"] as? JsonArray ?: JsonArray(emptyList())).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.contentOrNull ?: return null }
            if (slots.size != route.slots) return null
            // 每个槽值在原话里恰好出现一次,且把槽值填回模板要正好得到原话:槽的边界和模板的固定文字对齐
            // (「张三」不能从「张三丰」里抠出来)
            if (slots.any { it.isBlank() || occurrences(goal, it) != 1 }) return null
            var unknown = false
            val filled = SLOT_N.replace(route.template) { m -> slots.getOrNull(m.groupValues[1].toInt() - 1) ?: run { unknown = true; "" } }
            if (unknown || squash(filled) != squash(goal)) return null
            return RouteChoice(route, slots)
        }

        /** 字符二元组;占位符(\u0000)切断前后。 */
        internal fun bigrams(s: String): Set<String> =
            s.lowercase().filterNot { it.isWhitespace() }.windowed(2).filter { '\u0000' !in it }.toSet()

        internal fun jaccard(a: Set<String>, b: Set<String>): Double =
            if (a.isEmpty() || b.isEmpty()) 0.0 else a.intersect(b).size.toDouble() / a.union(b).size
    }
}
