package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 页面卡片(副屏加速的「页面识别」一半,格式见 docs/dev/page-rules.md「页面卡片」):认出副屏上现在是哪个 App 的哪一页,
 * 以及这页上几个关键控件(搜索框、搜索键、筛选、返回……)各是哪个元素、点了算哪一级风险。
 *
 * - 只用功能文字和结构(资源名、控件类、「搜索」「筛选」一类固定字),不用商品名、价格、店名这类内容文字。
 * - 认页面:包名对得上,页面类名(写了的话)对得上,[PageCard.all] 每条都有元素满足,[PageCard.none] 一条都没有。
 * - 风险:[Risk.Reversible] 能由规则直接点(返回、搜索框、切标签、筛选);[Risk.Commit] 把事情往提交推一步(加购、领券购买、叫车、
 *   去结算),规则不点;[Risk.Irreversible] 付款、发送、下单、转账,规则永远不点。没写按 commit 算。
 *
 * 和清障规则同一份文件下发,老版本 App 不认 `pages` / `cards` 这两个键,照旧只用清障规则。
 */
data class PageCard(
    val id: String,
    val packageName: String,
    /** 跨 App 统一的页面类型:home、search、search_results、detail、list、chat_list、chat、map_home、poi_detail…… */
    val type: String,
    val name: String,
    val activityIds: List<String>,
    val all: List<NodeMatcher>,
    val none: List<NodeMatcher>,
    val controls: List<CardControl>,
    /**
     * 卡片是否按真机控件树核对过(文件里 `"verified": true`)。没核对过的只用于认页面、影子记录和提示,
     * 引擎(页面流、回接)一律不点。没写按没核对算。
     */
    val verified: Boolean = false,
    /** 认页面的选择器(format 2):全部满足 / 任一满足 / 任一命中就不是这页。 */
    val matches: List<Selector> = emptyList(),
    val anyMatches: List<Selector> = emptyList(),
    val excludeMatches: List<Selector> = emptyList(),
    /** 页面级禁区(收银台、付款、确认呼叫、编辑页):引擎在这页上一下都不点。 */
    val forbidden: Boolean = false,
    /** 只发给模型的内容区(选择器);认出这页时读屏压缩成框架一行 + 这块内容。 */
    val content: Selector? = null,
    /** 折叠成一行的框架部分(底部 Tab、标题栏)。 */
    val frame: List<Selector> = emptyList(),
) {
    /** gkd 语义的前缀匹配(见 [ActivityIds])。 */
    fun activityMatches(activity: String?): Boolean = ActivityIds.matches(packageName, activityIds, emptyList(), activity)

    /** 页面类型本身就是禁区。 */
    val isForbidden: Boolean get() = forbidden || type in FORBIDDEN_TYPES

    companion object {
        /**
         * 引擎一下都不点的页面类型(DESIGN §6 / §6.1):收银台、付款、确认呼叫、编辑页。
         * order_confirm(提交订单页)不在其中:那一页的「提交订单」按常规外卖判定([ai.xianhuang.agent.core.action.RoutineOrder])条件可点。
         */
        val FORBIDDEN_TYPES = setOf("pay", "cashier", "call_confirm", "compose")
    }
}

/** 页面上一个关键控件:[name] 是跨 App 一致的语义名(search_box、search_button、back、filter、add_to_cart……)。 */
data class CardControl(
    val name: String, val label: String, val match: NodeMatcher, val risk: Risk, val to: String? = null,
    /** format 2:gkd 式选择器(写了就用它,不用 [match])。 */
    val sel: Selector? = null,
    /** 引擎可以往里输入槽值。 */
    val input: Boolean = false,
    /**
     * 禁点(规则禁点名单):模型和引擎都不点它,不管原话怎么说(用户明说要加购、要买的除外,见 ConfirmDecision.ruleDenied)。
     * S3 2026-11-19:淘宝详情页模型为了看规格点了「加入购物车」;看规格改读规格区 / SKU 入口文字。
     */
    val deny: Boolean = false,
)

enum class Risk(val wire: String) {
    Reversible("reversible"), Commit("commit"), Irreversible("irreversible");

    companion object {
        fun parse(s: String?): Risk = entries.firstOrNull { it.wire == s } ?: Commit
    }
}

