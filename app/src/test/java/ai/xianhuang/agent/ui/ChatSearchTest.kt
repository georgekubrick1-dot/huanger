package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatSearchTest {
    private fun row(id: String, start: Int, title: String, active: Long, pinned: Boolean = false, running: Boolean = false, current: Boolean = false) =
        TopicRow(id, start, title, active, pinned, running, current)

    @Test fun candidatesGroupTopicsPerConversationLastTopicFirst() {
        val rows = listOf(row("a", 0, "订票", 10), row("a", 3, "改签", 20, pinned = true), row("b", 0, "天气", 5))
        val c = searchCandidates(rows).associateBy { it.id }
        assertEquals(listOf("改签", "订票"), c.getValue("a").titles)
        assertEquals(true, c.getValue("a").pinned)
        assertEquals(20L, c.getValue("a").updatedAt)
        assertEquals(listOf("天气"), c.getValue("b").titles)
    }

    @Test fun rowsUseTheLastTopicStateAndDropGoneConversations() {
        val rows = listOf(row("a", 0, "订票", 10), row("a", 3, "改签", 20, running = true, current = true))
        val out = searchRows(listOf(ConversationHit("a", "订票", true, "片段", 1, "e1"), ConversationHit("gone", "x", true, null, 1)), rows) { "t$it" }
        val r = out.single()
        assertEquals("订票", r.title)
        assertEquals("片段", r.snippet)
        assertEquals("t20", r.time)
        assertEquals(true, r.running)
        assertEquals(true, r.current)
        assertEquals("e1", r.eventId)
    }

    @Test fun matchRangesMergeAndIgnoreCase() {
        assertEquals(listOf(0..2, 6..7), matchRanges("abcd  AB", listOf("ab", "bc")))
        assertEquals(emptyList<IntRange>(), matchRanges("abc", listOf("x")))
    }

    @Test fun jumpKeyOnlyForShownMessages() {
        val j = ChatJump("c", "e1", 1)
        assertEquals("body-e1", jumpKey(setOf("e1"), j))
        assertNull(jumpKey(setOf("e2"), j))
        assertNull(jumpKey(setOf("e1"), null))
    }
}
