package ai.xianhuang.agent.cap.phone.a11y

/**
 * 读一次屏(遍历无障碍树)最多花的时间。每取一个节点前问一次 [spent]:过了 [deadlineMs] 或调用方已取消就不再往下取,
 * 读到哪里算哪里([cut] 记下这一屏没读全)。
 *
 * 为什么要有:抖音视频播放页(vivo V2357A / OriginOS 4,11-24 G5 round 8/11)上,App 主线程忙着放视频,
 * 每个 getChild / 节点属性都是一次跨进程查询、要排队等主线程,一次整树遍历 15–20 秒,动作前后各读一次、再加一次界面指纹,
 * 一次点按 50 秒、动作前的等待 60 秒以上;阻塞的遍历也不理协程取消,上层「最多看 1 秒」的时限管不住它。
 * 时限到了停下,剩下的交给屏上文字(OCR)和画面补(见 core 的 TreeAdequacy:没读全的树不算够用)。
 */
internal class ReadBudget(
    private val now: () -> Long,
    private val deadlineMs: Long,
    private val cancelled: () -> Boolean = { false },
) {
    /** 这一屏没读全(时限到了或取消了)。 */
    var cut: Boolean = false
        private set

    /** 读过的节点数(只进日志)。 */
    var nodes: Int = 0
        private set

    /** 再取一个节点前问一次:true = 到点了,别再取。 */
    fun spent(): Boolean {
        if (cut) return true
        nodes++
        if (cancelled() || now() >= deadlineMs) cut = true
        return cut
    }

    /** 还剩多少毫秒(不小于 0)。 */
    fun remainingMs(): Long = (deadlineMs - now()).coerceAtLeast(0)

    companion object {
        /** 按持续时间 [ms] 构造有界读屏预算。 */
        fun timed(ms: Long, now: () -> Long, cancelled: () -> Boolean = { false }): ReadBudget =
            ReadBudget(now, now() + ms, cancelled)

        /** 不限时(仅测试用;生产调用点必须显式传有界预算)。 */
        fun unlimited(): ReadBudget = ReadBudget({ 0L }, Long.MAX_VALUE)
    }
}
