package ai.xianhuang.agent.core.rules

import ai.xianhuang.agent.core.scope.VersionSpans
import ai.xianhuang.agent.core.scope.optStr
import ai.xianhuang.agent.core.scope.scopeMatches
import ai.xianhuang.agent.core.scope.str
import kotlinx.coroutines.ThreadContextElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 主循环规则的档位(0.7.2.12,小明 拍板第 6 项 A,见 docs/dev/rule-standard.md 第四节):
 * - [On]:生效,命中计进 hits;
 * - [Shadow]:不生效,只记「这条规则会判」(shadow 次数);
 * - [Off]:不生效,不记。
 */
enum class Tier(val wire: String) {
    On("on"), Shadow("shadow"), Off("off");
    companion object { fun parse(s: String?): Tier? = entries.firstOrNull { it.wire == s } }
}

/**
 * 规则命中处的一行埋点。
 * - `Rules.fires("键", 原判定)`:原判定为 false 原样返回 false;为 true 时按档位:on 返回 true(计 hit),shadow 返回 false(计 shadow),off 返回 false。
 *   档位为 on 时和不埋点完全一样。
 * - `Rules.hit("键")`:只计数,不改判定;只许用在安全边界规则(登记表 safety = true,档位永远是 on)上,单测守着。
 * 键必须在 [LoopRuleRegistry] 里登记过(单测扫源码守着);没登记的键按 on、不计数,不会因为埋点把判定改掉。
 */
object Rules {
    /** 服务端下发的档位覆盖(已按本机品牌、闲晃版本取好);App 启动时接上,默认没有。 */
    @Volatile var overrides: () -> Map<String, Tier> = { emptyMap() }

    /** 这条规则此刻的档位:安全边界规则永远 on;否则下发覆盖 > 登记表默认档。 */
    fun tier(key: String): Tier {
        val rule = LoopRuleRegistry.byKey[key] ?: return Tier.On
        if (rule.safety) return Tier.On
        return runCatching { overrides()[key] }.getOrNull() ?: rule.tier
    }

    fun fires(key: String, verdict: Boolean): Boolean {
        if (!verdict) return false
        return when (tier(key)) {
            Tier.On -> { RuleTally.current()?.hit(key); true }
            Tier.Shadow -> { RuleTally.current()?.shadow(key); false }
            Tier.Off -> false
        }
    }

    fun hit(key: String) { RuleTally.current()?.hit(key) }
}

/**
 * 一次运行里的规则计数;作为协程上下文装在整个运行外层(TaskRun / AgentLoop.run),非挂起代码经线程变量取到。
 * 只有键名和次数,没有原话、屏幕文字。
 */
class RuleTally : ThreadContextElement<RuleTally?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RuleTally> {
        private val local = ThreadLocal<RuleTally?>()
        fun current(): RuleTally? = local.get()
        /** 不在协程里(单测)时临时装上。 */
        fun <T> using(t: RuleTally, block: () -> T): T {
            val old = local.get(); local.set(t)
            try { return block() } finally { local.set(old) }
        }
        /** 运行记录里的事件名(RunEvent.State),detail 见 [encode]。 */
        const val EVENT = "rule_stats"
        const val MAX_COUNT = 1000
    }

    private val hits = ConcurrentHashMap<String, AtomicInteger>()
    private val shadows = ConcurrentHashMap<String, AtomicInteger>()
    @Volatile var retryAfterAbandon: Int = 0
    /** 最近一次出卡的原因码(见 [CardReasons]),用户在确认卡上答了就清掉;不进 [encode]。 */
    @Volatile var pendingCard: String? = null

    fun hit(key: String) { hits.getOrPut(key) { AtomicInteger() }.incrementAndGet() }
    fun shadow(key: String) { shadows.getOrPut(key) { AtomicInteger() }.incrementAndGet() }
    fun hits(key: String): Int = hits[key]?.get() ?: 0
    fun shadows(key: String): Int = shadows[key]?.get() ?: 0
    fun keys(): Set<String> = hits.keys + shadows.keys
    fun isEmpty(): Boolean = hits.isEmpty() && shadows.isEmpty() && retryAfterAbandon == 0

    /** `v1|r=<重发>|键:hits:shadow,…`;次数多的在前,整串不超过 1800 字。读回见 [LoopRuleStats.decode]。 */
    fun encode(): String {
        val items = keys().map { Triple(it, hits(it).coerceAtMost(MAX_COUNT), shadows(it).coerceAtMost(MAX_COUNT)) }
            .sortedByDescending { it.second + it.third }
        val sb = StringBuilder("v1|r=${retryAfterAbandon.coerceIn(0, 20)}|")
        var first = true
        for ((k, h, s) in items) {
            val part = "$k:$h:$s"
            if (sb.length + part.length + 1 > 1800) break
            if (!first) sb.append(',')
            sb.append(part); first = false
        }
        return sb.toString()
    }

    override fun updateThreadContext(context: CoroutineContext): RuleTally? = local.get().also { local.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: RuleTally?) { local.set(oldState) }
}

