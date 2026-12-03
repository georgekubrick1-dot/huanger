package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ui.biz.BizTab
import ai.xianhuang.agent.ui.biz.BizTabBar
import ai.xianhuang.agent.ui.biz.TabBarLine
import ai.xianhuang.agent.ui.biz.XhColors
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import android.content.Context
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * 对话页上的底部 5 个 Tab(0.6.5):默认藏着。唤起和收回(0.6.13 起):
 * - 输入框区域(输入框顶上方 10dp 到屏幕底,含输入框):上滑跟手拉出、下滑收回([zoneDragStart]/[zoneDragBy]/[zoneDragEnd]);
 *   首页推荐态(0.6.15)整页都是这个手势区(问候区、插画这些空白处也能上滑拉出),只有卡片列表除外;
 * - 对话流([connection]):到底再上拉,消息区拉出弹性空间、Tab 跟着滑出,松手消息弹回、Tab 留着;
 *   到顶再往下拉(越界)收回。中间段的普通滚动不动 Tab。首页(推荐态、空态)内容不满一屏,整页上滑都能拉出;
 * - 首页推荐卡片列表(另一份 [connection],0.6.15):先滚列表,滑到底再上拉拉出,滑到顶再下拉(或甩到顶)收回。
 * 0.6.14.1 起:拉起之后只要下一个操作不是点底栏本身就收回——看消息的滑动(任一方向)、开左右侧栏(边缘滑动和按钮)、
 * 点卡片/按钮/链接、点输入框或发送、长按消息,都在手指按下时收回([onPagePress],拉起动画和跟手拖动中不算,见 [dismissable])。
 * 点「晃儿」Tab 放吸收动效收回,点别的 Tab 进对应页面(那边的底栏一样)。
 * 上面每个手势入口(输入框区域/首页整页手势区、对话流和推荐卡片列表的两份嵌套滚动)共用同一套收尾,见下「不许停在半截」。
 *
 * 0.6.14.2「不许停在半截」:手指没在页面上、也没有动画在放时,[reveal] 只能是 0 或 1。
 * - 每段动画都记着自己的终点([animTarget]),被外面取消(页面离开、协程作用域没了)时直接落到终点;
 *   被这里自己接手(新动画、跟手拖)时由接手的一方负责,不落([cancelAnim] 换代号)。
 * - 页面上每根手指的按下/抬起由页面根报进来([fingerDown]/[fingerUp]);最后一根抬起时把嵌套滚动没走到 onPreFling 的拖动收尾。
 * - 兜底 [settle]:静止却是半截,按 0.4 吸附到 0 或 1,打一条日志。对话页在 [reveal] 停住一小会儿后调它,进后台、页面离开时调 [finishNow]。
 * - 上滑提示不再让 Tab 冒头(那就是半截),改成输入框上方的把手亮起、往上轻轻弹两下([hintGlow]/[hintNudge])。
 *
 * 收起动效(0.6.14.2 起):在对话页点「晃儿」、或从业务页点「晃儿」回来时,「被晃儿吸收」从底栏顶上那条线开始——
 * 0.6.16 起:光从凹槽最低点、晃儿身后出发,沿那条线(和底栏同一条路径、同样粗细,见 `TabBarLine`)往两边跑到屏幕边缘,
 * 画在底板那一层、晃儿下面,不盖住晃儿;底栏随后滑下去,输入框外沿从底边中点往两边点亮一圈([ChatTabsOverlay])。
 *
 * 状态放在页面外面(HuangerRoot 里 remember),从业务页回来时还在,能接着放收起动画。
 */
@Stable
class ChatTabs {
    /** 0 藏着,1 完全出来。 */
    var reveal by mutableFloatStateOf(0f)
        private set
    /** 消息区被拉出的弹性距离(px,向上为正)。 */
    var stretch by mutableFloatStateOf(0f)
        private set
    /** 收起动效里光从晃儿身后沿底栏那条线往两边跑的进度 0..1;0 时照常画。 */
    var dissolve by mutableFloatStateOf(0f)
        private set
    /** 输入框外沿从底边中点往两边亮一圈的进度 0..1;0 时不画。 */
    var scatter by mutableFloatStateOf(0f)
        private set
    /** 上滑提示:输入框上方把手的亮度 0..1。 */
    var hintGlow by mutableFloatStateOf(0f)
        private set
    /** 上滑提示:把手往上弹的进度 0..1(最多 [HINT_NUDGE_DP])。 */
    var hintNudge by mutableFloatStateOf(0f)
        private set
    /** 正在放上滑提示。 */
    var hinting by mutableStateOf(false)
        private set
    /** 下一次对话页出现时要放收起动画(从别的 Tab 点「晃儿」回来)。 */
    var pendingCollapse by mutableStateOf(false)
        private set
    /** 页面上按着的手指数(页面根报进来);兜底只在 0 时动手。 */
    var fingerCount by mutableIntStateOf(0)
        private set

    /** Tab 整体高度(含系统导航栏),由底栏量出来;没量到时用 [fallbackHeight]。 */
    var barHeight by mutableFloatStateOf(0f)
    var fallbackHeight = 1f

    /** 完全出来的 Tab 被收回时调一次(提示不算);对话页拿它弹「以后可以上滑打开」。 */
    var onHidden: (() -> Unit)? = null
    /** 兜底吸附时打的那一条日志;测试里换掉。 */
    var log: (String) -> Unit = { msg -> runCatching { android.util.Log.w(TAG, msg) } }

