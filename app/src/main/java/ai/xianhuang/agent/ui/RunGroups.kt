package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.agent.Turn

/**
 * 一个「运行过程」(对话页顶部的吊顶)由哪几轮组成。
 *
 * - 0.6.14:用户发起的那一轮,加上并进它的跟进(外卖查单、问反馈、一次性复查,见 [Turn.parentRunKey])
 *   和这些跟进不记轮次的条件检查(只记在 [Turn.stageRuns] 里)。
 * - 0.6.16.1:同一个任务里用户接着说的各轮(补充信息、回答上一轮结尾问的话、追加要求)也并进去,不另起一张吊顶。
 *   「同一个任务」按对话里已有的话题([ai.xianhuang.agent.chat.Topic],`ConversationTitler.splitIfNewTopic` 判的,
 *   判断不了就不拆)认:同一个话题里用户发起的各轮是同一个任务;换了话题、或用户开口就说「新任务」「换个事」
 *   ([TaskBoundary.explicitNew])才开新的一张。晃儿自己发起、又不是跟进的一轮(定时任务到点、提醒)自成一张,不打断用户的任务。
 *
 * 对话页顶部的工作进度、长按「查看这一轮的过程」、运行过程页、点数都按这里合成一个,不各算各的。
 * [topicStarts] 为 null(话题还没读到)时只按跟进并,和 0.6.14 一样。
 * 0.7.2.3:一轮可以回到之前的话题(A→B→A),[owners] 是每一轮记下的话题起点(`ConversationStore.owners`);
 * 有它时按它认,没有(或比轮数短)的轮按 [topicStarts] 的区间推。
 */
object RunGroups {
    /** 分组只看这几样;对话页的 [Exchange] 和存下的 [Turn] 都换成它,两边是同一套规则。 */
    data class Node(
        val goal: String,
        val runId: String?,
        val runKey: String?,
        val parentRunKey: String?,
        val stageRuns: List<String>,
        /** 晃儿替用户发起的一轮(定时任务、提醒、跟进)。 */
        val system: Boolean,
    )

    fun node(ex: Exchange) = Node(ex.goal, ex.runId, ex.runKey, ex.parentRunKey, ex.stageRuns, ex.system)
    fun node(t: Turn) = Node(t.systemNote ?: t.userText, t.runId, t.runKey, t.parentRunKey, t.stageRuns, t.systemNote != null || t.scheduled)

    // ---------- 按下标的通用规则 ----------

    /** 第 [index] 轮是跟进时它并进的那一轮(总是最早那一轮);不是跟进或找不到时是它自己。 */
    private fun followRoot(nodes: List<Node>, index: Int): Int {
        val parent = nodes.getOrNull(index)?.parentRunKey ?: return index
        return nodes.indexOfFirst { it.runKey == parent }.takeIf { it in 0 until index } ?: index
    }

    /** 用户发起的一轮:不是晃儿自己发起的,也不是跟进。 */
    private fun userTurn(n: Node) = !n.system && n.parentRunKey == null

    /** 第 [index] 轮属于第几个话题(起点不超过它的最后一个);没有话题信息为 0。 */
    private fun topicOf(topicStarts: List<Int>, index: Int, owners: List<Int>?): Int =
        owners?.getOrNull(index) ?: (topicStarts.filter { it in 1..index }.maxOrNull() ?: 0)

    /** 第 [index] 轮所在那一组的第一轮(这个任务用户发起的第一轮)。 */
    fun rootOf(nodes: List<Node>, index: Int, topicStarts: List<Int>?, owners: List<Int>? = null): Int {
        if (index !in nodes.indices) return index
        var r = followRoot(nodes, index)
        // 自成一张的:话题还没读到、找不到并进的那一轮的跟进、晃儿自己发起的定时任务
        if (topicStarts == null || !userTurn(nodes[r])) return r
        while (true) {
            if (TaskBoundary.explicitNew(nodes[r].goal)) return r
            val prev = (r - 1 downTo 0).firstOrNull { userTurn(nodes[it]) } ?: return r
            if (topicOf(topicStarts, prev, owners) != topicOf(topicStarts, r, owners)) return r
            r = prev
        }
    }

    /** 和第 [root] 轮同一组的各轮(含它自己),按先后。 */
    fun membersOf(nodes: List<Node>, root: Int, topicStarts: List<Int>?, owners: List<Int>? = null): List<Int> {
        if (root !in nodes.indices) return listOf(root)
        return listOf(root) + (root + 1 until nodes.size).filter { rootOf(nodes, it, topicStarts, owners) == root }
    }

