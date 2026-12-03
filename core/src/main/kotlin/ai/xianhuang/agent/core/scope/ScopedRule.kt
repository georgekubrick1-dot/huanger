package ai.xianhuang.agent.core.scope

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 「按品牌和版本范围」的匹配(0.7.2.2 起,服务端按范围下发的开关用):版本范围文法、品牌匹配、多行命中取哪一行、
 * 加速 / 回放共用的细分行 [ScopedRule]。放在核心层,页面规则(core.cap.phone.pagerule)和路书回放(core.replay)都用它;
 * 这里不认识 RuleContext,本机环境用「品牌 + 按包名查版本号」两个参数传进来。
 */

/**
 * 版本范围:段用逗号分开(段之间是「或」),段是 `N`、`N-M`、`N-`、`-M`,两头都含,比安卓 versionCode。
 * 空串 = 所有版本。写错(不是数字、N > M、空段、超过 18 位)解析不出来。
 */
internal object VersionSpans {
    private val segment = Regex("""(\d{1,18})|(\d{1,18})-(\d{1,18})?|-(\d{1,18})""")

    /** 解析成闭区间列表;空串返回空表(调用方当作不限);写错返回 null。 */
    fun parse(text: String): List<LongRange>? {
        val t = text.trim()
        if (t.isEmpty()) return emptyList()
        return t.split(',').map { raw ->
            val m = segment.matchEntire(raw.trim()) ?: return null
            val (single, lo, hi, upTo) = m.destructured
            when {
                single.isNotEmpty() -> single.toLong().let { it..it }
                upTo.isNotEmpty() -> 0L..upTo.toLong()
                else -> {
                    val a = lo.toLong()
                    val b = if (hi.isEmpty()) Long.MAX_VALUE else hi.toLong()
                    if (a > b) return null
                    a..b
                }
            }
        }
    }
}

/** 一行的适用范围:品牌(null = 所有品牌)和版本范围(空串 = 所有版本)。 */
internal fun scopeMatches(brand: String?, spans: List<LongRange>, deviceBrand: String, version: () -> Long?): Boolean {
    if (brand != null && brand != deviceBrand) return false
    if (spans.isEmpty()) return true
    val v = version() ?: return false // 读不到版本而行里写了范围:不命中
    return spans.any { v in it }
}

/** 几行都命中时取哪一行的开关:[weight] 大的优先;一样大的几行里有一行是关就按关。没有命中行返回 null。 */
internal fun <T> pickSwitch(rows: List<T>, weight: (T) -> Int, enabled: (T) -> Boolean): Boolean? {
    if (rows.isEmpty()) return null
    val top = rows.maxOf(weight)
    return rows.filter { weight(it) == top }.all(enabled)
}

/**
 * 加速 / 回放的一条细分行:[packageName] 必填;[flow] 只有加速行才有(null = 整个包);[brand] null = 所有品牌;
 * [versionRange] 是这个包的 versionCode 范围,空串 = 所有版本。
 */
data class ScopedRule(
    val packageName: String,
    val flow: String?,
    val brand: String?,
    val versionRange: String,
    val enabled: Boolean,
) {
    private val spans: List<LongRange> = VersionSpans.parse(versionRange).orEmpty()

    /** [deviceBrand] 本机品牌(厂商名小写);[versionOf] 给包名返回已装版本号,读不到返回 null。 */
    fun matches(deviceBrand: String, versionOf: (String) -> Long?): Boolean =
        scopeMatches(brand, spans, deviceBrand) { versionOf(packageName) }

    /** 越具体越大:写了流的 > 没写的;同档里写了品牌的 > 没写的;再同档里写了版本范围的 > 没写的。 */
    internal val weight: Int get() = (if (flow != null) 4 else 0) + (if (brand != null) 2 else 0) + (if (versionRange.isNotEmpty()) 1 else 0)

    fun toJson(): JsonObject = JsonObject(buildMap {
        put("package", JsonPrimitive(packageName))
        flow?.let { put("flow", JsonPrimitive(it)) }
        brand?.let { put("brand", JsonPrimitive(it)) }
        if (versionRange.isNotEmpty()) put("versionRange", JsonPrimitive(versionRange))
        put("enabled", JsonPrimitive(enabled))
    })

    companion object {
        /** 最多收几行(和服务端每种的上限一致),多的丢掉。 */
        const val MAX_ROWS = 500

        /** 写错的行整行丢掉(包名空、开关不是布尔、范围写错、字段类型不对),其余行照常用。[withFlow] = false 时带 flow 的行也丢掉。 */
        fun listFrom(e: JsonElement?, withFlow: Boolean): List<ScopedRule> =
            (e as? JsonArray).orEmpty().asSequence().mapNotNull { from(it, withFlow) }.take(MAX_ROWS).toList()

        private fun from(e: JsonElement, withFlow: Boolean): ScopedRule? {
            val o = e as? JsonObject ?: return null
            val pkg = o.str("package")?.takeIf { it.isNotEmpty() } ?: return null
            val enabled = o.bool("enabled") ?: return null
            val flow = o.optStr("flow") ?: return null
            if (flow.isPresent && !withFlow) return null
            val brand = o.optStr("brand") ?: return null
            val range = o.optStr("versionRange") ?: return null
            val text = range.value.orEmpty().trim()
            if (VersionSpans.parse(text) == null) return null
            return ScopedRule(pkg, flow.value, brand.value, text, enabled)
        }

        /** 这个包的包级行(没写流的)里命中的,按规则取开关;没有命中行返回 null。 */
        fun forPackage(rows: List<ScopedRule>, packageName: String, deviceBrand: String, versionOf: (String) -> Long?): Boolean? =
            pickSwitch(rows.filter { it.flow == null && it.packageName == packageName && it.matches(deviceBrand, versionOf) }, { it.weight }, { it.enabled })

        /** 这条流的流级行里命中的,按规则取开关;没有命中行返回 null。 */
        fun forFlow(rows: List<ScopedRule>, packageName: String, flowId: String, deviceBrand: String, versionOf: (String) -> Long?): Boolean? =
            pickSwitch(rows.filter { it.flow == flowId && it.packageName == packageName && it.matches(deviceBrand, versionOf) }, { it.weight }, { it.enabled })
    }
}

/** 可选的字符串字段:没写(或 null、空串)是 [value] = null;写了但不是字符串,整行作废(调用处拿到 null)。 */
internal class OptStr(val value: String?) { val isPresent: Boolean get() = value != null }

internal fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull()
internal fun JsonObject.optStr(key: String): OptStr? = when (val v = this[key]) {
    null, is kotlinx.serialization.json.JsonNull -> OptStr(null)
    is JsonPrimitive -> if (v.isString) OptStr(v.content.trim().takeIf { it.isNotEmpty() }) else null
    else -> null
}