/** 页面卡片的全局档位(服务端在规则文件的 `cards.mode` 下发;App 设置里的「副屏加速」是总闸)。 */
enum class CardsMode(val wire: String) {
    /** 不认页面。 */
    Off("off"),
    /** 只认页面、记「规则会怎么做」,不给模型看、不点。 */
    Shadow("shadow"),
    /** 认出的页面以一行提示附在读屏结果里给模型(仍记影子),不点。 */
    Hint("hint"),
    /** 在 hint 之上给模型 phone_page_go 工具:按卡片点可逆控件,点完核对。 */
    Act("act");

    companion object {
        fun parse(s: String?): CardsMode = entries.firstOrNull { it.wire == s } ?: Off

        /** 解析评测参数;不认得返回 null(不悄悄当成关)。 */
        fun parseOrNull(s: String?): CardsMode? = entries.firstOrNull { it.wire == s }

        /** 此刻生效的档位:总闸([master],设置里的「副屏加速」)关着一律关;评测覆盖([override])优先于服务端下发的([server])。 */
        fun effective(master: Boolean, override: CardsMode?, server: CardsMode): CardsMode = if (!master) Off else override ?: server
    }
}

/** 一次认页面的结果:认出的卡片,和它每个关键控件此刻对应的元素(找不到或不唯一的不列)。 */
data class PageMatch(val card: PageCard, val controls: Map<String, UiElement>) {
    /**
     * 给模型的一行(DESIGN §5.2):「示例商城·搜索结果(search_results)」,只说明位置。
     * 不列控件编号和「可直接作答」一类的话:上一版列控件编号诱导模型抢答。卡片声明了框架([PageCard.frame])时,
     * 认得出的框架控件折成一段「框架: 首页/消息/我的」(只写字,不写编号)。
     */
    fun hint(): String = buildString {
        append(card.name).append('(').append(card.type).append(')')
        if (card.isForbidden) append(" | 付款/确认页,引擎不点")
    }

    /**
     * act 档的 page 行补一段:这一页是哪些页面流的一步,模型声明对应意图后引擎就能接着做(0.7.1.0 rules 评测:只靠工具描述,
     * B 组模型 0 次调 phone_intent,引擎一次没接手)。只列意图名和槽名,不列控件;禁区页、已声明过的意图不提。
     */
    fun hint(flows: List<RuleFlow>, declared: String?): String {
        val base = hint()
        if (card.isForbidden) return base
        val offer = flows.filter { f -> f.enabled && f.packageName == card.packageName && f.intent != declared &&
            f.steps.any { (it.on == card.id || it.on == card.type) && it.action != "stop" } }
            .distinctBy { it.intent }
        if (offer.isEmpty()) return base
        return base + " | engine can run this: " + offer.joinToString("; ") { f ->
            "phone_intent " + f.intent + (if (f.slots.isEmpty()) " {}" else f.slots.joinToString(",", " {", "}") { "\"$it\":…" })
        }
    }
}

/** 认页面(纯逻辑):对一份读屏。每份卡片最多看 [MAX_ELEMENTS] 个元素。 */
object PageCardMatcher {
    private const val MAX_ELEMENTS = 600

    fun match(cards: List<PageCard>, s: ScreenSnapshot, activity: String? = null): PageMatch? {
        val pkg = s.packageName ?: return null
        val candidates = cards.filter { it.packageName == pkg && it.activityMatches(activity) }
        if (candidates.isEmpty()) return null
        val nodes = flatten(s).take(MAX_ELEMENTS)
        val tree by lazy { SnapshotTree.of(s) }
        for (c in candidates) {
            if (c.matches.isNotEmpty() || c.anyMatches.isNotEmpty()) {
                matchV2(c, s, tree)?.let { return it }
                continue
            }
            if (c.all.isEmpty()) continue
            if (!c.all.all { m -> nodes.any(m::test) }) continue
            if (c.none.any { m -> nodes.any(m::test) }) continue
            val byRef = treeByRef(s)
            val els = s.elements.take(MAX_ELEMENTS).map { it to ElementNode(it, byRef[it.ref]) }
            val found = c.controls.mapNotNull { ctl ->
                // 旧格式卡片里也可能写选择器串控件(`sel` 是字符串),那样 ctl.match 是空的,要走选择器解析
                val hits = if (ctl.sel != null) elementsFor(ctl, s) else els.filter { (_, n) -> ctl.match.test(n) }.map { it.first }
                disambiguate(hits)?.let { ctl.name to it }
            }.toMap()
            return PageMatch(c, found)
        }
        return null
    }

