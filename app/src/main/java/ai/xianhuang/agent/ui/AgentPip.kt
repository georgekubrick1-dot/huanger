package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import android.view.Display
import android.util.DisplayMetrics
import android.hardware.display.DisplayManager
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import ai.xianhuang.agent.ui.theme.HuangerType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import ai.xianhuang.agent.ui.PipPhysics.Dock
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import ai.xianhuang.agent.ui.theme.HuangerTheme
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.components.floatShadow

/** 小窗宽度:收起 / 展开。高度按画面(没有画面时按主屏)的长宽比算,整屏完整显示、不裁底部。 */
private val CollapsedWidth = 96.dp
/** 小画面放大时的压暗层(点它收起);只盖到输入栏上沿。 */
internal const val PIP_SCRIM = "pip-scrim"
private val ExpandedWidth = 220.dp

/** 主屏的高宽比(按真实像素,含系统栏):虚拟屏按主屏尺寸建,还没有画面时小窗先按它定大小。 */
private fun mainScreenAspect(context: Context): Float {
    val m = DisplayMetrics()
    context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealMetrics(m)
    return if (m.widthPixels > 0 && m.heightPixels > 0) m.heightPixels.toFloat() / m.widthPixels else DEFAULT_ASPECT
}

private const val DEFAULT_ASPECT = 2.2f
private val Ease = CubicBezierEasing(0.2f, 0.8f, 0.2f, 1f)

/**
 * 悬浮画中画:盖在对话上,只显示 Agent 虚拟屏的实时画面,只看不点;上面不放文字和按钮,要你做的事都在对话卡片里。
 * 状态只靠边框光:干活中细绿边,需要你时橙色呼吸光晕(接管开始时由 [ChatViewModel] 自动展开)。
 * 平时停在右下角、输入栏上方,不挡顶栏和最新的消息。
 * 拖动 1:1 跟手;松手按速度投射落点横向吸到左边或右边、竖向停在落点(临界阻尼弹簧,见 [PipPhysics]);
 * 点一下展开,点 × 或外面收起;需要你时点一下交给 [onAttention](收起并滚到那张卡片)。
 * 展开时左上角「关掉小画面」([onClose]):这个任务结束前只剩右下角一个小按钮([PipUi.closed]),
 * 点它再打开([onReopen]);要你处理时小按钮变橙色、呼吸,点它同样交给 [onAttention]。
 * [reduceMotion] 时(系统关了动画)不做弹簧、缩放和呼吸,直接到位。
 * [topInset]/[bottomInset] 是顶栏和输入框占的像素高度,小窗不会停在它们下面。
 */
