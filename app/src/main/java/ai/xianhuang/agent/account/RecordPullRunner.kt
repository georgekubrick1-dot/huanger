package ai.xianhuang.agent.account

/**
 * 从云端拉一个对话时的失败处理(0.7.2.0 g1-D4),从 [RecordCloud] 拆出来便于单测:
 * - 普通失败(网络、解密、核对不上):记下这个版本的失败次数,按 [RecordSyncSchedule.backoffMs] 退避,版本变了才立即重试。
 * - 被限流(429,[RecordCloud.RateLimited]):不是数据坏,不记失败、不退避;按 Retry-After 调 [hold](整个账号先停),
 *   本轮剩下的对话不再拉,等 hold 到期再拉。这一个对话已经下好的块留着([carry]),下次拉同一版本时接着用,不重下。
 *
 * 失败记录存哪里由 [loadFailure]/[saveFailure] 决定(App 里是 `record-cloud-pulled-v1`)。不是线程安全的,调用方持有拉取锁。
 */
internal class RecordPullRunner(
    private val clock: () -> Long,
    private val loadFailure: (stamp: String) -> PullFailure?,
    private val saveFailure: (stamp: String, PullFailure) -> Unit,
    private val hold: (Long) -> Unit,
    private val holdUntil: () -> Long,
    private val carryMaxBytes: Long = CARRY_MAX_BYTES,
) {
    sealed interface Step {
        /** 拉到并处理完了(调用方记下这个版本已拉)。 */
        data object Pulled : Step
        /** 这个版本上次失败、还在退避期内,这次没拉。 */
        data object BackingOff : Step
        /** 失败,已记失败并退避。 */
        data class Failed(val error: Exception) : Step
        /** 被限流:已 hold [waitMs],本轮停下。 */
        data class RateLimited(val waitMs: Long) : Step
    }

    /** 被限流时留下的块:只给同一个对话([stamp])的同一个版本用。 */
    private class Carry(val stamp: String, val version: String, val blobs: HashMap<String, ByteArray>)
    private var carry: Carry? = null

    /** 还在 hold 期内:整个账号这会儿都不拉。 */
    fun held(): Boolean = clock() < holdUntil()

    /**
     * 拉一个对话。[fetch] 下载并落盘,下载用传进来的块缓存(同一块只下一次,被限流后留到下次)。
     * 抛出 [kotlinx.coroutines.CancellationException] 时原样抛出。
     */
    fun pullOne(stamp: String, version: String, fetch: (MutableMap<String, ByteArray>) -> Unit): Step {
        val failure = loadFailure(stamp)
        if (failure != null && failure.version == version && failure.retryAt > clock()) return Step.BackingOff
        val blobs = carry?.takeIf { it.stamp == stamp && it.version == version }?.blobs ?: BlobCache(carryMaxBytes)
        carry = null
        return try {
            fetch(blobs)
            Step.Pulled
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: RecordCloud.RateLimited) {
            if (blobs.isNotEmpty() && blobs.values.sumOf { it.size.toLong() } <= carryMaxBytes) carry = Carry(stamp, version, blobs)
            Step.RateLimited(limited(e))
        } catch (e: Exception) {
            val n = if (failure?.version == version) failure.failures + 1 else 1
            saveFailure(stamp, PullFailure(version, n, clock() + RecordSyncSchedule.backoffMs(n)))
            Step.Failed(e)
        }
    }

    /** 列表、清单或块被限流(429):按 Retry-After hold,没给就等 [DEFAULT_WAIT_MS];返回等多久。 */
    fun limited(e: RecordCloud.RateLimited): Long {
        val wait = (e.retryAfterMs ?: DEFAULT_WAIT_MS).coerceIn(MIN_WAIT_MS, MAX_WAIT_MS)
        hold(wait)
        return wait
    }

    /** 留着的块(测试用)。 */
    internal fun carried(stamp: String): Set<String> = carry?.takeIf { it.stamp == stamp }?.blobs?.keys.orEmpty()

    companion object {
        /** 服务端没给 Retry-After 时等多久(限流窗口是一分钟)。 */
        const val DEFAULT_WAIT_MS = 60_000L
        const val MIN_WAIT_MS = 1_000L
        const val MAX_WAIT_MS = 10 * 60_000L
        /**
         * 一次拉取最多把多少已下好的块留在内存里(同一块只下一次、被限流后留给下一次):64 MiB。
         * 对话上限放到 200 MiB 后不能再整份留着,超出的块用完就丢(要用时再下一次),见 [BlobCache]。
         */
        const val CARRY_MAX_BYTES = RecordChunks.LEGACY_MAX_TOTAL
    }
}

/**
 * 拉取时的块缓存:总量不超过 [maxBytes],放不下的不留(`getOrPut` 照样拿到刚下的那块,只是下次要重下)。
 * 这样 200 MiB 的对话不会把所有块都压在内存里。不是线程安全的,调用方持有拉取锁。
 */
internal class BlobCache(private val maxBytes: Long) : HashMap<String, ByteArray>() {
    private var held = 0L
    override fun put(key: String, value: ByteArray): ByteArray? {
        val old = get(key)
        val next = held - (old?.size ?: 0) + value.size
        if (next > maxBytes) return old
        held = next
        return super.put(key, value)
    }
    override fun remove(key: String): ByteArray? = super.remove(key)?.also { held -= it.size }
    override fun clear() { held = 0; super.clear() }
}
