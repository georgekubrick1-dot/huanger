package ai.xianhuang.agent.core.cap.phone.pagerule

/**
 * 页面规则引擎(纯逻辑,不认安卓):给它一棵界面树(只读)、当前包名和页面类名,它挑出该点的节点,点不点由调用方做。
 *
 * 节流:
 * - 两次扫描至少隔 [Limits.minScanIntervalMs](窗口内容一直在变时不会每个事件都扫);窗口变化的防抖由调用方按 [Limits.debounceMs] 做。
 * - 每次扫描最多看 [Limits.maxNodes] 个节点,超过 [Limits.scanBudgetMs] 就放弃这次(返回 [Outcome.GaveUp])。
 * - 每条规则:两次点击至少隔 actionCd;同一个页面里最多点 actionMaximum 次;进页面 matchTime 之后不再生效。
 *   换页面(包名或页面类名变了)时这些计数重来([onPage])。
 *
 * 线程:同一个引擎只在一个线程(或互斥)里用。
 */
class PageRuleEngine(
    private val rules: () -> PageRuleSet,
    private val enabled: (PageRule) -> Boolean = { it.enabled },
    private val clock: () -> Long,
    private val limits: Limits = Limits(),
) {
    data class Limits(
        val debounceMs: Long = 250,
        val minScanIntervalMs: Long = 200,
        /** 一次扫描最多看的节点(gkd 同为 4096,超限算没看完,不算没命中)。 */
        val maxNodes: Int = Selector.MAX_DESCENDANTS,
        val scanBudgetMs: Long = Selector.BUDGET_MS,
    )

    /** 选中的点击:[rule] 命中,要点的是 [target],它的字是 [label](已过 [PageRuleGuard])。 */
    data class Hit(val rule: PageRule, val target: RuleNode, val label: String)

    sealed interface Outcome {
        data class Click(val hit: Hit) : Outcome
        /** 这个包没有生效中的规则(或都过了次数、时间窗口)。 */
        data object NoRules : Outcome
        data object NoMatch : Outcome
        /** 离上次扫描太近,这次不扫。 */
        data object Throttled : Outcome
        /** 节点太多或超时,这次放弃。 */
        data class GaveUp(val nodes: Int, val reason: String) : Outcome
        /** 规则命中了,但目标过不了客户端硬约束。 */
        data class Refused(val rule: PageRule, val label: String, val reason: String) : Outcome
    }

    private var pagePackage: String? = null
    private var pageActivity: String? = null
    private var pageSince = 0L
    private var lastScan = Long.MIN_VALUE / 2
    private val clicks = HashMap<String, Int>()
    private val lastClick = HashMap<String, Long>()
    /** resetMatch=app 的规则:按包计次,换 App 才清。 */
    private val appClicks = HashMap<String, Int>()
    private var appSince = 0L
    /** actionDelay:第一次命中的时刻(规则 id → 时刻),等够了再命中一次才点。 */
    private val pendingSince = HashMap<String, Long>()

    /** 当前页面(包名 + 页面类名);变了就把各规则在这个页面上的计数清零。[activity] 读不到时传 null(不当成换页)。 */
    fun onPage(packageName: String?, activity: String?) {
        val now = clock()
        val newPackage = packageName != pagePackage
        val changed = newPackage || (activity != null && activity != pageActivity)
        if (!changed) return
        pagePackage = packageName
        if (activity != null || newPackage) pageActivity = activity
        pageSince = now
        clicks.clear()
        pendingSince.clear()
        if (newPackage) { appClicks.clear(); appSince = now }
    }

    /** 进这个 App / 这个页面之后过了多久(按规则的 resetMatch)。 */
    private fun since(r: PageRule, now: Long) = now - if (r.resetMatch == ResetMatch.App) appSince else pageSince

    private fun count(r: PageRule) = if (r.resetMatch == ResetMatch.App) appClicks[r.id] ?: 0 else clicks[r.id] ?: 0

    /** 此刻还在 forcedTime 里的规则(调用方据此每 300ms 主动查一次)。 */
    fun forced(): Boolean { val now = clock(); return active().any { it.forcedTimeMs > 0 && since(it, now) <= it.forcedTimeMs } }

    /** 当前页面上还可能生效的规则。 */
    fun active(): List<PageRule> {
        val pkg = pagePackage ?: return emptyList()
        val now = clock()
        // gkd evaluateRuleStatus 的次序:次数到顶 → 还在 matchDelay 内 → 超过 matchTime(冷却和 actionDelay 在 scan 里)
        return rules().forPackage(pkg).filter { r ->
            enabled(r) && r.activityMatches(pageActivity) &&
                count(r) < r.actionMaximum &&
                since(r, now) >= r.matchDelayMs &&
                (r.matchTimeMs == null || since(r, now) <= r.matchTimeMs)
        }
    }

    /** 扫一遍 [root](当前页面的界面树);返回该做什么。[screenWidth] 给图标关闭键判大小用。 */
    fun scan(root: RuleNode, screenWidth: Int): Outcome {
        val now = clock()
        if (now - lastScan < limits.minScanIntervalMs) return Outcome.Throttled
        lastScan = now
        val active = active().filter { r -> now - (lastClick[r.id] ?: Long.MIN_VALUE / 2) >= r.actionCdMs }
        if (active.isEmpty()) return Outcome.NoRules
        // format 2 的选择器规则:每条规则一次查询(能快查的走快查)
        var refused: Outcome.Refused? = null
        var incomplete: Outcome.GaveUp? = null
        for (r in active.filter { it.matches.isNotEmpty() || it.anyMatches.isNotEmpty() }) {
            when (val q = selectorHit(r, root)) {
                is SelHit.Hit -> when (val v = PageRuleGuard.check(q.target, r.unlabeledClose, screenWidth)) {
                    is PageRuleGuard.Verdict.Allow -> {
                        if (r.actionDelayMs > 0) {
                            val first = pendingSince.getOrPut(r.id) { now }
                            if (now - first < r.actionDelayMs) continue
                        }
                        pendingSince.remove(r.id)
                        return Outcome.Click(Hit(r, q.target, v.label))
                    }
                    is PageRuleGuard.Verdict.Deny -> if (refused == null) refused = Outcome.Refused(r, v.label, v.reason)
                }
                is SelHit.Incomplete -> if (incomplete == null) incomplete = Outcome.GaveUp(q.seen, q.reason)
                SelHit.None -> pendingSince.remove(r.id)
            }
        }
        val legacy = active.filter { it.matches.isEmpty() && it.anyMatches.isEmpty() }
        if (legacy.isEmpty()) return refused ?: incomplete ?: Outcome.NoMatch
        val deadline = now + limits.scanBudgetMs
        val queue = ArrayDeque<RuleNode>().apply { add(root) }
        var seen = 0
        while (queue.isNotEmpty()) {
            if (seen >= limits.maxNodes) return Outcome.GaveUp(seen, "max_nodes")
            if (clock() > deadline) return Outcome.GaveUp(seen, "timeout")
            val n = queue.removeFirst()
            seen++
            for (r in legacy) {
                if (!r.match.test(n) || !constraints(r, n)) continue
                val target = target(r, n) ?: continue
                when (val v = PageRuleGuard.check(target, r.unlabeledClose, screenWidth)) {
                    is PageRuleGuard.Verdict.Allow -> return Outcome.Click(Hit(r, target, v.label))
                    is PageRuleGuard.Verdict.Deny -> if (refused == null) refused = Outcome.Refused(r, v.label, v.reason)
                }
            }
            for (i in 0 until n.childCount()) n.child(i)?.let(queue::addLast)
        }
        return refused ?: incomplete ?: Outcome.NoMatch
    }

    private sealed interface SelHit {
        data class Hit(val target: RuleNode) : SelHit
        data object None : SelHit
        data class Incomplete(val reason: String, val seen: Int) : SelHit
    }

    private fun limits() = Selector.Limits(limits.maxNodes, Selector.MAX_CHILDREN, limits.scanBudgetMs)

    private fun q(root: RuleNode, sel: Selector, r: PageRule) =
        Selector.query(root, sel, clock, limits(), fast = if (r.fastQuery) root as? FastQuery else null, firstOnly = true)

    /** gkd 语义:matches 全部满足、anyMatches 任一满足、excludeMatches 都不满足;要点的是第一条命中的 @ 节点。 */
    private fun selectorHit(r: PageRule, root: RuleNode): SelHit {
        var target: RuleNode? = null
        for (sel in r.matches) when (val x = q(root, sel, r)) {
            is Selector.Query.Matched -> if (target == null) target = x.targets.first()
            Selector.Query.NoMatch -> return SelHit.None
            is Selector.Query.Incomplete -> return SelHit.Incomplete(x.reason, x.seen)
        }
        if (r.anyMatches.isNotEmpty()) {
            var any: RuleNode? = null
            for (sel in r.anyMatches) when (val x = q(root, sel, r)) {
                is Selector.Query.Matched -> { any = x.targets.first(); break }
                Selector.Query.NoMatch -> Unit
                is Selector.Query.Incomplete -> return SelHit.Incomplete(x.reason, x.seen)
            }
            if (any == null) return SelHit.None
            if (target == null) target = any
        }
        for (sel in r.excludeMatches) when (val x = q(root, sel, r)) {
            is Selector.Query.Matched -> return SelHit.None
            Selector.Query.NoMatch -> Unit
            // 防误触条件没看完:按命中算,不点
            is Selector.Query.Incomplete -> return SelHit.Incomplete(x.reason, x.seen)
        }
        return target?.let { SelHit.Hit(it) } ?: SelHit.None
    }

    /** 点过了(调用方点成功之后报):记次数和冷却。 */
    fun clicked(rule: PageRule) {
        clicks[rule.id] = (clicks[rule.id] ?: 0) + 1
        appClicks[rule.id] = (appClicks[rule.id] ?: 0) + 1
        lastClick[rule.id] = clock()
        // resetMatch=match:点过一次后重新从进页面算(下一次又要等 matchDelay)
        if (rule.resetMatch == ResetMatch.Match) pageSince = clock()
    }

    private fun constraints(r: PageRule, n: RuleNode): Boolean {
        r.parent?.let { p -> if (ancestors(n, p.depth).none(p.match::test)) return false }
        for (near in r.near) {
            // 「附近」是往上最多 depth 层:树没那么深时取到最上面那层为止
            val scope = ancestors(n, near.depth).lastOrNull() ?: n
            if (!findBelow(scope, near.match, exclude = n)) return false
        }
        return true
    }

    private fun target(r: PageRule, n: RuleNode): RuleNode? = when (val c = r.click) {
        ClickTarget.Self -> n
        is ClickTarget.Ancestor -> ancestorAt(n, c.depth)
        is ClickTarget.Near -> ancestorAt(n, c.depth)?.let { scope -> firstBelow(scope, c.match, exclude = n) }
    }

    private fun ancestors(n: RuleNode, depth: Int): Sequence<RuleNode> =
        generateSequence(n.parent()) { it.parent() }.take(depth)

    private fun ancestorAt(n: RuleNode, depth: Int): RuleNode? =
        if (depth == 0) n else ancestors(n, depth).drop(depth - 1).firstOrNull()

    private fun findBelow(scope: RuleNode, m: NodeMatcher, exclude: RuleNode) = firstBelow(scope, m, exclude) != null

    /** [scope] 及其下面(不含 [exclude])第一个满足 [m] 的节点,最多看 [NEAR_BUDGET] 个。 */
    private fun firstBelow(scope: RuleNode, m: NodeMatcher, exclude: RuleNode): RuleNode? {
        val q = ArrayDeque<RuleNode>().apply { add(scope) }
        var seen = 0
        while (q.isNotEmpty() && seen++ < NEAR_BUDGET) {
            val x = q.removeFirst()
            if (!same(x, exclude) && m.test(x)) return x
            for (i in 0 until x.childCount()) x.child(i)?.let(q::addLast)
        }
        return null
    }

    /** 同一个界面节点(安卓每次取子节点都是新对象,按位置和属性认)。 */
    private fun same(a: RuleNode, b: RuleNode): Boolean = a === b || (
        a.bounds != null && a.bounds.contentEquals(b.bounds) && a.text == b.text && a.desc == b.desc &&
            a.vid == b.vid && a.className == b.className)

    companion object {
        private const val NEAR_BUDGET = 80
    }
}
