package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 信源卡按运行编号记着,同内容卡:写下结局的运行只读一次记录;本机另外不算的包(桌面)由调用方给。 */
class SourceCardMemoTest {
    private val weather = "com.example.weather"
    private val home = "com.example.home"
    private fun seen(pkg: String) = RunEvent.Observed(1, 1, "北京 明天 晴 最高 3 度", 1, place = Place.app(pkg))
    private val ended = RunEvent.TaskEnded(2, "succeeded", "明天北京晴。")

    @Test
    fun finishedRunIsReadOnceAndSkipsLaunchers() {
        var reads = 0
        val read: (String) -> List<RunEvent> = { reads++; listOf(seen(home), seen(weather), ended) }
        assertEquals(listOf(weather), SourceCardMemo.load("source-finished", read) { it == home }.map { it.pkg })
        assertEquals(listOf(weather), SourceCardMemo.get("source-finished")?.map { it.pkg })
        SourceCardMemo.load("source-finished", read)
        assertEquals(1, reads)
    }

    @Test
    fun runStillBeingWrittenIsReadAgain() {
        var events: List<RunEvent> = listOf(seen(weather))
        assertTrue(SourceCardMemo.load("source-pending", { events }).isEmpty())
        assertNull(SourceCardMemo.get("source-pending"))
        events = events + ended
        assertEquals(listOf(weather), SourceCardMemo.load("source-pending", { events }).map { it.pkg })
    }
}
