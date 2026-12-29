package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.task.ComparisonScreen
import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.PipPhysics.Dock
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 同时比价时小窗上写的状态(纯函数)。怎么摆见 [PipArrangement],大小见 [PipSizing]。 */
object ComparisonLayout {
    /** 小窗上写的状态。 */
    fun statusText(s: ComparisonStatus, general: Boolean = false): String = tr(statusRes(s, general))

    /** 「没比完」只用于比价;[general](phone_parallel_run 办别的事)时写「没办完」。 */
    fun statusRes(s: ComparisonStatus, general: Boolean = false): Int = when (s) {
        ComparisonStatus.Running -> R.string.comparison_status_running
        ComparisonStatus.Retrying -> R.string.comparison_status_retrying
        ComparisonStatus.Done -> R.string.comparison_status_done
        ComparisonStatus.Unfinished -> if (general) R.string.comparison_status_unfinished_task else R.string.comparison_status_unfinished
    }

    /** 一块屏小窗左上角的状态和动作:用户在这块屏上操作时「你在操作 / 交回」,否则「晃儿在操作 / 接管」(同单屏 [PipControl])。 */
    fun control(handControl: Boolean): PipControl =
        if (handControl) PipControl(PipControl.Operator.You, PipControl.Action.HandBackFromPip) else PipControl.Huanger

    /**
     * 点了某块屏(收起时点一下 = 放大)后每块屏的大小档:同一时刻只放大一块(放大另一块时原来那块收起),
     * 保证几块屏都放得下、互不压住;拉满跟着放大走。
     */
    fun expand(states: Map<Int, PipUi>, id: Int): Map<Int, PipUi> =
        states.mapValues { (k, v) -> if (k == id) v.copy(expanded = true) else v.copy(expanded = false, full = false) }

    /**
     * 一块屏画面上盖的那行字:和单屏同一套 [PipCopy.frameNote](App 自己禁止截屏时说是它禁的、拉到主屏后说在主屏上);
     * 都不是、又还没有画面时写「还没有画面」。
     */
    fun frameNote(hasFrame: Boolean, secureApp: String?, onMain: Boolean): String? =
        PipCopy.frameNote(secureApp, onMain) ?: if (!hasFrame) tr(R.string.comparison_strip_no_frame) else null

    /**
     * 这块屏给不给「拉到主屏」(B4,XIAN-451):每块屏随时都给——黑屏(App 自己禁止截屏)的、普通画面的都能拉到手机主屏亲手操作,
     * 只停这块屏的子任务(正在做的那一步做完再挪)。一次只拉一个,已经有一块屏的 App 在主屏上时谁都不给。
     * [secureApp] 只决定画面上盖不盖黑屏提示,不再决定给不给按钮。
     */
    @Suppress("UNUSED_PARAMETER")
    fun grabbable(secureApp: String?, anyOnMain: Boolean): Boolean = !anyOnMain
}

/**
 * 同时比价 / 并行办事时的 N 个悬浮小窗:每块屏一个,和单屏小窗是同一个组件([PipWindow]),交互完全一样——
 * 外框紧贴画面、三档大小(收起 / 放大 / 拉满)、拖动贴左右边、状态色和辉光([PipTone])、拉满后接管 / 交回、一碰画面就接管。
 * 每块屏的大小档、贴边位置、接管各自独立;几块屏怎么排开不互相压住见 [PipArrangement]。
 * 每个小窗下沿写平台名和状态(进行中、重试中、已完成、没比完;办别的事时是没办完)。
 */
