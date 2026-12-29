package ai.xianhuang.agent.core.memory

/** 跨会话任务摘要的检索:按关键词、App 包名、时间下限筛,给回最新的几条。 */
class TaskMemoryIndex(private val items: List<TaskMemory>) {

    /**
     * [query] 拆成词,每个词都要在目标、结论、步骤、App、网站里出现(空 = 不按词筛);
     * [app] 按包名过滤;[since] 只要这之后(含)的。新的在前。
     */
    fun search(query: String, app: String?, since: Long?, limit: Int): List<TaskMemory> {
        val words = query.trim().split(SPACES).filter { it.isNotEmpty() }
        val appKey = app?.trim()?.takeIf { it.isNotEmpty() }
        return items.asSequence()
            .filter { since == null || it.createdAt >= since }
            .filter { appKey == null || it.apps.contains(appKey) }
            .filter { m -> words.all { w -> haystack(m).any { it.contains(w, ignoreCase = true) } } }
            .sortedByDescending { it.createdAt }
            .take(limit)
            .toList()
    }

    private fun haystack(m: TaskMemory): Sequence<String> =
        sequenceOf(m.goal, m.conclusion) + m.apps.asSequence() + m.sites.asSequence() + m.steps.asSequence().map { it.label }

    private companion object {
        val SPACES = Regex("\\s+")
    }
}