@Composable
fun AgentPip(
    pip: PipUi,
    frame: Bitmap?,
    webContent: Boolean,
    reduceMotion: Boolean,
    topInset: Float,
    bottomInset: Float,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onAttention: () -> Unit,
    onClose: () -> Unit = {},
    onReopen: () -> Unit = {},
    /** 放大时右上角:拉满 / 缩回中等大小。 */
    onFull: (Boolean) -> Unit = {},
    /** 拉满时中间的按钮:拉到主屏(在主屏上接管)。 */
    onGrab: () -> Unit = {},
    /** 用户正在小窗里亲手操作副屏。 */
    handControl: Boolean = false,
    /** 画面是黑的,因为这个 App 自己禁止截屏(系统强制,闲晃去不掉);小窗上用文字说清楚。不是为 null。 */
    secureApp: String? = null,
    /** 画面连着全黑又认不出原因(见 TaskCenterState.noPicture):调用方不给画面,这里写一句占位。 */
    noPicture: Boolean = false,
    /** 付款等交接时 App 已挪到主屏由用户操作(副屏是空的):小窗上说一句,不显示成黑屏。 */
    onMain: Boolean = false,
    /** 前台模式下主屏此刻就是闲晃自己:不画自身预览(会无限套娃),只写一句。 */
    selfOnMain: Boolean = false,
    /** 屏上是用户禁用的 App 时它的显示名:不放画面,改成一块占位写明是哪个 App;不是为 null。 */
    blockedApp: String? = null,
    /** 拉满时左上角:谁在操作(状态)和此刻能做的动作(接管 / 交回),见 [PipControl]。 */
    control: PipControl = PipControl.Huanger,
    /** 点了左上角的动作。 */
    onControl: (PipControl.Action) -> Unit = {},
    /** 接管时的触摸:MotionEvent 的动作和画面里 0..1 的相对位置。 */
    onTouch: (action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) -> Unit = { _, _, _, _, _ -> },
    /** 付款验证交在副屏上(0.7.2.0):画面上盖的提示和「完成 / 取消」(见 [PayOnPipBar]);不是为 null。 */
    payPrompt: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fade = if (reduceMotion) tween<Float>(150) else tween(300)
        // 关掉了:只留右下角的小按钮(任务做完那几秒不留)
        AnimatedVisibility(
            pip.visible && pip.closed && pip.mode != PipMode.Done, Modifier.align(Alignment.BottomEnd),
            enter = fadeIn(fade), exit = fadeOut(fade),
        ) {
            val bottom = with(LocalDensity.current) { bottomInset.toDp() }
            ClosedPip(pip.mode == PipMode.NeedsYou, reduceMotion, Modifier.padding(end = 12.dp, bottom = bottom + 12.dp), onReopen, onAttention)
        }
        // 每个小窗自己停在哪(贴边、拖动、弹簧):放在外面,压暗层据此判断「正在拖 / 贴边途中」不缩
        val dock = rememberSaveable(saver = PipDockState.Saver) { PipDockState(Dock.Default) }
        val currentHand by rememberUpdatedState(handControl)
        val currentPip by rememberUpdatedState(pip)
        AnimatedVisibility(pip.visible && !pip.closed && pip.expanded, enter = fadeIn(fade), exit = fadeOut(fade)) {
            PipScrim(bottomInset) {
                if (PipOutsideTap.shouldCollapse(currentPip.expanded, currentHand, dock.free != null)) onCollapse()
            }
        }
        AnimatedVisibility(pip.visible && !pip.closed, enter = fadeIn(fade), exit = fadeOut(if (reduceMotion) tween(150) else tween(500))) {
            val areaWidth = constraints.maxWidth.toFloat()
            val areaHeight = constraints.maxHeight.toFloat()
            val size = rememberPipSize(pip, frame, areaWidth, areaHeight, topInset, bottomInset, reduceMotion)
            val density = LocalDensity.current
            val wPx = with(density) { size.first.toPx() }
            val hPx = with(density) { size.second.toPx() }
            val bounds = PipPhysics.Bounds(areaWidth, areaHeight, wPx, hPx, with(density) { 12.dp.toPx() }, topInset, bottomInset)
            PipWindow(
                pip, PipTone.of(pip.mode), frame, webContent, reduceMotion,
                PipCopy.frameNote(secureApp, onMain, selfOnMain, blockedApp, noPicture), secureApp, blockedApp,
                w = size.first, h = size.second, dock = dock, bounds = bounds,
                targetOf = { d -> bounds.position(d).let { (x, y) -> Offset(x, y) } },
                onExpand = onExpand, onAttention = onAttention,
                onFull = onFull, onGrab = onGrab, onClose = onClose,
                handControl = handControl, control = control, onControl = onControl, onTouch = onTouch,
                caption = payPrompt,
            )
        }
    }
}

/**
 * 付款验证交在副屏小窗上时(0.7.2.0 用户 11-21)盖在画面底部的一条:「请在这里输入支付密码 / 验证指纹」+「取消」「完成」。
 * 不挡中间的密码键盘:只占底部一行,半透明深底白字。「完成」= 交回(晃儿收回控制、小窗恢复原来大小、接着往下做),
 * 「取消」= 这一步不付了(跳过,交回晃儿收尾)。
 */
@Composable
internal fun androidx.compose.foundation.layout.BoxScope.PayOnPipBar(onDone: () -> Unit, onCancel: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    androidx.compose.foundation.layout.Column(
        Modifier.align(Alignment.TopCenter).padding(top = 44.dp, start = 12.dp, end = 12.dp).fillMaxWidth()
            .clip(shape).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.72f)).padding(horizontal = 12.dp, vertical = 10.dp)
            .testTag("pay-on-pip"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(R.string.pay_on_pip_hint), style = HuangerType.Body, color = androidx.compose.ui.graphics.Color.White)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            Text(stringResource(R.string.pay_on_pip_cancel), style = HuangerType.Hint, color = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = 0.6f), RoundedCornerShape(50))
                    .clickable(role = Role.Button, onClick = onCancel).padding(horizontal = 14.dp, vertical = 6.dp).testTag("pay-on-pip-cancel"))
            Text(stringResource(R.string.pay_on_pip_done), style = HuangerType.Hint, color = androidx.compose.ui.graphics.Color.Black,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(androidx.compose.ui.graphics.Color(0xFFFFDDC8))
                    .clickable(role = Role.Button, onClick = onDone).padding(horizontal = 14.dp, vertical = 6.dp).testTag("pay-on-pip-done"))
        }
    }
}

