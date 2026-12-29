package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.knowledge.KnowledgeStore
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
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

/** 选中的路线和本次原话里的槽值(按 `{1}`、`{2}` 的顺序)。 */
data class RouteChoice(val route: Route, val slots: List<String>)

/**
 * 任务开始时找一条以往成功的路线:先按 App 与字面相似度取候选,再用一次模型调用(没有候选、或只有一条不带参数且逐字就是原话的就不调)选定并抽出槽值。
 * 代码再核一遍:槽值个数要对,且每个都是本次原话里逐字出现的一段。[store] 也供循环更新路线计数。
 */
class RouteMatcher(
    private val model: ChatModel,
    val store: RouteStore,
    private val knowledge: KnowledgeStore?,
    /** 这条路线放不放行回放(按包放行,见 [ReplayPolicy.allowsRoute]);不放行的不当候选。默认全放行。 */
    private val allow: (Route) -> Boolean = { true },
    /** 这个包放不放行回放(TM-4 区分 miss 与 none,见 [ReplayPolicy.allowsPackage]);null 表示不按包过滤。 */
    private val allowPackage: ((String) -> Boolean)? = null,
    /**
     * 按包名给手机上装的版本号(读不到为 null;K5):和路线记下的 [Route.appVersions] 不一样时,这一次回放按整屏固定文字严格认页,
     * 走完了再把新版本号写回路线。不给时不比版本。
     */
    val appVersion: (String) -> String? = { null },
) {

    /**
     * TM-4: 这次查路线是否落在回放放行范围内(区分 miss 与 none)。
     * 能定位到目标包([packages] 或知识命中包)时,须至少有一个包在放行表里才算「找过」;
     * 未定位到具体包时只在确有放行候选路线时才算找过,避免把未放行 App 或闲聊记成 miss。
     */
    fun canLookup(goal: String, packages: Collection<String>? = null): Boolean {
        val pkgFilter = allowPackage ?: return true
        val targetApps = packages?.toSet()?.takeIf { it.isNotEmpty() }
            ?: knowledge?.matchTask(goal, Int.MAX_VALUE)?.flatMap { it.packages }?.toSet()?.takeIf { it.isNotEmpty() }
        if (targetApps != null) return targetApps.any(pkgFilter)
        return candidates(goal, limit = 1, packages = null).isNotEmpty()
    }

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
     * 选路线:只问大模型。0.7.3.6 删掉了这里接决策模型的路(playway_match 场景,用户判无效),不论决策模型开在哪一档。
     */
    suspend fun choose(goal: String, packages: Collection<String>? = null): RouteChoice? {
        val list = candidates(goal, packages = packages)
        if (list.isEmpty()) return null
        // 只有一条能从原话唯一抽出槽值、而且没有参数、模板逐字就是原话:不用再问模型选哪条(回放每一步照样核对,
        // 对不上交还模型;移植 Mika #961)。有参数的照旧问:槽值可能把多出来的要求整个吞进去(「写{1}」对上「写买牛奶然后分享给张三」)
        bindable(list, goal).singleOrNull()?.takeIf { it.route.slots == 0 }?.let { return it }
        return askModel(goal, list)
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

        val PROMPT: String by lazy { Prompts.role("playway_match") }

        /** 代码能从原话里唯一抽出槽值、并过了 [parse] 复核的候选,按原来的先后(只用来判断能不能不问模型)。 */
        internal fun bindable(list: List<Route>, goal: String): List<RouteChoice> = list.mapNotNull { r ->
            val slots = (TemplateSlots.bind(r.template, goal) as? TemplateSlots.Binding.Unique)?.values ?: return@mapNotNull null
            val json = buildJsonObject { put("route", 1); putJsonArray("slots") { slots.forEach { add(it) } } }
            parse(json.toString(), listOf(r), goal)
        }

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