    /** 流步骤的 `read`:满足选择器的可见元素文字(去重,最多 6 条、每条 60 字);没有返回空。 */
    fun readTexts(sel: Selector, s: ScreenSnapshot): List<String> {
        val tree = SnapshotTree.of(s)
        val byRef = s.elements.associateBy { it.ref }
        val q = Selector.query(tree, sel) as? Selector.Query.Matched ?: return emptyList()
        return q.targets.mapNotNull { t -> (t as? SnapshotTree.Node)?.let { n -> n.text?.takeIf { it.isNotBlank() } ?: n.desc?.takeIf { it.isNotBlank() } ?: refUp(n)?.let(byRef::get)?.name } }
            .map { it.trim().take(60) }.filter { it.isNotEmpty() }.distinct().take(6)
    }

    /** 列表类控件(`pick` 用):此刻满足这个控件的全部可见元素,按屏幕上下左右排序。 */
    fun elementsFor(ctl: CardControl, s: ScreenSnapshot): List<UiElement> {
        val hits = if (ctl.sel != null) {
            val tree = SnapshotTree.of(s)
            val byRef = s.elements.associateBy { it.ref }
            val q = Selector.query(tree, ctl.sel) as? Selector.Query.Matched
            q?.targets.orEmpty().mapNotNull { t -> (t as? SnapshotTree.Node)?.let { refUp(it) }?.let(byRef::get) }
        } else {
            val byRef = treeByRef(s)
            s.elements.take(MAX_ELEMENTS).filter { ctl.match.test(ElementNode(it, byRef[it.ref])) }
        }
        return hits.filter(::visible).distinctBy { it.ref }
            .sortedWith(compareBy({ it.bounds.getOrElse(1) { 0 } }, { it.bounds.getOrElse(0) { 0 } }))
    }

    private fun found(root: RuleNode, sel: Selector) = Selector.query(root, sel) is Selector.Query.Matched

    /** format 2 的卡片:选择器认页面,控件按选择器解析到元素(经树节点上的编号)。 */
    private fun matchV2(c: PageCard, s: ScreenSnapshot, tree: SnapshotTree): PageMatch? {
        if (!c.matches.all { found(tree, it) }) return null
        if (c.anyMatches.isNotEmpty() && c.anyMatches.none { found(tree, it) }) return null
        if (c.excludeMatches.any { found(tree, it) }) return null
        val byRef = s.elements.associateBy { it.ref }
        val els = s.elements.take(MAX_ELEMENTS).map { it to ElementNode(it, null) }
        val controls = c.controls.mapNotNull { ctl ->
            val hits = if (ctl.sel != null) {
                val q = Selector.query(tree, ctl.sel) as? Selector.Query.Matched
                q?.targets.orEmpty().mapNotNull { t -> (t as? SnapshotTree.Node)?.let { refUp(it) }?.let(byRef::get) }
                    .filter { e -> visible(e) }.distinctBy { it.ref }
            } else els.filter { (_, n) -> ctl.match.test(n) }.map { it.first }
            disambiguate(hits)?.let { ctl.name to it }
        }.toMap()
        return PageMatch(c, controls)
    }

    /** 树节点自己没有编号时取最近的有编号的祖先(gkd 里点不可点的字会落到可点的外框)。 */
    private fun refUp(n: SnapshotTree.Node): String? {
        var x: SnapshotTree.Node? = n
        var d = 0
        while (x != null && d++ < 4) { x.t.ref?.let { return it }; x = x.up }
        return null
    }

    private fun visible(e: UiElement) = e.bounds.size != 4 || (e.bounds[2] > e.bounds[0] && e.bounds[3] > e.bounds[1])

    /**
     * 候选元素唯一时直接用;不唯一时先筛可点的。仍不唯一时,只有这些候选在画面上是同一个按钮的多层外框嵌套
     * (两两外框互相包含,且最外框面积不超过最内框的 3 倍)才取最内层那个;并排的多个按钮不替模型乱挑。
     */
    internal fun disambiguate(hits: List<UiElement>): UiElement? {
        if (hits.isEmpty()) return null
        if (hits.size == 1) return hits[0]
        val pool = hits.filter { it.clickable }.ifEmpty { hits }
        if (pool.size == 1) return pool[0]
        if (pool.any { it.bounds.size != 4 || area(it.bounds) <= 0L }) return null
        for (i in pool.indices) {
            for (j in i + 1 until pool.size) {
                if (!contains(pool[i].bounds, pool[j].bounds) && !contains(pool[j].bounds, pool[i].bounds)) return null
            }
        }
        val inner = pool.minBy { area(it.bounds) }
        val outer = pool.maxBy { area(it.bounds) }
        return if (area(outer.bounds) <= area(inner.bounds) * 3L) inner else null
    }

