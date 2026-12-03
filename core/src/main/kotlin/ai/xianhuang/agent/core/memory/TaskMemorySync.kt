package ai.xianhuang.agent.core.memory

/**
 * 任务摘要上云(`task_memory` 加密包,ADR 0025 修订)的合并规则:按 `id` 并集;墓碑压过 `at` 之前的同 id 条目;
 * 超 [limit] 丢最旧的;墓碑 [TOMB_KEEP_MS](90 天)后丢、最多 [MAX_TOMBS] 条。纯函数,两台设备各合各的结果一样。
 */
object TaskMemorySync {
    const val TOMB_KEEP_MS = 90L * 86_400_000L
    const val MAX_TOMBS = 1000

    data class Merged(val items: List<TaskMemory>, val tombstones: Map<String, Long>)

    fun merge(
        local: List<TaskMemory>, localTombs: Map<String, Long>,
        remote: List<TaskMemory>, remoteTombs: Map<String, Long>,
        now: Long, limit: Int = TaskMemoryStore.DEFAULT_LIMIT,
    ): Merged {
        val tombs = HashMap<String, Long>(localTombs)
        for ((id, at) in remoteTombs) if ((tombs[id] ?: Long.MIN_VALUE) < at) tombs[id] = at
        val byId = LinkedHashMap<String, TaskMemory>()
        for (t in local + remote) if (t.id !in byId) byId[t.id] = t
        // 墓碑在条目建立之后才压得过它(同 id 重新写入的不算被删)
        val items = byId.values.filter { t -> tombs[t.id]?.let { it < t.createdAt } ?: true }
            .sortedBy { it.createdAt }.takeLast(limit)
        val keptTombs = tombs.filterValues { now - it < TOMB_KEEP_MS }.entries
            .sortedByDescending { it.value }.take(MAX_TOMBS).associate { it.key to it.value }
        return Merged(items, keptTombs)
    }
}
