package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiTreeNode

/**
 * 回放认页(开关 SpeedFlags.pageScore,默认关):没有页面卡片可认的页,用整屏固定记号互相盖住的比例加稀有度打分,
 * 代替「3 段短文字命中 2 段」([Replayer] 的老办法)。分数不够、或和这条路线里别的页分不开,一律答「不知道」,不猜。
 *
 * 做法:录路线时每一步多记一份动作前那一屏的固定记号([Anchors.frame],[frame]):固定文字、用到的资源名、选中的标签。
 * 回放时两头都算:录下的记号这一屏盖住了多少,这一屏的记号录下的那份盖住了多少,取小的那个当分数
 * (只算前一头的话,记号少的页会被记号多的页整个盖住,认成同一页)。
 * 每段记号的分量 = 常见字(确定、返回、搜索这类哪页都有的)打两折,再除以它在这条路线里出现在几个不同的页上
 * (只在这一页出现的最能说明是这一页)。四个条件都满足才认:分数过 [THRESHOLD]、命中的分量够 [MIN_WEIGHT]、
 * 比这条路线里别的页的最高分高出 [MARGIN]、录下时选中的标签此刻也选中。回放里另外还要老办法的锚点也对得上([Replayer]),
 * 所以开着这个开关只会比关着认得更严,不会多认。门槛是按仓库里的真机界面样本调的(PageScoreOfflineTest,
 * 结果在 core/build/reports/page-score-offline.md)。
 *
 * 思路参考上游 Mika 的 openspec/changes/feat-screen-map/design.md(Apache-2.0):页面身份按稳定文字的集合算,拿不准时不给身份。
 * 这里只取「覆盖率 + 稀有度 + 不知道」这三点,数据结构和代码是自己的。
 */
object PageScore {
    enum class Verdict { Match, Unknown, Mismatch }

    /** [score] 这一步那一页的分数(0–1);[second] 这条路线里别的页的最高分。 */
    data class Result(val verdict: Verdict, val score: Double, val second: Double)

    /** 一屏最多记多少段固定文字、多少个资源名、多少个选中的标签;合起来是 [FRAME_MAX]。 */
    const val FRAME_TEXTS = 16
    const val FRAME_IDS = 16
    const val FRAME_SELECTED = 4
    const val FRAME_MAX = FRAME_TEXTS + FRAME_IDS + FRAME_SELECTED
    /** 分数门槛。 */
    const val THRESHOLD = 0.75
    /** 命中的记号合起来至少这么多分量(一段只在这页出现的不常见字是 1):只对上一两个到处都有的字不算。 */
    const val MIN_WEIGHT = 1.0
    /** 要比别的页的最高分高出这么多,否则算分不开。 */
    const val MARGIN = 0.15
    /** 低于这个分数直接算不是这一页(不是「不知道」)。 */
    const val FLOOR = 0.3
    /** 两步的固定记号重合到这个程度算同一页(同一页上先打字再点,两步不互相当对手)。 */
    private const val SAME_PAGE = 0.6
    private const val COMMON_FACTOR = 0.2
    private const val ID_MAX_LEN = 48
    /** 资源名记号的前缀。 */
    const val ID = "#"
    /** 选中的标签记号的前缀。 */
    const val SELECTED = "*"

    /** 哪页都可能有的字:分量打两折。 */
    val COMMON = setOf(
        "确定", "确认", "取消", "返回", "关闭", "完成", "搜索", "更多", "首页", "我的", "我", "消息", "设置", "分享", "保存", "编辑", "删除",
        "下一步", "上一步", "跳过", "知道了", "好的", "同意", "允许", "拒绝", "全部", "推荐", "发现", "筛选", "排序", "刷新", "清除", "清空",
        "收藏", "关注", "登录", "注册", "提交", "查看", "展开", "收起", "帮助", "客服", "扫一扫", "购物车", "订单", "附近", "热门",
        "OK", "Cancel", "Back", "Close", "Done", "Search", "More", "Home", "Next", "Skip",
    )

    /** 记号是不是文字(不是资源名、选中的标签)。 */
    fun isText(token: String): Boolean = !token.startsWith(ID) && !token.startsWith(SELECTED)

