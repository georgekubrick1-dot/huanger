package ai.xianhuang.agent.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlanChatsTest {
    private fun chat(conv: String, trigger: String = "daily", due: Long = 1_000) =
        PlanChat(conv, trigger, "$trigger:$due", due, "天气 · 11月15日")

    @Test fun recordsTheSourceTriggerOfEachNewConversation() {
        val all = PlanChats.add(emptyList(), chat("c1"))
        assertEquals("daily", PlanChats.sourceOf(all, "c1")?.triggerId)
        assertEquals("c1", PlanChats.venueOf(all, "daily:1000"))
        assertNull(PlanChats.sourceOf(all, "other"))
    }

    @Test fun sameWindowIsRecordedOnlyOnce() {
        val once = PlanChats.add(emptyList(), chat("c1"))
        assertEquals(once, PlanChats.add(once, chat("c2")))
    }

    @Test fun listsAPlansConversationsNewestFirstSkippingDeletedOnes() {
        var all = emptyList<PlanChat>()
        all = PlanChats.add(all, chat("c1", due = 1_000))
        all = PlanChats.add(all, chat("c2", due = 2_000))
        all = PlanChats.add(all, chat("x", trigger = "weekly", due = 1_500))
        all = PlanChats.add(all, chat("c3", due = 3_000))
        assertEquals(listOf("c3", "c2", "c1"), PlanChats.forPlan(all, "daily").map { it.conversationId })
        assertEquals(listOf("c3", "c1"), PlanChats.forPlan(all, "daily") { it != "c2" }.map { it.conversationId })
    }

    @Test fun keepsOnlyTheNewestPerPlan() {
        var all = emptyList<PlanChat>()
        (1..5).forEach { all = PlanChats.add(all, chat("c$it", due = it * 1_000L), keep = 3) }
        all = PlanChats.add(all, chat("w", trigger = "weekly"), keep = 3)
        assertEquals(listOf("c5", "c4", "c3"), PlanChats.forPlan(all, "daily").map { it.conversationId })
        assertEquals(1, PlanChats.forPlan(all, "weekly").size)
    }

    @Test fun removingAPlanDropsItsRecordsOnly() {
        var all = PlanChats.add(emptyList(), chat("c1"))
        all = PlanChats.add(all, chat("w", trigger = "weekly"))
        assertEquals(listOf("w"), PlanChats.removePlan(all, "daily").map { it.conversationId })
    }
}