    private var job: Job? = null
    private var hiding = false
    /** 正在放的拉起动画;放完之前不算「拉起之后的下一个操作」。 */
    private var showJob: Job? = null
    /** 正在放的「被晃儿吸收」;第一帧之前 [dissolve] 还是 0,单看 [collapsing] 会漏掉。 */
    private var absorbJob: Job? = null
    private var hintJob: Job? = null
    private var stretchJob: Job? = null
    /** 当前 [reveal] 动画的终点;外面取消时落到这里。 */
    private var animTarget = 0f
    /** 动画代号:这里自己接手时换代号,旧动画的完成回调就不再落终点。 */
    private var animToken = 0
    private var dragStartReveal: Float? = null
    private var hintToken = 0
    private val fingers = HashSet<Long>()

    val visible: Boolean get() = reveal > 0f
    /** 正在放收起动画:这时不响应点对话区、翻历史这些收回。 */
    val collapsing: Boolean get() = dissolve > 0f || scatter > 0f
    /**
     * 0.6.14.1:此刻可以被「下一个不是点底栏的操作」收回([TabsDismiss]):露着、不在放收起动效、
     * 不在输入框区域跟手拖、拉起动画已经放完(拉起那一下的手势和动画不算下一个操作)。
     */
    val dismissable: Boolean get() = visible && !collapsing && zoneStart == null && showJob?.isActive != true && absorbJob?.isActive != true
    /** 输入框区域正在跟手拉(已过阈值、还没松手)。 */
    val zoneDragging: Boolean get() = zoneStart != null
    /** 有 [reveal] 动画在放(含收起动效)。 */
    val animating: Boolean get() = job?.isActive == true || absorbJob?.isActive == true
    /** 底栏此刻露出来的高度(px),从页面底边往上算;按下点落在这一段里就是点底栏本身。 */
    val shownHeight: Float get() = h * reveal
    private val h: Float get() = if (barHeight > 0f) barHeight else fallbackHeight

    /** 这里自己接手:停掉正在放的 [reveal] 动画,不让它落终点(接手的一方马上会定 [reveal])。 */
    private fun cancelAnim() {
        animToken++
        job?.cancel()
        absorbJob?.cancel()
        hiding = false
    }

    /** 放一段 [reveal] 动画;被外面取消时([animToken] 没换)直接落到 [to]。 */
    private fun animateReveal(scope: CoroutineScope, to: Float, durationMs: Int, delayMs: Long = 0L, onEnd: () -> Unit = {}): Job {
        val my = ++animToken
        animTarget = to
        val j = scope.launch {
            if (delayMs > 0) delay(delayMs)
            animate(reveal, to, animationSpec = tween(durationMs, easing = FastOutSlowInEasing)) { v, _ -> reveal = v }
        }
        j.invokeOnCompletion { if (animToken == my) { reveal = to; onEnd() } }
        return j
    }

    /** 从业务页点「晃儿」:Tab 停在完全出来的样子,回到对话页后收起。 */
    fun prepareCollapse() {
        stopHint()
        cancelAnim()
        reveal = 1f; dissolve = 0f; scatter = 0f
        pendingCollapse = true
    }

    /**
     * 收回。[fancy] 为 true 时放「被晃儿吸收」的整套动效(点「晃儿」时),否则直接滑下去(点对话区、翻历史、返回键)。
     */
    fun hide(scope: CoroutineScope, reduceMotion: Boolean = false, fancy: Boolean = false) {
        stopHint()
        if (reveal == 0f && !animating) return
        // 已经在收回:不重新起动画(滑动时每一帧都会来一次)
        if (hiding && job?.isActive == true) return
        if (fancy && collapsing) return
        val wasShown = reveal >= 0.99f
        cancelAnim()
        dissolve = 0f; scatter = 0f
        if (wasShown) onHidden?.invoke()
        if (reduceMotion) { reveal = 0f; return }
        if (fancy && reveal >= 0.5f) { reveal = 1f; absorb(scope); return }
        slideDown(scope)
    }

    private fun slideDown(scope: CoroutineScope) {
        hiding = true
        job = animateReveal(scope, 0f, 220).also { j -> j.invokeOnCompletion { if (job === j) hiding = false } }
    }

    fun show(scope: CoroutineScope, reduceMotion: Boolean = false) {
        stopHint()
        cancelAnim()
        dissolve = 0f; scatter = 0f
        if (reduceMotion) { reveal = 1f; return }
        job = animateReveal(scope, 1f, 200)
        showJob = job
    }

    /** 拉起之后的下一个操作不是点底栏:能收回([dismissable])就直接滑下去;拉起动画、收起动效进行中不打断。 */
    fun dismiss(scope: CoroutineScope, reduceMotion: Boolean = false) {
        if (dismissable) hide(scope, reduceMotion)
    }

    /** 页面坐标里 [y] 落在露出来的底栏上(页面高 [pageHeight],底栏贴着页面底边)。 */
    fun hitsBar(y: Float, pageHeight: Float): Boolean = reveal > 0f && y >= pageHeight - shownHeight

    /** 从业务页回来的收起:和点「晃儿」同一套「被晃儿吸收」。 */
    fun collapse(scope: CoroutineScope, reduceMotion: Boolean) {
        pendingCollapse = false
        stopHint()
        cancelAnim()
        onHidden?.invoke()
        if (reduceMotion) { reveal = 0f; dissolve = 0f; scatter = 0f; return }
        reveal = 1f
        absorb(scope)
    }

