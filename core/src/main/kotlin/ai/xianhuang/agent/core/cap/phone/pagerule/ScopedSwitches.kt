package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.scope.VersionSpans
import ai.xianhuang.agent.core.scope.bool
import ai.xianhuang.agent.core.scope.optStr
import ai.xianhuang.agent.core.scope.pickSwitch
import ai.xianhuang.agent.core.scope.scopeMatches
import ai.xianhuang.agent.core.scope.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 服务端按范围下发的开关(0.7.2.2 起,`GET /v1/huanger/page-rules?caps=speed1,scope1,report1`):
 * 提速开关表 `speed.rules`、副屏加速细分行 `accel.scoped`、路书回放细分行 `replay.scoped`。
 * 三处共用同一套匹配:品牌整串相等,版本范围和规则文件同一文法,多行命中时越具体越优先、一样具体有一行是关就按关。
 * 没下发这些字段时(老服务端、后台没配行),各处的判定和 0.7.2.1 一样。
 */

/** 不知道本机环境时用:品牌为空、哪个包都读不到版本。只写了范围的行一条都不命中。 */
val NO_RULE_CONTEXT = RuleContext("", 0) { null }
/** 加速 / 回放的一条细分行;定义在核心层(core.scope),回放也用它。 */
typealias ScopedRule = ai.xianhuang.agent.core.scope.ScopedRule

/** 这一行在本机 [ctx] 上命不命中。 */
fun ScopedRule.matches(ctx: RuleContext): Boolean = matches(ctx.brand, ctx.versionOf)

/** 这个包的包级行(没写流的)里命中的,按规则取开关;没有命中行返回 null。 */
fun ai.xianhuang.agent.core.scope.ScopedRule.Companion.forPackage(rows: List<ScopedRule>, packageName: String, ctx: RuleContext): Boolean? =
    forPackage(rows, packageName, ctx.brand, ctx.versionOf)

/** 这条流的流级行里命中的,按规则取开关;没有命中行返回 null。 */
fun ai.xianhuang.agent.core.scope.ScopedRule.Companion.forFlow(rows: List<ScopedRule>, packageName: String, flowId: String, ctx: RuleContext): Boolean? =
    forFlow(rows, packageName, flowId, ctx.brand, ctx.versionOf)

/**
 * 提速开关表(`speed.rules`):每行是「开关名 × 品牌 × 闲晃自己的版本号范围 → 开/关」。
 * 开关名这里不挑(只要求像个标识符),认不认由取开关的地方决定。
 */
data class SpeedRules(val rules: List<Rule>) {
    data class Rule(val flag: String, val brand: String?, val versionRange: String, val enabled: Boolean) {
        internal val spans: List<LongRange> = VersionSpans.parse(versionRange).orEmpty()
        internal val weight: Int get() = (if (brand != null) 2 else 0) + (if (versionRange.isNotEmpty()) 1 else 0)
    }

    /** 按本机品牌和闲晃自己的版本号取好:开关名 → 下发值;没有命中行的开关名不出现。 */
    fun resolve(brand: String, selfVersion: Long): Map<String, Boolean> {
        return rules.filter { scopeMatches(it.brand, it.spans, brand) { selfVersion } }
            .groupBy { it.flag }
            .mapValues { (_, rows) -> pickSwitch(rows, { it.weight }, { it.enabled }) ?: false }
    }

    fun toJson(): String = JsonObject(mapOf("rules" to JsonArray(rules.map { r ->
        JsonObject(buildMap {
            put("flag", JsonPrimitive(r.flag))
            r.brand?.let { put("brand", JsonPrimitive(it)) }
            if (r.versionRange.isNotEmpty()) put("versionRange", JsonPrimitive(r.versionRange))
            put("enabled", JsonPrimitive(r.enabled))
        })
    }))).toString()

    companion object {
        val EMPTY = SpeedRules(emptyList())
        const val MAX_ROWS = 200
        private val flagName = Regex("^[a-z][A-Za-z0-9]{1,39}$")

        /** `speed` 对象;`rules` 不是数组时整体当作空表,写错的行整行丢掉。 */
        fun from(o: JsonObject): SpeedRules = SpeedRules((o["rules"] as? JsonArray).orEmpty().asSequence().mapNotNull { e ->
            val r = e as? JsonObject ?: return@mapNotNull null
            val flag = r.str("flag")?.takeIf(flagName::matches) ?: return@mapNotNull null
            val enabled = r.bool("enabled") ?: return@mapNotNull null
            val brand = r.optStr("brand") ?: return@mapNotNull null
            val range = r.optStr("versionRange") ?: return@mapNotNull null
            val text = range.value.orEmpty().trim()
            if (VersionSpans.parse(text) == null) return@mapNotNull null
            Rule(flag, brand.value, text, enabled)
        }.take(MAX_ROWS).toList())

        fun parse(text: String?): SpeedRules? = text?.let {
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull()?.let(::from)
        }
    }
}
