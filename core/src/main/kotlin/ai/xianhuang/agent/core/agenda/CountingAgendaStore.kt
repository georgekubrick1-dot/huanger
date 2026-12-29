package ai.xianhuang.agent.core.agenda

/**
 * 包一层 [AgendaStore]:真的新加了一条(不是重复的那条)就调一次 [onAdded]。
 * 宿主用它给「生成安排」计数(0.6.17 安排的悬浮通知);改、删、云同步都不经过这里,不算。
 */
class CountingAgendaStore(private val inner: AgendaStore, private val onAdded: (AgendaItem) -> Unit) : AgendaStore by inner {
    override fun add(item: AgendaItem): Pair<AgendaItem, Boolean> = inner.add(item).also { (saved, added) ->
        if (added) runCatching { onAdded(saved) }
    }
}