    /**
     * 光从晃儿身后沿线往两边跑([dissolve],[ABSORB_LINE_MS]) → 底栏滑下去 → 输入框外沿从中间往两边亮一圈([scatter]);叠着放,一共约 1.2 秒。
     * 被外面取消时直接收完:[reveal] 落 0,线和光圈都不画。
     */
    private fun absorb(scope: CoroutineScope) {
        val my = ++animToken
        animTarget = 0f
        val j = scope.launch {
            try {
                coroutineScope {
                    launch { animate(0.001f, 1f, animationSpec = tween(ABSORB_LINE_MS, easing = LinearEasing)) { v, _ -> dissolve = v } }
                    launch {
                        delay(ABSORB_LINE_MS * ABSORB_SLIDE_AT / 100L)
                        animate(reveal, 0f, animationSpec = tween(320, easing = FastOutSlowInEasing)) { v, _ -> reveal = v }
                    }
                    launch {
                        delay(ABSORB_LINE_MS * ABSORB_RISE_AT / 100L)
                        animate(0.001f, 1f, animationSpec = tween(760, easing = LinearEasing)) { v, _ -> scatter = v }
                    }
                }
            } finally {
                dissolve = 0f
                scatter = 0f
            }
        }
        j.invokeOnCompletion { if (animToken == my) { reveal = 0f; dissolve = 0f; scatter = 0f } }
        absorbJob = j
        job = j
    }