@Composable
fun ComparisonPips(
    screens: List<ComparisonScreen>,
    topInset: Float,
    bottomInset: Float,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    onControl: (displayId: Int, PipControl.Action) -> Unit = { _, _ -> },
    onTouch: (displayId: Int, action: Int, x: Float, y: Float, downTime: Long, eventTime: Long) -> Unit = { _, _, _, _, _, _ -> },
    /** 某块屏点「拉到主屏」:把那块屏的 App 拉到手机主屏,只停那块屏的子任务(每块屏都能拉,见 [ComparisonLayout.grabbable])。 */
    onGrab: ((displayId: Int) -> Unit)? = null,
    /** 测试用:每块屏开始时的大小档;不给时都收起。 */
    initial: Map<Int, PipUi> = emptyMap(),
) {
    if (screens.size < 2) return
    val density = LocalDensity.current
    val states = remember { mutableStateMapOf<Int, PipUi>().apply { putAll(initial) } }
    val docks = remember { mutableMapOf<Int, PipDockState>() }
    val hidden = remember { mutableStateMapOf<Int, Boolean>() }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val areaW = constraints.maxWidth.toFloat()
        val areaH = constraints.maxHeight.toFloat()
        val margin = with(density) { 12.dp.toPx() }
        val gap = with(density) { 8.dp.toPx() }
        val area = PipArrangement.Area(areaW, areaH, margin, topInset, bottomInset, gap)
        val fade = if (reduceMotion) tween<Float>(150) else tween(300)
        val screenAspect = pipScreenAspect()

        // 每块屏此刻的画面、状态、大小档
        val frames = screens.map { s -> s.frames.collectAsState().value }
        val statuses = screens.map { s -> s.status.collectAsState().value }
        val hands = screens.map { s -> s.handControl.collectAsState().value }
        val secures = screens.map { s -> s.secureApp.collectAsState().value }
        val mains = screens.map { s -> s.onMain.collectAsState().value }
        val anyOnMain = mains.any { it }
        val ids = screens.map { it.displayId }
        fun stateOf(i: Int): PipUi = (states[ids[i]] ?: PipUi()).copy(visible = true, mode = when (PipTone.of(statuses[i], hands[i])) {
            PipTone.NeedsYou -> PipMode.NeedsYou
            PipTone.Done -> PipMode.Done
            else -> PipMode.Running
        })
        val shown = screens.indices.filter { hidden[ids[it]] != true }
        val fullIndex = shown.firstOrNull { stateOf(it).full }
        // 拉满的那一块独占整块区域,其他这时不画
        val laid = if (fullIndex != null) listOf(fullIndex) else shown
        val dockOf = { i: Int -> docks.getOrPut(ids[i]) { PipDockState(Dock.Default) } }

        // 目标大小(dp)→ 排布(像素)→ 带动画的实际大小
        val targets = laid.map { i -> pipTargetSize(stateOf(i), frames[i], areaW, areaH, topInset, bottomInset) }
        fun itemsFor(sizes: List<Pair<Float, Float>>, override: Pair<Int, Dock>? = null) = laid.mapIndexed { k, i ->
            val st = stateOf(i)
            val (w, h) = sizes[k]
            val wPx = with(density) { w.dp.toPx() }
            val hPx = with(density) { h.dp.toPx() }
            val aspect = pipAspect(frames[i], screenAspect)
            val insetPx = with(density) { PipSizing.inset(st.expanded || st.full).dp.toPx() }
            PipArrangement.Item(if (override?.first == i) override.second else dockOf(i).corner, wPx, hPx, aspect, insetPx, st.expanded)
        }
        val plan = PipArrangement.plan(itemsFor(targets), area)
        val animated = laid.mapIndexed { k, i ->
            key(ids[i]) { animatePipSize(with(density) { plan[k].w.toDp().value } to with(density) { plan[k].h.toDp().value }, reduceMotion) }
        }
        val animatedDp = animated.map { (w, h) -> w.value to h.value }
        /** 第 [i] 块停在 [d] 时的左上角:按 [d] 重新分边(用目标大小),再按此刻动画中的大小排开。 */
        fun targetOf(i: Int, d: Dock): Offset {
            val k = laid.indexOf(i)
            if (k < 0) return Offset.Zero
            val sidesNow = PipArrangement.plan(itemsFor(targets, i to d), area).map { it.side }
            return PipArrangement.positions(itemsFor(animatedDp, i to d), sidesNow, area)[k].let { (x, y) -> Offset(x, y) }
        }

        // 放大时的压暗层:点小窗外面的对话区,放大的都缩回小档(和单屏同一套,见 PipOutsideTap);
        // 正在接管的那块不缩,有屏在拖动 / 贴边途中时都不缩
        val anyExpanded = laid.any { stateOf(it).expanded }
        val currentHands by rememberUpdatedState(ids.zip(hands).toMap())
        AnimatedVisibility(anyExpanded, enter = fadeIn(fade), exit = fadeOut(fade)) {
            PipScrim(bottomInset) {
                val moving = docks.values.any { it.free != null }
                states.putAll(PipOutsideTap.collapseAll(ids.associateWith { states[it] ?: PipUi() }, currentHands, moving))
            }
        }
        // 关掉了的:右下角一个小按钮,点它全部再打开;关着的那块屏被接管时变橙色
        val anyHidden = screens.indices.any { hidden[ids[it]] == true }
        AnimatedVisibility(anyHidden, Modifier.align(Alignment.BottomEnd), enter = fadeIn(fade), exit = fadeOut(fade)) {
            val bottom = with(density) { bottomInset.toDp() }
            ClosedPip(screens.indices.any { hidden[ids[it]] == true && hands[it] }, reduceMotion,
                Modifier.padding(end = 12.dp, bottom = bottom + 12.dp), onReopen = { hidden.clear() }, onAttention = { hidden.clear() })
        }

        laid.forEachIndexed { k, i ->
            val s = screens[i]
            val id = s.displayId
            key(id) {
                val st = stateOf(i)
                val tone = PipTone.of(statuses[i], hands[i])
                val (w, h) = animated[k]
                val bounds = PipPhysics.Bounds(areaW, areaH, with(density) { w.toPx() }, with(density) { h.toPx() }, margin, topInset, bottomInset)
                val frameNote = ComparisonLayout.frameNote(frames[i] != null, secures[i], mains[i])
                PipWindow(
                    st, tone, frames[i], webContent = false, reduceMotion = reduceMotion,
                    frameNote = frameNote, secureApp = secures[i], blockedApp = null,
                    w = w, h = h, dock = dockOf(i), bounds = bounds, targetOf = { d -> targetOf(i, d) },
                    onExpand = { states.putAll(ComparisonLayout.expand(ids.associateWith { states[it] ?: PipUi() }, id)) },
                    // 「要你处理」时点放大的小窗:单屏是收起并滚到要你处理的卡片;多屏里这只会是用户正在接管那块,
                    // 点它里面不收起(点屏幕内部不触发缩小)
                    onAttention = { if (!hands[i]) states[id] = (states[id] ?: PipUi()).copy(expanded = false, full = false) },
                    onFull = { on -> states[id] = (states[id] ?: PipUi()).copy(expanded = true, full = on) },
                    // 每块屏都给「拉到主屏」(XIAN-451):只拉这一个 App,只停这块屏的子任务(正在做的那一步做完再挪),
                    // 交回后挪回原屏接着做;一次只拉一个。黑屏的照旧盖一行提示
                    onGrab = if (onGrab != null && ComparisonLayout.grabbable(secures[i], anyOnMain)) ({ onGrab(id) }) else null,
                    onClose = { hidden[id] = true; states[id] = (states[id] ?: PipUi()).copy(expanded = false, full = false) },
                    handControl = hands[i], control = ComparisonLayout.control(hands[i]),
                    onControl = { a -> onControl(id, a) },
                    onTouch = { a, x, y, d, e -> onTouch(id, a, x, y, d, e) },
                    tag = "comparison-pip-$i",
                    caption = { ComparisonCaption(s.label, statuses[i], s.general, tone, st.expanded) },
                )
            }
        }
    }
}