    private fun contains(a: List<Int>, b: List<Int>): Boolean =
        a[0] <= b[0] && a[1] <= b[1] && a[2] >= b[2] && a[3] >= b[3]

    private fun area(b: List<Int>): Long =
        (b[2] - b[0]).coerceAtLeast(0).toLong() * (b[3] - b[1]).coerceAtLeast(0).toLong()

    /** 元素表 + 窗口树里所有节点(树里有元素表没有的不可点文字,认页面要用)。 */
    private fun flatten(s: ScreenSnapshot): List<RuleNode> {
        val out = ArrayList<RuleNode>(s.elements.size * 2)
        val byRef = treeByRef(s)
        s.elements.mapTo(out) { ElementNode(it, byRef[it.ref]) }
        fun walk(n: UiTreeNode) { out += TreeNode(n); n.children.forEach(::walk) }
        s.windows.filter { it.packageName == null || it.packageName == s.packageName }.forEach { w -> w.nodes.forEach(::walk) }
        return out
    }

    /** 窗口树里带元素编号的节点(元素表只留了合成的名字,资源名、文字、描述要从树里取)。 */
    private fun treeByRef(s: ScreenSnapshot): Map<String, UiTreeNode> {
        val out = HashMap<String, UiTreeNode>()
        fun walk(n: UiTreeNode) { n.ref?.let { out.putIfAbsent(it, n) }; n.children.forEach(::walk) }
        s.windows.forEach { w -> w.nodes.forEach(::walk) }
        return out
    }

    /**
     * 元素表里的一项(没有层级)。有对应的树节点时,文字、描述、资源名、类名取树上的原值(元素表的名字是合成的,
     * 有名字时资源名也被省掉了);自身没有文字和描述的可点容器(名字由子节点文字拼成)或树上没有的节点,退回元素表名字。
     */
    private class ElementNode(val e: UiElement, val t: UiTreeNode? = null) : RuleNode {
        private val fallback: String? get() = e.name.takeIf { it.isNotEmpty() && (t == null || (t.text == null && t.description == null)) }
        override val text get() = t?.text ?: fallback
        override val desc get() = t?.description ?: fallback
        override val vid get() = t?.resourceId ?: e.resourceId
        override val className get() = t?.role ?: e.role
        override val clickable get() = e.clickable
        override val bounds: IntArray? get() = e.bounds.takeIf { it.size == 4 }?.toIntArray()
        override fun parent(): RuleNode? = null
        override fun childCount() = 0
        override fun child(index: Int): RuleNode? = null
    }

    private class TreeNode(val n: UiTreeNode) : RuleNode {
        override val text get() = n.text
        override val desc get() = n.description
        override val vid get() = n.resourceId
        override val className get() = n.role
        override val clickable get() = n.clickable
        override val bounds: IntArray? get() = n.bounds.takeIf { it.size == 4 }?.toIntArray()
        override fun parent(): RuleNode? = null
        override fun childCount() = 0
        override fun child(index: Int): RuleNode? = null
    }
}

/** 解析规则文件里的 `apps[].pages` 和 `cards`(由 [PageRuleSet.parse] 调用)。 */
internal object PageCardParser {
    private val ID = Regex("^[a-z0-9][a-z0-9._-]{2,63}$")
    private val TYPE = Regex("^[a-z][a-z0-9_]{1,31}$")
    private val CONTROL = Regex("^[a-z][a-z0-9_]{1,31}$")

    fun mode(o: JsonObject): CardsMode = CardsMode.parse(((o["cards"] as? JsonObject)?.get("mode") as? JsonPrimitive)?.contentOrNull)

