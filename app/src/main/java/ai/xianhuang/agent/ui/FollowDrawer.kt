package ai.xianhuang.agent.ui

import kotlin.math.abs
import ai.xianhuang.agent.ui.components.GlassBlurSupported
import ai.xianhuang.agent.ui.theme.HuangerMotion
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 跟手的抽屉(0.6.18):手指拖多少、抽屉就出来多少,蒙层深浅和后面页面的模糊程度也跟着拖动的进度走;
 * 松手时甩得够快(惯性大、意图明确)按甩的方向开或关,不用过一半(0.6.18.1);慢慢松手按停在哪儿决定——过了一半就打开,没过就关上。
 * 打开、关上、点蒙层关的动画都从当前位置接着走。
 *
 * 进度 [progress]:0 是完全关着,1 是完全打开。对外的 [currentValue] / [targetValue] / [isOpen] / [open] / [close] / [snapTo]
 * 和安卓 DrawerState 同名同义,侧栏原来的开关、存取逻辑不用改。
 */
@Stable
class FollowDrawerState(initialOpen: Boolean) {
    private val anim = Animatable(if (initialOpen) 1f else 0f)
    private var dragProgress by mutableFloatStateOf(0f)
    /** 手指正按着拖。 */
    var dragging by mutableStateOf(false)
        private set
    private var settled by mutableStateOf(if (initialOpen) DrawerValue.Open else DrawerValue.Closed)
    private var target by mutableStateOf(settled)
    /** 抽屉本身的宽(量出来之前为 0,这时拖动不动)。 */
    var widthPx by mutableFloatStateOf(0f)
        internal set

    val progress: Float get() = if (dragging) dragProgress else anim.value
    /** 停稳后的样子(动画、拖动中保持原来的)。 */
    val currentValue: DrawerValue get() = settled
    /** 要去的样子:拖动中按现在过没过一半。 */
    val targetValue: DrawerValue get() = if (dragging) (if (dragProgress >= OPEN_AT) DrawerValue.Open else DrawerValue.Closed) else target
    val isOpen: Boolean get() = settled == DrawerValue.Open
    /** 露出来了一点或更多(拖动中、动画中也算)。 */
    val visible: Boolean get() = progress > 0f

    suspend fun open() = animateTo(DrawerValue.Open, false)
    suspend fun close() = animateTo(DrawerValue.Closed, false)
    suspend fun open(reduceMotion: Boolean) = animateTo(DrawerValue.Open, reduceMotion)
    suspend fun close(reduceMotion: Boolean) = animateTo(DrawerValue.Closed, reduceMotion)

    suspend fun snapTo(value: DrawerValue) {
        dragging = false
        target = value
        anim.snapTo(value.fraction())
        settled = value
    }

    private suspend fun animateTo(value: DrawerValue, reduceMotion: Boolean) {
        if (dragging) { anim.snapTo(dragProgress); dragging = false }
        target = value
        if (reduceMotion) anim.snapTo(value.fraction())
        else anim.animateTo(value.fraction(), tween(SETTLE_MS, easing = HuangerMotion.Decelerate))
        settled = value
    }

    /**
     * 正跟着手指拖的这一滑被系统接走了(返回手势,见 [chatSwipeFollow]):停在原地,开没开照旧(还算关着);
     * 之后 [open] / [close] 从这里接着走。没在拖时什么也不做。
     */
    suspend fun park() {
        if (!dragging) return
        anim.snapTo(dragProgress)
        dragging = false
    }

    /** 最近一段拖动的(时刻毫秒, 进度),算松手时的速度用(0.6.18.1 惯性)。 */
    private val samples = ArrayDeque<Pair<Long, Float>>()

    /** 手指按下开始拖:从现在的位置接着走(正在放的动画停在原地)。 */
    fun startDrag(nowMs: Long = clockMs()) {
        dragProgress = anim.value
        dragging = true
        samples.clear()
        samples.addLast(nowMs to dragProgress)
    }

    /** 拖了 [deltaPx](往打开的方向为正)。 */
    fun drag(deltaPx: Float, nowMs: Long = clockMs()) {
        if (!dragging) startDrag(nowMs)
        val w = widthPx
        if (w <= 0f) return
        dragProgress = (dragProgress + deltaPx / w).coerceIn(0f, 1f)
        samples.addLast(nowMs to dragProgress)
        while (samples.size > 2 && nowMs - samples.first().first > VELOCITY_WINDOW_MS) samples.removeFirst()
    }

