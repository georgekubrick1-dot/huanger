package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.scope.ScopedRule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 路书回放按包放行(服务端随 `GET /v1/huanger/page-rules` 的 `replay` 下发,运营后台「路书」组):
 * - [enabled]:总闸 `replay.enabled`,应急一键全关;关着时谁都不回放(本机强制开的除外,见 [ReplayPolicy])。
 * - [apps]:放行表 `replay.apps`,包名 → 放不放行;没列出的按 [default]。服务端下发的整张表覆盖 [BUILTIN]。
 * - [default](`replay.default`,0.7.2.2 起,可选):[apps] 和 [scoped] 都没命中的包放不放行。没下发、写错都是 false,
 *   也就是「没列出的不放行」,和以前一样。内置表不带它。
 * - [scoped](`replay.scoped`,0.7.2.2 起):细分到「包 × 品牌 × 该包版本范围」的行,见 [ScopedRule];没下发为空。
 *
 * 0.7.3.7 起(caps 带 `replay2`,K5)多认三项,老版本不认、不受影响:
 * - [allApps](`replay.allApps`):全部 App 开本机回放(只给 0.7.3.7 起的版本,所以不复用 `default`)。
 * - [paused](`replay.paused`):按 App 关回放的名单,写内置 App 知识条目名(和回放上报的 key 同一套)或包名。
 * - [report](`replay.report`):服务端收「用没用回放 × 办没办成」按 App 上报(还要 `loopRules.report` 开着才发)。
 *
 * 一个包放不放行,先命中的算数:总闸关 → 不放行;在 [paused] 里 → 不放行;有命中的细分行 → 按它;[allApps] 开着 → 放行;
 * [apps] 里列了 → 按它(写 false 就是不放行,[default] 改不了);都没有 → [default]。
 * [allApps] 排在 [apps] 前面:`apps` 里那些 false 是给老版本留的(0.7.1.2 调优时的放行表),新版本按 App 关走 [paused]。
 */
