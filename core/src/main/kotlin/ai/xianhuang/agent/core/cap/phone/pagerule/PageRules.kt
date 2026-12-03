package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.knowledge.Link
import ai.xianhuang.agent.core.tool.LinkPolicy
import ai.xianhuang.agent.core.uistate.Hant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * 页面规则(在晃儿的副屏上自动关掉挡路弹窗)的数据格式。格式说明见 docs/dev/page-rules.md。
 *
 * 一份规则文件:`{"version":1,"revision":N,"apps":[{"package":"…","rules":[…]}]}`。[version] 是格式版本(App 认得的最高是
 * [FORMAT_VERSION],更高的整份不用),[revision] 是内容修订号(服务端下发的比内置的大才换上)。
 * 写坏的单条规则整条丢掉(写进 [PageRuleSet.problems]),不影响其他规则。
 */
data class PageRuleSet(
    val version: Int,
    val revision: Int,
    val updated: String,
    val rules: List<PageRule>,
    val problems: List<String> = emptyList(),
    /** 页面卡片(apps[].pages);老文件没有为空。 */
    val cards: List<PageCard> = emptyList(),
    /** 页面卡片的全局档位(`cards.mode`,服务端定);不写为关。 */
    val cardsMode: CardsMode = CardsMode.Off,
    /** 全局清障组(format 2 的 `global`):按 [PageRule.apps] 白名单对多个 App 生效。 */
    val global: List<PageRule> = emptyList(),
    /** 页面流(format 2 的 `apps[].flows`):意图链,引擎连续执行。 */
    val flows: List<RuleFlow> = emptyList(),
    /**
     * 直达入口(format 2 的 `apps[].links`,写作「名称 | uri」,包名取所在 App):真机核对过、能从冷启动直接落到能读树的页面的
     * 搜索链接(带 `{keyword}` 空位)。只在卡片档位 act 时登记给 phone_open_link 并在开局告诉模型,跳过首页里读不到树的容器页
     * (淘宝闪购首页搜索框在 TMS 容器里、抖音首页全屏视频)。
     */
    val links: List<Link> = emptyList(),
    /**
     * 证据(规则、卡片、流的 id → [Evidence]):核对用的快照、核对记录,和只在哪些 App 版本、品牌上生效。只收写了证据字段的那些;
     * 老文件没有为空。格式和标准见 docs/dev/rule-standard.md。
     */
    val evidence: Map<String, Evidence> = emptyMap(),
    /**
     * 按证据过滤的闸(文件根上 `"evidence":{"gate":"on"}`):开着才按版本范围和品牌过滤([scoped]);没写、写错为关,
     * 关着时这些字段不影响行为。
     */
    val evidenceGate: Boolean = false,
) {
    fun evidenceOf(id: String): Evidence = evidence[id] ?: Evidence.NONE

    /**
     * 按本机环境 [ctx] 收窄:写了版本范围或品牌、而本机不在其中的清障规则、页面卡片、页面流去掉(引擎在这台机上就不认这页、不接这条流,
     * 交给模型)。[gate] 关着,或没有一条规则写过范围时,原样返回。
     *
     * 留下不滤的:安全卡(禁区页 [PageCard.isForbidden]、带禁点控件 deny 的页)。它们的作用是拦,滤掉等于放宽安全闸。
     * 写了版本范围而读不到已装版本([RuleContext.versionOf] 返回 null)的,按不在范围内算。全局清障组没有固定的包,只看品牌。
     */
    fun scoped(ctx: RuleContext, gate: Boolean = EvidenceGate.effective(evidenceGate)): PageRuleSet {
        if (!gate || evidence.values.none { it.scopes }) return this
        fun ok(id: String, pkg: String?) = evidence[id]?.inScope(ctx, pkg) ?: true
        fun keepCard(c: PageCard) = c.isForbidden || c.controls.any { it.deny } || ok(c.id, c.packageName)
        val r = rules.filter { ok(it.id, it.packageName) }
        val g = global.filter { ok(it.id, null) }
        val c = cards.filter(::keepCard)
        val f = flows.filter { ok(it.id, it.packageName) }
        if (r.size == rules.size && g.size == global.size && c.size == cards.size && f.size == flows.size) return this
        return copy(rules = r, global = g, cards = c, flows = f)
    }

    fun linksFor(packages: Collection<String>): List<Link> = links.filter { it.packageName in packages }

    private val flowsByPackage: Map<String, List<RuleFlow>> = flows.groupBy { it.packageName }

    fun flowsFor(packageName: String): List<RuleFlow> = flowsByPackage[packageName].orEmpty()

    private val cardsByPackage: Map<String, List<PageCard>> = cards.groupBy { it.packageName }

    fun cardsFor(packageName: String): List<PageCard> = cardsByPackage[packageName].orEmpty()

    private val byPackage: Map<String, List<PageRule>> = rules.groupBy { it.packageName }

    /** 这个 App 生效的清障规则:自己的 + 白名单里有它的全局组,按 order 从小到大。 */
    fun forPackage(packageName: String): List<PageRule> =
        (byPackage[packageName].orEmpty() + global.filter { g -> g.appliesTo(packageName) }).sortedBy { it.order }

    fun byId(id: String): PageRule? = rules.firstOrNull { it.id == id } ?: global.firstOrNull { it.id == id }

    /**
     * 按 App 开关([AccelSwitches],运营后台「副屏加速」页)收窄:关着的 App 去掉页面卡片、页面流、直达链接,引擎就不会接管这个 App。
     * 留下的:安全卡(禁区页 [PageCard.forbidden]、带禁点控件 deny 的页,ConfirmDecision 靠它拦加购/购买)和清障规则
     * ([rules]、[global],弹窗照样关)。全开时原样返回。
     *
     * [exemptFlows] 是不受开关限制的页面流 id(`accel.exemptFlows`,见 [AccelSwitches.exemptFlows]):评测验证过的读法流,
     * 所在 App 关着加速也照留,连同它各步 `on`/`expect` 认的那几张卡(按卡片 id 或 type),流里的 link 步也就照常能登记放行。
     * 同一 App 的其他流(下单类)、其他卡片、`apps[].links` 仍按开关去掉。
     */
    fun gated(on: (String) -> Boolean, exemptFlows: Set<String> = emptySet()): PageRuleSet {
        fun flowKept(f: RuleFlow) = on(f.packageName) || f.id in exemptFlows
        val exemptCards: Map<String, Set<String>> = flows.filter { !on(it.packageName) && it.id in exemptFlows }
            .groupBy { it.packageName }
            .mapValues { (_, fs) -> fs.flatMap { f -> f.steps.flatMap { s -> listOfNotNull(s.on, s.expect) } }.toSet() }
        fun keep(c: PageCard) = on(c.packageName) || c.forbidden || c.controls.any { it.deny } ||
            exemptCards[c.packageName]?.let { refs -> c.id in refs || c.type in refs } == true
        if (cards.all(::keep) && flows.all(::flowKept) &&
            links.all { l -> l.packageName?.let(on) ?: true }) return this
        return copy(
            cards = cards.filter(::keep),
            flows = flows.filter(::flowKept),
            links = links.filter { l -> l.packageName?.let(on) ?: true },
        )
    }

    @Volatile private var forcedCache: Pair<Set<String>, PageRuleSet>? = null

    /**
     * 只给评测用:把 [ids] 这几个页面流当作开着(发版默认关着的流在评测包里调优)。没有要强开的、或都已开着时返回自己。
     */
    fun withFlowsOn(ids: Set<String>): PageRuleSet {
        if (ids.isEmpty() || flows.none { !it.enabled && it.id in ids }) return this
        forcedCache?.takeIf { it.first == ids }?.let { return it.second }
        return copy(flows = flows.map { if (it.id in ids) it.copy(enabled = true) else it }).also { forcedCache = ids to it }
    }

    companion object {
        /** App 认得的最高格式版本。 */
        const val FORMAT_VERSION = 2
        val EMPTY = PageRuleSet(FORMAT_VERSION, 0, "", emptyList())

        private val json = Json { ignoreUnknownKeys = true }

        /** 打进 App 的那份规则(兜底);读不出来时是空规则。 */
        const val RESOURCE = "/page-rules/page-rules.json"

        fun bundled(): PageRuleSet = PageRuleSet::class.java.getResourceAsStream(RESOURCE)
            ?.use { it.readBytes().toString(Charsets.UTF_8) }?.let(::parse) ?: EMPTY

        /** 解析整份规则文件;格式版本不认得、修订号不对、整体不是 JSON 时返回 null。 */
        fun parse(text: String): PageRuleSet? = runCatching { from(json.parseToJsonElement(text)) }.getOrNull()

        /** [bundled] 和 [remote] 里取修订号大的(远程的解析不了、格式更新、修订号不更大都用 [bundled])。 */
        fun newer(bundled: PageRuleSet, remote: String?): PageRuleSet {
            val r = remote?.let(::parse) ?: return bundled
            return if (r.revision > bundled.revision) r else bundled
        }

        private fun from(root: JsonElement): PageRuleSet? {
            val o = root as? JsonObject ?: return null
            val version = o.int("version") ?: return null
            if (version < 1 || version > FORMAT_VERSION) return null
            val revision = o.int("revision")?.takeIf { it >= 1 } ?: return null
            val problems = mutableListOf<String>()
            val rules = mutableListOf<PageRule>()
            val cards = mutableListOf<PageCard>()
            val seen = HashSet<String>()
            val global = mutableListOf<PageRule>()
            val flows = mutableListOf<RuleFlow>()
            val links = mutableListOf<Link>()
            val evidence = LinkedHashMap<String, Evidence>()
            // 证据字段写错的(版本范围、品牌、快照编号、核对记录)整条丢掉:不能把写错的范围当成「所有版本」。
            // 例外是安全卡(禁区页、带禁点控件的页):它们只管拦,丢掉等于放宽,所以留下卡片、不要它的证据。
            fun ev(raw: JsonElement): Result<Evidence> = runCatching { (raw as? JsonObject)?.let(Evidence::parse) ?: Evidence.NONE }
            fun <T> take(where: String, raw: JsonElement, parsed: Result<T>, id: (T) -> String, safety: (T) -> Boolean, into: MutableList<T>) {
                val item = parsed.getOrElse { problems += "$where: ${it.message}"; return }
                val e = ev(raw).getOrElse {
                    problems += "$where: ${it.message}"
                    if (!safety(item)) return
                    Evidence.NONE
                }
                if (!seen.add(id(item))) { problems += "$where: duplicate id ${id(item)}"; return }
                into += item
                if (e != Evidence.NONE) evidence[id(item)] = e
            }
            for ((gi, raw) in (o["global"] as? JsonArray).orEmpty().withIndex()) {
                take("global[$gi]", raw, runCatching { rule(GLOBAL, raw) }.getOrElse { Result.failure(it) }, PageRule::id, { false }, global)
            }
            for ((ai, app) in (o["apps"] as? JsonArray).orEmpty().withIndex()) {
                val a = app as? JsonObject
                val pkg = a?.str("package")?.takeIf(PACKAGE::matches)
                if (a == null || pkg == null) { problems += "apps[$ai]: bad package"; continue }
                for ((ri, raw) in ((a["rules"] as? JsonArray).orEmpty() + (a["groups"] as? JsonArray).orEmpty()).withIndex()) {
                    take("$pkg[$ri]", raw, runCatching { rule(pkg, raw) }.getOrElse { Result.failure(it) }, PageRule::id, { false }, rules)
                }
                for ((ci, raw) in (a["pages"] as? JsonArray).orEmpty().withIndex()) {
                    take("$pkg.pages[$ci]", raw, PageCardParser.card(pkg, raw, ::matcher), PageCard::id, { c -> c.isForbidden || c.controls.any { it.deny } }, cards)
                }
                for ((fi, raw) in (a["flows"] as? JsonArray).orEmpty().withIndex()) {
                    take("$pkg.flows[$fi]", raw, RuleFlow.parse(pkg, raw), RuleFlow::id, { false }, flows)
                }
                for ((li, raw) in (a["links"] as? JsonArray).orEmpty().withIndex()) {
                    val parts = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.split("|")?.map { it.trim() }
                    if (parts == null || parts.size != 2 || parts.any(String::isEmpty)) { problems += "$pkg.links[$li]: write 名称 | uri"; continue }
                    val bad = LinkPolicy.check(null, parts[1], pkg)
                    if (bad != null || Link.KEYWORD !in parts[1]) { problems += "$pkg.links[$li]: ${bad ?: "needs {keyword}"}"; continue }
                    links += Link(parts[0], parts[1], pkg)
                }
            }
            val gate = (o["evidence"] as? JsonObject)?.str("gate") == "on"
            return PageRuleSet(version, revision, o.str("updated").orEmpty(), rules, problems, cards, PageCardParser.mode(o), global, flows, links, evidence, gate)
        }

        private fun rule(pkg: String, raw: JsonElement): Result<PageRule> {
            val o = raw as? JsonObject ?: return Result.failure(IllegalArgumentException("not an object"))
            val id = o.str("id")?.takeIf(ID::matches) ?: return fail("bad id")
            val sels = selectors(o, "matches")
            val any = selectors(o, "anyMatches")
            val exclude = selectors(o, "excludeMatches")
            val match = (o["match"] as? JsonObject)?.let(::matcher) ?: if (sels.isNotEmpty() || any.isNotEmpty()) NodeMatcher() else return fail("missing match")
            if (match.isEmpty() && sels.isEmpty() && any.isEmpty()) return fail("empty match")
            val parent = (o["parent"] as? JsonObject)?.let { p ->
                val m = (p["match"] as? JsonObject)?.let(::matcher)?.takeUnless { it.isEmpty() } ?: return fail("bad parent")
                Related(m, (p.int("depth") ?: 1).coerceIn(1, MAX_DEPTH))
            }
            val near = (o["near"] as? JsonArray).orEmpty().map { n ->
                val no = n as? JsonObject ?: return fail("bad near")
                val m = (no["match"] as? JsonObject)?.let(::matcher)?.takeUnless { it.isEmpty() } ?: return fail("bad near")
                Related(m, (no.int("depth") ?: 2).coerceIn(0, MAX_DEPTH))
            }
            val click = click(o["click"]) ?: return fail("bad click")
            val activities = (o["activityIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            return Result.success(
                PageRule(
                    id = id,
                    packageName = pkg,
                    name = o.str("name").orEmpty().take(40),
                    scene = o.str("scene")?.takeIf { it in SCENES } ?: "other",
                    enabled = o.bool("enabled") ?: true,
                    activityIds = activities,
                    match = match,
                    parent = parent,
                    near = near,
                    click = click,
                    actionCdMs = (o.long("actionCd") ?: DEFAULT_CD_MS).coerceIn(MIN_CD_MS, MAX_CD_MS),
                    actionMaximum = (o.int("actionMaximum") ?: 1).coerceIn(1, MAX_ACTIONS),
                    matchTimeMs = o.long("matchTime")?.coerceIn(500, MAX_MATCH_TIME_MS),
                    unlabeledClose = o.bool("unlabeledClose") ?: false,
                    matches = sels, anyMatches = any, excludeMatches = exclude,
                    excludeActivityIds = strings(o, "excludeActivityIds"),
                    apps = strings(o, "apps"), excludeApps = strings(o, "excludeApps"),
                    matchDelayMs = (o.long("matchDelay") ?: 0L).coerceIn(0, MAX_MATCH_TIME_MS),
                    actionDelayMs = (o.long("actionDelay") ?: 0L).coerceIn(0, 10_000),
                    forcedTimeMs = (o.long("forcedTime") ?: 0L).coerceIn(0, MAX_FORCED_MS),
                    resetMatch = ResetMatch.parse(o.str("resetMatch"), pkg == GLOBAL),
                    fastQuery = o.bool("fastQuery") ?: true,
                    order = o.int("order") ?: 0,
                ),
            )
        }

        private fun selectors(o: JsonObject, k: String): List<Selector> = when (val v = o[k]) {
            null -> emptyList()
            is JsonPrimitive -> listOf(Selector.parse(v.content))
            is JsonArray -> v.map { Selector.parse((it as JsonPrimitive).content) }
            else -> throw IllegalArgumentException("bad $k")
        }

        private fun strings(o: JsonObject, k: String): List<String> =
            (o[k] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }

        /** 全局组的包名占位。 */
        const val GLOBAL = "*"
        const val MAX_FORCED_MS = 15_000L

        private fun fail(why: String): Result<PageRule> = Result.failure(IllegalArgumentException(why))

        private fun click(e: JsonElement?): ClickTarget? = when {
            e == null -> ClickTarget.Self
            e is JsonPrimitive && e.contentOrNull == "self" -> ClickTarget.Self
            e is JsonObject && e["ancestor"] != null -> e.int("ancestor")?.takeIf { it in 1..MAX_DEPTH }?.let { ClickTarget.Ancestor(it) }
            e is JsonObject && e["near"] != null -> (e["near"] as? JsonObject)?.let(::matcher)?.takeUnless { it.isEmpty() }
                ?.let { ClickTarget.Near(it, (e.int("depth") ?: 1).coerceIn(0, MAX_DEPTH)) }
            else -> null
        }

        internal fun matcher(o: JsonObject): NodeMatcher {
            fun text(k: String): TextMatch? = when (val v = o[k]) {
                null -> null
                is JsonPrimitive -> v.contentOrNull?.let { TextMatch.Eq(it) }
                is JsonObject -> v.str("eq")?.let { TextMatch.Eq(it) }
                    ?: v.str("contains")?.let { TextMatch.Contains(it) }
                    ?: v.str("regex")?.let { r ->
                        require(r.length <= MAX_REGEX) { "regex too long" }
                        TextMatch.Pattern(Regex(r))
                    }
                    ?: throw IllegalArgumentException("bad $k")
                else -> throw IllegalArgumentException("bad $k")
            }
            return NodeMatcher(
                text = text("text"), desc = text("desc"), vid = text("vid"),
                className = o.str("className"), clickable = o.bool("clickable"),
            )
        }

        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
        private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
        private fun JsonObject.bool(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull

        private val ID = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
        internal val PACKAGE = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
        const val MAX_DEPTH = 6
        const val MAX_REGEX = 200
        const val MIN_CD_MS = 300L
        const val DEFAULT_CD_MS = 1_000L
        const val MAX_CD_MS = 600_000L
        const val MAX_ACTIONS = 5
        const val MAX_MATCH_TIME_MS = 120_000L
        /** 场景:更新提示、红包/优惠券大窗、通知权限引导、其它。 */
        val SCENES = setOf("update", "promo", "notification", "other")
    }
}

/**
 * 一条规则:在 [packageName] 的(可选)[activityIds] 页面上,有节点满足 [match](以及 [parent]、[near] 的约束)时,点 [click] 指的那个节点。
 * [actionCdMs]:同一条规则两次点击至少隔多久;[actionMaximum]:进同一个页面后最多点几次(换页面重新计);
 * [matchTimeMs]:进页面之后多久内才生效(null 为一直生效);[unlabeledClose]:目标没有文字时,允许按「小图标关闭键」点(仍受客户端限制)。
 */
data class PageRule(
    val id: String,
    val packageName: String,
    val name: String,
    val scene: String,
    val enabled: Boolean,
    val activityIds: List<String>,
    val match: NodeMatcher,
    val parent: Related?,
    val near: List<Related>,
    val click: ClickTarget,
    val actionCdMs: Long,
    val actionMaximum: Int,
    val matchTimeMs: Long?,
    val unlabeledClose: Boolean,
    /** gkd 式选择器(format 2):全部满足才算命中,要点的是第一条的 @ 节点。 */
    val matches: List<Selector> = emptyList(),
    /** 任一满足(和 [matches] 同时写时两者都要满足;只写它时点的是命中那条的 @ 节点)。 */
    val anyMatches: List<Selector> = emptyList(),
    /** 任一命中就不点(防误触)。 */
    val excludeMatches: List<Selector> = emptyList(),
    val excludeActivityIds: List<String> = emptyList(),
    /** 全局组:只对这些 App 生效(空为全部);[excludeApps] 里的不生效。 */
    val apps: List<String> = emptyList(),
    val excludeApps: List<String> = emptyList(),
    val matchDelayMs: Long = 0,
    val actionDelayMs: Long = 0,
    /** 进页面后这段时间内不等事件,每 300ms 主动查一次(Flutter、WebView)。 */
    val forcedTimeMs: Long = 0,
    val resetMatch: ResetMatch = ResetMatch.Activity,
    val fastQuery: Boolean = true,
    /** 小的先查。 */
    val order: Int = 0,
) {
    /**
     * 页面类名对不对得上(gkd 语义):以「.」开头的先补成包名 + 后缀,再按前缀比(覆盖 `HWSettings`/`Settings`、`com.autonavi.map.activity.*` 一类差异);
     * 读不到页面类名时算对得上;[excludeActivityIds] 命中的不算。
     */
    fun activityMatches(activity: String?): Boolean = ActivityIds.matches(packageName, activityIds, excludeActivityIds, activity)

    fun appliesTo(pkg: String): Boolean = packageName == pkg ||
        (packageName == PageRuleSet.GLOBAL && (apps.isEmpty() || pkg in apps) && pkg !in excludeApps)
}

/** gkd 的 resetMatch:什么时候把次数和计时清零。 */
enum class ResetMatch { Activity, App, Match;
    companion object { fun parse(s: String?, global: Boolean) = when (s) { "app" -> App; "match" -> Match; "activity" -> Activity; else -> if (global) App else Activity } }
}

/** activityIds 前缀匹配(规则、页面卡片共用)。 */
object ActivityIds {
    fun full(pkg: String, id: String) = if (id.startsWith(".") && pkg != PageRuleSet.GLOBAL) pkg + id else id

    fun matches(pkg: String, ids: List<String>, exclude: List<String>, activity: String?): Boolean {
        val a = activity ?: return true
        fun hit(id: String) = a.startsWith(full(pkg, id)) || (id.startsWith(".") && a.contains(id))
        if (exclude.any(::hit)) return false
        return ids.isEmpty() || ids.any(::hit)
    }
}

/** 节点(父节点/附近节点)与 [match] 相符,且在 [depth] 层以内。 */
data class Related(val match: NodeMatcher, val depth: Int)

sealed interface ClickTarget {
    /** 点命中的节点本身。 */
    data object Self : ClickTarget
    /** 点命中节点往上第 [depth] 层祖先。 */
    data class Ancestor(val depth: Int) : ClickTarget
    /** 点命中节点往上第 [depth] 层祖先之下(含它本身)满足 [match] 的节点(兄弟、表亲节点)。 */
    data class Near(val match: NodeMatcher, val depth: Int) : ClickTarget
}

sealed interface TextMatch {
    fun test(value: String?): Boolean

    /** 去掉空白后完全相等。 */
    data class Eq(val value: String) : TextMatch {
        private val want = norm(value)
        override fun test(value: String?) = value != null && norm(value) == want
    }

    data class Contains(val value: String) : TextMatch {
        private val want = norm(value)
        override fun test(value: String?) = value != null && want.isNotEmpty() && want in norm(value)
    }

    class Pattern(val regex: Regex) : TextMatch {
        override fun test(value: String?) = value != null && regex.containsMatchIn(Hant.fold(value).trim())
        override fun equals(other: Any?) = other is Pattern && other.regex.pattern == regex.pattern
        override fun hashCode() = regex.pattern.hashCode()
    }

    companion object {
        fun norm(s: String) = Hant.fold(s).filterNot(Char::isWhitespace)
    }
}

/** 节点条件:写了的都要满足。vid 写短名(不带「:id/」)时按资源名的最后一段比。 */
data class NodeMatcher(
    val text: TextMatch? = null,
    val desc: TextMatch? = null,
    val vid: TextMatch? = null,
    val className: String? = null,
    val clickable: Boolean? = null,
) {
    fun isEmpty() = text == null && desc == null && vid == null && className == null && clickable == null

    fun test(n: RuleNode): Boolean {
        if (clickable != null && n.clickable != clickable) return false
        if (className != null) {
            val c = n.className ?: return false
            if (c != className && !c.endsWith(".$className")) return false
        }
        if (text != null && !text.test(n.text)) return false
        if (desc != null && !desc.test(n.desc)) return false
        if (vid != null) {
            val v = n.vid ?: return false
            if (!vid.test(v) && !vid.test(v.substringAfter(":id/"))) return false
        }
        return true
    }
}

/** 引擎看到的一个界面节点(App 用无障碍节点实现;测试用假节点)。[bounds] 是 左、上、右、下(像素),拿不到为 null。 */
interface RuleNode {
    val text: String?
    val desc: String?
    val vid: String?
    val className: String?
    val clickable: Boolean
    val bounds: IntArray?
    val focusable: Boolean get() = false
    val editable: Boolean get() = false
    val checked: Boolean get() = false
    val selected: Boolean get() = false
    /** 在屏上看得见;拿不到时按看得见算。 */
    val visibleToUser: Boolean get() = true
    fun parent(): RuleNode?
    fun childCount(): Int
    fun child(index: Int): RuleNode?
}
