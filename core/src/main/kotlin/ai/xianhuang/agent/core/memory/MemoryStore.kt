package ai.xianhuang.agent.core.memory

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 一次变更;[undoToken] 交给 [MemoryStore.undo] 可恢复到变更之前。 */
sealed interface Change {
    val undoToken: String

    /** [repeated]:只说过一次的要求([MemoryCandidates])又说了一次,这才记成长期的(卡片下的提示换一种说法)。 */
    data class Added(val item: MemoryItem, override val undoToken: String, val repeated: Boolean = false) : Change
    data class Updated(val item: MemoryItem, val before: MemoryItem, override val undoToken: String) : Change
    data class Forgot(val before: MemoryItem, override val undoToken: String) : Change
}

/** 整份读写;加密落盘由 app 层实现。 */
interface MemoryPersistence {
    fun load(): List<MemoryItem>
    fun save(items: List<MemoryItem>)
}

/** [code]:`sensitive`|`too_long`|`memory_full`|`not_found`|`unavailable`(记忆文件暂时读不出)。 */
class MemoryRejected(val code: String) : Exception(code)

/**
 * 记忆的唯一写入口。所有写方法共用一把锁:并行任务的写入串行化。
 * 写入前过 [SensitiveFilter];每次变更整份落盘;撤销令牌只在内存里保留最近 [UNDO_KEEP] 个。
 */
