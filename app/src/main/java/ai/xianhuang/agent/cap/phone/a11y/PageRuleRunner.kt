package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.cap.phone.pagerule.PageRule
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleEngine
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleGuard
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleHitLog
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleNode
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 副屏加速:在晃儿的副屏上按页面规则关掉挡路的弹窗。一块副屏一个。
 *
 * - 只看 [displayId] 给出的那块屏(晃儿的副屏;接管期间是接管屏)的无障碍事件和窗口;屏号是主屏(前台模式)时什么都不做。
 * - 窗口变化防抖 [PageRuleEngine.Limits.debounceMs] 后扫一次;任务读屏、截图前也先扫一次([beforeObserve])。
 * - 要点的节点先过 [PageRuleGuard](写死的禁点名单),过了才点;每次点了记一行本地日志(规则 id、包名、按钮字、时间)。
 * - [enabled] 为 false(总开关关了)、[paused] 为 true(用户接管中)时不扫不点。
 */
class PageRuleRunner(
    private val a11y: ScreenAccessibility,
    private val displayId: () -> Int,
    private val rules: () -> PageRuleSet,
    private val enabled: () -> Boolean,
    private val ruleOn: (PageRule) -> Boolean,
    private val log: PageRuleHitLog?,
    private val paused: () -> Boolean = { false },
    private val screenWidth: Int,
    limits: PageRuleEngine.Limits = APP_LIMITS,
    private val onClaimRefused: (String) -> Unit = {},
    /** 点掉了一个挡路弹窗(规则 id、按钮字);宿主记成 `page_rule_clear` 运行事件,供清障统计。 */
    private val onClear: (ruleId: String, label: String) -> Unit = { _, _ -> },
) {
    private val engine = PageRuleEngine(rules, { it.enabled && ruleOn(it) }, SystemClock::uptimeMillis, limits)
    private val debounce = limits.debounceMs
    private val lock = Mutex()
    @Volatile private var activity: String? = null
    @Volatile private var activityPackage: String? = null
    private var lastPageKey: String? = null
    private val refusedReported = HashSet<String>()

    /** 跟着这块屏的无障碍事件跑,直到 [scope] 结束。 */
    fun start(scope: CoroutineScope): Job = scope.launch {
        a11y.eventsOn(displayId).filter { it.eventType in WATCHED }.collectLatest { e ->
            if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val cls = e.className?.toString()
                val pkg = e.packageName?.toString()
                // 只认真正的页面类名(Activity),不认弹窗、控件的类名
                if (pkg != null && cls != null && looksLikeActivity(cls)) { activity = cls; activityPackage = pkg }
            }
            delay(debounce)
            if (runOnce("event") || engine.forced()) followUp()
        }
    }

    /**
     * 动作之后(或 forcedTime 生效时)不等事件:每 [FOLLOW_MS] 主动补查一次,最多 [FOLLOW_WINDOW_MS](gkd 的动作后补查节拍;
     * Flutter、WebView 页常不发内容变化事件)。点到就从头再计时。
     */
    private suspend fun followUp() {
        var until = SystemClock.uptimeMillis() + FOLLOW_WINDOW_MS
        while (SystemClock.uptimeMillis() < until || engine.forced()) {
            delay(FOLLOW_MS)
            if (runOnce("follow")) until = SystemClock.uptimeMillis() + FOLLOW_WINDOW_MS
        }
    }

    /** 任务读屏、截图之前:先清一次弹窗。最多点 [MAX_ROUNDS] 下(关掉一层可能露出下一层)。 */
    suspend fun beforeObserve() {
        repeat(MAX_ROUNDS) {
            if (!runOnce("observe")) return
            delay(SETTLE_MS)
        }
    }

    /** 扫一次,点了返回 true。 */
    suspend fun runOnce(why: String): Boolean {
        if (!enabled() || paused()) return false
        val display = displayId()
        if (display < 0 || display == Display.DEFAULT_DISPLAY) return false
        return lock.withLock { scanAndClick(display, why) }
    }

    private suspend fun scanAndClick(display: Int, why: String): Boolean {
        val windows = runCatching { a11y.windowsOn(display) }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.sortedByDescending { it.layer }
        val roots = windows.mapNotNull { runCatching { it.root }.getOrNull() }
        val pkg = roots.firstNotNullOfOrNull { it.packageName?.toString() } ?: return false
        val mine = roots.filter { it.packageName?.toString() == pkg }
        val curAct = activity.takeIf { activityPackage == pkg }
        val pageKey = "$pkg|${curAct.orEmpty()}"
        if (lastPageKey != pageKey) { lastPageKey = pageKey; refusedReported.clear() }
        engine.onPage(pkg, curAct)
        if (engine.active().isEmpty()) return false
        val top = WindowsNode(mine.map(::AndroidRuleNode))
        val out = try { engine.scan(top, screenWidth) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.w(TAG, "scan failed: ${e.javaClass.simpleName}"); return false
        }
        when (out) {
            is PageRuleEngine.Outcome.Click -> {
                val target = (out.hit.target as? AndroidRuleNode)?.node ?: return false
                val ok = click(display, target)
                Log.i(TAG, "rule=${out.hit.rule.id} pkg=$pkg clicked=$ok why=$why")
                if (!ok) return false
                engine.clicked(out.hit.rule)
                runCatching { log?.append(PageRuleHitLog.Hit(out.hit.rule.id, pkg, out.hit.label, System.currentTimeMillis())) }
                runCatching { onClear(out.hit.rule.id, out.hit.label) }
                return true
            }
            is PageRuleEngine.Outcome.Refused -> {
                Log.i(TAG, "rule=${out.rule.id} refused reason=${out.reason}")
                if (PageRuleGuard.isClaimRefusal(out.reason, out.label) && refusedReported.add(out.rule.id))
                    runCatching { onClaimRefused(out.label.ifEmpty { out.rule.id }) }
            }
            is PageRuleEngine.Outcome.GaveUp -> Log.i(TAG, "gave up nodes=${out.nodes} reason=${out.reason}")
            else -> Unit
        }
        return false
    }

    /** 点目标:自己可点就按无障碍点击;不然在目标中心点一下(落在这块屏上)。 */
    private suspend fun click(display: Int, node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && checkedDispatch { node.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) return true
        val r = Rect().also(node::getBoundsInScreen)
        if (r.isEmpty) return false
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        return a11y.gesture(display, path, TAP_MS)
    }

    private fun looksLikeActivity(cls: String) = !cls.startsWith("android.widget.") && !cls.startsWith("android.app.Dialog") &&
        (cls.endsWith("Activity") || cls.contains(".activity.", ignoreCase = true) || cls.contains("Activity"))

    /** 包住无障碍节点给引擎看。 */
    class AndroidRuleNode(val node: AccessibilityNodeInfo) : RuleNode {
        override val text: String? get() = node.text?.toString()
        override val desc: String? get() = node.contentDescription?.toString()
        override val vid: String? get() = node.viewIdResourceName
        override val className: String? get() = node.className?.toString()
        override val clickable: Boolean get() = node.isClickable
        override val bounds: IntArray? get() = Rect().also(node::getBoundsInScreen).let { intArrayOf(it.left, it.top, it.right, it.bottom) }
        override val focusable: Boolean get() = node.isFocusable
        override val editable: Boolean get() = node.isEditable
        override val checked: Boolean get() = node.isChecked
        override val selected: Boolean get() = node.isSelected
        override val visibleToUser: Boolean get() = node.isVisibleToUser
        override fun parent(): RuleNode? = node.parent?.let(::AndroidRuleNode)
        override fun childCount(): Int = node.childCount
        override fun child(index: Int): RuleNode? = runCatching { node.childFast(index) }.getOrNull()?.let(::AndroidRuleNode)
    }

    /** 同一个包的几个窗口(主窗口、弹窗窗口)拼成一棵树给引擎扫,最上层的窗口在前。窗口根之间互不算父子。 */
    private class WindowsNode(private val roots: List<RuleNode>) : RuleNode, ai.xianhuang.agent.core.cap.phone.pagerule.FastQuery {
        /** gkd fastQuery:按资源名或文字让系统直接找候选(不遍历整棵树),再由选择器完整校验。 */
        override fun fastFind(key: ai.xianhuang.agent.core.cap.phone.pagerule.Selector.FastKey): List<RuleNode> = roots.flatMap { r ->
            val n = (r as? AndroidRuleNode)?.node ?: return@flatMap emptyList()
            val found = when (key.kind) {
                ai.xianhuang.agent.core.cap.phone.pagerule.Selector.FastKey.Kind.Text -> n.findAccessibilityNodeInfosByText(key.value)
                else -> {
                    val id = if (key.kind == ai.xianhuang.agent.core.cap.phone.pagerule.Selector.FastKey.Kind.Vid && ':' !in key.value)
                        "${n.packageName}:id/${key.value}" else key.value
                    n.findAccessibilityNodeInfosByViewId(id)
                }
            }
            runCatching { found }.getOrDefault(emptyList()).orEmpty().map(::AndroidRuleNode)
        }
        override val text: String? = null; override val desc: String? = null; override val vid: String? = null
        override val className: String? = null; override val clickable = false; override val bounds: IntArray? = null
        override fun parent(): RuleNode? = null
        override fun childCount() = roots.size
        override fun child(index: Int) = roots.getOrNull(index)
    }

    companion object {
        private const val TAG = "HuangerPageRules"
        private val WATCHED = setOf(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED)
        /** 节点是跨进程读的(每个零点几毫秒):比纯逻辑放宽时间,收紧个数。 */
        val APP_LIMITS = PageRuleEngine.Limits(debounceMs = 250, minScanIntervalMs = 200, maxNodes = 1500, scanBudgetMs = 250)
        private const val MAX_ROUNDS = 3
        private const val FOLLOW_MS = 300L
        private const val FOLLOW_WINDOW_MS = 3_000L
        private const val SETTLE_MS = 350L
        private const val TAP_MS = 60L
    }
}