/**
 * 小画面放大时的压暗层:点小窗外面的对话区就调 [onOutsideTap](由调用方按 [PipOutsideTap] 判断缩不缩)。
 * 只旁观、不吞手指([observeTap]):点到的链接、按钮、卡片照常生效,对话列表照常滚。
 * 不盖输入栏:接管开始时小画面会自己放大,这时点发送(插话)要直接发出去。
 */
@Composable
internal fun PipScrim(bottomInset: Float, onOutsideTap: () -> Unit) {
    // (vivo Y37 0.6.14 中间包:「需要你处理」刚出来时点发送没反应)
    val bottom = with(LocalDensity.current) { bottomInset.toDp() }
    val tap by rememberUpdatedState(onOutsideTap)
    Box(Modifier.fillMaxSize().padding(bottom = bottom).testTag(PIP_SCRIM)
        .background(HuangerTheme.colors.floatShadow.copy(alpha = 0.12f)).observeTap { tap() })
}

/**
 * 小窗这一档([PipUi.expanded]/[PipUi.full])的目标大小,带大小动画。大小跟着画面的长宽比走([PipSizing]):
 * 手机游戏和桌面网页都可能横向,按固定的宽度定高度,画面整张放得下;放不下时按比例整体缩小。
 * [maxHeight] 不为 null 时(多屏时一列里分到的高度)再按它压一次。
 */
@Composable
internal fun rememberPipSize(
    pip: PipUi, frame: Bitmap?, areaWidth: Float, areaHeight: Float, topInset: Float, bottomInset: Float, reduceMotion: Boolean,
): Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> {
    val target = pipTargetSize(pip, frame, areaWidth, areaHeight, topInset, bottomInset)
    return animatePipSize(target, reduceMotion)
}

/** 小窗这一档的目标宽高(dp,不带动画)。 */
@Composable
internal fun pipTargetSize(pip: PipUi, frame: Bitmap?, areaWidth: Float, areaHeight: Float, topInset: Float, bottomInset: Float): Pair<Float, Float> {
    val density = LocalDensity.current
    val context = LocalContext.current
    val screenAspect = remember { mainScreenAspect(context) }
    val aspect = pipAspect(frame, screenAspect)
    val margin = with(density) { PipSizing.AREA_MARGIN.dp.toPx() }
    val availableWidth = with(density) { (areaWidth - margin).coerceAtLeast(1f).toDp().value }
    val availableHeight = with(density) { (areaHeight - topInset - bottomInset - margin).coerceAtLeast(1f).toDp().value }
    return PipSizing.target(pip.full, pip.expanded, frame != null && frame.width > frame.height, aspect, availableWidth, availableHeight)
}

/** 画面的高宽比;还没有画面时按主屏(虚拟屏按主屏尺寸建)。 */
internal fun pipAspect(frame: Bitmap?, screenAspect: Float): Float = frame?.let { it.height.toFloat() / it.width } ?: screenAspect

@Composable
internal fun pipScreenAspect(): Float {
    val context = LocalContext.current
    return remember { mainScreenAspect(context) }
}

@Composable
internal fun animatePipSize(target: Pair<Float, Float>, reduceMotion: Boolean): Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> {
    val sizeSpec = if (reduceMotion) snap() else tween<androidx.compose.ui.unit.Dp>(350, easing = Ease)
    val w by animateDpAsState(target.first.dp, sizeSpec, label = "pipW")
    val h by animateDpAsState(target.second.dp, sizeSpec, label = "pipH")
    return w to h
}

/**
 * 小画面关掉后剩下的小按钮:平时写「显示画面」,点了再打开;要你处理时橙色呼吸、写「等你处理」,
 * 点了滚到要你处理的那张卡片(小画面关着也不漏掉要你做的事)。
 */
