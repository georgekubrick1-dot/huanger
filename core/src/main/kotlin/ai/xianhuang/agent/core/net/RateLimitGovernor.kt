package ai.xianhuang.agent.core.net

import ai.xianhuang.agent.core.model.RateLimitKey
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * 进程级共享的 429 限流冷却(移植上游 Mika 371c4bcab,按本仓两条模型路改成按端点 + 模型分别冷却)。
 * 平时零开销;某个端点 + 模型撞了 429,之后发给**同一个**端点 + 模型的请求(本任务的下一次重试、并行比价的别的屏、
 * 同时在跑的别的任务)先等冷却窗口过去,成功一次即恢复全速。逐请求「退避 3 次就放弃」改成跨任务统一等窗口,
 * 不再几个任务各自撞上去把服务商打得更狠。
 *
 * 冷却按 [RateLimitKey] 分开,一个模型的 429 不拖慢另一个:
 * - 用户自带模型:Key 是「请求地址 + 模型名」,大小模型分工(lightSteps)的轻量模型、看图模型、主模型各算各的,
 *   哪怕在同一家服务商下也不连坐(各家限流多半按模型算;同一 Key 的账户级限流靠各自撞一次再各自冷却,偏宽松)。
 * - 闲晃官方模型(经网关):网关自己的限流(`rate_limited` 每分钟次数、`too_many_concurrent` 并发)按账户算,
 *   和模型无关;这类 429 冷却整个网关地址([accountWide]),发给网关的所有角色一起等——等着本来就会被网关再拒。
 *   上游服务商对某个模型的 429(网关原样转回,没有网关原话)只冷却那个模型。
 *
 * 冷却存的是截止时刻(由 [now] 给),等完不清,到点自然失效;成功一次清掉这个模型和它所在地址的冷却与退避链。
 */
class RateLimitGovernor(private val now: () -> Long = System::currentTimeMillis) {
    private class State {
        @Volatile var untilMs = 0L
        @Volatile var consecutive = 0
    }

    private val states = ConcurrentHashMap<String, State>()

    private fun modelKey(key: RateLimitKey) = key.endpoint + "\u0000" + key.model
    private fun endpointKey(key: RateLimitKey) = key.endpoint

    /** 这个端点 + 模型还要等多久(含它所在地址的账户级冷却);不在冷却为 0。 */
    fun remainingMs(key: RateLimitKey): Long {
        val t = now()
        return listOfNotNull(states[modelKey(key)], states[endpointKey(key)]).maxOfOrNull { it.untilMs - t }?.coerceAtLeast(0) ?: 0
    }

    private fun deadline(key: RateLimitKey): Long =
        maxOf(states[modelKey(key)]?.untilMs ?: 0, states[endpointKey(key)]?.untilMs ?: 0)

    /**
     * 发请求前调用:在冷却就等到窗口过去(等待中可取消),返回等了多久;不在冷却立即返回 0。
     * 等的时候别处又撞了 429、把窗口往后推了,接着等新的;窗口没变就不再看钟(测试里的虚拟时间不推动 [now])。
     */
    suspend fun awaitClear(key: RateLimitKey): Long {
        var waited = 0L
        while (true) {
            val until = deadline(key)
            val wait = remainingMs(key)
            if (wait <= 0) return waited
            delay(wait)
            waited += wait
            if (deadline(key) == until) return waited
        }
    }

    /**
     * 撞了 429:记冷却并返回冷却时长(ms)。有 Retry-After 照它(最短 [MIN_RETRY_AFTER_MS]、上限 [RETRY_AFTER_CAP_MS],退避链归零;
     * 上游 #752:服务端回 Retry-After: 0 时不能按 0 等,否则一直 429 的服务会被无间隔地连打、任务等待上限也不涨);
     * 没有按连续 429 指数退避 1s→2s→4s…,上限 [MAX_BACKOFF_MS]。[accountWide] 为 true 时冷却整个地址(见类说明)。
     * 已在冷却的不缩短。
     */
    fun reportRateLimited(key: RateLimitKey, retryAfterMs: Long?, accountWide: Boolean = false): Long {
        val s = states.computeIfAbsent(if (accountWide) endpointKey(key) else modelKey(key)) { State() }
        val wait = synchronized(s) {
            val w = if (retryAfterMs != null) {
                s.consecutive = 0
                retryAfterMs.coerceIn(MIN_RETRY_AFTER_MS, RETRY_AFTER_CAP_MS)
            } else {
                s.consecutive += 1
                backoff(s.consecutive)
            }
            s.untilMs = maxOf(s.untilMs, now() + w)
            w
        }
        return wait
    }

    /** 成功(2xx):清掉这个模型和它所在地址的冷却、退避链归零,回到全速。 */
    fun reportSuccess(key: RateLimitKey) {
        listOfNotNull(states[modelKey(key)], states[endpointKey(key)]).forEach { s ->
            synchronized(s) { s.untilMs = 0; s.consecutive = 0 }
        }
    }

    /** 测试用:清空所有冷却状态。 */
    internal fun reset() = states.clear()

    companion object {
        /** 进程里所有任务、子任务、并行副屏共用的那一份。 */
        val shared = RateLimitGovernor()

        const val MIN_RETRY_AFTER_MS = 1_000L
        const val RETRY_AFTER_CAP_MS = 30_000L
        const val BASE_BACKOFF_MS = 1_000L
        const val MAX_BACKOFF_MS = 60_000L

        internal fun backoff(n: Int): Long {
            var ms = BASE_BACKOFF_MS
            repeat(minOf(n - 1, 6).coerceAtLeast(0)) { ms *= 2 }
            return minOf(ms, MAX_BACKOFF_MS)
        }
    }
}
