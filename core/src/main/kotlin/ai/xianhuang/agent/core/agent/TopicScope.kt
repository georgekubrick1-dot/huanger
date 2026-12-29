package ai.xianhuang.agent.core.agent

/**
 * 话题归属(0.7.2.3):同一对话里聊着话题 A,插了 B,又回到 A。开跑前判出这一句属于哪个话题([Verdict]),
 * 再按归属挑出交给任务的之前几轮([select]):上下文、复核用的「之前用户说的话」、办成判断、路书录制、续跑都从这份读,
 * 不用逐处改。判不准一律当 [Verdict.Same],和没有这个功能时一模一样。
 *
 * [topicOf] 是每一轮属于哪个话题(话题的起始轮号);不在本话题里的轮次不交出去,只在 [Scoped.note] 里留一句它们的标题,
 * 让模型知道中间还聊过别的(说「刚才那个」时不至于装作不知道),但不会被那些内容带偏。
 */
object TopicScope {
    /** 这一句的归属。 */
    sealed interface Verdict {
        /** 接着最近的那个话题(含判不准):照旧把最近几轮都交出去。 */
        data object Same : Verdict
        /** 全新的话题:之前的轮次一轮不交,只留其他话题的标题。 */
        data class New(val title: String) : Verdict
        /** 回到之前的某个话题(它的起始轮号 [start]):只交那个话题的轮次。 */
        data class Back(val start: Int) : Verdict
    }

    /** 一个话题:起始轮号与标题(和 app 侧 ConversationStore.Topic 对应)。 */
    data class Topic(val start: Int, val title: String)

    /** 挑出来的之前几轮,和给模型的一句说明(没有为 null)。 */
    data class Scoped(val turns: List<Turn>, val note: String?)

    /** 摘要里最多列几个别的话题。 */
    const val MAX_OTHER_TITLES = 4

    /**
     * 按 [verdict] 挑之前的轮次。[topicOf] 第 i 轮属于哪个话题(起始轮号),和 [turns] 一样长;短了的轮次按最后一个话题算。
     * [topics] 是本对话已有的话题。
     */
    fun select(turns: List<Turn>, topicOf: List<Int>, topics: List<Topic>, verdict: Verdict): Scoped {
        if (turns.isEmpty()) return Scoped(turns, null)
        val owner = { i: Int -> topicOf.getOrNull(i) ?: topicOf.lastOrNull() ?: 0 }
        return when (verdict) {
            Verdict.Same -> Scoped(turns, null)
            is Verdict.New -> {
                val others = topics.map { it.title }.filter { it.isNotBlank() }.distinct().takeLast(MAX_OTHER_TITLES)
                // 上一话题最后一轮的结局留一句(现存状态,如「已设 15:01、16:01 两条闹钟」),不带细节,免得新任务把刚做过的事当没发生
                val last = turns.lastOrNull { !notUserTurn(it) }?.outcome?.trim()?.take(LAST_OUTCOME_CHARS)?.takeIf { it.isNotEmpty() }
                val note = listOfNotNull(
                    if (others.isEmpty()) null else NEW_NOTE + others.joinToString("; ") { "「$it」" },
                    last?.let { LAST_NOTE + it },
                ).joinToString("\n").ifEmpty { null }
                Scoped(emptyList(), note)
            }
            is Verdict.Back -> {
                val mine = turns.indices.filter { owner(it) == verdict.start }
                // 目标话题一轮都对不上(数据坏了):保守地照旧
                if (mine.isEmpty()) return Scoped(turns, null)
                val after = (mine.last() + 1 until turns.size).map(owner).distinct()
                val skipped = topics.filter { it.start in after && it.start != verdict.start }.map { it.title }.filter { it.isNotBlank() }
                Scoped(mine.map { turns[it] }, if (skipped.isEmpty()) null else BACK_NOTE + skipped.takeLast(MAX_OTHER_TITLES).joinToString("; ") { "「$it」" })
            }
        }
    }

    /** 每一轮属于哪个话题:有记下的用记下的,没记的按话题区间(起始轮号 ≤ 它的最后一个话题)推出,和旧数据一致。 */
    fun owners(turnCount: Int, topics: List<Topic>, recorded: Map<Int, Int>): List<Int> {
        val starts = topics.map { it.start }.sorted()
        return (0 until turnCount).map { i -> recorded[i] ?: starts.lastOrNull { it <= i } ?: 0 }
    }

    /** 话题说明那一轮的 [Turn.runId] 前缀:不是用户说的话,也没有运行记录。 */
    const val NOTE_RUN_PREFIX = "topic-note:"

    fun isNote(t: Turn): Boolean = t.runId?.startsWith(NOTE_RUN_PREFIX) == true

    /** 不算用户说过的话的轮次(通知提醒、话题说明):进「之前用户说的话」、续跑判断前先去掉。 */
    fun notUserTurn(t: Turn): Boolean = NoticeTurn.isNotice(t) || isNote(t)

    /** 交给任务的之前几轮:挑出来的轮次,有说明时在最前面插一轮说明。 */
    fun priorFor(turns: List<Turn>, topicOf: List<Int>, topics: List<Topic>, verdict: Verdict): List<Turn> {
        val s = select(turns, topicOf, topics, verdict)
        return if (s.note == null) s.turns else listOf(Turn("", s.note, "succeeded", runId = NOTE_RUN_PREFIX + verdict.javaClass.simpleName.lowercase())) + s.turns
    }

    const val NEW_NOTE = "This message starts a new topic in this conversation, unrelated to what came before. " +
        "Earlier in this conversation the user talked about other things (do not carry their details over unless the user refers to them): "
    const val LAST_OUTCOME_CHARS = 200
    const val LAST_NOTE = "Result of the previous turn (current state, for reference only): "
    const val BACK_NOTE = "The user has come back to an earlier topic of this conversation; the turns below are that topic. " +
        "In between they talked about something else, left out here: "
}
