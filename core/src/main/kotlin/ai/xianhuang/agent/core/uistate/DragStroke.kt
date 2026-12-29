package ai.xianhuang.agent.core.uistate

import kotlin.math.roundToInt

/**
 * 按住拖动的一笔(phone_drag):按下后原地停一会儿(系统认成长按、把东西「拿起来」),再一段段移到途经点和终点,
 * 到终点停一下再松手。这里只排点和时刻(纯函数),注入由端口做(内置助手的 injectStroke:第一个点按下、逐点移动、最后一个点抬起)。
 *
 * 为什么要自己排时刻:长滑动(一按下就开始移动)在四家桌面上都被当成滑动,不会变成拖动(0/7);
 * 「按住—移动—停顿—移动—松手」里中途的停顿(悬停建文件夹、移到文件夹面板外等它收起、碰一下屏幕边缘翻页)只能靠带时刻的点序列表达。
 * 按住和停留用同一点隔一小段时间重复,移动按直线匀速插点(同 `input draganddrop` 的走法,四台实测能拖)。
 */
object DragStroke {
    /** 一个带时刻的点:像素坐标,[t] 是距按下的毫秒数。 */
    data class Point(val x: Int, val y: Int, val t: Long)

    /** 路上的一站(像素):到了之后原地停 [pauseMs] 再往下走;终点的停留就是松手前的悬停。 */
    data class Stop(val x: Int, val y: Int, val pauseMs: Long = 0)

    /** 排不出来:[reason] 是给模型看的英文原因。 */
    class Invalid(val reason: String) : Exception(reason)

    /** 一笔从按下到抬起最长这么久、最多这么多点(内置助手 injectStroke 的上限,见 ShellService.STROKE_MAX_MS / STROKE_MAX_POINTS)。 */
    const val MAX_MS = 10_000L
    const val MAX_POINTS = 1_024
    /** 移动时隔多久出一个点(约一帧)。 */
    const val MOVE_STEP_MS = 16L
    /** 原地按住、停留时隔多久重复一次同一点。 */
    const val HOLD_STEP_MS = 100L

    /**
     * 从 [from] 按下停 [holdMs],再依次移到 [stops] 的每一站(每段用 [moveMs]),各站按自己的 [Stop.pauseMs] 停留,最后一站停完松手。
     * 时刻从 0 起、不减;最后一个点的时刻就是整笔的时长。超过 [MAX_MS] 或 [MAX_POINTS] 抛 [Invalid],不悄悄截短(截短会让东西落在半路)。
     */
    fun plan(from: Pair<Int, Int>, stops: List<Stop>, holdMs: Long, moveMs: Long): List<Point> {
        if (stops.isEmpty()) throw Invalid("a drag needs an end point")
        if (holdMs < 0 || moveMs <= 0 || stops.any { it.pauseMs < 0 }) throw Invalid("durations must not be negative")
        val total = holdMs + stops.sumOf { moveMs + it.pauseMs }
        if (total > MAX_MS) throw Invalid("the whole drag takes $total ms; the limit is $MAX_MS ms (shorten holdMs, moveMs, hoverMs or the via pauses, or use fewer via points)")
        val out = ArrayList<Point>()
        var t = 0L
        var x = from.first
        var y = from.second
        out += Point(x, y, 0)
        fun stay(ms: Long) {
            val end = t + ms
            while (t + HOLD_STEP_MS < end) { t += HOLD_STEP_MS; out += Point(x, y, t) }
            if (end > t) { t = end; out += Point(x, y, t) }
        }
        fun moveTo(tx: Int, ty: Int) {
            val steps = ((moveMs + MOVE_STEP_MS - 1) / MOVE_STEP_MS).toInt().coerceAtLeast(1)
            val start = t
            val sx = x
            val sy = y
            for (i in 1..steps) {
                val f = i.toDouble() / steps
                out += Point((sx + (tx - sx) * f).roundToInt(), (sy + (ty - sy) * f).roundToInt(), start + moveMs * i / steps)
            }
            t = start + moveMs
            x = tx
            y = ty
        }
        stay(holdMs)
        for (s in stops) {
            moveTo(s.x, s.y)
            stay(s.pauseMs)
        }
        if (out.size > MAX_POINTS) throw Invalid("the drag needs ${out.size} points; the limit is $MAX_POINTS (use fewer via points or shorter durations)")
        return out
    }
}
