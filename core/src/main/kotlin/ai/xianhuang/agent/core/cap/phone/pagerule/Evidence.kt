package ai.xianhuang.agent.core.cap.phone.pagerule

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 一条清障规则、一张页面卡片或一条页面流的「证据」(docs/dev/rule-standard.md):它在哪些界面快照上核对过、只在哪些
 * App 版本和品牌上生效。规则文件里和规则写在同一个对象上,键是 `snapshots`、`excludeSnapshots`、`versionRange`、
 * `brands`、`excludeBrands`、`checks`,都可以不写。
 *
 * 客户端只用 [versionRange]、[brands]、[excludeBrands] 过滤(见 [PageRuleSet.scoped]);快照和核对记录是给校验工具、
 * 快照回归看的(tools/page-rules/)。
 */
data class Evidence(
    /** 应该认出(清障规则:应该点中)的快照编号。 */
    val snapshots: List<String> = emptyList(),
    /** 不该认出(不该点)的反例快照编号。 */
    val excludeSnapshots: List<String> = emptyList(),
    /** 核对过的 App 版本号范围;null 为没写(所有版本)。 */
    val versionRange: VersionRange? = null,
    /** 只在这些品牌上生效(小写的 Build.MANUFACTURER);空为全部。 */
    val brands: List<String> = emptyList(),
    val excludeBrands: List<String> = emptyList(),
    val checks: List<RuleCheck> = emptyList(),
) {
    /** 写了会影响生效范围的字段(版本或品牌)。 */
    val scopes: Boolean get() = versionRange != null || brands.isNotEmpty() || excludeBrands.isNotEmpty()

    /**
     * 在 [ctx] 这台机上、对 [packageName] 这个 App 生不生效。写了版本范围而读不到已装版本(没装、查不到)按不生效算;
     * [packageName] 为 null(全局清障组没有固定的包)时不看版本。
     */
    fun inScope(ctx: RuleContext, packageName: String?): Boolean {
        if (brands.isNotEmpty() && ctx.brand !in brands) return false
        if (ctx.brand in excludeBrands) return false
        val range = versionRange ?: return true
        val pkg = packageName ?: return true
        return range.matches(ctx.versionOf(pkg))
    }

    /** 核对记录里出现过的品牌(去重)。 */
    val checkedBrands: Set<String> get() = checks.mapTo(LinkedHashSet()) { it.brand }

    companion object {
        val NONE = Evidence()
        const val MAX_SNAPSHOTS = 64
        const val MAX_CHECKS = 64
        const val MAX_BRANDS = 32
        val SNAPSHOT_ID = Regex("^(farm:)?[A-Za-z0-9][A-Za-z0-9._/-]{0,119}$")
        /** 品牌:Build.MANUFACTURER 去首尾空白、转小写,不做别名归并(和服务端下发的开关行同一个写法)。 */
        val BRAND = Regex("^[a-z0-9][a-z0-9 ._-]{0,31}$")

        fun brandOf(manufacturer: String?): String = manufacturer.orEmpty().trim().lowercase()
        private val DATE = Regex("^\\d{4}-\\d{2}-\\d{2}$")
        val KEYS = listOf("snapshots", "excludeSnapshots", "versionRange", "brands", "excludeBrands", "checks")

        /**
         * 从规则对象 [o] 上读证据字段;一个都没写返回 [NONE]。写错了抛 [IllegalArgumentException](调用方把这条规则整条丢掉):
         * 版本范围写错不能当成「所有版本」,品牌写错不能当成「全部品牌」。
         */
        fun parse(o: JsonObject): Evidence {
            if (KEYS.none { it in o }) return NONE
            fun ids(k: String): List<String> = when (val v = o[k]) {
                null -> emptyList()
                is JsonArray -> v.map { e ->
                    (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(SNAPSHOT_ID::matches) ?: throw IllegalArgumentException("bad $k")
                }.distinct().also { require(it.size <= MAX_SNAPSHOTS) { "too many $k" } }
                else -> throw IllegalArgumentException("bad $k")
            }
            fun brands(k: String): List<String> = when (val v = o[k]) {
                null -> emptyList()
                is JsonArray -> v.map { e ->
                    (e as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(BRAND::matches) ?: throw IllegalArgumentException("bad $k")
                }.distinct().also { require(it.size <= MAX_BRANDS) { "too many $k" } }
                else -> throw IllegalArgumentException("bad $k")
            }
            // 空串和没写一样是「所有版本」;写了但写错的不能当成所有版本
            val range = when (val v = o["versionRange"]) {
                null -> null
                is JsonPrimitive -> {
                    val text = v.takeIf { it.isString }?.content ?: throw IllegalArgumentException("bad versionRange")
                    if (text.isBlank()) null else VersionRange.parse(text) ?: throw IllegalArgumentException("bad versionRange")
                }
                else -> throw IllegalArgumentException("bad versionRange")
            }
            val checks = when (val v = o["checks"]) {
                null -> emptyList()
                is JsonArray -> v.map { e -> check(e as? JsonObject ?: throw IllegalArgumentException("bad checks")) }
                    .also { require(it.size <= MAX_CHECKS) { "too many checks" } }
                else -> throw IllegalArgumentException("bad checks")
            }
            return Evidence(ids("snapshots"), ids("excludeSnapshots"), range, brands("brands"), brands("excludeBrands"), checks)
        }

        private fun check(c: JsonObject): RuleCheck {
            fun s(k: String) = (c[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun prim(k: String) = (c[k] as? JsonPrimitive)?.takeIf { !it.isString }
            val brand = s("brand")?.takeIf(BRAND::matches) ?: throw IllegalArgumentException("bad checks.brand")
            val snapshot = s("snapshot")?.takeIf(SNAPSHOT_ID::matches) ?: throw IllegalArgumentException("bad checks.snapshot")
            val date = s("date")?.takeIf(DATE::matches) ?: throw IllegalArgumentException("bad checks.date")
            val code = if ("versionCode" in c && c["versionCode"] !is kotlinx.serialization.json.JsonNull) {
                prim("versionCode")?.longOrNull?.takeIf { it >= 0 } ?: throw IllegalArgumentException("bad checks.versionCode")
            } else null
            val sdk = if ("sdk" in c && c["sdk"] !is kotlinx.serialization.json.JsonNull) {
                prim("sdk")?.intOrNull?.takeIf { it in 1..999 } ?: throw IllegalArgumentException("bad checks.sdk")
            } else null
            return RuleCheck(brand, snapshot, date, code, s("versionName")?.take(40), s("model")?.take(40), sdk)
        }
    }
}

/** 一次核对:在 [brand] 品牌、App 版本 [versionCode] / [versionName] 上,用快照 [snapshot] 核对过,快照采集于 [date](YYYY-MM-DD)。 */
data class RuleCheck(
    val brand: String,
    val snapshot: String,
    val date: String,
    /** 采集时 App 的版本号;不知道为 null(不许猜)。 */
    val versionCode: Long? = null,
    val versionName: String? = null,
    val model: String? = null,
    val sdk: Int? = null,
)

/**
 * 「按证据过滤」的闸:规则文件根上 `"evidence":{"gate":"on"}` 才按版本范围和品牌过滤([PageRuleSet.evidenceGate]),
 * 没写为关,关着时行为和没有这些字段时一致。[override] 给评测用(同一个包里切开和关),null 为按规则文件。
 */
object EvidenceGate {
    @Volatile var override: Boolean? = null

    fun effective(fromFile: Boolean): Boolean = override ?: fromFile

    /**
     * 给宿主用的带缓存的过滤:每次读屏都会取规则,不能每次都查一遍已装版本。同一份规则、同一个闸,[ttlMs] 内直接用上次的结果;
     * 过期后重查版本,版本没变仍返回同一个对象(下游按对象是否同一个判断要不要重算)。闸关着时原样返回 [rules] 的结果。
     */
    fun scoped(rules: () -> PageRuleSet, ctx: () -> RuleContext, clock: () -> Long = System::currentTimeMillis, ttlMs: Long = 60_000): () -> PageRuleSet {
        class Memo(val src: PageRuleSet, val key: Any, val at: Long, val out: PageRuleSet)
        val ref = java.util.concurrent.atomic.AtomicReference<Memo?>(null)
        return {
            val src = rules()
            if (!effective(src.evidenceGate) || src.evidence.values.none { it.scopes }) src else {
                val now = clock()
                val l = ref.get()
                if (l != null && l.src === src && now - l.at in 0 until ttlMs) l.out else {
                    val c = ctx()
                    val seen = HashMap<String, Long?>()
                    val cached = RuleContext(c.brand, c.sdk) { p -> seen.getOrPut(p) { c.versionOf(p) } }
                    val out = src.scoped(cached, true)
                    val key = listOf(c.brand, seen.toMap())
                    // 版本没变:仍给上次那个对象(下游按是不是同一个对象决定要不要重算)
                    val keep = if (l != null && l.src === src && l.key == key) l.out else out
                    ref.set(Memo(src, key, now, keep))
                    keep
                }
            }
        }
    }
}
