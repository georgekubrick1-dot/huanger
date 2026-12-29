package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class HistorySelectTest {
    private fun row(id: String, start: Int, running: Boolean = false) =
        TopicRow(id, start, "$id#$start", active = 0L, pinned = false, running = running, current = false)

    /** 多选按对话选:一个对话只留最后一个话题那一行,顺序照原列表。 */
    @Test fun oneRowPerConversation() {
        val rows = listOf(row("a", 0), row("a", 3), row("b", 0), row("a", 7))
        assertEquals(listOf("b#0", "a#7"), selectableRows(rows).map { it.title })
    }

    /** 全选不包括在跑任务的对话。 */
    @Test fun selectAllSkipsRunning() {
        val rows = listOf(row("a", 0), row("b", 0, running = true), row("c", 2))
        assertEquals(setOf("a", "c"), selectableIds(rows))
    }

    /** 0.6.14 S12:存储里标着进行中的对话(新对话里第一个任务在跑)在历史里排最前、标进行中,多选时不能选。 */
    @org.junit.Rule @JvmField val tmp = org.junit.rules.TemporaryFolder()

    @Test fun storedRunningConversationIsListedAsRunning() {
        val store = ai.xianhuang.agent.chat.ConversationStore(tmp.newFolder())
        val all = listOf(
            ai.xianhuang.agent.chat.ConversationSummary("old", "查天气", 100L),
            ai.xianhuang.agent.chat.ConversationSummary("new", "帮我查一下明天四城的天气", 50L, running = true),
        )
        val rows = topicRows(all, store, running = emptySet(), currentId = null)
        assertEquals(listOf("new" to true, "old" to false), rows.map { it.conversationId to it.running })
        assertEquals(setOf("old"), selectableIds(rows))
    }
}
