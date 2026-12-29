package ai.xianhuang.agent.core.run

import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * 本次运行在「等一块屏」上排队花掉的时间(0.7.1.2:不操作手机的任务不占屏名额,第一次要用屏时才占,满了在那一步等)。
 * 装在运行的协程上下文里;宿主排队时往上加,循环算兜底上限和目标预算时扣掉,和等用户的时间一样不算干活的时间。
 */
class ScreenQueueWait : AbstractCoroutineContextElement(Key) {
    private val total = AtomicLong()

    /** 到此刻一共排了多久(毫秒)。 */
    val ms: Long get() = total.get()

    fun add(ms: Long) { if (ms > 0) total.addAndGet(ms) }

    companion object Key : CoroutineContext.Key<ScreenQueueWait>
}