/** 小窗下沿的平台名和状态:玻璃底,浅色、深色主题各取自己的颜色;状态字和边框光同一种颜色。 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ComparisonCaption(label: String, status: ComparisonStatus, general: Boolean, tone: PipTone, expanded: Boolean) {
    val c = HuangerTheme.colors
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(c.glass)
            .padding(horizontal = if (expanded) 8.dp else 4.dp, vertical = 2.dp),
    ) {
        Text(label, color = c.ink, fontSize = if (expanded) 12.sp else 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(ComparisonLayout.statusText(status, general), color = tone.textColor(c), fontSize = if (expanded) 11.sp else 9.sp, maxLines = 1)
    }
}

/** 对话页读多屏接管状态用。 */
internal object ComparisonHandsUi {
    /** 有没有一块屏此刻是用户在操作(每块屏的接管状态各是一个流,合成一个来读)。 */
    @Composable
    fun anyHandControl(screens: List<ComparisonScreen>): Boolean {
        val flow = remember(screens) {
            if (screens.isEmpty()) kotlinx.coroutines.flow.flowOf(false)
            else kotlinx.coroutines.flow.combine(screens.map { it.handControl }) { all -> all.any { it } }
        }
        return flow.collectAsState(initial = screens.any { it.handControl.value }).value
    }
}

/**
 * 多屏小窗跟着哪段对话出(0.7.0.3):多屏是显示中那个任务的,只在它所属的对话([owner])里画;
 * 切到别的对话、新建对话([current] 不同或还没有编号)时不画,切回来照常。[known] 为 false(没接上归属,测试/旧调用)时照旧全画。
 */
internal object ComparisonOwner {
    fun <T> screensFor(screens: List<T>, owner: String?, current: String?, known: Boolean = true): List<T> = when {
        screens.isEmpty() || !known -> screens
        owner != null && owner == current -> screens
        else -> emptyList()
    }
}
