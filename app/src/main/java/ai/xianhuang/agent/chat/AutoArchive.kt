package ai.xianhuang.agent.chat

/**
 * 自动归档:太久没有新消息的对话收进归档(和手动归档一样,随时能在历史记录的「已归档」里恢复)。
 * 默认关闭,天数在 设置 › 我的数据 › 自动归档对话 里选。移植自上游 Mika 的对话归档(642ff694c 起)。
 */
object AutoArchive {
    /** 可选的「多久没新消息就归档」天数;0 表示关闭。 */
    val DAYS = listOf(0, 7, 30, 90, 180)

    fun cutoff(days: Int, now: Long): Long = now - days * DAY_MS

    /**
     * 按设置跑一次,返回归档了几个。[running] 里的(在跑的任务)和 [currentId](用户此刻在看的)不动;
     * 置顶的、手动恢复后还在宽限期里的也不动。之后再有新的一轮写进来会自动取消归档(见 [ConversationStore.append])。
     */
    fun run(
        store: ConversationStore,
        days: Int,
        running: Collection<String> = emptyList(),
        currentId: String? = null,
        now: Long = System.currentTimeMillis(),
        isRunning: (String) -> Boolean = { false },
    ): Int {
        if (days <= 0) return 0
        val keep = running.toSet() + listOfNotNull(currentId)
        val cutoff = cutoff(days, now)
        return store.autoArchiveCandidates().asSequence()
            .filter { it.id !in keep }
            .count { store.archiveIfStillEligible(it, cutoff, at = now, isRunning = isRunning) }
    }

    private const val DAY_MS = 24L * 60 * 60 * 1000
}
