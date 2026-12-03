package ai.xianhuang.agent.core.action

/**
 * 本对话近期用 phone_set_alarm 设好的闹钟(0.7.2.2 荣耀回归 P1-1 / backlog I):用户上一轮设了「交电费」闹钟,
 * 这一轮说「把刚才设的闹钟删掉」,在时钟里删它和撤回本对话刚建的日程一样不先问(见 [OWN_FRESH_MS])。
 *
 * 只在进程内存里记,按对话分开;App 重启、别的对话、超过 [OWN_FRESH_MS] 的都不算(照旧先问)。
 * 只记标签和时刻,不记别的;每个对话最多留 [MAX_PER_CONVERSATION] 条。
 */
object RecentAlarms {
    /** 一个设好的闹钟:[time] 是「09:00」,[label] 是用户给的标签(没有为 null),[atMs] 是设好的时刻。 */
    data class Entry(val time: String, val label: String?, val atMs: Long)

    private val byConversation = HashMap<String, ArrayDeque<Entry>>()

    @Synchronized fun record(conversationId: String?, time: String, label: String?, atMs: Long) {
        val conv = conversationId?.takeIf { it.isNotBlank() } ?: return
        val q = byConversation.getOrPut(conv) { ArrayDeque() }
        q.addLast(Entry(time, label?.trim()?.takeIf { it.isNotEmpty() }, atMs))
        while (q.size > MAX_PER_CONVERSATION) q.removeFirst()
    }

    /** [conversationId] 里 [nowMs] 往前 [windowMs] 内设好的闹钟;没有为空。 */
    @Synchronized fun fresh(conversationId: String?, nowMs: Long, windowMs: Long): List<Entry> {
        val conv = conversationId?.takeIf { it.isNotBlank() } ?: return emptyList()
        return byConversation[conv]?.filter { nowMs - it.atMs in 0..windowMs }.orEmpty()
    }

    /** [s] 是 [recent] 里某个闹钟的编辑页:闹钟名一样;编辑页读得出时刻时时刻也一样。列表页、没起名的闹钟不算。 */
    fun editing(s: ai.xianhuang.agent.core.uistate.ScreenSnapshot, recent: List<Entry>): Boolean {
        if (recent.isEmpty()) return false
        val label = ai.xianhuang.agent.core.gate.ClockAlarm.editingLabel(s) ?: return false
        val time = ai.xianhuang.agent.core.gate.ClockAlarm.editingTime(s)
        val n = ai.xianhuang.agent.core.gate.ClockAlarm::norm
        return recent.any { r -> r.label != null && n(r.label) == n(label) && (time == null || time == r.time) }
    }

    /** 测试用:清空。 */
    @Synchronized fun clear() = byConversation.clear()

    private const val MAX_PER_CONVERSATION = 16

    /** 本对话这么久内建的日程、设的闹钟算「刚建的」,撤回它不先问(日程、闹钟同一口径)。 */
    const val OWN_FRESH_MS = 30 * 60_000L
}
