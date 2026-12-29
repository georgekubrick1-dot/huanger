package ai.xianhuang.agent.task

import android.view.MotionEvent

/**
 * 接管时小窗触摸写进运行记录(pip_touch,见 [ai.xianhuang.agent.cap.phone.display.DisplayLifecycle.PIP_TOUCH])的取舍和字段。
 * 只记按下、抬起、取消,不记移动(一次滑动几十个 MOVE,运行记录会被冲掉);坐标只到千分之一,不写屏上内容。
 */
internal object PipTouchLog {
    fun logged(action: Int): Boolean =
        action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL

    fun actionName(action: Int): String = when (action) {
        MotionEvent.ACTION_DOWN -> "down"
        MotionEvent.ACTION_UP -> "up"
        MotionEvent.ACTION_CANCEL -> "cancel"
        MotionEvent.ACTION_MOVE -> "move"
        else -> "a$action"
    }

    fun fields(
        action: Int, display: Int, content: Int, x: Float, y: Float, hand: Boolean,
        typingOnMain: Int, back: Boolean, rec: String, injected: Boolean?,
    ): Map<String, Any?> = linkedMapOf(
        "action" to actionName(action), "display" to display, "content" to content,
        "x" to "%.3f".format(java.util.Locale.ROOT, x), "y" to "%.3f".format(java.util.Locale.ROOT, y),
        "hand" to hand, "typingOnMain" to typingLabel(typingOnMain), "back" to back, "rec" to rec,
        "injected" to (injected?.toString() ?: "error"),
    )

    /** typingOnMain 的三种:-1 没有、moving 正在挪、其余是挪到主屏的任务号。 */
    fun typingLabel(t: Int): String = if (t == Int.MAX_VALUE) "moving" else t.toString()
}
