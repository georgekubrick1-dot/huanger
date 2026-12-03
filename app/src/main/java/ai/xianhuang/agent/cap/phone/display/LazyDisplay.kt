package ai.xianhuang.agent.cap.phone.display

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 用到时才建的虚拟屏:任务第一次打开 App、或第一次用系统命令、事件工具时由 [get] 建好,之后一直是同一块;纯对话的任务从头到尾不建。
 * [width]、[height] 是将要建的屏的尺寸,屏还没建时读屏用它们报尺寸。
 * 泛型只为让单元测试能换成假对象,产品里是 [LazyAgentDisplay]。
 */
class LazyDisplay<T : Any>(val width: Int, val height: Int, private val create: suspend () -> T) {
    private val lock = Mutex()
    @Volatile private var made: T? = null

    /** 已经建好的屏;还没建时为 null。不会去建。 */
    val current: T? get() = made

    /** 取屏,第一次调用时建;建失败抛出,下次再调会重试。 */
    suspend fun get(): T = made ?: lock.withLock { made ?: create().also { made = it } }

    /**
     * 换一块新屏:这块屏出不了画面(只出黑帧)时用。先建好新的,再交给 [handOver](把旧屏上的 App 挪过来、放掉旧屏),
     * 之后 [current] 就是新屏。建新屏失败抛出,旧屏照旧留着。还没建过时就是 [get]。
     * [handOver] 返回 false(旧屏上的任务没挪全,不能放旧屏)时作废新屏、[current] 退回旧屏,返回旧屏;新屏由 [handOver] 自己放掉。
     */
    suspend fun rebuild(handOver: suspend (old: T, new: T) -> Boolean): T = lock.withLock {
        val old = made ?: return@withLock create().also { made = it }
        val fresh = create()
        made = fresh
        if (handOver(old, fresh)) fresh else old.also { made = it }
    }
}

typealias LazyAgentDisplay = LazyDisplay<AgentDisplay>
