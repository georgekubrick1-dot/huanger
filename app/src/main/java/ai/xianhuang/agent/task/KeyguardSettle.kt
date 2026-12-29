package ai.xianhuang.agent.task

import kotlinx.coroutines.delay

/**
 * 接管主屏回桌面(phone_home_screen)之前,等锁屏页退下。
 *
 * 为什么要等:[LockState] 的「锁着」不含没有密码的滑动锁屏(那种任务可以自己滑开),所以屏一亮它就报「没锁」,
 * 而锁屏页还盖在最上面;这时按 HOME 是按在锁屏页上。
 *
 * 做法:先等它自己退下([graceMs]:用户正在滑、解锁动画还没走完);还在就请助手解除一次(只对没有密码的锁屏有效,
 * 等同任务自己滑开),再等 [afterDismissMs]。到时仍没退下也返回(false),不死等:有的系统解锁后仍报锁屏页在(HyperOS,#590)。
 * 只读状态和发一次解除请求,不碰凭据。时间按睡过的时长累计,测试里用虚拟时间。
 */
internal object KeyguardSettle {
    const val GRACE_MS = 2_500L
    const val AFTER_DISMISS_MS = 3_000L
    const val POLL_MS = 100L

    /** 返回 true:锁屏页已经不在;false:等到头还在(调用方照旧往下走)。 */
    suspend fun await(
        showing: () -> Boolean,
        dismiss: suspend () -> Unit,
        graceMs: Long = GRACE_MS,
        afterDismissMs: Long = AFTER_DISMISS_MS,
        pollMs: Long = POLL_MS,
    ): Boolean {
        if (gone(showing, graceMs, pollMs)) return true
        dismiss()
        return gone(showing, afterDismissMs, pollMs)
    }

    private suspend fun gone(showing: () -> Boolean, maxMs: Long, pollMs: Long): Boolean {
        var waited = 0L
        while (true) {
            if (!showing()) return true
            if (waited >= maxMs) return false
            delay(pollMs)
            waited += pollMs
        }
    }
}
