package ai.xianhuang.agent.core.assist

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 四步法(0723 测试版)的精简路书:从第 2 步通过的卡片里「精简路径」导入(tools/accel-farm/s4/card2route.py)。
 * 和 [ai.xianhuang.agent.core.replay.Route](本机原样录的点按序列)不同:每步带「到了哪一页」的页面特征和变量标记,
 * 默认只当提示给模型;[followable] 为真(第 2 步后半引擎照着点 3 次过 2 次)才允许模型调 playway_follow 让引擎照着点。
 */
@OptIn(ExperimentalSerializationApi::class)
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
    /** 可选结构化意图键(如 read.period、ride.to);默认不序列化以保持与 assist.json rev 45 字节兼容。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val intentKey: String? = null,
    /** 可选结构化槽位名列表(如 destination、query);默认不序列化以保持字节兼容。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val slots: List<String> = emptyList(),
)

/** 结构化匹配请求:归一化后的意图键与槽位名集合。 */
data class StructuredIntent(
    val intentKey: String,
    val slots: Set<String> = emptySet(),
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
     * 给这句原话挑一条:App 对得上(原话点名的包在 [packages] 里,没给包时不限):
     * 1. 先尝试结构化 `(packageName, intentKey, normalized-slots)` 精确匹配(可选显式传入 [intent],或从 [task] 自动提取);
     * 2. 未命中结构化意图时,回退到二元组 Jaccard 字面相似度(不低于 [MIN_SIM])。
     * 同分一律优先 `followable = true`。
     */
    fun match(
        task: String,
        routes: List<AssistRoute>,
        packages: Collection<String>,
        intent: StructuredIntent? = null,
    ): Pair<AssistRoute, Double>? {
        val candidates = routes.filter { packages.isEmpty() || it.packageName in packages }
        if (candidates.isEmpty()) return null
        val g = bigrams(task)
        val targetIntent = intent?.let { StructuredIntent(normalizeIntentKey(it.intentKey), it.slots.map(::normalizeSlot).toSet()) }
            ?: inferIntent(task)
        if (targetIntent != null) {
            val structured = candidates.mapNotNull { r ->
                val rk = routeIntentKey(r) ?: return@mapNotNull null
                if (rk != targetIntent.intentKey) return@mapNotNull null
                val rSlots = routeSlots(r)
                val slotScore = slotOverlap(targetIntent.slots, rSlots)
                val sim = jaccard(g, bigrams(VAR.replace(r.template, "\u0000")))
                r to (STRUCTURED_BASE + STRUCTURED_SLOT_WEIGHT * slotScore + STRUCTURED_BIGRAM_WEIGHT * sim)
            }
            if (structured.isNotEmpty()) {
                return structured.maxWithOrNull(compareBy<Pair<AssistRoute, Double>> { it.second }.thenBy { it.first.followable })
            }
        }
        return candidates
            .map { it to jaccard(g, bigrams(VAR.replace(it.template, "\u0000"))) }
            .filter { it.second >= MIN_SIM }
            .maxWithOrNull(compareBy<Pair<AssistRoute, Double>> { it.second }.thenBy { it.first.followable })
    }

    const val MIN_SIM = 0.3
    private const val STRUCTURED_BASE = 0.85
    private const val STRUCTURED_SLOT_WEIGHT = 0.10
    private const val STRUCTURED_BIGRAM_WEIGHT = 0.05

    private val ROUTE_ID_PREFIX = Regex("^(?:flow|hint)-[a-z0-9_]+\\.(.+)$")
    private val SLOT_ALIASES = mapOf(
        "目的地" to "destination", "终点" to "destination", "destination" to "destination", "dest" to "destination", "to" to "destination",
        "起点" to "origin", "出发地" to "origin", "origin" to "origin", "from" to "origin",
        "关键词" to "query", "商品" to "query", "食物" to "query", "店名" to "query", "搜索词" to "query", "query" to "query", "keyword" to "query",
        "日期" to "date", "时间" to "date", "date" to "date",
        "城市" to "city", "city" to "city",
    )

    internal fun normalizeIntentKey(raw: String): String {
        val k = raw.trim().lowercase().replace('_', '.')
            .removePrefix("flow.")
        return when (k) {
            "read.sport" -> "read.workout"
            "shop.rank" -> "takeout.rating"
            else -> k
        }
    }

    internal fun normalizeSlot(raw: String): String {
        val s = raw.trim().lowercase()
        return SLOT_ALIASES[s] ?: s
    }

    /** 路书的结构化意图键:优先读显式 [AssistRoute.intentKey],否则从 `flow-<app>.<intent>` / `hint-<app>.<intent>` 提取。 */
    fun routeIntentKey(r: AssistRoute): String? {
        r.intentKey?.trim()?.takeIf { it.isNotEmpty() }?.let { return normalizeIntentKey(it) }
        val m = ROUTE_ID_PREFIX.matchEntire(r.id.trim().lowercase()) ?: return null
        return normalizeIntentKey(m.groupValues[1])
    }

    /** 路书涉及的归一化槽位集合(合并显式 [AssistRoute.slots] 与模板/步骤里的 `{变量}`)。 */
    fun routeSlots(r: AssistRoute): Set<String> =
        (r.slots + variables(r) + VAR.findAll(r.template).map { it.groupValues[1] }).map(::normalizeSlot).filter { it.isNotEmpty() }.toSet()

    private fun slotOverlap(req: Set<String>, route: Set<String>): Double = when {
        req.isEmpty() && route.isEmpty() -> 0.5
        req.isEmpty() || route.isEmpty() -> 0.0
        else -> req.intersect(route).size.toDouble() / req.union(route).size
    }

    /** 从用户原话抽取高频结构化意图与槽位(仅命中明确模式;拿不准返回 null 走二元组回退)。 */
    fun inferIntent(task: String): StructuredIntent? {
        val t = task.trim()
        if (t.isEmpty()) return null
        return when {
            "芝麻分" in t || "芝麻信用" in t -> StructuredIntent("read.credit")
            "会员" in t && ("积分" in t || "等级" in t) -> StructuredIntent("read.member")
            "余额宝" in t -> StructuredIntent("read.yuebao")
            ("花了多少" in t || "总消费" in t || "消费多少" in t) && ("这个月" in t || "本月" in t || "账单" in t) -> StructuredIntent("read.spending")
            "易孕期" in t || "排卵期" in t -> StructuredIntent("read.fertile")
            ("最长" in t && "最短" in t) && ("周期" in t || "经期" in t) -> StructuredIntent("read.cycle.range")
            "平均" in t && ("经期" in t || "姨妈" in t) && "几天" in t -> StructuredIntent("read.period.length")
            ("最近几次" in t || "近几次" in t) && ("经期" in t || "姨妈" in t) -> StructuredIntent("read.period.starts")
            ("最近一次" in t || "上次" in t) && ("经期" in t || "姨妈" in t) -> StructuredIntent("read.period.last")
            ("经期" in t || "姨妈" in t) && ("周期" in t || "下次" in t) -> StructuredIntent("read.period")
            ("步数" in t || "多少步" in t) && ("这个月" in t || "本月" in t) -> StructuredIntent("read.steps.month")
            ("步数" in t || "多少步" in t) && ("这周" in t || "本周" in t || "一周" in t) -> StructuredIntent("read.steps.week")
            "心率" in t -> StructuredIntent("read.heart")
            "睡了多久" in t || "睡眠" in t -> StructuredIntent("read.sleep")
            ("最近一次" in t || "上次" in t) && "运动" in t -> StructuredIntent("read.workout")
            "打车" in t && ("去" in t || "到" in t) -> StructuredIntent("ride.to", setOf("destination"))
            ("高铁" in t || "动车" in t || "火车票" in t) && ("到" in t || "去" in t) -> StructuredIntent("train.search")
            "收藏" in t && ("酒店" in t || "景点" in t) -> StructuredIntent("read.fav")
            "团购" in t -> StructuredIntent("groupon.nearby", setOf("query"))
            "点赞最多" in t -> StructuredIntent("video.top.liked", setOf("query"))
            "百亿补贴" in t -> StructuredIntent("read.subsidy", setOf("query"))
            "卖得最多" in t || "销量最高" in t -> StructuredIntent("top.sales", setOf("query"))
            "药店" in t -> StructuredIntent("pharmacy.nearest", setOf("query"))
            "超市" in t && "最便宜" in t -> StructuredIntent("goods.cheapest", setOf("query"))
            ("外卖" in t || "闪购" in t) && ("评分" in t || "卖得好" in t) -> StructuredIntent("takeout.rating", setOf("query"))
            else -> null
        }
    }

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
