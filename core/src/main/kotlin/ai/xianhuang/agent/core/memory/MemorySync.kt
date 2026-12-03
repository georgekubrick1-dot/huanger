package ai.xianhuang.agent.core.memory

import kotlin.math.abs

/**
 * 记忆上云(`memory` 加密包)的合并规则(ADR 0048「被更新的版本挡住时先拉、合并、再推」):
 * - 条目按 `id` 并集;两边都有的取 `updatedAt` 新的那份(一样新留本机的),使用次数、最近使用时间取大的;
 * - 删除标记 [marks]:`id → 时间`。正数 = 那一刻被忘掉(压过 `updatedAt` 不晚于它的同 id 条目,之后又改过的不算被删);
 *   负数 = 那一刻被放回(撤销忘掉、撤销整理),压过更早的忘掉。两边都有的取绝对值大的;
 * - 超 [limit] 丢 `updatedAt` 最旧的;标记 [MARK_KEEP_MS](90 天)后丢、最多 [MAX_MARKS] 条。
 * 纯函数,两台设备各合各的结果一样。老版本传上来的包没有标记,按空处理。
 */
object MemorySync {
    const val MARK_KEEP_MS = 90L * 86_400_000L
    const val MAX_MARKS = 2000

    data class Merged(val items: List<MemoryItem>, val marks: Map<String, Long>)

    fun merge(
        local: List<MemoryItem>, localMarks: Map<String, Long>,
        remote: List<MemoryItem>, remoteMarks: Map<String, Long>,
        now: Long, limit: Int = 500,
    ): Merged {
        val marks = HashMap<String, Long>(localMarks)
        for ((id, at) in remoteMarks) {
            val cur = marks[id]
            // 绝对值一样时取正的(忘掉),两台算出来才一样
            if (cur == null || abs(at) > abs(cur) || (abs(at) == abs(cur) && at > cur)) marks[id] = at
        }
        // 先本机后云端:本机条目的顺序不变,云端新来的排在后面
        val byId = LinkedHashMap<String, MemoryItem>()
        for (m in local + remote) {
            val cur = byId[m.id]
            byId[m.id] = if (cur == null) m else {
                val win = if (m.updatedAt > cur.updatedAt) m else cur
                win.copy(
                    useCount = maxOf(m.useCount, cur.useCount),
                    lastUsedAt = listOfNotNull(m.lastUsedAt, cur.lastUsedAt).maxOrNull(),
                )
            }
        }
        var items = byId.values.filter { m -> marks[m.id]?.let { it <= 0 || it < m.updatedAt } ?: true }
        if (items.size > limit) {
            val keep = items.sortedByDescending { it.updatedAt }.take(limit).map { it.id }.toSet()
            items = items.filter { it.id in keep }
        }
        val kept = marks.filterValues { now - abs(it) < MARK_KEEP_MS }.entries
            .sortedByDescending { abs(it.value) }.take(MAX_MARKS).associate { it.key to it.value }
        return Merged(items, kept)
    }
}
