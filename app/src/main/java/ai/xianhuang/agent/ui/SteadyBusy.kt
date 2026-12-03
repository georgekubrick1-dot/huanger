package ai.xianhuang.agent.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/**
 * 把「后台一阵一阵的忙」变成界面上稳定的「进行中」:
 * - 忙不到 [showAfterMs] 就结束的不显示(后台同步一个没变化的对话只要几十毫秒,以前每次都闪一下「同步中」);
 * - 一旦显示,至少保持 [minShowMs],其间又忙起来就接着显示,不在「同步中 / 立即同步」之间来回跳;
 * - 不忙后再等 [settleMs] 才收起,把一连串挨着的短同步(一次一个对话)合成一段。
 *
 * 纯状态机,时间由调用方给,便于单测;界面用 [rememberSteadyBusy]。
 */
internal class SteadyBusy(
    private val showAfterMs: Long = SHOW_AFTER_MS,
    private val minShowMs: Long = MIN_SHOW_MS,
    private val settleMs: Long = SETTLE_MS,
) {
    var shown = false; private set
    private var busySince = -1L
    private var shownAt = -1L
    private var idleSince = -1L

    /** 输入此刻是否在忙,返回界面该不该显示进行中。 */
    fun update(busy: Boolean, now: Long): Boolean {
        if (busy) {
            idleSince = -1L
            if (busySince < 0) busySince = now
            if (!shown && now - busySince >= showAfterMs) { shown = true; shownAt = now }
        } else {
            busySince = -1L
            if (shown) {
                if (idleSince < 0) idleSince = now
                if (now - shownAt >= minShowMs && now - idleSince >= settleMs) { shown = false; idleSince = -1L }
            }
        }
        return shown
    }

    /** 下一次需要重新算的时刻距现在多久;null 表示状态不会自己变。 */
    fun nextCheckIn(busy: Boolean, now: Long): Long? = when {
        busy && !shown -> (busySince + showAfterMs - now).coerceAtLeast(1)
        !busy && shown -> maxOf(shownAt + minShowMs, idleSince + settleMs).minus(now).coerceAtLeast(1)
        else -> null
    }

    companion object {
        const val SHOW_AFTER_MS = 600L
        const val MIN_SHOW_MS = 1_500L
        const val SETTLE_MS = 800L
    }
}

@Composable
internal fun rememberSteadyBusy(busy: Boolean): Boolean {
    val machine = remember { SteadyBusy() }
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        while (true) {
            val now = System.currentTimeMillis()
            shown = machine.update(busy, now)
            val wait = machine.nextCheckIn(busy, now) ?: break
            delay(wait)
        }
    }
    return shown
}