data class ReplaySwitches(
    val enabled: Boolean,
    val apps: Map<String, Boolean>,
    val default: Boolean = false,
    val scoped: List<ScopedRule> = emptyList(),
    val allApps: Boolean = false,
    val paused: Set<String> = emptySet(),
    val report: Boolean = false,
) {
    /**
     * [brand] 本机品牌、[versionOf] 按包名查已装版本号:细分行按它们判命中;不给时写了品牌或版本范围的行都不命中。
     * [appOf] 按包名给内置 App 知识条目名([paused] 按条目名写时要它);不给时 [paused] 只按包名认。
     */
    fun allows(packageName: String, brand: String = "", versionOf: (String) -> Long? = NO_VERSION,
               appOf: (String) -> String? = NO_APP): Boolean {
        if (!enabled) return false
        if (isPaused(packageName, appOf)) return false
        val row = if (scoped.isEmpty()) null else ScopedRule.forPackage(scoped, packageName, brand, versionOf)
        if (row != null) return row
        if (allApps) return true
        return apps[packageName] ?: default
    }

    /** 服务端按 App 关了这个包的回放([paused] 里写了它的包名或内置 App 知识条目名)。 */
    fun isPaused(packageName: String, appOf: (String) -> String? = NO_APP): Boolean =
        paused.isNotEmpty() && (packageName in paused || runCatching { appOf(packageName) }.getOrNull()?.let { it in paused } == true)

    /** 可能放行某个包(总闸开着,且全开、放行表、默认值、细分行里至少有一处是放行)。 */
    val mayAllow: Boolean get() = enabled && (allApps || default || apps.values.any { it } || scoped.any { it.enabled })

    /** 没有默认值、细分行和 0.7.3.7 的三项时和 0.7.2.1 存的一样(不带这些键)。 */
    fun toJson(): String = JsonObject(buildMap {
        put("enabled", JsonPrimitive(enabled))
        put("apps", JsonObject(apps.toSortedMap().mapValues { JsonPrimitive(it.value) }))
        if (default) put("default", JsonPrimitive(true))
        if (scoped.isNotEmpty()) put("scoped", JsonArray(scoped.map { it.toJson() }))
        if (allApps) put("allApps", JsonPrimitive(true))
        if (paused.isNotEmpty()) put("paused", JsonArray(paused.sorted().map(::JsonPrimitive)))
        if (report) put("report", JsonPrimitive(true))
    }).toString()

    companion object {
        /** 读不到任何包的版本。 */
        val NO_VERSION: (String) -> Long? = { null }
        /** 不知道包属于哪个内置 App 知识条目。 */
        val NO_APP: (String) -> String? = { null }
        /**
         * 内置放行表:服务端没下发过(老服务端、断网、新装)时用。按 0.7.1.2 调优 A/B/C 实测:回放比只用规则更快或更省、
         * 办成率不降的才放行(抖音团购 s45 E-C、滴滴报价 s2 C、美团搜店/高德驾车/vivo 天气 scenes C)。和服务端 DEFAULT_REPLAY_APPS 必须一致。
         */
        val BUILTIN = ReplaySwitches(true, mapOf(
            "com.ss.android.ugc.aweme" to true,
            "com.sdu.didi.psnger" to true,
            "me.ele" to false,
            "com.taobao.taobao" to false,
            "com.hihonor.health" to false,
            "com.lingan.seeyou" to false,
            "com.heytap.health" to false,
            "com.autonavi.minimap" to true,
            "com.sankuai.meituan" to true,
            "com.jingdong.app.mall" to false,
            "com.xunmeng.pinduoduo" to false,
            "com.sina.weibo" to false,
            "com.miui.weather2" to false,
            "com.vivo.weather" to true,
        ))

        /**
         * `enabled` 缺省为开、写错(不是布尔)整体作废;`apps` 必须是对象,里面不是布尔的项丢掉。整体不对返回 null。
         * `default` 不是布尔按 false;`scoped` 里写错的行丢掉。`allApps`、`report` 不是布尔按 false;
         * `paused` 不是数组按空,里面不是字符串、空白的项丢掉。
         */
        fun from(o: JsonObject): ReplaySwitches? {
            val raw = o["enabled"]
            val enabled = if (raw == null) true
                else (raw as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull() ?: return null
            val apps = (o["apps"] as? JsonObject ?: return null).mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull()?.let { k to it }
            }.toMap()
            fun flag(key: String) = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull() == true
            val paused = (o["paused"] as? JsonArray).orEmpty().mapNotNull { v ->
                (v as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            }.toSet()
            return ReplaySwitches(enabled, apps, flag("default"), ScopedRule.listFrom(o["scoped"], withFlow = false),
                allApps = flag("allApps"), paused = paused, report = flag("report"))
        }

        fun parse(text: String?): ReplaySwitches? = text?.let {
            runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull()?.let(::from)
        }
    }
}

/** 开发者选项里本机对回放的设定:跟随服务端放行表、本机强制全开、本机强制全关。 */
enum class ReplayLocal { Auto, On, Off }

/**
 * 这次任务回放谁:本机强制开 → 所有包;本机强制关 → 都不;否则按放行表,路线经过的包都放行才回放(没记包的路线不回放)。
 */
class ReplayPolicy(
    val local: ReplayLocal,
    val server: ReplaySwitches,
    /** 本机品牌和按包名查版本号(0.7.2.2 起的细分行用);不给时只有没写范围的细分行会命中。 */
    private val brand: String = "",
    private val versionOf: (String) -> Long? = ReplaySwitches.NO_VERSION,
    /** 按包名给内置 App 知识条目名(服务端按条目名写的 [ReplaySwitches.paused] 要它,见 [naming])。 */
    private val appOf: (String) -> String? = ReplaySwitches.NO_APP,
) {
    /** 同一份设定,按 [appOf] 认包属于哪个内置 App 知识条目(任务开工时有知识库再补上)。 */
    fun naming(appOf: (String) -> String?): ReplayPolicy = ReplayPolicy(local, server, brand, versionOf, appOf)

    /** 可能回放任何路线(据此决定要不要建路线匹配)。 */
    val any: Boolean get() = when (local) {
        ReplayLocal.On -> true
        ReplayLocal.Off -> false
        ReplayLocal.Auto -> server.mayAllow
    }

    fun allowsPackage(packageName: String): Boolean = when (local) {
        ReplayLocal.On -> true
        ReplayLocal.Off -> false
        ReplayLocal.Auto -> server.allows(packageName, brand, versionOf, appOf)
    }

    fun allowsRoute(route: Route): Boolean = when (local) {
        ReplayLocal.On -> true
        ReplayLocal.Off -> false
        ReplayLocal.Auto -> route.packages.isNotEmpty() && route.packages.all { server.allows(it, brand, versionOf, appOf) }
    }
}