    /** 松手前最近一段的速度:每秒走多少个抽屉宽(往打开为正);手指停住超过 [VELOCITY_WINDOW_MS] 为 0。 */
    fun velocity(nowMs: Long = clockMs()): Float {
        if (samples.size < 2) return 0f
        val (t1, p1) = samples.last()
        if (nowMs - t1 > VELOCITY_WINDOW_MS) return 0f
        val (t0, p0) = samples.first()
        // 窗口里走得太少(抬手时手指回弹几像素)不算甩,按位置定(0.6.18.2)
        if (abs(p1 - p0) < MIN_FLING_TRAVEL) return 0f
        val dt = (t1 - t0).coerceAtLeast(1L)
        return (p1 - p0) * 1000f / dt
    }

    /**
     * 松手,速度由手势按触摸事件自带的时间算([androidx.compose.ui.input.pointer.util.VelocityTracker],0.6.18.2):
     * [velocityPxPerSec] 往打开的方向为正。甩得够快按甩的方向,否则按过没过一半。
     */
    suspend fun releaseWithVelocity(reduceMotion: Boolean, velocityPxPerSec: Float) {
        if (!dragging) return
        val w = widthPx
        val v = if (w > 0f) velocityPxPerSec / w else 0f
        animateTo(settleTarget(dragProgress, v), reduceMotion)
    }

    /** 松手:甩得够快按甩的方向(不用过一半),否则过了一半打开、没过关上;从当前位置接着动。 */
    suspend fun release(reduceMotion: Boolean, nowMs: Long = clockMs()) {
        if (!dragging) return
        animateTo(settleTarget(dragProgress, velocity(nowMs)), reduceMotion)
    }

    companion object {
        /** 松手时过了这个进度就打开。 */
        const val OPEN_AT = 0.5f
        const val SETTLE_MS = 260

        /** 甩的速度过了这个(每秒几个抽屉宽,约 250dp/s)就按甩的方向开或关,不看停在哪儿。 */
        const val FLING_PER_SEC = 0.8f
        /** 算速度只看松手前这么久的拖动。 */
        const val VELOCITY_WINDOW_MS = 100L
        /** 窗口里至少走这么多(抽屉宽的比例)才算甩。 */
        const val MIN_FLING_TRAVEL = 0.05f

        /** 松手停在 [progress]、速度 [velocity](每秒几个抽屉宽,往打开为正)时该去哪(纯函数,单测用)。 */
        fun settleTarget(progress: Float, velocity: Float = 0f): DrawerValue = when {
            velocity >= FLING_PER_SEC -> DrawerValue.Open
            velocity <= -FLING_PER_SEC -> DrawerValue.Closed
            progress >= OPEN_AT -> DrawerValue.Open
            else -> DrawerValue.Closed
        }

        private fun clockMs(): Long = System.nanoTime() / 1_000_000L

        private fun DrawerValue.fraction() = if (this == DrawerValue.Open) 1f else 0f
    }
}

/** 抽屉完全打开时后面页面的模糊半径(安卓 12 起;更早的只有蒙层)。 */
internal val DrawerBlur = 12.dp

/**
 * 抽屉开着时后面页面模不模糊:安卓 12 起、不是低内存机(Android Go 等)时才模糊,否则只有蒙层变暗。
 * 为 null 时按本机定;截图、界面测试可以指定。
 */
internal val DrawerBlurEnabled = androidx.compose.runtime.staticCompositionLocalOf<Boolean?> { null }

