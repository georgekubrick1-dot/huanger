package ai.xianhuang.agent.core.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 整份读写;加密落盘由 app 层实现。 */
interface TaskMemoryPersistence {
    fun load(): List<TaskMemory>
    fun save(items: List<TaskMemory>)
}

/**
 * 跨会话任务摘要的唯一写入口。和 [MemoryStore] 一样:所有写方法共用一把锁,并行任务的写入串行化;
 * 写之前先读盘解密,读不出(密钥库一时不可用)时不写,免得用空表盖掉真正的文件;超出 [limit] 丢最旧的。
 * 这是机器按运行记录写的摘要,没有记忆的待批准和撤销;用户在设置里能看、能逐条删、能全部清掉。
 */
class TaskMemoryStore(
    private val persistence: TaskMemoryPersistence,
    val limit: Int = DEFAULT_LIMIT,
    /** 用户删掉了这些条目(逐条删、全部清除):云同步据此写墓碑,别的设备也删掉。 */
    private val onRemoved: (List<String>) -> Unit = {},
) {
    private val lock = Any()
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    /** 全部摘要,旧的在前。 */
    val items: StateFlow<List<TaskMemory>> = _items.asStateFlow()

    /** 文件这次读到了没有;false 时写入一律拒绝,下次再试。 */
    val available: Boolean get() = loaded

    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    private fun tryLoad(): List<TaskMemory>? = try {
        persistence.load().also { loaded = true }
    } catch (e: Exception) {
        null
    }

    /** 写进一条摘要;读不出、编号重复都返回 false(调用方不依赖它成功)。 */
    fun add(task: TaskMemory): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        if (_items.value.any { it.id == task.id }) return false
        commit((_items.value + task).sortedBy { it.createdAt }.takeLast(limit))
        true
    }

    fun forget(id: String): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        if (_items.value.none { it.id == id }) return false
        commit(_items.value.filter { it.id != id })
        onRemoved(listOf(id))
        true
    }

    /** 用户要全部清除:读不出的原文件也一并用空表覆盖。 */
    fun clearAll(): Unit = synchronized(lock) {
        val gone = _items.value.map { it.id }
        loaded = true
        commit(emptyList())
        if (gone.isNotEmpty()) onRemoved(gone)
    }

    /**
     * 云同步合并后整份换成 [next](见 [TaskMemorySync.merge]);读不出时不写,返回 false。
     * 被合并掉的不算用户删除,不回调 [onRemoved]。
     */
    fun replaceAll(next: List<TaskMemory>): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        val sorted = next.distinctBy { it.id }.sortedBy { it.createdAt }.takeLast(limit)
        if (sorted == _items.value) return true
        commit(sorted)
        true
    }

    private fun commit(next: List<TaskMemory>) {
        check(loaded) { "task memory not loaded" }
        persistence.save(next)
        _items.value = next
    }

    companion object {
        const val DEFAULT_LIMIT = 200
    }
}