@Composable
internal fun ClosedPip(needsYou: Boolean, reduceMotion: Boolean, modifier: Modifier, onReopen: () -> Unit, onAttention: () -> Unit) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(50)
    val breath = if (needsYou && !reduceMotion) {
        rememberInfiniteTransition(label = "closedBreathe").animateFloat(
            1f, 0.45f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "closedBreathe",
        ).value
    } else 1f
    val label = stringResource(if (needsYou) R.string.pip_closed_needs_you else R.string.pip_reopen)
    Row(
        modifier.floatShadow(c, shape).background(c.glass, shape)
            .border(if (needsYou) 2.dp else 0.5.dp, if (needsYou) c.warnSolid.copy(alpha = breath) else c.glassEdge, shape)
            .clip(shape)
            .clickable(onClickLabel = label, role = Role.Button) { if (needsYou) onAttention() else onReopen() }
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("pip-closed"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (needsYou) Box(Modifier.size(7.dp).alpha(breath).background(c.warnSolid, CircleShape))
        else Icon(HuangerIcons.Screens, null, Modifier.size(14.dp), tint = c.ink2)
        Text(label, style = HuangerType.Hint, color = if (needsYou) c.warn else c.ink2)
    }
}

/**
 * 一个小窗停在哪:贴哪边 + 竖向比例([corner]),拖动或弹簧途中的像素位置([free],为空表示停在 corner 上)。
 * 单屏和多屏的每块屏各持一份,互不影响。跨配置变化只保存 [corner]。
 */
@androidx.compose.runtime.Stable
internal class PipDockState(initial: Dock) {
    var corner by mutableStateOf(initial)
    var free by mutableStateOf<Offset?>(null)
    var settle: Job? = null
    /** 完成 / 要你处理时为让开卡片挪去的位置和原来的位置(见 [PipPhysics.clearOfCards])。 */
    var liftedTo by mutableStateOf<Dock?>(null)
    var liftedFrom by mutableStateOf<Dock?>(null)

    companion object {
        val Saver = androidx.compose.runtime.saveable.Saver<PipDockState, List<Any>>(
            save = { listOf(it.corner.side.ordinal, it.corner.fraction) },
            restore = { PipDockState(Dock(PipPhysics.Side.entries[it[0] as Int], it[1] as Float)) },
        )
    }
}

/**
 * 一块屏的悬浮小窗本身:单屏([AgentPip])和多屏([ComparisonPips])的每一块都是它,交互完全一样:
 * - 外框紧贴画面(玻璃框只多 3/4dp 内边距),尺寸由调用方按画面比例和三档大小算好传进来([w]/[h]);
 * - 颜色和辉光按 [tone]([PipTone]);
 * - 拖动 1:1 跟手,松手按速度投射落点贴左边或右边([PipPhysics.snap],用这个窗自己的 [bounds]),弹簧归位到 [targetOf];
 * - 点一下放大,放大时要你处理再点就交给 [onAttention];放大后右上角拉满 / 缩回,左上角隐藏;
 *   拉满时左上角是状态 + 接管/交回([PipControl]),[onGrab] 不为 null 时还有拉到主屏;拉满时手指落在画面上就是接管([onTouch])。
 * - 完成、要你处理时停在下半屏的先挪到同侧最上面让开卡片,答完放回([PipPhysics.clearOfCards])。
 */