    /**
     * 上滑提示:输入框上方的把手亮起、往上轻轻弹两下再暗下去;底栏一点都不露出来([reveal] 不动)。
     * 用户中途一碰、一拉就让给用户。[reduceMotion] 时不弹,只亮一会儿。
     */
    fun playHint(scope: CoroutineScope, reduceMotion: Boolean): Job? {
        if (reveal > 0f || collapsing || animating || hintJob?.isActive == true) return null
        val my = ++hintToken
        hinting = true
        return scope.launch {
            try {
                if (reduceMotion) {
                    hintGlow = 1f
                    delay(2200)
                } else repeat(2) { round ->
                    coroutineScope {
                        launch { animate(hintGlow, 1f, animationSpec = tween(240)) { v, _ -> hintGlow = v } }
                        animate(0f, 1f, animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessLow)) { v, _ -> hintNudge = v }
                    }
                    delay(if (round == 0) 360 else 620)
                    animate(hintNudge, 0f, animationSpec = tween(260, easing = FastOutSlowInEasing)) { v, _ -> hintNudge = v }
                    if (round == 0) delay(220)
                }
                if (!reduceMotion) animate(hintGlow, 0f, animationSpec = tween(420)) { v, _ -> hintGlow = v }
            } finally {
                if (hintToken == my) { hinting = false; hintGlow = 0f; hintNudge = 0f }
            }
        }.also { hintJob = it }
    }

    /** 提示放到一半被打断(窗口被对话框盖住):收掉,不算放过。 */
    fun cancelHint() {
        if (!hinting) return
        stopHint()
    }

    private fun stopHint() {
        if (!hinting && hintJob?.isActive != true) return
        hintToken++
        hintJob?.cancel()
        hinting = false
        hintGlow = 0f
        hintNudge = 0f
    }

    /** 页面上一根手指按下(页面根在 Final 阶段报,只看不消费)。一碰就让掉正在放的提示。 */
    fun fingerDown(id: Long) {
        if (fingers.add(id)) fingerCount = fingers.size
        stopHint()
    }

    /**
     * 页面上一根手指抬起或被取消。最后一根抬起时:嵌套滚动那一段如果没走到 onPreFling
     * (手势被取消、列表换了、内容变短、嵌套滚动被摘掉)就在这里收尾,按 0.4 补全或收回,弹性距离弹回。
     */
    fun fingerUp(id: Long, scope: CoroutineScope, reduceMotion: Boolean) {
        if (fingers.remove(id)) fingerCount = fingers.size
        if (fingers.isEmpty()) releaseAll(scope, reduceMotion)
    }

    /** 没有手指了:输入框区域的跟手拖没走到 [zoneDragEnd](手势被取消、监听被换掉)就按松手处理,嵌套滚动那一段收尾。 */
    private fun releaseAll(scope: CoroutineScope, reduceMotion: Boolean) {
        if (zoneStart != null) zoneDragEnd(scope, 0f, Float.MAX_VALUE, reduceMotion)
        releaseNested(scope, reduceMotion)
    }

    /** 页面根的手势监听没了(页面离开、重组换了键):当作所有手指都抬起。 */
    fun fingersGone(scope: CoroutineScope, reduceMotion: Boolean) {
        fingers.clear(); fingerCount = 0
        releaseAll(scope, reduceMotion)
    }

    /**
     * 兜底:手指都抬起、没有动画在放、却停在 0 和 1 之间时,按 0.4 吸附到 0 或 1,打一条日志,返回 true。
     * 残留的跟手起点([zoneStart]、嵌套滚动的起点)一并清掉——没有手指按着,它们不可能还有效。
     */
    fun settle(): Boolean {
        if (fingers.isNotEmpty() || animating) return false
        zoneStart = null
        dragStartReveal = null
        val r = reveal
        if (r <= 0f || r >= 1f) return false
        val to = if (r >= SNAP_THRESHOLD) 1f else 0f
        log("tabs settle: reveal=$r with no finger and no animation; snap to ${to.toInt()}")
        animToken++
        reveal = to
        return true
    }

    /**
     * 进后台、页面离开:立刻收尾。正在放的动画直接落到它的终点(收起动效收完),弹性距离归零,
     * 提示停掉;然后照 [settle] 兜底。
     */
    fun finishNow() {
        fingers.clear(); fingerCount = 0
        stopHint()
        val target = if (animating) animTarget else null
        cancelAnim()
        stretchJob?.cancel(); stretch = 0f
        dissolve = 0f; scatter = 0f
        if (target != null) reveal = target
        settle()
    }

    private fun relaxStretch(scope: CoroutineScope, reduce: Boolean) {
        if (stretch <= 0f || stretchJob?.isActive == true) return
        if (reduce) { stretch = 0f; return }
        val from = stretch
        stretchJob = scope.launch {
            animate(from, 0f, animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMediumLow)) { v, _ -> stretch = v }
        }.also { it.invokeOnCompletion { cause -> if (cause == null) stretch = 0f } }
    }

    /** 嵌套滚动这一段收尾(onPreFling 或最后一根手指抬起,谁先到谁做,另一个什么也不做)。 */
    private fun releaseNested(scope: CoroutineScope, reduce: Boolean) {
        val start = dragStartReveal ?: run { relaxStretch(scope, reduce); return }
        dragStartReveal = null
        relaxStretch(scope, reduce)
        // 0.6.14.1:按下时 Tab 已经完全出来,这一下是「拉起之后的下一个操作」,按下就收回了([dismiss]);不再按位置补全回去
        if (start < 0.99f && !animating && reveal > 0f && reveal < 1f) {
            if (reveal >= SNAP_THRESHOLD) show(scope, reduce) else hide(scope, reduce)
        }
    }

    /**
     * 接在对话流、首页推荐页整页滚动容器外面的嵌套滚动(各挂一份):列表到底后剩下的上拉变成弹性距离(带阻尼),Tab 跟着同样的 px 滑出;
     * 往下拉先收回弹性距离;列表到顶后剩下的下拉收回 Tab。中间段的滚动不动 Tab。
     * 松手弹回,出来过 40% 的 Tab 补全,不到的收回。
     * [reduceMotion] 为 true 时松手后直接到位,不放弹回和补全动画。
     * [hideOnFlingToTop] 为 true 时(首页推荐页)甩到顶还有剩余速度也收回,不用再补一下下拉。
     */
    fun connection(
        scope: CoroutineScope,
        reduceMotion: () -> Boolean = { false },
        hideOnFlingToTop: Boolean = false,
        enabled: () -> Boolean,
    ): NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput || !enabled()) return Offset.Zero
            stopHint()
            // 正在收回(这一下拖动本身刚触发了 [dismiss]):当作从完全出来开始,不在到底上拉时把收回打断、又拉出来
            if (dragStartReveal == null) dragStartReveal = if (hiding && job?.isActive == true) 1f else reveal
            if (available.y > 0f) {
                if (stretch > 0f) {
                    stretchJob?.cancel()
                    val take = min(stretch, available.y)
                    stretch -= take
                    if ((dragStartReveal ?: 0f) < 1f) reveal = (stretch / h).coerceIn(0f, 1f)
                    return Offset(0f, take)
                }
            }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source != NestedScrollSource.UserInput) return Offset.Zero
            // 已经到顶还在往下拉(越界):收回 Tab。到底、中间段往下翻会被列表自己吃掉,到不了这里
            if (available.y > 0f) {
                if (reveal > 0f && !collapsing && stretch <= 0f) hide(scope, reduceMotion())
                return Offset.Zero
            }
            if (!enabled() || available.y >= 0f) return Offset.Zero
            if (dragStartReveal == null) dragStartReveal = reveal
            stretchJob?.cancel()
            // 越拉越沉:越接近上限阻尼越大
            val damp = 0.55f * (1f - (stretch / (h * 1.3f)).coerceIn(0f, 0.9f))
            stretch = (stretch - available.y * damp).coerceAtMost(h * 1.3f)
            if ((dragStartReveal ?: 0f) < 1f) {
                cancelAnim()
                reveal = (stretch / h).coerceIn(reveal, 1f)
            }
            return Offset(0f, available.y)
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            releaseNested(scope, reduceMotion())
            // 拉出过弹性空间:这一甩留给弹回,不让列表再甩(最后一根手指抬起时多半已经收过尾,这里只看还有没有弹性距离)
            return if (stretch > 0f && available.y < 0f) available else Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (hideOnFlingToTop && available.y > 0f && reveal > 0f && !collapsing && stretch <= 0f) hide(scope, reduceMotion())
            return Velocity.Zero
        }
    }

    private var zoneStart: Float? = null

    /** 输入框区域里竖向拖动过了触摸阈值:接手(停掉提示和进行中的动画)。正在放收起动效时不接,返回 false。 */
    fun zoneDragStart(): Boolean {
        if (collapsing || absorbJob?.isActive == true) return false
        stopHint()
        cancelAnim()
        zoneStart = reveal
        return true
    }

    /** 跟手:[dy] 是从过阈值那一刻算起的竖向位移(px,向下为正),Tab 跟着同样的距离进出。 */
    fun zoneDragBy(dy: Float) {
        val from = zoneStart ?: return
        reveal = (from - dy / h).coerceIn(0f, 1f)
    }

    /** 松手:快速上甩出来、快速下甩收回([ZONE_FLING_DP_PER_S]);慢慢放开时出来过 40% 就补全,不到就收回。[velocity] 向下为正(px/s)。 */
    fun zoneDragEnd(scope: CoroutineScope, velocity: Float, flingThreshold: Float, reduceMotion: Boolean = false) {
        val from = zoneStart ?: return
        zoneStart = null
        val open = when {
            velocity <= -flingThreshold -> true
            velocity >= flingThreshold -> false
            else -> reveal >= SNAP_THRESHOLD
        }
        if (open) { show(scope, reduceMotion); return }
        // 从完全出来拉下去收回:和点对话区收回一样算一次「隐藏」(第一次弹 toast)
        if (from >= 0.99f && reveal < 0.99f) onHidden?.invoke()
        if (reveal == 0f) return
        if (reduceMotion) { reveal = 0f; return }
        slideDown(scope)
    }

    companion object {
        private const val TAG = "ChatTabs"
        /** 光从中间往两边跑完的时长。 */
        const val ABSORB_LINE_MS = 560
        /** 线跑到这个百分比时底栏开始往下滑、输入框外沿开始亮。 */
        const val ABSORB_SLIDE_AT = 86L
        const val ABSORB_RISE_AT = 82L
        /** 松手、兜底吸附的分界:出来过这么多就补全,不到就收回。 */
        const val SNAP_THRESHOLD = 0.4f
        /** 对话页上 [reveal] 停住这么久(毫秒)还是半截,就调 [settle]。 */
        const val SETTLE_CHECK_MS = 160L
        /** 上滑提示把手最多往上弹的距离(dp)。 */
        const val HINT_NUDGE_DP = 6f
        /**
         * 输入框区域松手时算「甩」的速度(dp/s),超过就按方向直接出来/收回,不看拉了多远。
         * 0.6.14 前是 600:手快的人一下短甩(拉了不到 Tab 高度的四成、速度三四百 dp/s)会弹回去,得慢慢拉
         * (OPPO A3x RC0)。改成和 Material 3 底部弹层(SheetState 的 velocityThreshold)一样的 125。
         */
        const val ZONE_FLING_DP_PER_S = 125f
    }
}

