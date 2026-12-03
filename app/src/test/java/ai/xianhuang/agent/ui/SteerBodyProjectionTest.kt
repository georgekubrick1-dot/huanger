package ai.xianhuang.agent.ui

import ai.xianhuang.agent.chat.ConversationStore
import ai.xianhuang.agent.core.agent.Interaction
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.task.SteerNote
import ai.xianhuang.agent.task.SteerState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SteerBodyProjectionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val note = SteerNote("stable-id", "相同文字", SteerState.Pending, at = 10)
    private fun ui(notes: List<SteerNote> = listOf(note)) = ChatUi(conversationId = "c", exchanges = listOf(
        Exchange("task", emptyList(), ExchangeStatus.Working, true, steers = notes)))

    @Test fun classifyingOrHeldBeforeCheckpointIsVisible() {
        val before = ui()
        assertEquals(listOf("相同文字"), displayedBody(before).map { it.text })
        assertEquals(listOf("steer:stable-id"), displayedBody(before).map { it.eventId })
        val reordered = ui(listOf(note.copy(id = "other", text = "另一句"), note))
        assertEquals(setOf("steer:other", "steer:stable-id"), displayedBody(reordered).map { it.eventId }.toSet())
    }

    @Test fun checkpointAndReopenKeepOneAndHiddenReplayStaysHidden() {
        val dir = tmp.newFolder()
        val store = ConversationStore(dir)
        store.startTurn("c", Turn("task", "", "running", runKey = "run", at = 1,
            interactions = listOf(Interaction("steer", answer = note.text, at = 10, messageId = note.id))))
        val persisted = store.bodyMessages("c")
        val after = ui().copy(bodyMessages = persisted)
        assertEquals(1, displayedBody(after).count { it.sourceEventId == note.id })
        store.hideBody("c", "steer:stable-id")
        val reopened = ConversationStore(dir)
        val hidden = ui().copy(bodyMessages = reopened.bodyMessages("c"), hiddenBodyIds = reopened.hiddenBodyIds("c"))
        assertFalse(displayedBody(hidden).any { it.sourceEventId == note.id })
        assertEquals(note.text, reopened.turns("c", includeRunning = true).single().interactions.single().answer)
        // 隐藏只是不显示,这句话仍在当前轮里等着交给模型
        assertEquals(SteerState.Pending, hidden.exchanges.single().steers.single().state)
    }

    @Test fun checkpointAsAnswerUsesSameIdAndCompletedSnapshotAddsNoDuplicate() {
        val store = ConversationStore(tmp.newFolder())
        val turn = Turn("task", "done", "succeeded", runKey = "run", at = 1,
            steers = listOf(note.text), interactions = listOf(Interaction("ask", "配送?", answer = note.text, at = 5, answeredAt = 10, messageId = note.id)))
        store.append("c", turn)
        val persisted = store.bodyMessages("c")
        assertEquals(1, persisted.count { it.eventId == "steer:${note.id}" })
        assertEquals(1, persisted.count { it.text == note.text })
        val reopened = ChatUi(conversationId = "c", exchanges = listOf(ChatViewModel.fromTurn(turn)), bodyMessages = persisted)
        assertEquals(persisted, displayedBody(reopened))
    }

    @Test fun publishedBodyWinsOverTemporaryInputWithTheSameId() {
        val published = displayedBody(ui()).single().copy(text = "已发布的原文")
        assertEquals(listOf(published), displayedBody(ui().copy(bodyMessages = listOf(published))))
        assertEquals(listOf(published), displayedBody(ui(listOf(note.copy(state = SteerState.Joined))).copy(bodyMessages = listOf(published))))
    }
}
