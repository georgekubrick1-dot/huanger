package ai.xianhuang.agent.settings

import ai.xianhuang.agent.BuildConfig
import ai.xianhuang.agent.core.agent.SpeedOverrides
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleControls
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleContext
import ai.xianhuang.agent.core.cap.phone.pagerule.SpeedRules
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

/**
 * 服务端按范围下发的开关里,不归 [FeatureFlags] 管的那两样(0.7.2.2 起,随 `GET /v1/huanger/page-rules?caps=…`):
 * - 提速开关表(`speed.rules`):按本机品牌和闲晃自己的版本号取好,经 [speedOverrides] 给取开关的地方。
 *   生效顺序由取开关的地方定:评测启动参数 > 开发者选项手动设的 > 这里 > 内置默认值。
 * - 命中上报开关(`report.hits`):见 [reportHits];屏图原料上传开关(`report.traces`):见 [reportTraces]。
 *
 * 每次拉到 200 整张替换上次收下的(服务端没给就是空表、不上报);拉不到沿用上次的;从没拉到过是空表、不上报。
 * [speedOverrides] 只读内存和 SharedPreferences,不发网络请求。
 */
class ServerSwitchStore(
    private val prefs: SharedPreferences,
    private val brand: () -> String = { deviceBrand() },
    private val selfVersion: () -> Long = { BuildConfig.VERSION_CODE.toLong() },
) {
    @Volatile private var cachedRaw: String? = null
    @Volatile private var cached: Map<String, Boolean> = emptyMap()

    /** 服务端下发的提速开关默认值;没下发过、断网、老服务端都是空表。 */
    val speedOverrides: SpeedOverrides = SpeedOverrides {
        val raw = prefs.getString(SPEED_RULES, null)
        if (raw != cachedRaw) {
            cached = runCatching { SpeedRules.parse(raw)?.resolve(brand(), selfVersion()) }.getOrNull().orEmpty()
            cachedRaw = raw
        }
        cached
    }

    /** 要不要上报规则命中:服务端明确下发 true 才报。 */
    fun reportHits(): Boolean = prefs.getBoolean(REPORT_HITS, false)

    /** 要不要上传屏图原料(去隐私的界面骨架):服务端明确下发 true 才传。 */
    fun reportTraces(): Boolean = prefs.getBoolean(REPORT_TRACES, false)

    /** 收下一次 200 里的这两样(和 [FeatureFlags.setPageRulesServer] 一起调)。 */
    fun accept(c: PageRuleControls) {
        prefs.edit().apply {
            if (c.speed.rules.isEmpty()) remove(SPEED_RULES) else putString(SPEED_RULES, c.speed.toJson())
            putBoolean(REPORT_HITS, c.reportHits)
            putBoolean(REPORT_TRACES, c.reportTraces)
        }.commit()
    }

    companion object {
        private const val SPEED_RULES = "server_speed_rules"
        private const val REPORT_HITS = "server_report_hits"
        private const val REPORT_TRACES = "server_report_traces"

        fun get(context: Context) =
            ServerSwitchStore(context.applicationContext.getSharedPreferences(FeatureFlags.PREFS, Context.MODE_PRIVATE))

        /** 品牌:厂商名去首尾空白、转小写,不做别名合并(和规则文件、服务端的写法一致)。 */
        fun brandOf(manufacturer: String?): String = manufacturer.orEmpty().trim().lowercase(java.util.Locale.ROOT)

        fun deviceBrand(): String = brandOf(Build.MANUFACTURER)

        /**
         * 本机环境:品牌、系统版本、按包名查已装版本号(没装、查不到返回 null)。
         * 查版本要问系统,每次读屏都可能问到,所以每个包记 [VERSION_TTL_MS];App 升级后最多晚这么久看到新版本号。
         */
        fun ruleContext(context: Context, now: () -> Long = System::currentTimeMillis): RuleContext {
            val pm = context.applicationContext.packageManager
            val seen = ConcurrentHashMap<String, Pair<Long, Long?>>()
            return RuleContext(deviceBrand(), Build.VERSION.SDK_INT) { pkg ->
                val t = now()
                seen[pkg]?.takeIf { t - it.first in 0 until VERSION_TTL_MS }?.second ?: run {
                    val v = runCatching { pm.getPackageInfo(pkg, 0).longVersionCode }.getOrNull()
                    if (seen.size > 256) seen.clear()
                    seen[pkg] = t to v
                    v
                }
            }
        }

        const val VERSION_TTL_MS = 30_000L
    }
}