/**
 * 0.6.14.1「拉起之后下一个操作不是点底栏就收回」的判定,按手指逐个记(多指各算各的)。页面上每次按下记一笔:
 * - 按下时 Tab 没露出来([ChatTabs.visible] 为假):这一下与收回无关(多半就是拉起 Tab 的那一下),整段不管;
 * - 按在露出来的底栏上:留给底栏自己(点「晃儿」吸收、点别的 Tab 进页面、在底栏上下滑),整段不管;
 * - 这一段里输入框区域接手了跟手拖([ChatTabs.zoneDragging]):上拉/下拉由 [ChatTabs.zoneDragEnd] 定,整段不管;
 * - 其余的:手指移过触摸阈值(看消息的上下滑、开左右侧栏的横滑)或者抬起(点卡片/按钮/链接、点输入框或发送、长按消息)时收回一次。
 *   不在按下那一刻收:输入栏和对话流跟着 Tab 往上让,按下就收会把按钮从手指底下挪走,点击落空。
 */
class TabsDismissTracker {
    private class Press(val y0: Float, var live: Boolean)
    private val presses = HashMap<Long, Press>()

    /** 手指 [id] 按下(页面坐标 [y],页面高 [pageHeight])。 */
    fun down(tabs: ChatTabs, id: Long, y: Float, pageHeight: Float) {
        presses[id] = Press(y, tabs.visible && !tabs.hitsBar(y, pageHeight))
    }

    /** 手指 [id] 移到离按下点 [distance] 远(px);返回 true 时调 [ChatTabs.dismiss]。 */
    fun move(tabs: ChatTabs, id: Long, distance: Float, slop: Float): Boolean {
        val p = presses[id] ?: return false
        if (tabs.zoneDragging) p.live = false
        if (!p.live || distance <= slop) return false
        p.live = false
        return true
    }

    /** 手指 [id] 抬起或取消;返回 true 时调 [ChatTabs.dismiss]。 */
    fun up(tabs: ChatTabs, id: Long): Boolean {
        val p = presses.remove(id) ?: return false
        return p.live && !tabs.zoneDragging
    }
}

/**
 * 新手提示记在本机:第一次进对话页的上滑提示、第一次收回 Tab 的 toast 各一次。
 * 0.6.9 之前装过的(覆盖升级)不算新用户,不放上滑提示;toast 照样弹一次。
 */
class ChatTabsHints(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    init {
        if (!prefs.getBoolean(MIGRATED, false)) {
            val upgraded = runCatching {
                val info = app.packageManager.getPackageInfo(app.packageName, 0)
                info.lastUpdateTime - info.firstInstallTime > 60_000L
            }.getOrDefault(false)
            prefs.edit().putBoolean(MIGRATED, true).apply { if (upgraded) putBoolean(HINTED, true) }.apply()
        }
    }

    fun shouldHint(): Boolean = !prefs.getBoolean(HINTED, false)
    fun markHinted() { if (shouldHint()) prefs.edit().putBoolean(HINTED, true).apply() }

    /** 第一次收回时返回 true 并记下;之后都是 false。 */
    fun takeFirstHideToast(): Boolean {
        if (prefs.getBoolean(TOASTED, false)) return false
        prefs.edit().putBoolean(TOASTED, true).apply()
        return true
    }

    private companion object {
        const val PREFS = "chat_tabs"
        const val HINTED = "pull_up_hinted"
        const val TOASTED = "first_hide_toasted"
        const val MIGRATED = "hints_migrated"
    }
}

private val HotWhite = Color(0xFFFFF7EE)
private val Gold = Color(0xFFF6D73A)

/**
 * 对话页底下的那条 Tab(和业务页底栏同一个组件),按 [ChatTabs.reveal] 从底边滑出。
 * 收起动效时在底栏顶上那条线上画:光从晃儿身后的凹槽最低点出发,沿线往两边跑到屏幕边缘(见 [drawLineSpread]),画在晃儿下面。
 */
@Composable
fun ChatTabBarLayer(tabs: ChatTabs, unread: Int, onSelect: (BizTab) -> Unit, modifier: Modifier = Modifier) {
    // reveal/dissolve 每帧都变:组合里只看「要不要画」,平移和光线都在 layout/draw 阶段读(0.6.17,不每帧重组底栏)
    val shown by androidx.compose.runtime.remember(tabs) { androidx.compose.runtime.derivedStateOf { tabs.reveal > 0f || tabs.dissolve > 0f } }
    if (!shown) return
    Box(
        modifier.layout { m, c ->
            val p = m.measure(c)
            layout(p.width, p.height) { p.placeWithLayer(0, 0) { translationY = (1f - tabs.reveal) * p.height } }
        },
    ) {
        // 光线画在底栏底板那一层(线之上、晃儿和图标之下),从晃儿身后出发,不盖住晃儿
        BizTabBar(
            BizTab.Huanger, unread, gather = { tabs.dissolve }, onMeasured = { tabs.barHeight = it },
            lineOverlay = { val d = tabs.dissolve; if (d > 0f) drawLineSpread(d) },
            onSelect = onSelect,
        )
    }
}