@Composable
private fun drawerBlurEnabled(): Boolean {
    DrawerBlurEnabled.current?.let { return it }
    if (!GlassBlurSupported) return false
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember(context) {
        (context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.isLowRamDevice != true
    }
}

/**
 * 跟手抽屉的宿主:[content] 是后面的页面,[drawerContent] 从一侧滑出来([fromEnd] 为 true 时从结束边,LTR 是右边)。
 * 打开的手势由调用方接(对话页上的横滑、业务页左边缘右滑),拖的时候调 [FollowDrawerState.drag];
 * 抽屉开着时,在抽屉或蒙层上往回拖也跟手,点蒙层关上。
 */
@Composable
internal fun FollowDrawerHost(
    state: FollowDrawerState,
    scrimColor: Color,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    fromEnd: Boolean = false,
    closeLabel: String? = null,
    drawerContent: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onLeft = (LocalLayoutDirection.current == LayoutDirection.Ltr) != fromEnd
    val blurMax = with(LocalDensity.current) { DrawerBlur.toPx() }
    val shown by remember(state) { derivedStateOf { state.progress > 0f } }
    // 后面页面的模糊(0.7.0.0 侧栏性能):以前每帧按进度换半径、新建一个 BlurEffect,整屏的模糊每帧重做一遍;
    // 现在是固定半径的一层模糊副本,按进度淡入盖在原页面上(看上去一样是越拉越糊),拖动中只改透明度
    val blurOn = drawerBlurEnabled()
    val page = rememberGraphicsLayer()
    val blur = remember(blurMax) { BlurEffect(blurMax, blurMax, TileMode.Clamp) }
    Box(modifier.fillMaxSize()) {
        Box(
            // 页面自己一层(RenderNode):抽屉动的时候页面不重画、不重录,模糊副本也就不用每帧重做
            Modifier.fillMaxSize().graphicsLayer {}.then(
                if (blurOn) Modifier.drawWithContent {
                    page.record { this@drawWithContent.drawContent() }
                    drawLayer(page)
                } else Modifier,
            ),
        ) { content() }
        if (blurOn && shown) {
            Box(
                Modifier.fillMaxSize()
                    // 只在绘制阶段读进度:拖动时不重组、不重排
                    .graphicsLayer { alpha = state.progress.coerceIn(0f, 1f) }
                    .graphicsLayer { renderEffect = blur; clip = true }
                    .drawBehind { drawLayer(page) }
                    .clearAndSetSemantics {},
            )
        }
        if (shown) {
            Box(
                Modifier.fillMaxSize()
                    // 蒙层深浅用层的透明度跟进度(只改 RenderNode 属性):不在绘制里读进度,免得每帧把整页(和模糊副本)重画一遍
                    .graphicsLayer { alpha = state.progress.coerceIn(0f, 1f) }
                    .drawBehind { drawRect(scrimColor) }
                    .followCloseDrag(state, onLeft, scope, reduceMotion)
                    .pointerInput(state) { detectTapGestures { scope.launch { state.close(reduceMotion) } } }
                    .semantics { onClick(closeLabel) { scope.launch { state.close(reduceMotion) }; true } },
            )
        }
        Box(
            Modifier.align(if (onLeft) Alignment.CenterStart else Alignment.CenterEnd).fillMaxHeight()
                .onSizeChanged { state.widthPx = it.width.toFloat() }
                .graphicsLayer {
                    // 抓 trace 时记下抽屉露出多少(千分比),量「点了到动起来」和动画的帧;没在抓时不花钱
                    if (android.os.Trace.isEnabled()) android.os.Trace.setCounter(if (fromEnd) "drawer.end" else "drawer.start", (state.progress * 1000).toLong())
                    val hidden = state.widthPx * (1f - state.progress)
                    translationX = if (onLeft) -hidden else hidden
                    alpha = if (state.progress <= 0f) 0f else 1f
                }
                .then(if (shown) Modifier.followCloseDrag(state, onLeft, scope, reduceMotion) else Modifier.clearAndSetSemantics {}),
        ) { drawerContent() }
    }
}

/** 开着的抽屉上往回拖:跟手关,松手按位置定。里面能横向滑的(左滑归档)先吃掉的不算。 */
private fun Modifier.followCloseDrag(state: FollowDrawerState, onLeft: Boolean, scope: CoroutineScope, reduceMotion: Boolean): Modifier =
    pointerInput(state, onLeft) {
        // 速度按触摸事件自带的时间算(0.6.18.2,同对话页横滑的 FlingTracker);acc 往打开方向为正
        var vt = FlingTracker()
        var acc = 0f
        detectHorizontalDragGestures(
            onDragStart = { vt = FlingTracker(); acc = 0f; state.startDrag() },
            onDragEnd = {
                val v = vt.velocity(vt.lastTime)
                // 往回拖过一段、松手时没在往打开方向走,就关上(卡帧时尾速常被算成 0)
                val rv = ChatSwipe.releaseVelocity(-acc, -v, ChatSwipe.OpenDistanceDp.dp.toPx(), state.widthPx)
                scope.launch { state.releaseWithVelocity(reduceMotion, -rv) }
            },
            onDragCancel = { scope.launch { state.release(reduceMotion) } },
        ) { change, dx ->
            val d = if (onLeft) dx else -dx
            if (vt.lastTime == 0L) vt.add(change.previousUptimeMillis, 0f)
            acc += d
            vt.add(change.uptimeMillis, acc)
            change.consume()
            state.drag(d)
        }
    }


