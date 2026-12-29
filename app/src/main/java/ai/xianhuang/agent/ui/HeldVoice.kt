package ai.xianhuang.agent.ui

import android.os.SystemClock
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 业务页按住底栏晃儿说话(见 docs/dev/hold-to-talk.md):按满 [VOICE_HOLD_MS] 时业务页换成对话页,
 * 手指还按在屏幕上。按下的那个底栏晃儿随页面一起没了,手指后面的移动和松开由界面根上的 [trackHeldVoice] 一直看着,
 * 经这里转给对话页输入栏的那份 [VoiceHold](`PickUpHeldVoice`),和在输入栏上按住说话一样:上滑取消、松开发送。
 *
 * 也记下手指最近一次碰屏幕的时刻([lastTouchMs])和此刻是否按着([pressing]):业务页情境气泡用它判断「停着没动」。
 */
class HeldVoiceRelay(private val clock: () -> Long = SystemClock::uptimeMillis) {
    /** 一次从业务页带过来的按住。坐标都是屏幕坐标。 */
    data class Hold(
        val seq: Int,
        val down: Offset,
        val at: Offset,
        val pressed: Boolean = true,
        /** 这根手指的事件没了(手势被系统取消)。 */
        val gone: Boolean = false,
        /** 对话页已经接手、开始听了。 */
        val started: Boolean = false,
    )

    /** 对话页输入栏拿到一次 [Hold] 时该做什么。 */
    enum class Step { Start, Drop, Move, Release, Abort }

    private val _hold = MutableStateFlow<Hold?>(null)
    val hold: StateFlow<Hold?> = _hold.asStateFlow()
    private var seq = 0

    @Volatile var lastTouchMs: Long = 0L
        private set
    @Volatile var pressing: Boolean = false
        private set

    /** 底栏晃儿按满了:记下按下的位置,等对话页接手。上一次没接手的作废。 */
    fun arm(at: Offset) {
        _hold.value = Hold(++seq, at, at)
    }

    /** 根上看到手指按下、移动或抬起([pressed] 为 false)。没有在转交的按住时只记时刻。 */
    fun pointer(at: Offset, pressed: Boolean) {
        lastTouchMs = clock()
        pressing = pressed
        _hold.update { h -> if (h != null && h.pressed && !h.gone) h.copy(at = at, pressed = pressed) else h }
    }

    /** 根上这根手指的事件没了。 */
    fun pointerGone() {
        lastTouchMs = clock()
        pressing = false
        _hold.update { h -> if (h != null && h.pressed && !h.gone) h.copy(pressed = false, gone = true) else h }
    }

    fun started(seq: Int) = _hold.update { h -> if (h?.seq == seq) h.copy(started = true) else h }

    /** 这一次结束了(发出、取消、没接上);只清同一次的,后来又按的一次不动。 */
    fun clear(seq: Int) = _hold.update { h -> if (h?.seq == seq) null else h }

    companion object {
        /**
         * - 还没开始听:手指已经松开或没了 → 丢掉(只留下空的新对话);还按着 → 开始听。
         * - 开始听以后:手指没了 → 这段不要了;松开 → 交给状态机收尾发送(在取消区就丢掉);否则跟着手指走。
         */
        fun step(h: Hold): Step = when {
            !h.started && (h.gone || !h.pressed) -> Step.Drop
            !h.started -> Step.Start
            h.gone -> Step.Abort
            !h.pressed -> Step.Release
            else -> Step.Move
        }
    }
}

/** App 里只有一份:按下在业务页、松开在对话页,两边经它交接。 */
object HeldVoice {
    val relay = HeldVoiceRelay()
}

/**
 * 装在界面根上:每根第一根手指的按下、移动、抬起都在子节点之前(Initial)看一眼,不消费,报给 [relay]。
 * 页面换了它还在,所以按住底栏晃儿跳到对话页后,手指后面的动作照样收得到。
 */
@Composable
fun Modifier.trackHeldVoice(relay: HeldVoiceRelay): Modifier {
    val coordinates = remember { arrayOfNulls<LayoutCoordinates>(1) }
    return onGloballyPositioned { coordinates[0] = it }.pointerInput(relay) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            fun screen(p: Offset): Offset = coordinates[0]?.takeIf { it.isAttached }?.localToScreen(p) ?: p
            relay.pointer(screen(down.position), true)
            while (true) {
                val ch = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                if (ch == null) { relay.pointerGone(); break }
                relay.pointer(screen(ch.position), ch.pressed)
                if (!ch.pressed) break
            }
        }
    }
}
