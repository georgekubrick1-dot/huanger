package ai.xianhuang.agent.task

/**
 * 信源小窗([SidePeek])第一下触摸之前的等待:换到接管屏之后,等那块屏上的页面在了、稳住了,再把这一下送过去。
 *
 * 为什么要等:换屏的那一刻页面可能正在重建(接管屏一建出来,原屏的配置才补上「有触摸屏」;接管屏的 dpi 也可能不同)。
 * 旧窗口已经没了、新窗口还没接上输入,这时注入的按下和抬起系统都会丢掉,用户看到的就是小窗里第一下点不动
 * (0.7.3.4,红米安卓 15)。任务里的接管是同一个道理,在 [TaskRun] 自己的 awaitWindows 里等;这里只给信源小窗用。
 *
 * 判定:接管屏上有画好的窗口,并且这一组窗口连着 [SETTLE_MS] 没换过(页面重建时窗口会换一个,换了就重新计时)。
 * 最多等 [READY_MS],到点照样往下走,触摸照旧送出,不会比不等更差;读不到窗口(无障碍服务没连上)时只等 [BLIND_MS]。
 */
internal object TakeoverReady {
    enum class Outcome {
        /** 页面在接管屏上稳住了。 */
        Ready,
        /** 等到上限还没稳住:照旧往下走。 */
        TimedOut,
        /** 读不到那块屏上的窗口:只等了固定的一小段。 */
        Blind,
        /** 等的时候小窗关了。 */
        Aborted,
    }

    const val READY_MS = 2_000L
    const val SETTLE_MS = 300L
    const val BLIND_MS = 600L
    const val POLL_MS = 50L

    /**
     * 在调用的线程上等。[windows] 给出接管屏上此刻画好的窗口(无障碍的窗口号),读不到给 null;
     * [aborted] 为真时立刻停。[now]、[sleep] 只为测试时换掉。
     */
    fun await(
        windows: () -> Set<Int>?,
        aborted: () -> Boolean = { false },
        now: () -> Long = { android.os.SystemClock.uptimeMillis() },
        sleep: (Long) -> Unit = { Thread.sleep(it) },
    ): Outcome {
        val start = now()
        var seen: Set<Int> = emptySet()
        var since = start
        while (true) {
            if (aborted()) return Outcome.Aborted
            val current = windows()
            val t = now()
            if (current == null) {
                sleep(BLIND_MS)
                return Outcome.Blind
            }
            if (current.isEmpty() || current != seen) {
                seen = current
                since = t
            } else if (t - since >= SETTLE_MS) {
                return Outcome.Ready
            }
            if (t - start >= READY_MS) return Outcome.TimedOut
            sleep(POLL_MS)
        }
    }
}