/**
 * 服务端随 `GET /page-rules?caps=…,rules1` 下发的 `loopRules`:
 * [report] 要不要上报规则级统计;[rows] 档位覆盖行。没下发为 null(全部按登记表默认档、不上报)。
 * [usage] 服务端收不收使用统计(`POST /loop-rules/usage`,caps 带 `usage1` 的才下发,约定 §8);和 [report] 都为 true 才报。
 * [usage2] 服务端收不收使用统计第二版(caps 带 `usage2` 的才下发,0.7.3.6 TM-4):使用统计多报 /assist、骨架、
 * 引擎照着点和本机回放;和 [report]、[usage] 都为 true 才用。
 * [absence] 服务端收不收结局 `absence`(如实答没有,caps 同时带 `absence1` 和 `rules1` 的才下发,0.7.3.8):
 * 为 true 时四种上报(规则统计、使用统计、决策遥测、回放)把「判办成、不可学原因是 absence」的报成 `absence`,否则照旧报办成
 * (老后端认不出的结局会把整次上报拒掉)。
 */
data class LoopRuleControls(val report: Boolean, val rows: List<Row>, val usage: Boolean = false, val usage2: Boolean = false,
                            val absence: Boolean = false) {
    data class Row(val key: String, val tier: Tier, val brand: String?, val versionRange: String) {
        internal val spans: List<LongRange> = VersionSpans.parse(versionRange).orEmpty()
        internal val weight: Int get() = (if (brand != null) 2 else 0) + (if (versionRange.isNotEmpty()) 1 else 0)
    }

    /**
     * 按本机品牌和闲晃版本取好:键 → 档位。只认登记表里有的键;安全边界键的降档行忽略;
     * 最具体的几行档位不一致时按登记表默认档。
     */
    fun resolve(brand: String, selfVersion: Long): Map<String, Tier> =
        rows.filter { r -> LoopRuleRegistry.byKey[r.key]?.safety == false && scopeMatches(r.brand, r.spans, brand) { selfVersion } }
            .groupBy { it.key }
            .mapValues { (key, rs) ->
                val top = rs.maxOf { it.weight }
                val tiers = rs.filter { it.weight == top }.map { it.tier }.distinct()
                tiers.singleOrNull() ?: LoopRuleRegistry.byKey.getValue(key).tier
            }

    fun toJson(): String = JsonObject(mapOf(
        "report" to JsonPrimitive(report),
        "usage" to JsonPrimitive(usage),
        "usage2" to JsonPrimitive(usage2),
        "absence" to JsonPrimitive(absence),
        "rules" to JsonArray(rows.map { r ->
            JsonObject(buildMap {
                put("key", JsonPrimitive(r.key)); put("tier", JsonPrimitive(r.tier.wire))
                r.brand?.let { put("brand", JsonPrimitive(it)) }
                if (r.versionRange.isNotEmpty()) put("versionRange", JsonPrimitive(r.versionRange))
            })
        }),
    )).toString()

    companion object {
        const val MAX_ROWS = 200
        val KEY = Regex("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+){1,3}$")

        /** `loopRules` 对象;`report`、`usage`、`usage2`、`absence` 不是布尔按 false,写错的行整行丢。 */
        fun from(o: JsonObject): LoopRuleControls {
            fun flag(k: String) = (o[k] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull() == true
            val report = flag("report")
            val rows = (o["rules"] as? JsonArray).orEmpty().asSequence().mapNotNull { e ->
                val r = e as? JsonObject ?: return@mapNotNull null
                val key = r.str("key")?.takeIf { it.length <= 64 && KEY.matches(it) } ?: return@mapNotNull null
                val tier = Tier.parse(r.str("tier")) ?: return@mapNotNull null
                val brand = r.optStr("brand") ?: return@mapNotNull null
                val range = (r.optStr("versionRange") ?: return@mapNotNull null).value.orEmpty().trim()
                if (VersionSpans.parse(range) == null) return@mapNotNull null
                Row(key, tier, brand.value, range)
            }.take(MAX_ROWS).toList()
            return LoopRuleControls(report, rows, usage = flag("usage"), usage2 = flag("usage2"), absence = flag("absence"))
        }

        fun parse(text: String?): LoopRuleControls? = text?.let {
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull()?.let(::from)
        }
    }
}