/**
 * 收起动效的线条段,画在底栏底板那一层(线之上、晃儿和图标之下,跟着底栏平移),[d] 0..1(见 [LineSpread]):
 * 1) 起点:凹槽最低点、晃儿身后先亮起一团光,被晃儿挡住,只从晃儿四周透出来;
 * 2) 外扩:光从中间沿着底栏那条线(同一条路径、同样的拉伸和线宽)往两边跑,两个亮点在跑的端头;
 * 3) 退去:尾巴也从中间往两边退,两头跑到屏幕边缘后熄灭;接着底栏滑下去,输入框外沿从底边中点往两边亮一圈。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawLineSpread(d: Float) {
    val dp = density
    val sx = size.width / TabBarLine.WIDTH
    val measure = LineCache.measure
    val mid = LineCache.mid
    val origin = LineSpread.origin(d)
    if (origin > 0f) drawCore(Offset(size.width / 2f, TabBarLine.GROOVE_DEPTH * dp), origin, dp)
    val head = LineSpread.head(d) * mid
    val tail = LineSpread.tail(d) * mid
    val fade = LineSpread.fade(d)
    if (head - tail > 0.5f && fade > 0f) {
        for (s in listOf(-1f, 1f)) {
            val seg = LineCache.seg.apply { rewind() }.also { if (s < 0f) measure.getSegment(mid - head, mid - tail, it, true) else measure.getSegment(mid + tail, mid + head, it, true) }
            // 线本身:和底栏画线同一个变换、同一线宽,颜色升到实色
            scale(sx, dp, pivot = Offset.Zero) {
                drawPath(seg, XhColors.Brand.copy(alpha = fade), style = Stroke(TabBarLine.STROKE))
            }
            // 贴着线的一层薄光晕(换到像素坐标,宽度不跟着横向拉伸)
            // 0.6.17:原来是 BlurMaskFilter 模糊描边,路径每帧都变,模糊遮罩每帧在 CPU 上重新栅格化,中低端机掉帧;
            // 改成两层半透明宽描边叠出同样宽度的柔光,不再模糊
            val px = LineCache.px.apply { rewind(); addPath(seg); transform(LineCache.matrix(sx, dp)) }
            softGlow(px, XhColors.Brand, 0.45f * fade, 2.5f * dp, 4f * dp)
            // 往外跑的端头
            if (LineSpread.running(d)) {
                val p = measure.getPosition(mid + s * head)
                val at = Offset(p.x * sx, p.y * dp)
                drawCircle(Brush.radialGradient(listOf(HotWhite.copy(alpha = 0.9f * fade), XhColors.Brand.copy(alpha = 0.35f * fade), Color.Transparent), at, 7f * dp), 7f * dp, at)
                drawCircle(HotWhite.copy(alpha = fade), 1.4f * dp, at)
            }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCore(at: Offset, a: Float, dp: Float) {
    val r = (3f + 4f * a) * dp
    drawCircle(Brush.radialGradient(listOf(XhColors.Brand.copy(alpha = 0.55f * a), Color.Transparent), at, r * 3f), r * 3f, at)
    drawCircle(HotWhite.copy(alpha = a), r * 0.5f, at)
    drawCircle(XhColors.Brand.copy(alpha = 0.9f * a), r * 0.8f, at, style = Stroke(1.2f * dp))
}

/** 线条段的分段时间(纯函数,单测和截图都按它)。长度都按半条线算:0 在凹槽最低点(晃儿身后),1 在屏幕边缘。 */
internal object LineSpread {
    private fun smooth(x: Float): Float { val t = x.coerceIn(0f, 1f); return t * t * (3f - 2f * t) }
    /** 晃儿身后的起点光:0..0.12 亮起,0.3..0.5 退掉。 */
    fun origin(d: Float): Float = minOf((d / 0.12f).coerceIn(0f, 1f), 1f - ((d - 0.3f) / 0.2f).coerceIn(0f, 1f))
    /** 亮段外端离中心的比例:0.06..0.75 从 0 跑到 1(先慢后快再慢)。 */
    fun head(d: Float): Float = smooth((d - 0.06f) / 0.69f)
    /** 亮段内端(尾巴)离中心的比例:0.3..0.92 从 0 退到 1,始终不超过外端。 */
    fun tail(d: Float): Float = minOf(head(d), smooth((d - 0.3f) / 0.62f))
    /** 整段亮度:0..0.1 升到实色,0.85..1 熄灭。 */
    fun fade(d: Float): Float = minOf((d / 0.1f).coerceIn(0f, 1f), 1f - ((d - 0.85f) / 0.15f).coerceIn(0f, 1f))
    fun running(d: Float): Boolean = d > 0.06f && d < 0.75f
}

/**
 * 盖在输入栏上的一层,不拦点击:
 * - 上滑提示([ChatTabs.hintGlow]/[ChatTabs.hintNudge]):输入框上方的把手亮起、往上弹,上面一个小箭头;底栏不露出来;
 * - 收起的最后一段([ChatTabs.scatter]):输入框外沿从底边中点亮起,分两路往两边沿外沿往上绕(和底栏线一样从中间往两边),
 *   在顶上会合,整圈亮一下再退;一道横向的光扫过输入框里面。不再有从凹槽升上来的光核,免得从晃儿身上划过去盖住它。
 * [bottomInsetPx] 是输入栏底下垫的导航栏/输入法高度;[tabLiftPx] 是输入栏此刻被底栏顶起的高度,[barHeightPx] 是底栏整体高度。
 */
