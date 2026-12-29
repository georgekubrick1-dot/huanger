package ai.xianhuang.agent.task

/**
 * 比价时一个任务能同时开几块屏(第一块是本任务自己的屏,不另占内存):每多开一块,要留出 [PER_EXTRA_MB] 的可用内存
 * (真机实测:拼多多在副屏上约 330~480MB,模拟滴滴约 80~100MB)。系统已报内存紧张时一块都不加。
 * 少于两块就不是并行:由调用方如实报「内存不够」,不排队冒充。
 */
object ComparisonMemory {
    const val PER_EXTRA_MB = 500L

    fun screens(requested: Int, availMb: Long, lowMemory: Boolean): Int {
        if (lowMemory) return 1
        val extras = (availMb / PER_EXTRA_MB).toInt().coerceAtLeast(0)
        return minOf(requested, 1 + extras)
    }
}

/** 同时比价的子任务:每块屏最多走多少步、每一步模型请求最多重试几次。整次比价另有总时长上限 [ComparisonDeadline]。 */
const val COMPARISON_STEPS = 40
const val COMPARISON_RETRIES = 2

/**
 * 整次同时比价的总时长上限(0727 cmpcard):从开比起最多 [LIMIT_MS](5 分钟);到点还没比完的那一家放弃(记 timed_out),
 * 父任务用已拿到的价出卡。真机 1a70953a 三家用了 602s、467408fc 用了 483s,一家慢就拖住整体。
 */
object ComparisonDeadline {
    const val LIMIT_MS = 5 * 60_000L

    /** 还剩多少毫秒;过了上限也给 1ms(立刻超时),不给负数。 */
    fun leftMs(startedMs: Long, nowMs: Long, limitMs: Long = LIMIT_MS): Long = (limitMs - (nowMs - startedMs)).coerceAtLeast(1L)
}

/**
 * 几块屏同时比价时错开发模型请求:两次发送之间至少隔 [gapMs](零点几秒),不在同一瞬间挤着发。
 * 时钟和等待可注入,便于在 JVM 上测。
 */
class ComparisonStagger(
    private val gapMs: Long = GAP_MS,
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    private var next = 0L

    /** 轮到自己发时返回;返回值是等了多久。 */
    suspend fun await(): Long {
        val wait = lock.withLock {
            val t = now()
            val at = maxOf(t, next)
            next = at + gapMs
            at - t
        }
        if (wait > 0) sleep(wait)
        return wait
    }

    companion object { const val GAP_MS = 400L }
}

private suspend inline fun <T> kotlinx.coroutines.sync.Mutex.withLock(block: () -> T): T {
    lock(); try { return block() } finally { unlock() }
}
