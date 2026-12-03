package ai.xianhuang.agent.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.launch

/**
 * 业务页(发现、安排、晃友、我的和它们的子页面)上右滑打开左边侧栏(0.6.16.1)。
 *
 * 和对话页的区别:业务页里横向手势多(地图、横向列表、轮播、页签、RN 页的横向滚动),所以只认从左边缘起手、
 * 往右为主的滑动;页面里能横向滚的先自己处理:
 * - 在 Main 阶段(子组件之后)看,Compose 的横向列表、Pager 滚动时吃掉了位移,这里就放手;
 * - RN 页和地图是原生 View:地图一按下就 requestDisallowIntercept,RN 横向滚动过了 View 的触摸阈值也会,
 *   之后的位移在 Initial 阶段就被吃掉,这里也放手;为了让它们先抢到,这里要多走一段([ClaimSlops] 倍阈值)才认。
 * 系统返回手势占着屏幕最边上那一条(systemGestures 左边距),边缘区从那条的内侧再往里 [EdgeWidthDp]。
 * 认定以后整段手势归侧栏(吃掉位移,下面的 View 收到取消),之后侧栏跟手出来(0.6.18,见 [FollowDrawerState]),
 * 抬手时过半打开、没过关上,和对话页同一套。
 */
internal object DrawerEdgeSwipe {
    /** 系统返回手势区内侧再往里多宽算「左边缘」。 */
    const val EdgeWidthDp = 48f
    /** 抬手时往右至少这么远才打开侧栏(和对话页 64dp 一致)。 */
    const val OpenDistanceDp = 64f
    /** 往右走过几倍触摸阈值才认作开侧栏(先让原生 View 抢)。 */
    const val ClaimSlops = 2f

    enum class Verdict { Pending, Claim, Reject }

    /**
     * 起手位置在不在左边缘区(LTR 的 x;RTL 时调用方先换算成离起始边的距离)。
     * 落在系统返回手势那一条([systemInset])里的不算(XH8-023):那一滑是系统返回。系统认出返回后取消触摸,
     * Compose 把取消当成抬手,以前侧栏按甩的速度打开,手势返回完侧栏却拉开了,和按返回键不一样。
     */
    fun startsAtEdge(startFromStart: Float, systemInset: Float, edgeWidth: Float): Boolean =
        startFromStart >= systemInset && startFromStart <= systemInset + edgeWidth

    /**
     * 到目前为止的位移(往起始边相反方向为正)要不要认作开侧栏:往回、往竖直方向为主就放弃;
     * 往右过了 [claimDistance] 且横向占主导就认。
     */
    fun judge(dx: Float, dy: Float, slop: Float, claimDistance: Float): Verdict = when {
        abs(dy) > slop && abs(dy) > abs(dx) -> Verdict.Reject
        dx < -slop -> Verdict.Reject
        dx >= claimDistance && dx > abs(dy) * 2 -> Verdict.Claim
        else -> Verdict.Pending
    }

    fun shouldOpen(dx: Float, openDistance: Float): Boolean = dx >= openDistance

    /**
     * 刚一滑就跟手(0.6.18.1):还没认定之前,只要这一下往打开的方向、横向不小于竖向,抽屉就先跟着手指出来;
     * 之后被放弃(竖着滑、往回、被页面里的横向滚动吃掉)时抽屉直接收回去。
     */
    fun startsFollowing(dx: Float, dy: Float): Boolean = dx > 0f && dx >= abs(dy)
}

/**
 * 副屏接管期间关掉拉抽屉的横滑(0.7.2.7 用户反馈):拉满的小窗里亲手操作副屏时,对话页的 [chatSwipeFollow]
 * 在 Initial 阶段(小窗之前)就看到横滑,一左滑/右滑就把历史记录或侧栏拉出来,抢了副屏上的滑动。
 * 接管中([userOperating] 为真)整段横滑都归小窗;交回后照旧。没接管时行为一点不变。
 */
internal object TakeoverSwipeLock {
    /** 用户此刻在副屏上亲手操作:单屏小窗接管、多屏某块屏接管、付款验证交在小窗上(用户在小窗里输密码)。 */
    fun userOperating(handControl: Boolean, screenHandControl: Boolean, payOnPip: Boolean): Boolean =
        handControl || screenHandControl || payOnPip

    /** 横滑拉侧栏 / 历史记录开不开。 */
    fun swipeEnabled(userOperatingPip: Boolean): Boolean = !userOperatingPip
}