@Composable
fun ChatTabsOverlay(tabs: ChatTabs, composerHeightPx: Float, bottomInsetPx: Float, tabLiftPx: () -> Float, barHeightPx: () -> Float, modifier: Modifier = Modifier) {
    // scatter/hintGlow 每帧都变:组合里只看「要不要画」,数值在 draw 阶段读(0.6.17)
    val shown by androidx.compose.runtime.remember(tabs) { androidx.compose.runtime.derivedStateOf { tabs.scatter > 0f || tabs.hintGlow > 0f } }
    if (!shown) return
    val density = androidx.compose.ui.platform.LocalDensity.current
    Canvas(modifier.fillMaxWidth().height(with(density) { composerHeightPx.toDp() })) {
        val t = tabs.scatter
        val glow = tabs.hintGlow
        val dp = density.density
        val pill = ComposerPill.rect(size.width, size.height, bottomInsetPx, dp)
        if (glow > 0f) drawHandleHint(pill, glow, tabs.hintNudge, dp)
        if (t > 0f) {
            drawComposerTrace(t, pill, dp)
        }
    }
}

/** 输入框(胶囊)在输入栏里的位置:贴着底(垫导航栏/输入法再 6dp),左右各 12dp,高 46dp(见 Composer、HomeComposer)。 */
internal object ComposerPill {
    const val HEIGHT_DP = 46f
    const val INSET_DP = 12f
    const val BOTTOM_DP = 6f
    fun rect(width: Float, height: Float, bottomInsetPx: Float, dp: Float): androidx.compose.ui.geometry.Rect {
        val bottom = height - bottomInsetPx - BOTTOM_DP * dp
        return androidx.compose.ui.geometry.Rect(INSET_DP * dp, bottom - HEIGHT_DP * dp, width - INSET_DP * dp, bottom)
    }
}

/**
 * 新的上滑提示:输入框上沿往上 5.5dp(输入栏和对话视口之间那 11dp 安全距离的正中)一根 28×3dp 的把手亮起,
 * 往上弹 [ChatTabs.HINT_NUDGE_DP],上面一个往上的小箭头和一圈很淡的光;底栏一点都不露。
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawHandleHint(pill: androidx.compose.ui.geometry.Rect, g: Float, nudge: Float, dp: Float) {
    val cx = pill.center.x
    val y = pill.top - 5.5f * dp - nudge * ChatTabs.HINT_NUDGE_DP * dp
    drawCircle(Brush.radialGradient(listOf(XhColors.Brand.copy(alpha = 0.22f * g), Color.Transparent), Offset(cx, y), 36f * dp), 36f * dp, Offset(cx, y))
    drawRoundRect(XhColors.Brand.copy(alpha = g), Offset(cx - 14f * dp, y - 1.5f * dp), Size(28f * dp, 3f * dp), CornerRadius(1.5f * dp))
    val ay = y - 6f * dp
    val arrow = Path().apply { moveTo(cx - 4f * dp, ay + 2.5f * dp); lineTo(cx, ay - 1.5f * dp); lineTo(cx + 4f * dp, ay + 2.5f * dp) }
    drawPath(arrow, XhColors.Brand.copy(alpha = 0.8f * g * nudge.coerceIn(0f, 1f)), style = Stroke(1.6f * dp, cap = StrokeCap.Round))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawComposerTrace(t: Float, box: androidx.compose.ui.geometry.Rect, dp: Float) {
    val left = box.left
    val right = box.right
    val top = box.top
    val bottom = box.bottom
    val rad = box.height / 2f
    val cx = box.center.x
    // 输入框外沿,从底边中点开始顺时针一圈
    // 外沿路径和测量只在输入框尺寸变了时重建(0.6.17:原来每帧都 new Path + PathMeasure)
    val pill = PillCache.path(box)
    val measure = PillCache.measure
    val len = PillCache.len

    // 2) 从底边中点分两路沿外沿往两边绕上去,0..0.7;带渐隐的尾巴
    val trace = (t / 0.7f).coerceIn(0f, 1f)
    if (trace > 0f) {
        val e = 1f - (1f - trace) * (1f - trace) * (1f - trace)
        val head = e * len / 2f
        val tail = (head - len * 0.22f).coerceAtLeast(0f)
        val fade = if (t > 0.78f) (1f - (t - 0.78f) / 0.22f).coerceIn(0f, 1f) else 1f
        for (arm in 0..1) {
            val seg = PillCache.seg.apply { rewind() }
            if (arm == 0) measure.getSegment(0f, head, seg, true) else measure.getSegment(len - head, len, seg, true)
            drawPath(seg, XhColors.Brand.copy(alpha = 0.28f * fade), style = Stroke(1.4f * dp))
            // 尾巴是一条连续渐变(0.6.17):不再把尾巴切成首尾相接的小段(6 段圆头时接缝叠深、一节一节;细片平头时抗锯齿接缝又是一道道细缝),
            // 而是 N 条都到端头为止、起点从尾巴依次往前挪的完整描边叠在一起:越靠近端头叠得越多越亮、越粗,中间没有任何接缝,
            // 每条起点只多一层很淡的颜色。叠出来的透明度按 [TraceTail.layerAlpha] 反算,端头 0.95、尾巴 0,线性过渡,和原设计一样。
            val span = head - tail
            if (span > 0.5f) {
                val n = TraceTail.LAYERS
                for (i in 0 until n) {
                    val a0 = tail + span * i / n
                    val s = PillCache.tail.apply { rewind() }
                    if (arm == 0) measure.getSegment(a0, head, s, true) else measure.getSegment(len - head, len - a0, s, true)
                    val k = (i + 1f) / n
                    drawPath(s, XhColors.Brand.copy(alpha = TraceTail.layerAlpha(i, n) * fade), style = Stroke((1.2f + 1.8f * k) * dp, cap = StrokeCap.Butt))
                }
                val tip = measure.getPosition(if (arm == 0) head else len - head)
                drawCircle(XhColors.Brand.copy(alpha = 0.95f * fade), 1.5f * dp, tip)
            }
            if (trace < 1f) {
                val pos = measure.getPosition(if (arm == 0) head else len - head)
                drawCircle(Brush.radialGradient(listOf(HotWhite.copy(alpha = 0.9f), XhColors.Brand.copy(alpha = 0.4f), Color.Transparent), pos, 9f * dp), 9f * dp, pos)
            }
        }
    }
    // 3) 两路在顶上会合:整圈闪一下再退,0.65..1
    val flash = ((t - 0.65f) / 0.35f).coerceIn(0f, 1f)
    if (flash > 0f) {
        val a = sin(flash * PI.toFloat())
        drawPath(pill, Brush.horizontalGradient(listOf(XhColors.BrandSoft.copy(alpha = 0.5f * a), Gold.copy(alpha = 0.9f * a), XhColors.BrandSoft.copy(alpha = 0.5f * a)), startX = left, endX = right), style = Stroke(2.2f * dp))
        drawPath(pill, XhColors.Brand.copy(alpha = 0.10f * a), style = Stroke(10f * dp))
    }
    // 4) 一道光横着扫过输入框里面
    val sheen = ((t - 0.45f) / 0.5f).coerceIn(0f, 1f)
    if (sheen > 0f && sheen < 1f) {
        val sx = left + (right - left + 80f * dp) * sheen - 40f * dp
        clipRect(left + rad * 0.3f, top, right - rad * 0.3f, bottom) {
            drawRect(
                Brush.horizontalGradient(listOf(Color.Transparent, XhColors.Brand.copy(alpha = 0.16f), Color.Transparent), startX = sx - 40f * dp, endX = sx + 40f * dp),
                Offset(sx - 40f * dp, top), Size(80f * dp, box.height),
            )
        }
    }
}

/** 底栏线条的路径和测量是常量(逻辑坐标),只建一次;临时路径复用,只在主线程绘制时用。 */
private object LineCache {
    val measure: androidx.compose.ui.graphics.PathMeasure by lazy { androidx.compose.ui.graphics.PathMeasure().apply { setPath(TabBarLine.fillOutline(), false) } }
    val mid: Float by lazy { measure.length / 2f }
    val seg = Path()
    val px = Path()
    private val m = androidx.compose.ui.graphics.Matrix()
    fun matrix(sx: Float, sy: Float): androidx.compose.ui.graphics.Matrix = m.apply { reset(); scale(sx, sy) }
}