class MemoryStore(
    private val persistence: MemoryPersistence,
    val clock: () -> Long,
    private val ids: () -> String,
    val limit: Int = 500,
    /**
     * 云同步的删除标记用:用户忘掉、撤销新增、整理合并去掉了哪些编号(`removed`),撤销忘掉、撤销整理放回了哪些(`revived`)。
     * 落盘成功后在锁内调用。全部清除([clearAll])按全部忘掉报;[mergeSync] 不报。
     */
    private val onSyncMark: ((removed: List<String>, revived: List<String>) -> Unit)? = null,
) {
    private val lock = Any()
    // 读不出(密钥库一时不可用)时先当空的用,但不许写:写了就会用空表盖掉真正的记忆文件
    @Volatile private var loaded = false
    private val _items = MutableStateFlow(tryLoad() ?: emptyList())
    val items: StateFlow<List<MemoryItem>> = _items.asStateFlow()

    /** 记忆文件这次读到了没有;false 时写入一律拒绝(`unavailable`),[reloadIfNeeded] 下次再试。 */
    val available: Boolean get() = loaded

    /** 之前没读出来就再读一次(每个任务开始、每次写入前调用);读到返回 true。 */
    fun reloadIfNeeded(): Boolean = synchronized(lock) {
        if (loaded) return true
        val got = tryLoad() ?: return false
        _items.value = got
        true
    }

    private fun tryLoad(): List<MemoryItem>? = try {
        persistence.load().map(::promoteStanding).also { loaded = true }
    } catch (e: Exception) {
        null
    }

    /**
     * 0.6.11 以前,用户亲口说的「以后/默认……」也被存成待批准的做法,一直没进上下文(XH2-001)。读出来时按原话补成生效,
     * 不改文件;下次写入时随整份落盘。
     */
    private fun promoteStanding(m: MemoryItem): MemoryItem =
        if (m.kind == MemoryKind.procedure && m.status == MemoryStatus.pending && m.source.type == "user_said" &&
            m.source.quote?.let(MemoryExtractor::isStanding) == true) m.copy(status = MemoryStatus.active) else m

    // 插入顺序即新旧顺序,超出时丢最旧的
    private val undos = LinkedHashMap<String, Change>()

    /**
     * [standing]:用户亲口说了这是以后的固定要求(「以后/默认/每次……」,见 [MemoryExtractor.isStanding]),做法直接生效;
     * 否则做法等用户批准。事实和偏好总是直接生效。
     */
    fun add(kind: MemoryKind, content: String, keywords: List<String>, source: MemorySource, standing: Boolean = false): Result<Change.Added> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val text = clean(content)
        val kws = cleanKeywords(keywords)
        check(text, kws, source)?.let { return Result.failure(it) }
        if (_items.value.size >= limit) return Result.failure(MemoryRejected("memory_full"))
        val now = clock()
        val item = MemoryItem(
            id = ids(), kind = kind, content = text, keywords = kws, source = source,
            status = if (kind == MemoryKind.procedure && !standing) MemoryStatus.pending else MemoryStatus.active,
            createdAt = now, updatedAt = now,
        )
        commit(_items.value + item)
        Result.success(remember { Change.Added(item, it) })
    }

    /**
     * [keywords]/[source] 为 null 时沿用原值。做法被新的非手写来源(模型提取、memory_save)改动后要重新批准;
     * 用户在设置里改(manual)或不带来源的改动保持原状态;[standing](用户亲口说了以后都这样)时直接生效。
     */
    fun update(id: String, content: String, keywords: List<String>?, source: MemorySource?, standing: Boolean = false): Result<Change.Updated> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val before = _items.value.find { it.id == id } ?: return Result.failure(MemoryRejected("not_found"))
        val text = clean(content)
        val kws = keywords?.let(::cleanKeywords) ?: before.keywords
        val src = source ?: before.source
        check(text, kws, src)?.let { return Result.failure(it) }
        val reapprove = before.kind == MemoryKind.procedure && source != null && source.type != "manual" && !standing
        val item = before.copy(
            content = text, keywords = kws, source = src, updatedAt = clock(),
            replaces = if (text != before.content) before.content else before.replaces,
            status = if (standing && before.kind == MemoryKind.procedure) MemoryStatus.active else if (reapprove) MemoryStatus.pending else before.status,
        )
        commit(_items.value.map { if (it.id == id) item else it })
        Result.success(remember { Change.Updated(item, before, it) })
    }

    fun forget(id: String): Result<Change.Forgot> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val before = _items.value.find { it.id == id } ?: return Result.failure(MemoryRejected("not_found"))
        commit(_items.value.filter { it.id != id })
        onSyncMark?.invoke(listOf(id), emptyList())
        Result.success(remember { Change.Forgot(before, it) })
    }

    /**
     * 令牌未知、过期或已用过 → false。更新的撤销只在条目仍是这次改后的样子时才做(之后又被改过/忘掉 → false),
     * 免得把后来的改动一并抹掉。落盘失败时抛出,令牌保留可重试。
     */
    fun undo(token: String): Boolean = synchronized(lock) {
        val change = undos[token] ?: return false
        val cur = _items.value
        val next = when (change) {
            is Change.Added -> cur.filter { it.id != change.item.id }
            is Change.Updated -> {
                // 只看这次改动的字段;之后的使用计数、置顶不算「又被改过」,恢复时也保留
                val now = cur.find { it.id == change.item.id }
                if (now == null || now.content != change.item.content || now.keywords != change.item.keywords || now.source != change.item.source) return false
                val restored = change.before.copy(useCount = now.useCount, lastUsedAt = now.lastUsedAt, pinned = now.pinned)
                cur.map { if (it.id == restored.id) restored else it }
            }
            is Change.Forgot -> cur.filter { it.id != change.before.id } + change.before
        }
        commit(next)
        undos.remove(token)
        when (change) {
            is Change.Added -> onSyncMark?.invoke(listOf(change.item.id), emptyList())
            is Change.Forgot -> onSyncMark?.invoke(emptyList(), listOf(change.before.id))
            is Change.Updated -> Unit
        }
        true
    }

    /**
     * 把快照里的条目原样放回(定期整理的撤销):编号已在的跳过,其余按原编号、原内容、原计数追加。
     * 不过敏感关卡(这些都是当初过了关卡的原条目);读不出时返回 0。返回放回了几条。
     */
    fun restore(snapshot: List<MemoryItem>): Int = synchronized(lock) {
        if (!reloadIfNeeded()) return 0
        val have = _items.value.map { it.id }.toSet()
        val back = snapshot.filter { it.id !in have }.distinctBy { it.id }
        if (back.isEmpty()) return 0
        commit(_items.value + back)
        onSyncMark?.invoke(emptyList(), back.map { it.id })
        back.size
    }

    /**
     * 定期整理的合并:一次落盘里加上合并后的 [merged](过敏感与长度关卡)并去掉 [ids]。
     * 有一条不在、或 [merged] 不合格就整个不做。
     */
    fun replaceWith(ids: List<String>, merged: MemoryItem): Result<MemoryItem> = synchronized(lock) {
        if (!reloadIfNeeded()) return Result.failure(MemoryRejected("unavailable"))
        val set = ids.toSet()
        if (set.size < 2 || _items.value.count { it.id in set } != set.size) return Result.failure(MemoryRejected("not_found"))
        val text = clean(merged.content)
        val kws = cleanKeywords(merged.keywords)
        check(text, kws, merged.source)?.let { return Result.failure(it) }
        val item = merged.copy(content = text, keywords = kws)
        commit(_items.value.filter { it.id !in set } + item)
        onSyncMark?.invoke(ids.filter { it != item.id }.distinct(), emptyList())
        Result.success(item)
    }

    /** 按编号去掉一条,不留撤销令牌(定期整理自己有快照)。 */
    fun remove(id: String): Boolean = synchronized(lock) {
        if (!reloadIfNeeded()) return false
        if (_items.value.none { it.id == id }) return false
        commit(_items.value.filter { it.id != id })
        onSyncMark?.invoke(listOf(id), emptyList())
        true
    }

    fun approve(id: String): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        if (cur.none { it.id == id && it.status == MemoryStatus.pending }) return false
        commit(cur.map { if (it.id == id) it.copy(status = MemoryStatus.active) else it })
        true
    }

    fun setPinned(id: String, pinned: Boolean): Unit = synchronized(lock) {
        if (!loaded) return
        val cur = _items.value
        if (cur.none { it.id == id }) return
        commit(cur.map { if (it.id == id) it.copy(pinned = pinned) else it })
    }

    fun markUsed(ids: List<String>): Unit = synchronized(lock) {
        if (ids.isEmpty() || !loaded) return
        val set = ids.toSet()
        val now = clock()
        commit(_items.value.map { if (it.id in set) it.copy(useCount = it.useCount + 1, lastUsedAt = now) else it })
    }

    /** 云同步用:本机还没有记忆时,用服务器上的那份恢复。本机已有内容或读不出时不动,返回 false。 */
    fun restoreIfEmpty(items: List<MemoryItem>): Boolean = synchronized(lock) {
        if (!loaded || _items.value.isNotEmpty() || items.isEmpty()) return false
        commit(items.take(limit))
        true
    }

    /**
     * 云同步用:在锁内把本机这份交给 [merge](和云端那份合并),结果和本机不一样才落盘。
     * 读不出时不动,返回 false;落盘了返回 true。不过敏感关卡(云端条目当初在别的设备上过了关卡)。
     */
    fun mergeSync(merge: (List<MemoryItem>) -> List<MemoryItem>): Boolean = synchronized(lock) {
        if (!loaded) return false
        val cur = _items.value
        val next = merge(cur)
        if (next == cur) return false
        commit(next)
        true
    }

    /** 用户要全部清除:读不出的原文件也一并用空表覆盖,这正是用户的意思。清掉的编号报给云同步,免得推之前的合并又把云端那份并回来。 */
    fun clearAll(): Unit = synchronized(lock) {
        undos.clear()
        // 读不出时这里是空的:那些条目报不了,云端还有的话会并回来
        val gone = _items.value.map { it.id }
        loaded = true
        commit(emptyList())
        if (gone.isNotEmpty()) onSyncMark?.invoke(gone, emptyList())
    }

    private fun check(content: String, keywords: List<String>, source: MemorySource): MemoryRejected? {
        if (content.isEmpty() || content.length > MAX_CONTENT) return MemoryRejected("too_long")
        val texts = listOf(content) + keywords + listOfNotNull(source.quote)
        if (texts.any { SensitiveFilter.hit(it) != null }) return MemoryRejected("sensitive")
        return null
    }

    // 换行、连续空白压成一个空格:记忆块按行编号,内容里不能有换行
    private fun clean(content: String) = WHITESPACE.replace(content.trim(), " ")

    private fun cleanKeywords(keywords: List<String>) =
        keywords.map(::clean).filter { it.isNotEmpty() }.distinct().take(MAX_KEYWORDS)

    private fun commit(next: List<MemoryItem>) {
        // 兜底:任何写入都不能在没读到原文件时发生
        check(loaded) { "memory not loaded" }
        persistence.save(next)
        _items.value = next
    }

    private fun <C : Change> remember(make: (String) -> C): C {
        val change = make(ids())
        undos[change.undoToken] = change
        while (undos.size > UNDO_KEEP) undos.remove(undos.keys.first())
        return change
    }

    companion object {
        const val MAX_CONTENT = 200
        const val MAX_KEYWORDS = 8
        const val UNDO_KEEP = 50
        private val WHITESPACE = Regex("\\s+")
    }
}