/** 左边缘右滑跟手拉出侧栏 [drawer],见 [DrawerEdgeSwipe]。 */
@Composable
internal fun Modifier.drawerEdgeSwipe(enabled: Boolean, drawer: FollowDrawerState, reduceMotion: Boolean): Modifier {
    if (!enabled) return this
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val density = LocalDensity.current
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val insets = WindowInsets.systemGestures
    val slop = LocalViewConfiguration.current.touchSlop
    val systemInset = (if (ltr) insets.getLeft(density, LayoutDirection.Ltr) else insets.getRight(density, LayoutDirection.Ltr)).toFloat()
    val edge = with(density) { DrawerEdgeSwipe.EdgeWidthDp.dp.toPx() }
    val claim = slop * DrawerEdgeSwipe.ClaimSlops
    return this.pointerInput(ltr, systemInset, edge, slop) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
            val fromStart = if (ltr) down.position.x else size.width - down.position.x
            if (!DrawerEdgeSwipe.startsAtEdge(fromStart, systemInset, edge)) return@awaitEachGesture
            var dx = 0f
            var dy = 0f
            var claimed = false
            var following = false
            val vt = androidx.compose.ui.input.pointer.util.VelocityTracker()
            vt.addPosition(down.uptimeMillis, down.position)
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Main)
                val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
                recordHistorical(vt, change, true, change.previousPosition.x, change.previousPosition.y)
                vt.addPosition(change.uptimeMillis, change.position)
                if (!change.pressed) {
                    val v = vt.calculateVelocity().x.let { if (ltr) it else -it }
                    if (claimed || following) scope.launch { drawer.releaseWithVelocity(reduceMotion, v) }
                    return@awaitEachGesture
                }
                // 下面的横向滚动(Compose 列表、地图、RN 横向滚动)先吃掉了:归它们
                if (!claimed && change.isConsumed) { if (following) scope.launch { drawer.snapTo(DrawerValue.Closed) }; return@awaitEachGesture }
                val d = change.positionChange()
                val step = if (ltr) d.x else -d.x
                dx += step
                dy += d.y
                if (!claimed) {
                    when (DrawerEdgeSwipe.judge(dx, dy, slop, claim)) {
                        DrawerEdgeSwipe.Verdict.Reject -> { if (following) scope.launch { drawer.snapTo(DrawerValue.Closed) }; return@awaitEachGesture }
                        // 认定:之前已经跟着出来了就接着跟;没跟的把走过的那段一起算上
                        DrawerEdgeSwipe.Verdict.Claim -> {
                            claimed = true
                            if (following) drawer.drag(step) else { drawer.startDrag(); drawer.drag(dx) }
                            change.consume(); continue
                        }
                        // 还没认定:刚一滑就先跟手出来(不吃位移,页面里的横向滚动仍可先抢)
                        DrawerEdgeSwipe.Verdict.Pending -> {
                            if (following) drawer.drag(step)
                            else if (DrawerEdgeSwipe.startsFollowing(dx, dy)) { following = true; drawer.startDrag(); drawer.drag(dx) }
                            continue
                        }
                    }
                }
                if (claimed) { drawer.drag(step); change.consume() }
            }
        }
    }
}

/**
 * 对话页横滑开抽屉和竖滑滚动的分辨(0.6.18.2,抽屉优先)。参考 Flutter 手势竞技场 / Windows cross-slide 的做法:
 * 起手先不认,谁的方向先越过阈值归谁;但竖向列表只看 |dy| 过阈值就认领,斜着甩(横为主、带点竖)会被它抢走,
 * 所以这里在子组件之前(Initial 阶段)抢先:横向为主(dx ≥ |dy|)且竖向已走到阈值的 [PreemptFraction],就锁给抽屉。
 * 明显竖滑(竖向过阈值且大于横向)放手,不碍对话列表滚动、上滑拉出底 Tab。
 */
internal object ChatSwipe {
    const val PreemptFraction = 0.6f
    /** 往打开方向拖过这么远、松手时没往回走,就打开。 */
    const val OpenDistanceDp = 40f

    /** 松手用的速度(px/s,往打开为正):拖过 [openPx] 且 [velocity] ≥ 0 时至少给到甩开门槛,否则原样。 */
    fun releaseVelocity(openTravel: Float, velocity: Float, openPx: Float, widthPx: Float): Float =
        if (openTravel >= openPx && velocity >= 0f && widthPx > 0f)
            maxOf(velocity, FollowDrawerState.FLING_PER_SEC * widthPx * 1.01f)
        else velocity
    /**
     * 起手落在左右系统返回手势区里([x] 离左边的距离,[left]/[right] 两侧手势区宽):这一滑归系统返回,抽屉不跟(XH8-023)。
     * 否则系统接走返回时取消触摸、Compose 当成抬手,抽屉按甩的速度打开。三键导航两侧为 0,不受影响。
     */
    fun inSystemBackZone(x: Float, width: Float, left: Float, right: Float): Boolean =
        x < left || x > width - right

