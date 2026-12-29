package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 内容卡按运行编号记着:写下结局的运行只读一次记录;结局还没写下、记录读不出的不记,下次再读。 */
class ContentCardMemoTest {
    private val name = "一条很长很长的笔记标题"
    private val seen = RunEvent.Observed(1, 1, name, 1, place = Place.app("com.xingin.xhs"))
    private fun ended(answer: String) = RunEvent.TaskEnded(2, "succeeded", answer)

    @Test
    fun finishedRunIsReadOnce() {
        var reads = 0
        val read: (String) -> List<RunEvent> = { reads++; listOf(seen, ended("**$name**")) }
        assertNull(ContentCardMemo.get("memo-finished"))
        assertEquals(listOf(name), ContentCardMemo.load("memo-finished", read).map { it.title })
        assertEquals(listOf(name), ContentCardMemo.get("memo-finished")?.map { it.title })
        assertEquals(listOf(name), ContentCardMemo.load("memo-finished", read).map { it.title })
        assertEquals(1, reads)
    }

    @Test
    fun finishedRunWithoutContentIsRememberedAsEmpty() {
        var reads = 0
        val read: (String) -> List<RunEvent> = { reads++; listOf(seen, ended("没找到合适的")) }
        assertTrue(ContentCardMemo.load("memo-empty", read).isEmpty())
        assertEquals(emptyList<Any>(), ContentCardMemo.get("memo-empty"))
        ContentCardMemo.load("memo-empty", read)
        assertEquals(1, reads)
    }

    @Test
    fun runStillBeingWrittenIsReadAgain() {
        var events: List<RunEvent> = listOf(seen)
        val read: (String) -> List<RunEvent> = { events }
        assertTrue(ContentCardMemo.load("memo-pending", read).isEmpty())
        assertNull(ContentCardMemo.get("memo-pending"))
        events = events + ended("**$name**")
        assertEquals(listOf(name), ContentCardMemo.load("memo-pending", read).map { it.title })
    }

    @Test
    fun unreadableRecordIsNotRemembered() {
        assertTrue(ContentCardMemo.load("memo-broken") { error("disk") }.isEmpty())
        assertNull(ContentCardMemo.get("memo-broken"))
        // 记录已被清掉(读出来是空的):也不记
        assertTrue(ContentCardMemo.load("memo-gone") { emptyList() }.isEmpty())
        assertNull(ContentCardMemo.get("memo-gone"))
    }
}