    fun card(pkg: String, raw: JsonElement, matcher: (JsonObject) -> NodeMatcher): Result<PageCard> = runCatching {
        val o = raw as? JsonObject ?: error("not an object")
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(ID::matches) ?: error("bad id")
        val type = (o["type"] as? JsonPrimitive)?.contentOrNull?.takeIf(TYPE::matches) ?: error("bad type")
        fun sels(k: String): List<Selector> = when (val v = o[k]) {
            null -> emptyList()
            is JsonPrimitive -> listOf(Selector.parse(v.content))
            is JsonArray -> v.map { Selector.parse((it as JsonPrimitive).content) }
            else -> error("bad $k")
        }
        val matches = sels("matches"); val anyMatches = sels("anyMatches"); val excludeMatches = sels("excludeMatches")
        val m = o["match"] as? JsonObject
        fun list(k: String) = (m?.get(k) as? JsonArray).orEmpty().map { (it as? JsonObject)?.let(matcher)?.takeUnless(NodeMatcher::isEmpty) ?: error("bad $k") }
        val all = list("all")
        require(all.isNotEmpty() || matches.isNotEmpty() || anyMatches.isNotEmpty()) { "match.all empty" }
        val controls = (o["controls"] as? JsonObject).orEmpty().map { (k, v) ->
            require(CONTROL.matches(k)) { "bad control $k" }
            val c = v as? JsonObject ?: error("bad control $k")
            val selText = (c["sel"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val sel2 = selText?.let(Selector::parse)
            val sel = if (sel2 != null) NodeMatcher() else (c["sel"] as? JsonObject)?.let(matcher)?.takeUnless(NodeMatcher::isEmpty) ?: error("bad control $k")
            CardControl(k, (c["label"] as? JsonPrimitive)?.contentOrNull?.take(12) ?: k, sel,
                Risk.parse((c["risk"] as? JsonPrimitive)?.contentOrNull), (c["to"] as? JsonPrimitive)?.contentOrNull,
                sel = sel2, input = (c["input"] as? JsonPrimitive)?.contentOrNull == "true",
                deny = (c["deny"] as? JsonPrimitive)?.contentOrNull == "true")
        }
        val activities = (o["activityIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
        PageCard(id, pkg, type, (o["name"] as? JsonPrimitive)?.contentOrNull?.take(24) ?: id, activities, all, list("none"), controls,
            verified = (o["verified"] as? JsonPrimitive)?.contentOrNull == "true",
            matches = matches, anyMatches = anyMatches, excludeMatches = excludeMatches,
            forbidden = (o["forbidden"] as? JsonPrimitive)?.contentOrNull == "true",
            content = (o["content"] as? JsonPrimitive)?.contentOrNull?.let(Selector::parse),
            frame = sels("frame"))
    }
}

/**
 * 宿主给任务的页面卡片来源:[set] 现用的规则文件(内置或服务端下发),[mode] 此刻生效的档位
 * (宿主按「副屏加速」总闸、服务端 `cards.mode`、评测参数合出来;总闸关时为 [CardsMode.Off]);
 * [onClaimRefused] 规则点击拒点领取/开通类按钮时的回调(宿主据此记一条 `safety_claim_refused` 运行事件)。
 */
class PageCardsPort(val set: () -> PageRuleSet, val mode: () -> CardsMode, val onClaimRefused: (String) -> Unit = {}) {
    companion object {
        /**
         * [set] 按 App 开关收窄([PageRuleSet.gated]):规则文件或开关变了才重算(每次读屏都会调 set,不能每次都拷一份)。
         */
        fun gatedSet(rules: () -> PageRuleSet, accel: () -> AccelSwitches): () -> PageRuleSet {
            var last: Triple<PageRuleSet, AccelSwitches, PageRuleSet>? = null
            return {
                val r = rules(); val a = accel()
                val l = last
                if (l != null && l.first === r && l.second == a) l.third
                else r.gated(a::on, a.exemptFlows).also { last = Triple(r, a, it) }
            }
        }

        /**
         * 同上,另按本机环境 [context] 看细分行([AccelSwitches.scoped],0.7.2.2 起):
         * - 包开不开:有命中的包级行按它,没有按原来的 `apps[包] ?: default`。
         * - 一条流留不留:有命中的流级行按它(盖过包开关和 `exemptFlows`);没有按原来的算法。
         *   流级行打开的流,它各步认的页面卡片照留(和 `exemptFlows` 的做法一样)。
         *   规则文件里 `enabled = false` 的流不会因为流级行变成开着:那一项只能改规则文件。
         * 没有细分行时和上面那个逐项相同。规则文件、开关、命中结果有一样变了才重算。
         */
        fun gatedSet(rules: () -> PageRuleSet, accel: () -> AccelSwitches, context: () -> RuleContext): () -> PageRuleSet {
            val plain = gatedSet(rules, accel)
            var last: Pair<List<Any?>, PageRuleSet>? = null
            return gated@{
                val a = accel()
                if (a.scoped.isEmpty()) return@gated plain()
                val r = rules(); val ctx = context()
                // 细分行提到的包此刻的开关,和每条流的流级结论:算出来一样就不用重拷规则
                val pkgs = a.scoped.mapTo(sortedSetOf()) { it.packageName }.associateWith { a.on(it, ctx) }
                val flowIds = a.scoped.mapNotNullTo(HashSet()) { it.flow }
                val flows = r.flows.filter { it.id in flowIds }.mapNotNull { f -> a.flowOverride(f.packageName, f.id, ctx)?.let { f.id to it } }.toMap()
                val key = listOf(r, a.default, a.apps, a.exemptFlows, pkgs, flows)
                val l = last
                if (l != null && l.first[0] === r && l.first.drop(1) == key.drop(1)) return@gated l.second
                val forcedOn = flows.filterValues { it }.keys
                val forcedOff = flows.filterValues { !it }.keys
                val g = r.gated({ pkg -> pkgs[pkg] ?: a.on(pkg) }, a.exemptFlows - forcedOff + forcedOn)
                (if (forcedOff.isEmpty() || g.flows.none { it.id in forcedOff }) g else g.copy(flows = g.flows.filter { it.id !in forcedOff }))
                    .also { last = key to it }
            }
        }
    }
}

/**
 * 服务端随 `GET /v1/huanger/page-rules` 下发的运行时开关(运营后台改,不发版):
 * - [defaultOn]:`defaults.pageRules`,0.7.1.2 以前的 App 用的总闸默认值;0.7.1.2 起客户端不再看它(见 FeatureFlags.pageRules)。
 * - [cardsMode]:`cards.mode`,页面卡片的全量档位;没下发或写错为 null(退回规则文件里的)。
 * - [accel]:`accel`,0.7.1.2 起的按 App 开关(运营后台「副屏加速」页);没下发或写错为 null(沿用上次收下的)。
 *
 * - [replay]:`replay`,0.7.1.2 起的路书回放总闸与按包放行表;没下发或写错为 null(沿用上次收下的,从没收到过用内置表)。
 * - [speed]:`speed`,0.7.2.2 起的提速开关表;没下发或写错为空表(每次 200 整张替换上次收下的)。
 * - [reportHits]:`report.hits`,0.7.2.2 起要不要上报规则命中;没下发、不是布尔都算 false。
 * - [reportTraces]:`report.traces`,0.7.2.2 起要不要上传屏图原料(去隐私的界面骨架);没下发、不是布尔都算 false。
 *
 * 和规则内容不同,这几项不看修订号:每次拉到都收下(运营只改开关、不改规则时修订号不变)。
 */
data class PageRuleControls(
    val defaultOn: Boolean?,
    val cardsMode: CardsMode?,
    val accel: AccelSwitches? = null,
    val replay: ai.xianhuang.agent.core.replay.ReplaySwitches? = null,
    val speed: SpeedRules = SpeedRules.EMPTY,
    val reportHits: Boolean = false,
    val reportTraces: Boolean = false,
    /** `loopRules`,0.7.2.12 起主循环规则档位覆盖与规则级统计上报开关(caps 含 rules1);没下发为 null。 */
    val loopRules: ai.xianhuang.agent.core.rules.LoopRuleControls? = null,
) {
    companion object {
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        fun parse(text: String): PageRuleControls? = runCatching {
            val o = json.parseToJsonElement(text) as? JsonObject ?: return null
            val on = ((o["defaults"] as? JsonObject)?.get("pageRules") as? JsonPrimitive)?.let { p -> if (p.isString) null else p.contentOrNull?.toBooleanStrictOrNull() }
            fun report(key: String) = ((o["report"] as? JsonObject)?.get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull() == true
            val mode = CardsMode.parseOrNull(((o["cards"] as? JsonObject)?.get("mode") as? JsonPrimitive)?.contentOrNull)
            PageRuleControls(on, mode, (o["accel"] as? JsonObject)?.let(AccelSwitches::from),
                (o["replay"] as? JsonObject)?.let(ai.xianhuang.agent.core.replay.ReplaySwitches::from),
                (o["speed"] as? JsonObject)?.let(SpeedRules::from) ?: SpeedRules.EMPTY,
                report("hits"), report("traces"),
                (o["loopRules"] as? JsonObject)?.let(ai.xianhuang.agent.core.rules.LoopRuleControls::from))
        }.getOrNull()
    }
}

/**
 * 副屏加速按 App 开关(`accel`):[apps] 里列出的包按它,没列出的按 [default]。
 * 关着的 App 不接管:页面卡片(禁区卡除外)、页面流、直达链接都不给;清障弹窗(L1)和禁区卡照常(见 [PageRuleSet.gated])。
 *
 * [exemptFlows](`accel.exemptFlows`,0.7.1.2 起):不受开关限制的页面流 id。只放评测验证过的读法流(搜店、驾车路线这类不下单的),
 * 下单类的流不能放进来。服务端下发了就整张覆盖(空数组 = 全部受开关限制);没下发用内置的 [EXEMPT_FLOWS_BUILTIN]。
 *
 * [scoped](`accel.scoped`,0.7.2.2 起):细分到「包 × 流 × 品牌 × 该包版本范围」的行,见 [ScopedRule];没下发为空,判定和以前一样。
 */
data class AccelSwitches(
    val default: Boolean,
    val apps: Map<String, Boolean>,
    val exemptFlows: Set<String> = EXEMPT_FLOWS_BUILTIN,
    val scoped: List<ScopedRule> = emptyList(),
) {
    fun on(packageName: String): Boolean = apps[packageName] ?: default

    /** 按本机环境:有命中的包级细分行按它,没有按 [on]。 */
    fun on(packageName: String, ctx: RuleContext): Boolean =
        if (scoped.isEmpty()) on(packageName) else ScopedRule.forPackage(scoped, packageName, ctx) ?: on(packageName)

    /** 这条流有没有命中的流级细分行:有就是它的开关,没有返回 null(按包开关和 [exemptFlows] 的老算法)。 */
    fun flowOverride(packageName: String, flowId: String, ctx: RuleContext): Boolean? =
        if (scoped.isEmpty()) null else ScopedRule.forFlow(scoped, packageName, flowId, ctx)

    /** 没有细分行时和 0.7.2.1 存的一样(不带 `scoped` 键)。 */
    fun toJson(): String = JsonObject(buildMap {
        put("default", JsonPrimitive(default))
        put("apps", JsonObject(apps.toSortedMap().mapValues { JsonPrimitive(it.value) }))
        put("exemptFlows", JsonArray(exemptFlows.sorted().map(::JsonPrimitive)))
        if (scoped.isNotEmpty()) put("scoped", JsonArray(scoped.map { it.toJson() }))
    }).toString()

    companion object {
        /** 从没收到过服务端开关:全开(功能默认开)。 */
        /**
         * 内置的不受加速开关限制的流:现在是空的。0.7.1.2 放过美团搜店(`mt.shop.search`)、高德驾车(`amap.drive.route`),
         * 规则 rev 26、27 把这两条流停用了(直达链接落报错页 / 限频页),内置名单跟着清掉;服务端下发了 `exemptFlows` 照旧整张覆盖。
         */
        val EXEMPT_FLOWS_BUILTIN: Set<String> = emptySet()

        /** 放在 [EXEMPT_FLOWS_BUILTIN] 之后:companion 按声明顺序初始化,先建它会拿到 null 的默认名单。 */
        val ALL_ON = AccelSwitches(true, emptyMap())

        /** `default` 必须是布尔;`apps` 里不是布尔的项丢掉。整体不对返回 null。 */
        fun from(o: JsonObject): AccelSwitches? {
            val def = (o["default"] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull() ?: return null
            val apps = (o["apps"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                (v as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull()?.let { k to it }
            }.toMap()
            val exempt = (o["exemptFlows"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }?.toSet()
                ?: EXEMPT_FLOWS_BUILTIN
            return AccelSwitches(def, apps, exempt, ScopedRule.listFrom(o["scoped"], withFlow = true))
        }

        fun parse(text: String?): AccelSwitches? = text?.let {
            runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) as? JsonObject }.getOrNull()?.let(::from)
        }
    }
}