    enum class Verdict { Pending, PreemptVertical, Vertical }
    fun judge(dx: Float, dy: Float, slop: Float): Verdict = when {
        abs(dy) > slop && abs(dy) > abs(dx) -> Verdict.Vertical
        abs(dx) >= abs(dy) && abs(dy) >= slop * PreemptFraction -> Verdict.PreemptVertical
        else -> Verdict.Pending
    }
}

/**
 * 对话页上横滑拉抽屉(往右左侧栏、往左历史记录)。刚一滑就跟手(0.6.18.1):不等过触摸阈值,第一下横向位移就把抽屉拉出来;
 * 过阈值前不吃位移,竖着滑(对话列表滚动)或被宽表格、代码块的横向滚动先吃掉时抽屉直接收回去。松手按 [FollowDrawerState.release](含惯性)。
 */
@Composable
internal fun Modifier.chatSwipeFollow(ltr: Boolean, drawer: FollowDrawerState, history: FollowDrawerState, reduceMotion: Boolean): Modifier {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val slop = LocalViewConfiguration.current.touchSlop
    val density = LocalDensity.current
    val gestures = WindowInsets.systemGestures
    val leftInset = gestures.getLeft(density, LayoutDirection.Ltr).toFloat()
    val rightInset = gestures.getRight(density, LayoutDirection.Ltr).toFloat()
    return this.pointerInput(ltr, slop, leftInset, rightInset) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            // 系统返回手势区起手:归系统返回,抽屉不跟(XH8-023)
            if (ChatSwipe.inSystemBackZone(down.position.x, size.width.toFloat(), leftInset, rightInset)) return@awaitEachGesture
            var which: FollowDrawerState? = null
            var dx = 0f
            var dy = 0f
            var locked = false
            val vt = FlingTracker().apply { add(down.uptimeMillis, 0f) }
            fun abandon() { which?.let { d -> scope.launch { d.snapTo(DrawerValue.Closed) } } }
            while (true) {
                // 先在 Initial 阶段(子组件之前)看:横向为主、竖向快到滚动阈值了,就抢在竖向列表认领之前锁给抽屉(0.6.18.2)
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val ch = event.changes.firstOrNull { it.id == down.id }
                if (ch == null || !ch.pressed) {
                    // 速度按触摸事件自带的时间算;往打开这个抽屉的方向为正(侧栏往右、历史记录往左)
                    // 用累计位移(和拉抽屉用的同一个量)按事件时间算速度:不受页面在手指下跟着动的影响
                    // 抬手那一帧也带位移:算进去
                    if (ch != null) { val q = ch.position.x - ch.previousPosition.x; dx += if (ltr) q else -q; vt.add(ch.uptimeMillis, dx) }
                    // 抽屉接了这一滑:抬手也吃掉,下面的卡片不再当成点击(快甩只来一两帧时,子组件没机会先看到被吃掉的位移)
                    if (ch != null && which != null && abs(dx) > slop) ch.consume()
                    val vx = vt.velocity(ch?.uptimeMillis ?: vt.lastTime)
                    // 抽屉优先(0.6.18.2):往打开方向拖过 [ChatSwipe.OpenDistanceDp] 且松手时没往回走,就当甩开。
                    // 卡帧时最后一段速度常被拉平,只看速度会把明显的一滑判成没甩
                    val openPx = ChatSwipe.OpenDistanceDp.dp.toPx()
                    which?.let { d ->
                        val open = if (d === drawer) dx else -dx
                        val v = if (d === drawer) vx else -vx
                        scope.launch { d.releaseWithVelocity(reduceMotion, ChatSwipe.releaseVelocity(open, v, openPx, d.widthPx)) }
                    }
                    return@awaitEachGesture
                }
                if (event.changes.size > 1 && !locked) { abandon(); return@awaitEachGesture }
                val p = ch.positionChange()
                val step = if (ltr) p.x else -p.x
                // 一帧里合并掉的中间点也记上(主线程忙时一帧攒几十毫秒)
                addHistorical(vt, ch, ltr, dx)
                dx += step
                dy += p.y
                vt.add(ch.uptimeMillis, dx)
                if (!locked) {
                    when (ChatSwipe.judge(dx, dy, slop)) {
                        ChatSwipe.Verdict.Vertical -> { abandon(); return@awaitEachGesture }
                        ChatSwipe.Verdict.PreemptVertical -> locked = true
                        ChatSwipe.Verdict.Pending -> Unit
                    }
                }
                // 拉哪一个按到目前为止的累计方向定:认定之前方向反过来就换(先拉出来的收回去)
                val want: FollowDrawerState? = when {
                    abs(dx) < abs(dy) || dx == 0f -> which
                    dx > 0f -> drawer
                    else -> history
                }
                val w = which
                if (want != null && want !== w && (!locked || w == null)) {
                    w?.let { old -> scope.launch { old.snapTo(DrawerValue.Closed) } }
                    want.startDrag(); want.drag(if (want === drawer) dx else -dx); which = want
                } else w?.drag(if (w === drawer) step else -step)
                if (locked) { ch.consume(); continue }
                // 再看子组件这一帧有没有吃掉:吃掉的是页面里的横向滚动(宽表格、代码块、附件条),归它们
                awaitPointerEvent(PointerEventPass.Main)
                if (ch.isConsumed) { abandon(); return@awaitEachGesture }
                if (which != null && abs(dx) > slop) { locked = true; ch.consume() }
            }
        }
    }
}

