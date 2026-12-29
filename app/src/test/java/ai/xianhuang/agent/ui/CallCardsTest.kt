package ai.xianhuang.agent.ui

import ai.xianhuang.agent.calls.CallFeed
import ai.xianhuang.agent.calls.CallFeedLine
import ai.xianhuang.agent.calls.CallLine
import ai.xianhuang.agent.calls.CallRecord
import ai.xianhuang.agent.calls.CallRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallCardsTest {
    private fun record(id: String, conversation: String?, at: Long, connected: Boolean = true) = CallRecord(
        id = id, number = "0", conversationId = conversation, startedAt = at, connectedAt = if (connected) at + 5_000 else null, endedAt = at + 65_000,
        status = if (connected) CallRecord.COMPLETED else CallRecord.NO_ANSWER, goal = "g", questions = listOf("q"),
        transcript = if (connected) listOf(CallLine(CallLine.AI, "Hi", at + 5_100), CallLine(CallLine.OTHER, "Hello", at + 8_000)) else emptyList(),
    )

    private fun feed(id: String, conversation: String?, at: Long, phase: CallRuntime.Phase = CallRuntime.Phase.Active) = CallFeed(
        id, conversation, "en", phase, at, at + 5_000, listOf(CallFeedLine(CallLine.AI, "Hi"), CallFeedLine(CallLine.OTHER, "Hel", final = false)),
    )

    @Test fun liveCallShowsInItsOwnConversationOnly() {
        val f = feed("b", "c1", 2_000)
        val cards = CallCards.of("c1", f, listOf(record("a", "c1", 1_000), record("x", "c2", 1_500)))
        assertEquals(listOf("a", "b"), cards.map { it.id })
        assertTrue(cards[1].live)
        assertEquals(false, cards[1].lines.last().final)
        assertEquals(emptyList<CallCard>(), CallCards.of("c2", f, emptyList()))
        assertEquals(emptyList<CallCard>(), CallCards.of(null, f, listOf(record("a", null, 1))))
    }

    @Test fun savedRecordReplacesTheLiveCardInPlace() {
        // 记录存下和实时内容清掉之间有一瞬间两边都有:只画记录那一张,id 和时刻不变(位置不跳)
        val cards = CallCards.of("c1", feed("b", "c1", 2_000, CallRuntime.Phase.Ending), listOf(record("b", "c1", 2_000)))
        assertEquals(1, cards.size)
        assertEquals(false, cards[0].live)
        assertEquals(CallRecord.COMPLETED, cards[0].status)
        assertEquals(2_000L, cards[0].at)
        assertEquals(listOf("Hi", "Hello"), cards[0].lines.map { it.text })
    }

    @Test fun unansweredCallStillLeavesACard() {
        val card = CallCards.of("c1", null, listOf(record("a", "c1", 1_000, connected = false))).single()
        assertEquals(CallRecord.NO_ANSWER, card.status)
        assertEquals(null, card.connectedAt)
        assertTrue(card.lines.isEmpty())
    }

    @Test fun clockFormatsMinutesAndSeconds() {
        assertEquals("0:00", CallCards.clock(-3))
        assertEquals("0:07", CallCards.clock(7))
        assertEquals("2:41", CallCards.clock(161))
        assertEquals("61:05", CallCards.clock(3665))
    }
}