@Composable
internal fun PipWindow(
    pip: PipUi,
    tone: PipTone,
    frame: Bitmap?,
    webContent: Boolean,
    reduceMotion: Boolean,
    frameNote: String?,
    secureApp: String?,
    blockedApp: String?,
    w: androidx.compose.ui.unit.Dp,
    h: androidx.compose.ui.unit.Dp,
    dock: PipDockState,
    bounds: PipPhysics.Bounds,
    /** 停在 [Dock] 上时窗的左上角(多屏时已按 [PipArrangement] 排开)。 */
    targetOf: (Dock) -> Offset,
    onExpand: () -> Unit,
    onAttention: () -> Unit,
    onFull: (Boolean) -> Unit,
    onGrab: (() -> Unit)?,
    onClose: () -> Unit,
    handControl: Boolean = false,
    control: PipControl = PipControl.Huanger,
    onControl: (PipControl.Action) -> Unit = {},
    onTouch: (Int, Float, Float, Long, Long) -> Unit = { _, _, _, _, _ -> },
    /** 小窗测试标记;多屏时每块屏带上自己的序号。 */
    tag: String = "pip-window",
    /** 盖在画面上的说明(多屏时写平台名和状态);单屏没有。 */
    caption: (@Composable androidx.compose.foundation.layout.BoxScope.() -> Unit)? = null,
) {
    val currentBounds by rememberUpdatedState(bounds)
    val currentTarget by rememberUpdatedState(targetOf)
    val motionOff by rememberUpdatedState(reduceMotion)
    val expanded by rememberUpdatedState(pip.expanded)
    val expand by rememberUpdatedState(onExpand)
    val needsYou by rememberUpdatedState(tone == PipTone.NeedsYou)
    val attend by rememberUpdatedState(onAttention)
    val scope = rememberCoroutineScope()

    /** 从 [start] 以速度 (vx, vy) 弹到 [c];关了动画时直接到位。 */
    fun springTo(c: Dock, start: Offset, vx: Float, vy: Float) {
        dock.settle?.cancel()
        dock.corner = c
        if (motionOff) {
            dock.free = null
            return
        }
        dock.settle = scope.launch {
            val spring = PipPhysics.Spring()
            var mx = PipPhysics.Motion(start.x, vx)
            var my = PipPhysics.Motion(start.y, vy)
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val dt = (now - last) / 1e9f
                last = now
                val t = currentTarget(c)
                mx = spring.step(mx, t.x, dt)
                my = spring.step(my, t.y, dt)
                dock.free = Offset(mx.position, my.position)
                if (spring.settled(mx, t.x) && spring.settled(my, t.y)) break
            }
            dock.free = null
        }
    }

    fun release(vx: Float, vy: Float) {
        val start = dock.free ?: return
        springTo(PipPhysics.snap(start.x, start.y, vx, vy, currentBounds), start, vx, vy)
    }

    // 完成时如果停在下半屏,先挪到同侧最上面,免得盖住刚出来的结果卡片
    // 要你处理(决策卡、提问卡)时也一样让开卡片;答完、用户没拖过就放回原处(见 PipPhysics.clearOfCards)
    LaunchedEffect(tone, pip.expanded) {
        fun here() = dock.free ?: currentTarget(dock.corner)
        if (tone == PipTone.Done) {
            dock.liftedTo = null; dock.liftedFrom = null
            if (dock.corner.fraction < 0.5f) return@LaunchedEffect
            springTo(dock.corner.copy(fraction = 0f), here(), 0f, 0f)
            return@LaunchedEffect
        }
        val needs = tone == PipTone.NeedsYou
        PipPhysics.clearOfCards(needs, pip.expanded, dock.corner)?.let { up ->
            dock.liftedFrom = dock.corner; dock.liftedTo = up
            springTo(up, here(), 0f, 0f)
            return@LaunchedEffect
        }
        PipPhysics.backFromCards(needs, dock.corner, dock.liftedTo, dock.liftedFrom)?.let { back -> springTo(back, here(), 0f, 0f) }
        if (!needs) { dock.liftedTo = null; dock.liftedFrom = null }
    }

    val pos = dock.free ?: targetOf(dock.corner)
    val outer = RoundedCornerShape(if (pip.expanded) 26.dp else 16.dp)
    val inner = RoundedCornerShape(if (pip.expanded) 22.dp else 13.dp)
    val glow = tone.glow
    val breath = if (glow.breathing && !reduceMotion) {
        rememberInfiniteTransition(label = "breathe").animateFloat(
            1f, 0.55f, infiniteRepeatable(tween(1000), RepeatMode.Reverse), label = "breathe",
        ).value
    } else 1f
    val glowColor = tone.color(HuangerTheme.colors)

    Box(Modifier.offset { IntOffset(pos.x.roundToInt(), pos.y.roundToInt()) }) {
        if (glow.halo && glowColor != null) {
            // 光晕:色块比窗口大一圈,模糊后自然淡出到全透明。
            // 模糊层四周要留出比模糊半径大的空白,否则光晕在层边缘被硬切掉(安卓 12 以下不模糊,只是一圈淡橙色)
            val room = 28.dp
            Box(
                Modifier.offset(-room, -room).size(w + room * 2, h + room * 2).alpha(breath)
                    .blur(12.dp, BlurredEdgeTreatment.Unbounded)
                    .padding(room - 6.dp)
                    .background(glowColor.copy(alpha = 0.6f), outer)
                    .testTag("$tag-halo"),
            )
        }
        Box(
            Modifier.testTag(tag).size(w, h)
                .alpha(glow.windowAlpha)
                .floatShadow(HuangerTheme.colors, outer)
                .background(HuangerTheme.colors.glass, outer)
                .border(0.5.dp, HuangerTheme.colors.glassEdge, outer)
                .pointerInput(pip.full) {
                    // 拉满时画面占满可用空间,不拖动;手指交给画面(接管时转发到副屏)
                    if (pip.full) return@pointerInput
                    val tracker = VelocityTracker()
                    // 自己数位移而不用 detectDragGestures:越过触摸阈值时把阈值内的那段也补上,
                    // 窗口始终保持按下时的抓取位置,真正 1:1 跟手
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val origin = dock.free ?: currentTarget(dock.corner)
                        var total = Offset.Zero
                        var dragging = false
                        tracker.resetTracking()
                        tracker.addPosition(down.uptimeMillis, origin + down.position)
                        while (true) {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            total += change.positionChange()
                            if (!dragging && total.getDistance() > viewConfiguration.touchSlop) {
                                dragging = true
                                dock.settle?.cancel()
                            }
                            if (dragging) {
                                change.consume()
                                dock.free = origin + total
                                tracker.addPosition(change.uptimeMillis, origin + down.position + total)
                            }
                        }
                        if (dragging) tracker.calculateVelocity().let { v -> release(v.x, v.y) }
                    }
                }
                // 小窗时点一下总是放大(要你处理时也一样,否则收起后再也放不大);已放大时要你处理才去处理
                .pointerInput(pip.full) { if (!pip.full) detectTapGestures { if (!expanded) expand() else if (needsYou) attend() } }
                .padding(if (pip.expanded) 4.dp else 3.dp),
        ) {
            Box(Modifier.fillMaxSize().clip(inner).background(HuangerTheme.colors.surface)) {
                if (frame != null) {
                    val image = remember(frame) { frame.asImageBitmap() }
                    val fw = frame.width.toFloat()
                    val fh = frame.height.toFloat()
                    val touch by rememberUpdatedState(onTouch)
                    Image(image, stringResource(R.string.pip_screen), Modifier.testTag("pip-frame").fillMaxSize()
                        // 拉满时手指落在画面上:一碰就算接管(人机互斥),按画面实际显示区域换算成 0..1 转发到副屏
                        .then(if (pip.full && !webContent) Modifier.pointerInput(fw, fh) {
                            awaitEachGesture {
                                val scale = minOf(size.width / fw, size.height / fh)
                                val ox = (size.width - fw * scale) / 2f
                                val oy = (size.height - fh * scale) / 2f
                                fun rel(p: Offset) = ((p.x - ox) / (fw * scale)).coerceIn(0f, 1f) to ((p.y - oy) / (fh * scale)).coerceIn(0f, 1f)
                                val down = awaitFirstDown(requireUnconsumed = false)
                                down.consume()
                                val downAt = android.os.SystemClock.uptimeMillis()
                                rel(down.position).let { (x, y) -> touch(android.view.MotionEvent.ACTION_DOWN, x, y, downAt, downAt) }
                                var last = down.position
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    change.consume()
                                    last = change.position
                                    val now = android.os.SystemClock.uptimeMillis()
                                    if (!change.pressed) {
                                        rel(last).let { (x, y) -> touch(android.view.MotionEvent.ACTION_UP, x, y, downAt, now) }
                                        return@awaitEachGesture
                                    }
                                    rel(last).let { (x, y) -> touch(android.view.MotionEvent.ACTION_MOVE, x, y, downAt, now) }
                                }
                                val now = android.os.SystemClock.uptimeMillis()
                                rel(last).let { (x, y) -> touch(android.view.MotionEvent.ACTION_CANCEL, x, y, downAt, now) }
                            }
                        } else Modifier),
                        alignment = Alignment.Center, contentScale = ContentScale.Fit)
                    // 画面全黑是那个 App 自己禁止截屏(系统强制),或 App 已挪到主屏:盖一行字说清楚,不显示成闲晃的黑屏
                    // 字底下垫一层半透明黑:画面是浅色(或没合成出内容、显示成小窗底色)时白字也看得见
                    if (frameNote != null) Text(frameNote, style = HuangerType.Hint, color = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.testTag("pip-secure-note").align(Alignment.Center).padding(if (pip.expanded) 20.dp else 6.dp)
                            .clip(RoundedCornerShape(8.dp)).background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 4.dp))
                } else if (frameNote != null && !(pip.full && handControl)) {
                    Text(frameNote, style = HuangerType.Hint, color = HuangerTheme.colors.ink2,
                        modifier = Modifier.testTag(if (blockedApp != null) "pip-blocked-note" else "pip-secure-note").align(Alignment.Center).padding(if (pip.expanded) 20.dp else 6.dp))
                } else if (pip.full && handControl) {
                    // 画面拿不到(多半是那个 App 自己禁止截屏):说清楚是哪个 App,这一步挪到主屏完成。闲晃自己不盖黑
                    androidx.compose.foundation.layout.Column(
                        Modifier.align(Alignment.Center).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        // 屏上是用户禁用的 App 时照实写是它(不放画面),不说成「截不到画面」
                        Text(if (blockedApp != null) PipCopy.blockedHint(blockedApp) else PipCopy.secureHint(secureApp), style = HuangerType.Hint, color = HuangerTheme.colors.ink2)
                        if (onGrab != null) Text(stringResource(R.string.pip_secure_action), style = HuangerType.Hint, color = HuangerTheme.colors.warn,
                            modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onGrab).padding(horizontal = 12.dp, vertical = 6.dp))
                    }
                }
                caption?.invoke(this)
            }
            if (pip.expanded) {
                // 左上角:中等大小时是隐藏(关掉这个任务的小画面,只剩右下角的小按钮);拉满时是状态 + 接管/交回 + 拉到主屏
                // 右上角:拉满 / 缩回中等大小(不接管)
                if (pip.full) {
                    // 最大化:左上角先是状态(谁在操作,只显示),再是此刻能做的那一个动作(接管 / 交回),旁边是拉到主屏
                    Row(
                        Modifier.align(Alignment.TopStart).padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PipOperatorChip(control.operator, control.recordedSteps)
                        // 录制时步数还不够生成路书:点「录完了」先问一句,不直接结束(用户反馈 XH4-003)
                        var confirmShort by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                        PipActionButton(control.action) {
                            val n = control.recordedSteps
                            if (control.action == PipControl.Action.FinishRecording && n != null && n < ai.xianhuang.agent.core.routebook.RoutebookRules.MIN_STEPS) confirmShort = true
                            else onControl(control.action)
                        }
                        if (confirmShort) RecordingTooShortDialog(control.recordedSteps ?: 0,
                            onKeep = { confirmShort = false },
                            onFinish = { confirmShort = false; onControl(control.action) })
                        if (onGrab != null) PipGrabButton(onGrab)
                    }
                } else {
                    val hideLabel = stringResource(R.string.pip_close)
                    Box(
                        Modifier.align(Alignment.TopStart).padding(6.dp).size(26.dp)
                            .floatShadow(HuangerTheme.colors, CircleShape).background(HuangerTheme.colors.glass, CircleShape).clip(CircleShape)
                            .clickable(onClickLabel = hideLabel, onClick = onClose)
                            .testTag("pip-close"),
                        contentAlignment = Alignment.Center,
                    ) { Icon(HuangerIcons.EyeOff, hideLabel, Modifier.size(13.dp), tint = HuangerTheme.colors.ink) }
                }
                val sizeLabel = stringResource(if (pip.full) R.string.pip_shrink else R.string.pip_full)
                // 放大/缩小:只有两个直角线条(图 2 的样式),浅色半透明底,颜色随系统深浅色
                Box(
                    Modifier.align(Alignment.TopEnd).padding(6.dp).size(28.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(HuangerTheme.colors.surface.copy(alpha = 0.55f))
                        .clickable(onClickLabel = sizeLabel) { onFull(!pip.full) }
                        .testTag("pip-size"),
                    contentAlignment = Alignment.Center,
                ) { Icon(if (pip.full) HuangerIcons.Minimize else HuangerIcons.Maximize, sizeLabel, Modifier.size(16.dp), tint = HuangerTheme.colors.ink.copy(alpha = 0.85f)) }
            }
        }
        // 边框光画在玻璃框外沿
        if (glowColor != null) Box(Modifier.size(w, h).border(glow.widthDp.dp, glowColor.copy(alpha = glowColor.alpha * breath), outer).testTag("$tag-glow"))
    }
}

