package ai.xianhuang.agent.core.usage

import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.Usage
import ai.xianhuang.agent.core.record.RunEvent
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 一次运行里经计量的模型请求合计。运行把它放进自己的协程上下文,[metered] 套上的模型每次请求结束顺手加一笔,
 * 所以主循环之外的旁路调用(意图判断、核查、看图、压缩……)和失败重试的每一次都算在这次运行名下;
 * 不在这个上下文里的调用(交出回答后的结局判定、记忆提取)不算,Token 用量页照样都记。只在内存里加,多线程安全。
 *
 * [tokenBudget] 是本任务已报告的输入加输出 Token 上限(null 不限):每次真正发请求前 [checkBudget],到了就抛
 * [ModelError.TaskBudgetExceeded],不发、不记。循环在两步之间看 [overBudget] 决定收尾;收尾汇报那几次请求
 * 由 [beginCloseout] 放行,至多 [CLOSEOUT_CALLS] 次,之后照样拒。
 */
class RunUsageTally(val tokenBudget: Long? = null) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RunUsageTally> {
        /** 到上限后收尾汇报还能发的请求数:收尾一问(插话时至多重答两次)和对回答的核对。 */
        const val CLOSEOUT_CALLS = 4
    }

    init { require(tokenBudget == null || tokenBudget > 0) }

    private val calls = AtomicInteger()
    private val unreported = AtomicInteger()
    private val input = AtomicLong()
    private val output = AtomicLong()
    private val cached = AtomicLong()

    /** 记一次请求;[usage] 为 null 表示没报用量或调用失败。 */
    fun add(usage: Usage?) {
        calls.incrementAndGet()
        if (usage == null) {
            unreported.incrementAndGet()
            return
        }
        input.addAndGet(usage.inputTokens.toLong())
        output.addAndGet(usage.outputTokens.toLong())
        cached.addAndGet(usage.cachedInputTokens.toLong())
    }

    /** 到此刻为止的请求次数(含失败、没报用量的);宿主据此给一次任务的模型调用设兜底上限。 */
    val callCount: Int get() = calls.get()

    /** 已报告的输入加输出;缓存命中已包含在输入里,不重复相加。 */
    fun totalTokens(): Long = input.get() + output.get()

    /** 设了上限且已用到上限。 */
    fun overBudget(): Boolean = tokenBudget?.let { totalTokens() >= it } == true

    private val closeoutLeft = AtomicInteger(-1)

    /** 因 Token 上限收尾:之后的 [CLOSEOUT_CALLS] 次请求不再拦,够收尾汇报用。只生效一次。 */
    fun beginCloseout() {
        closeoutLeft.compareAndSet(-1, CLOSEOUT_CALLS)
    }

    /** 下一次真正发请求之前调;到上限且不在收尾放行里时抛 [ModelError.TaskBudgetExceeded]。 */
    fun checkBudget() {
        val limit = tokenBudget ?: return
        val used = totalTokens()
        if (used < limit) return
        if (closeoutLeft.getAndUpdate { if (it > 0) it - 1 else it } > 0) return
        throw ModelError.TaskBudgetExceeded(limit, used)
    }

    /** 此刻的合计,作为运行记录里的一条 [RunEvent.ModelCalls]。 */
    fun event(atMs: Long) = RunEvent.ModelCalls(atMs, calls.get(), unreported.get(), input.get(), output.get(), cached.get())
}
