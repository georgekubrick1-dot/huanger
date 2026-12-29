package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.DragHand
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.coroutines.CancellationException

/**
 * 活的拖动里的那只手([AndroidScreen.liveDrag]):记着手指此刻在哪、按下的时刻;移动按约一帧一个点匀速走,原地按住时隔一会儿重发同一点。
 * 触摸事件怎么发、时钟、怎么等、怎么读屏都由外面给,这里只有顺序(不依赖安卓,可单测)。
 *
 * 任务被停止时立刻收手(复验3 s23_sd2、13r_sd1、honor_sd2:点了停止之后拖动又走了 0.6–2.5 秒才落下,期间还去贴边):
 * 拖动整段跑在不可取消的一段里(浮层隔离要成对恢复,见 [InjectedGestures.passThrough]),协程的取消进不来,
 * 所以每发一个点、每等一小段之前自己看一眼 [stopped]。停了就发一个取消事件([CANCEL]):桌面把拿着的东西放回它原来的格子,
 * 不落在手指此刻碰巧所在的地方(那里可能是别的图标、别的页、屏幕边缘;直接抬手会留下半截)。取消事件没发出去才退回抬手。
 * 脚本中途抛了别的异常时也一样收手([release])。无论怎么结束,按下过就一定以抬手或取消收尾,不留按着的手指。
 */
internal class LiveTouch(
    /** 发一个触摸事件(动作、像素坐标、按下的时刻);没发出去为 false。 */
    private val send: (action: Int, x: Int, y: Int, downAt: Long) -> Boolean,
    private val now: () -> Long,
    private val pause: suspend (Long) -> Unit,
    /** 任务已经被停止(发起这次拖动的协程被取消了)。 */
    private val stopped: () -> Boolean,
    private val capture: suspend () -> ScreenSnapshot?,
    /** 按下之前的核对(任务还在办);不通过就抛。 */
    private val beforeDown: () -> Unit = {},
    private val log: (String) -> Unit = {},
    private val stepMs: Long = STEP_MS,
    private val holdStepMs: Long = HOLD_STEP_MS,
) : DragHand {
    /** 按下没注入成功(或还没按下就要移动)。 */
    class NotInjected : Exception()

    private var downAt = 0L
    private var x = 0
    private var y = 0
    private var pressed = false
    var everDown = false
        private set
    /** 这一笔是被停止 / 出错收掉的(发了取消或兜底抬手),不是脚本自己松的手。 */
    var aborted = false
        private set

    /** 任务停了:收手并把取消抛给脚本(脚本不该接着走)。 */
    private fun stopIfAsked() {
        if (!stopped()) return
        release()
        throw CancellationException("task stopped during a live drag")
    }

    override suspend fun down(x: Int, y: Int) {
        beforeDown()
        if (stopped()) throw CancellationException("task stopped before the press")
        downAt = now()
        this.x = x; this.y = y
        if (!send(DOWN, x, y, downAt)) throw NotInjected()
        pressed = true; everDown = true
    }

    override suspend fun moveTo(x: Int, y: Int, ms: Long) {
        if (!pressed) throw NotInjected()
        val steps = (ms / stepMs).toInt().coerceAtLeast(1)
        val sx = this.x; val sy = this.y
        val start = now()
        for (i in 1..steps) {
            val wait = start + ms * i / steps - now()
            if (wait > 0) pause(wait)
            stopIfAsked()
            val px = sx + ((x - sx).toLong() * i / steps).toInt()
            val py = sy + ((y - sy).toLong() * i / steps).toInt()
            send(MOVE, px, py, downAt)
            // 走到哪记到哪:中途收手时取消 / 抬手发在手指实际所在的点上
            this.x = px; this.y = py
        }
        this.x = x; this.y = y
    }

    override suspend fun rest(ms: Long) {
        if (!pressed) throw NotInjected()
        var left = ms
        while (left > 0) {
            val d = minOf(left, holdStepMs)
            pause(d); left -= d
            stopIfAsked()
            send(MOVE, x, y, downAt)
        }
    }

    override suspend fun up() {
        if (!pressed) return
        stopIfAsked()
        pressed = false
        send(UP, x, y, downAt)
    }

    override suspend fun look(): ScreenSnapshot? {
        if (pressed) stopIfAsked()
        val t = now()
        val s = try { capture() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        log("look ${now() - t}ms")
        if (pressed) stopIfAsked()
        return s
    }

    override fun clock(): Long = now()

    override fun note(text: String) = log(text)

    /** 还按着就收手(任务停了、脚本抛了异常):发取消,桌面把东西放回原处;取消没发出去就抬手。没按着什么都不做。 */
    fun release() {
        if (!pressed) return
        pressed = false
        aborted = true
        if (!send(CANCEL, x, y, downAt)) send(UP, x, y, downAt)
        log("released early: cancel sent at $x,$y")
    }

    companion object {
        // 同 android.view.MotionEvent 的 ACTION_DOWN / ACTION_UP / ACTION_MOVE / ACTION_CANCEL
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
        const val STEP_MS = 16L
        const val HOLD_STEP_MS = 100L
    }
}