/**
 * 拉满时左上角的状态:谁在操作副屏。只显示,不能点。
 * 晃儿在操作:品牌色圆点、正文色字;你在操作:提示色圆点和描边、提示色字(浅色、深色主题各取自己的那套颜色)。
 */
@Composable
private fun PipOperatorChip(operator: PipControl.Operator, recordedSteps: Int? = null) {
    val c = HuangerTheme.colors
    val you = operator == PipControl.Operator.You
    val shape = RoundedCornerShape(50)
    // 录制路书时:写明是你在亲手示范、已录几步,不和「交给晃儿」混
    val text = if (you && recordedSteps != null) stringResource(R.string.pip_recording_you, recordedSteps)
        else stringResource(if (you) R.string.pip_operator_you else R.string.pip_operator_huanger)
    Row(
        Modifier.height(26.dp)
            .floatShadow(c, shape)
            .background(c.glass, shape)
            .border(if (you) 1.dp else 0.5.dp, if (you) c.warnSolid else c.glassEdge, shape)
            .padding(horizontal = 9.dp)
            .testTag("pip-operator"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(Modifier.size(7.dp).background(if (you) c.warnSolid else c.accent, CircleShape))
        Text(text, style = HuangerType.Hint, color = if (you) c.warn else c.ink)
    }
}

/** 拉满时状态旁边的动作:晃儿在操作时「接管」(浅底按钮),你在操作时「交回」(品牌色实心按钮)。 */
@Composable
private fun PipActionButton(action: PipControl.Action, onClick: () -> Unit) {
    val c = HuangerTheme.colors
    val takeOver = action == PipControl.Action.TakeOver
    val shape = RoundedCornerShape(50)
    val label = stringResource(when {
        takeOver -> R.string.pip_hand_control
        action == PipControl.Action.FinishRecording -> R.string.pip_finish_recording
        else -> R.string.pip_hand_back
    })
    val tint = if (takeOver) c.ink else c.onAccent
    Row(
        Modifier.height(26.dp)
            .floatShadow(c, shape)
            .background(if (takeOver) c.glass else c.accent, shape)
            .border(0.5.dp, if (takeOver) c.glassEdge else c.accent, shape)
            .clip(shape)
            .clickable(onClickLabel = label, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp)
            .testTag("pip-hand-control"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(if (takeOver) HuangerIcons.Hand else HuangerIcons.Robot, null, Modifier.size(14.dp), tint = tint)
        Text(label, style = HuangerType.Hint, color = tint)
    }
}

/**
 * 拉满时动作旁边的「全屏」(放大到前台,把副屏上的 App 拉到主屏):图标和字并排(0.7.2.7,以前只有图标看不出是干嘛的)。
 * 无障碍读出来的名字就是这个字(图标不另读),点了做什么用 [R.string.pip_take_over] 说清楚。
 */
@Composable
private fun PipGrabButton(onGrab: () -> Unit) {
    val c = HuangerTheme.colors
    val shape = RoundedCornerShape(50)
    val label = stringResource(R.string.pip_take_over_label)
    val action = stringResource(R.string.pip_take_over)
    Row(
        Modifier.height(26.dp)
            .floatShadow(c, shape)
            .background(c.glass, shape)
            .border(0.5.dp, c.glassEdge, shape)
            .clip(shape)
            .clickable(onClickLabel = action, role = Role.Button, onClick = onGrab)
            .padding(horizontal = 10.dp)
            .testTag("pip-take-over"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(HuangerIcons.TakeOver, null, Modifier.size(14.dp), tint = c.ink)
        Text(label, style = HuangerType.Hint, color = c.ink, maxLines = 1)
    }
}

/** 录制路书时步数还不够就点了「录完了」:说清楚现在结束不会生成路书,默认继续录。 */
@Composable
private fun RecordingTooShortDialog(steps: Int, onKeep: () -> Unit, onFinish: () -> Unit) {
    ai.xianhuang.agent.ui.components.AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.rec_too_short_title)) },
        text = { Text(stringResource(R.string.rec_too_short_body, steps, ai.xianhuang.agent.core.routebook.RoutebookRules.MIN_STEPS)) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onKeep, Modifier.testTag("rec-too-short-keep")) { Text(stringResource(R.string.rec_too_short_keep)) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onFinish, Modifier.testTag("rec-too-short-finish")) { Text(stringResource(R.string.rec_too_short_finish)) }
        },
    )
}