/** 输入框外沿(从底边中点顺时针一圈):尺寸不变就复用同一条路径和测量。只在主线程绘制时用。 */
private object PillCache {
    private var key: androidx.compose.ui.geometry.Rect? = null
    private val pill = Path()
    val measure = androidx.compose.ui.graphics.PathMeasure()
    var len = 0f; private set
    val seg = Path()
    val tail = Path()
    fun path(box: androidx.compose.ui.geometry.Rect): Path {
        if (box != key) {
            key = box
            val rad = box.height / 2f
            pill.rewind()
            pill.moveTo(box.center.x, box.bottom)
            pill.lineTo(box.left + rad, box.bottom)
            pill.arcTo(androidx.compose.ui.geometry.Rect(box.left, box.top, box.left + 2 * rad, box.bottom), 90f, 180f, false)
            pill.lineTo(box.right - rad, box.top)
            pill.arcTo(androidx.compose.ui.geometry.Rect(box.right - 2 * rad, box.top, box.right, box.bottom), 270f, 180f, false)
            pill.close()
            measure.setPath(pill, false)
            len = measure.length
        }
        return pill
    }
}

/** 输入框外沿光的尾巴:[LAYERS] 层到端头为止的描边叠出从尾巴 0 到端头 0.95 的线性透明度(纯函数,单测按它)。 */
internal object TraceTail {
    const val LAYERS = 24
    const val PEAK = 0.95f
    /** 第 [i] 层(从尾巴数)自己的透明度:叠到第 i 层时总透明度 = PEAK·(i+1)/n。 */
    fun layerAlpha(i: Int, n: Int): Float {
        val now = PEAK * (i + 1f) / n
        val before = PEAK * i.toFloat() / n
        return (1f - (1f - now) / (1f - before)).coerceIn(0f, 1f)
    }
    /** 前 [count] 层叠起来的总透明度(src-over)。 */
    fun stacked(count: Int, n: Int): Float { var keep = 1f; for (i in 0 until count) keep *= 1f - layerAlpha(i, n); return 1f - keep }
}

/** 沿 [path] 叠一层柔光(代替 BlurMaskFilter):一层宽而淡、一层窄而亮,总宽度和原来的模糊半径相当,不做模糊运算。 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.softGlow(path: Path, color: Color, alpha: Float, width: Float, blur: Float) {
    if (alpha <= 0f) return
    drawPath(path, color.copy(alpha = 0.35f * alpha), style = Stroke(width + 2f * blur, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
    drawPath(path, color.copy(alpha = 0.6f * alpha), style = Stroke(width + blur, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}
