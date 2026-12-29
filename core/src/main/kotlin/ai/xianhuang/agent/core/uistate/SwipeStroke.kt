package ai.xianhuang.agent.core.uistate

import kotlin.math.roundToInt

/**
 * 主屏(前台模式)上一笔滑动的点和时刻。纯函数;注入由端口做(内置助手的 injectStroke:第一个点按下、逐点移动、最后一个点抬起)。
 *
 * 为什么要排:原来主屏上的滑动只交两个点(起点 t=0、终点 t=时长),助手按下后原地等满整个时长才一步跳到终点。
 * 时长默认 400 毫秒,正好是系统认长按的时限,桌面把它当成「按住图标、拖到终点」:图标被拖走,落在别的图标上就并成文件夹
 * (13r 两次把同一个图标挤到末位)。
 * 这里改成一按下就匀速往终点走(同 `adb shell input swipe`,摸底里它从不会拖起图标):第一步就离开起点,十几毫秒内越过触摸阈值。
 *
 * 起点终点是同一个点的(长按,见 phone_tap 的 holdMs)照旧原地按满时长,不加点。
 */
object SwipeStroke {
    /** 隔多久出一个点(约一帧)。 */
    const val STEP_MS = 10L

    /** 沿 [path](像素,按先后)用 [durationMs] 匀速走完;各段按长度分时间。点数不超过 [DragStroke.MAX_POINTS]。 */
    fun plan(path: List<Pair<Int, Int>>, durationMs: Long): List<DragStroke.Point> {
        require(path.size >= 2) { "a stroke needs two points" }
        val total = durationMs.coerceAtLeast(1)
        val lengths = (1 until path.size).map { i -> Math.hypot((path[i].first - path[i - 1].first).toDouble(), (path[i].second - path[i - 1].second).toDouble()) }
        val whole = lengths.sum()
        if (whole == 0.0) return listOf(DragStroke.Point(path[0].first, path[0].second, 0), DragStroke.Point(path[0].first, path[0].second, total))
        val steps = (total / STEP_MS).toInt().coerceIn(1, DragStroke.MAX_POINTS - 1)
        val out = ArrayList<DragStroke.Point>(steps + 1)
        out += DragStroke.Point(path[0].first, path[0].second, 0)
        for (i in 1..steps) {
            var d = whole * i / steps
            var seg = 0
            while (seg < lengths.size - 1 && d > lengths[seg]) { d -= lengths[seg]; seg++ }
            val f = if (lengths[seg] == 0.0) 1.0 else (d / lengths[seg]).coerceIn(0.0, 1.0)
            val (ax, ay) = path[seg]
            val (bx, by) = path[seg + 1]
            out += DragStroke.Point((ax + (bx - ax) * f).roundToInt(), (ay + (by - ay) * f).roundToInt(), total * i / steps)
        }
        return out
    }
}
