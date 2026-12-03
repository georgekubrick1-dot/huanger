package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.run.SteerSignal
import kotlinx.coroutines.Job
import kotlinx.coroutines.ThreadContextElement
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Live task state, not an entry-time permission. Also survives NonCancellable recording scopes. */
class FinalDispatchBoundary private constructor(
    private val originalJob: Job?,
    private val pending: () -> Boolean,
) : ThreadContextElement<FinalDispatchBoundary?>, AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<FinalDispatchBoundary> {
        private val local = ThreadLocal<FinalDispatchBoundary?>()
        fun capture(context: CoroutineContext): FinalDispatchBoundary = context[Key]
            ?: FinalDispatchBoundary(context[Job], { context[SteerSignal]?.pending?.value == true })
        /** No context means a non-agent caller; it does not manufacture a task permission. */
        fun current(): FinalDispatchBoundary? = local.get()
        fun check() { local.get()?.checkTask() }
    }

    fun checkTask() {
        if (originalJob?.isActive == false) throw DispatchStopped("task_cancelled")
        if (pending()) throw DispatchStopped("skipped_for_new_message")
    }

    override fun updateThreadContext(context: CoroutineContext): FinalDispatchBoundary? =
        local.get().also { local.set(this) }
    override fun restoreThreadContext(context: CoroutineContext, oldState: FinalDispatchBoundary?) { local.set(oldState) }
}

/** A stop is not evidence that an earlier stage or a previous dispatch had no effect. */
class DispatchStopped(val reason: String) : RuntimeException(reason)

/** 投递前被拦的原因里,引擎要单独认的那几个(其余只按 `dispatch_` 前缀归类)。 */
object DispatchCodes {
    /**
     * 投递前闲晃的无障碍服务断着,什么都没发出去。系统自己会连回(多数机型一两秒,小米上别的无障碍客户端注册一次要断约 10 秒),
     * 所以它和「App 的窗口读不到」不是一回事:该等一下原样再做,不该重开 App,也不该换办法。
     */
    const val ACCESSIBILITY_OFF = "dispatch_accessibility_off"
}