    /** 这一组的运行记录编号:各轮按先后,每轮自己的、再是记在它上面的各段,去重。 */
    fun recordIdsOf(nodes: List<Node>, root: Int, topicStarts: List<Int>?, owners: List<Int>? = null): List<String> =
        membersOf(nodes, root, topicStarts, owners).flatMap { listOfNotNull(nodes[it].runId) + nodes[it].stageRuns }.distinct()

    // ---------- 对话页([Exchange]) ----------

    /** 第 [index] 轮所在那一组的第一轮。 */
    fun rootIndex(exchanges: List<Exchange>, index: Int, topicStarts: List<Int>? = null, owners: List<Int>? = null): Int =
        rootOf(exchanges.map(::node), index, topicStarts, owners)

    /** 和第 [root] 轮同一组的各轮(含它自己),按先后。 */
    fun members(exchanges: List<Exchange>, root: Int, topicStarts: List<Int>? = null, owners: List<Int>? = null): List<Int> =
        membersOf(exchanges.map(::node), root, topicStarts, owners)

    /** 这一组的运行记录编号。 */
    fun recordIds(exchanges: List<Exchange>, root: Int, topicStarts: List<Int>? = null, owners: List<Int>? = null): List<String> =
        recordIdsOf(exchanges.map(::node), root, topicStarts, owners)

    // ---------- 存下的轮次([Turn]):运行过程页、点数 ----------

    /** 运行记录 [runId] 在 [turns] 里是哪一轮(自己的或记在 stageRuns 里的);找不到为 -1。 */
    private fun indexOfRun(turns: List<Turn>, runId: String): Int =
        turns.indexOfLast { it.runId == runId }.takeIf { it >= 0 } ?: turns.indexOfLast { runId in it.stageRuns }

    /** 已存下的轮次里,运行记录 [runId] 所在的那一组的全部记录编号(运行过程页、点数用);认不出时只有它自己。 */
    fun recordIdsOf(turns: List<Turn>, runId: String, topicStarts: List<Int>? = null, owners: List<Int>? = null): List<String> {
        val own = indexOfRun(turns, runId).takeIf { it >= 0 } ?: return listOf(runId)
        val nodes = turns.map(::node)
        return recordIdsOf(nodes, rootOf(nodes, own, topicStarts, owners), topicStarts, owners).ifEmpty { listOf(runId) }
    }

    /** 运行记录 [runId] 所在那一组的第一轮;不在任何一轮里为 null。 */
    fun rootTurn(turns: List<Turn>, runId: String, topicStarts: List<Int>? = null, owners: List<Int>? = null): Turn? {
        val own = indexOfRun(turns, runId).takeIf { it >= 0 } ?: return null
        return turns[rootOf(turns.map(::node), own, topicStarts, owners)]
    }

    /** [root] 那一组的各轮(含它自己)。 */
    fun memberTurns(turns: List<Turn>, root: Turn, topicStarts: List<Int>? = null, owners: List<Int>? = null): List<Turn> {
        val i = turns.indexOfFirst { it === root }.takeIf { it >= 0 } ?: return listOf(root)
        return membersOf(turns.map(::node), i, topicStarts, owners).map { turns[it] }
    }
}

/**
 * 用户明说这是另一件事:话一开头(前 [HEAD] 个字里)就有「新任务」「换个事」这类说法。
 * 只认明说的;别的一律当接着说(同一话题里拿不准就并进当前任务)。
 */
object TaskBoundary {
    const val HEAD = 10
    private val MARKERS = listOf("新任务", "新的任务", "换个任务", "换个事", "换件事", "另一件事", "另外一件事", "另一个任务", "另外一个任务")

    fun explicitNew(goal: String): Boolean {
        val plain = ChatCopy.plainTitle(goal).filterNot { it.isWhitespace() }
        if (plain.isEmpty()) return false
        val head = plain.take(HEAD + MARKERS.maxOf { it.length })
        return MARKERS.any { m ->
            val at = head.indexOf(m)
            // 「不是新任务」「别换个事」这类是说接着做,不算
            at in 0 until HEAD && NEGATIONS.none { n -> head.substring(0, at).endsWith(n) }
        }
    }

    private val NEGATIONS = listOf("不是", "不算", "别", "不要", "不用", "没")
}