/**
 * 松手速度(0.6.18.2):按触摸事件自带的时间,取松手前 [WindowMs] 内的首尾两点算平均速度(px/s)。
 * 不用 Compose VelocityTracker:它把相邻两点隔 40ms 以上当作「手指停过」只剩最后一点,主线程忙(首页刚进、对话流在排版)
 * 时一帧攒好几十毫秒,快甩被算成 0。手指最后一次移动到抬手隔了 [StopMs] 以上才算停住。
 */
internal class FlingTracker {
    private val t = ArrayDeque<Long>()
    private val x = ArrayDeque<Float>()
    val lastTime: Long get() = t.lastOrNull() ?: 0L
    private var firstTime = -1L
    private var firstX = 0f
    fun add(timeMs: Long, pos: Float) {
        if (firstTime < 0) { firstTime = timeMs; firstX = pos }
        t.addLast(timeMs); x.addLast(pos)
        while (t.size > 2 && timeMs - t.first() > WindowMs * 2) { t.removeFirst(); x.removeFirst() }
    }
    fun velocity(upTimeMs: Long): Float {
        if (t.size < 2) return 0f
        val lt = t.last()
        if (upTimeMs - lt > StopMs) return 0f
        var k = t.size - 2
        while (k > 0 && lt - t.elementAt(k - 1) <= WindowMs) k--
        // 窗口里剩的太短(中间一帧卡了上百毫秒)时再往前带一个锚点,不然只剩一小段会把快甩算慢
        if (k > 0 && lt - t.elementAt(k) < WindowMs / 2) k--
        val dt = (lt - t.elementAt(k)).coerceAtLeast(1L)
        val recent = (x.last() - x.elementAt(k)) * 1000f / dt
        // 整段很短的快甩(按下到抬手不超过 [QuickMs]):用整段平均速度兜底。帧卡住时最后一段常被拉平,
        // 只看最后 100ms 会把明显的一甩算成停住
        val total = lt - firstTime
        if (total in 1..QuickMs) {
            val avg = (x.last() - firstX) * 1000f / total
            if (abs(avg) > abs(recent) && (recent == 0f || (avg > 0f) == (recent > 0f) || abs(recent) < abs(avg) * 0.25f)) return avg
        }
        return recent
    }
    companion object {
        const val WindowMs = 100L
        const val StopMs = 80L
        const val QuickMs = 300L
    }
}

/** 把 [ch] 这一帧的历史点按累计位移([dx]/[dy] 是这一帧之前的累计)记进 [vt]。 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun recordHistorical(
    vt: androidx.compose.ui.input.pointer.util.VelocityTracker,
    ch: androidx.compose.ui.input.pointer.PointerInputChange,
    ltr: Boolean, dx: Float, dy: Float,
) {
    val base = ch.previousPosition
    ch.historical.forEach { h ->
        val hx = h.position.x - base.x
        vt.addPosition(h.uptimeMillis, androidx.compose.ui.geometry.Offset(dx + if (ltr) hx else -hx, dy + (h.position.y - base.y)))
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun addHistorical(vt: FlingTracker, ch: androidx.compose.ui.input.pointer.PointerInputChange, ltr: Boolean, dxBefore: Float) {
    val base = ch.previousPosition.x
    ch.historical.forEach { h -> val q = h.position.x - base; vt.add(h.uptimeMillis, dxBefore + if (ltr) q else -q) }
}