    /** 资源名的记号:`#` 加资源名的最后一段(`com.x:id/title` 记成 `#title`)。 */
    private fun idToken(resourceId: String?): String? =
        resourceId?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() && it.length <= ID_MAX_LEN }?.let { ID + it }

    /** 这一屏上选中的标签(界面树里标了「选中」的节点自己的字,没有就取它里面第一段字),`*` 开头;没有界面树时为空。 */
    private fun selected(s: ScreenSnapshot): List<String> {
        val out = LinkedHashSet<String>()
        fun label(n: UiTreeNode): String? = (n.text ?: n.description)?.trim()?.takeIf { it.isNotEmpty() } ?: n.children.firstNotNullOfOrNull(::label)
        fun walk(n: UiTreeNode, inside: Boolean) {
            // 选中的节点里面的子节点常跟着标「选中」:只记最外面那个
            if (n.selected && !inside) label(n)?.takeIf(RouteAnchors::stable)?.let { out += SELECTED + it }
            n.children.forEach { walk(it, inside || n.selected) }
        }
        s.windows.forEach { w -> w.nodes.forEach { walk(it, false) } }
        return out.take(FRAME_SELECTED)
    }

    /**
     * 这一屏的固定记号,最多 [FRAME_MAX] 段(录制时记下,回放时对当前屏也算一份)。三类:
     * 固定文字([RouteAnchors.texts]:列表、可滚动区里的内容和输入框里的字不算,短、不带数字),最多 [FRAME_TEXTS] 段。
     * 和锚点不同,要点的那个目标自己的名字也留着(回放时它也在屏上,去掉了两头就对不齐);带本次参数的字由 [RouteRecorder] 存路线时去掉;
     * 这一屏用到的资源名(`#` 开头,按屏上顺序去重,最多 [FRAME_IDS] 个)——资源名是界面结构不是内容,
     * 整页都在可滚动区里、固定文字只剩底栏的页(各标签页的底栏一样)靠它分开;
     * 选中的标签(`*` 开头,最多 [FRAME_SELECTED] 个)——同一个界面上切换的几个分页,字和资源名都一样,只有选中的不一样。
     */
    fun frame(s: ScreenSnapshot?): List<String> {
        if (s == null) return emptyList()
        val texts = RouteAnchors.texts(s).filter(::isText).take(FRAME_TEXTS)
        val ids = s.elements.mapNotNull { idToken(it.resourceId) }.distinct().take(FRAME_IDS)
        return texts + ids + selected(s)
    }

    /** 这一屏上有的全部记号(元素的名字、各元素的资源名、选中的标签),不截短。 */
    private fun shown(s: ScreenSnapshot, now: List<String>): Set<String> {
        val out = HashSet<String>(now)
        for (e in s.elements) { out += e.name.trim(); idToken(e.resourceId)?.let(out::add) }
        return out
    }

    private fun overlap(a: List<String>, b: List<String>): Double {
        val x = a.toSet(); val y = b.toSet()
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return x.intersect(y).size.toDouble() / x.union(y).size
    }

    private fun samePage(a: RouteStep, b: RouteStep): Boolean {
        if (a.before.packageName != b.before.packageName) return false
        if (a.page != null && b.page != null) return a.page == b.page
        return overlap(a.before.frame, b.before.frame) >= SAME_PAGE
    }

    /** 这条路线里各不相同的页(每页取第一步作代表)。 */
    private fun pages(steps: List<RouteStep>): List<RouteStep> {
        val reps = mutableListOf<RouteStep>()
        for (s in steps) if (s.before.frame.isNotEmpty() && reps.none { samePage(it, s) }) reps += s
        return reps
    }

    private fun weight(token: String, pagesWith: Int): Double = (if (token in COMMON) COMMON_FACTOR else 1.0) / maxOf(1, pagesWith)

    /** [tokens] 里被 [seen] 盖住的比例(按分量)和盖住的分量;[pagesWith] 给出一段记号在这条路线几个页上出现。 */
    internal fun coverage(tokens: List<String>, seen: Set<String>, pagesWith: (String) -> Int): Pair<Double, Double> {
        var total = 0.0
        var hit = 0.0
        for (t in tokens.distinct()) {
            val w = weight(t, pagesWith(t))
            total += w
            if (t in seen) hit += w
        }
        return (if (total <= 0.0) 0.0 else hit / total) to hit
    }

    private fun kind(token: String): Char = when { token.startsWith(ID) -> '#'; token.startsWith(SELECTED) -> '*'; else -> 't' }

    /** 录下的 [frame] 和这一屏([now] 它的记号、[shown] 屏上全部记号)两头互相盖住的比例,取小的;第二个值是命中的分量。 */
    private fun mutual(frame: List<String>, now: List<String>, shown: Set<String>, pagesWith: (String) -> Int): Pair<Double, Double> {
        val (recall, hit) = coverage(frame, shown, pagesWith)
        // 反过来只比录下那份里也有的那几类记号(老路线升级、读不到界面树时某一类整个没有,不能因此算对不上)
        val kinds = frame.map(::kind).toSet()
        val mine = now.filter { kind(it) in kinds }
        val back = if (mine.isEmpty()) recall else coverage(mine, frame.toSet(), pagesWith).first
        return minOf(recall, back) to hit
    }

    /**
     * [snap] 这一屏是不是 [steps] 第 [i] 步「动作前那一页」。这一步没记固定记号(老路线)时返回 null,调用方退回老办法。
     * [threshold]、[margin] 只给离线对比调门槛用,正常调用不传。
     */
    fun judge(steps: List<RouteStep>, i: Int, snap: ScreenSnapshot, threshold: Double = THRESHOLD, margin: Double = MARGIN): Result? {
        val step = steps.getOrNull(i) ?: return null
        val frame = step.before.frame
        if (frame.isEmpty()) return null
        step.before.packageName?.let { if (snap.packageName != it) return Result(Verdict.Mismatch, 0.0, 0.0) }
        val now = frame(snap)
        val shown = shown(snap, now)
        val reps = pages(steps)
        val count = HashMap<String, Int>()
        reps.forEach { r -> r.before.frame.distinct().forEach { t -> count[t] = (count[t] ?: 0) + 1 } }
        val (score, hit) = mutual(frame, now, shown) { count[it] ?: 1 }
        val second = reps.filter { !samePage(it, step) && (it.before.packageName == null || it.before.packageName == snap.packageName) }
            .maxOfOrNull { mutual(it.before.frame, now, shown) { t -> count[t] ?: 1 }.first } ?: 0.0
        // 录下时选中的标签,此刻要还选中着(同一个界面切到了另一个分页:字和资源名都对得上,但不是那一页)
        val tabs = frame.filter { it.startsWith(SELECTED) }
        val tabsOk = tabs.all { it in shown } || now.none { it.startsWith(SELECTED) }
        val verdict = when {
            score >= threshold && hit >= MIN_WEIGHT && score - second >= margin && tabsOk -> Verdict.Match
            score < FLOOR -> Verdict.Mismatch
            // 别的页明显更像:不是这一页
            second >= threshold && second - score >= margin -> Verdict.Mismatch
            else -> Verdict.Unknown
        }
        return Result(verdict, score, second)
    }
}
