package ai.xianhuang.agent.cap.phone.a11y

/**
 * 截图、认字前副屏没有可用画面(还没出帧,或这一帧是全黑)时先等一会儿,不立刻回「看不到」:
 * 虚拟屏只在画面变化时出帧,App 刚挪过来、刚冷启动时头几百毫秒常常还没有第一帧,或停在黑的过渡帧上。
 * 每 [POLL_MS] 看一次,最多等 [WAIT_MS];等到能用的一帧返回 true,到时限还是没有返回 false(调用方照旧回 null)。
 *
 * [black] 的意思同 AndroidScreen.frameBlack:true = 全黑,false = 有画面,null = 还没有帧。时钟和等待由调用方注入,便于在 JVM 上测。
 */
internal object FrameWait {
    const val POLL_MS = 150L
    const val WAIT_MS = 1_500L

    suspend fun awaitUsable(now: () -> Long, sleep: suspend (Long) -> Unit, black: () -> Boolean?, waitMs: Long = WAIT_MS): Boolean {
        if (black() == false) return true
        val deadline = now() + waitMs
        while (now() < deadline) {
            sleep(minOf(POLL_MS, (deadline - now()).coerceAtLeast(1)))
            if (black() == false) return true
        }
        return false
    }
}
