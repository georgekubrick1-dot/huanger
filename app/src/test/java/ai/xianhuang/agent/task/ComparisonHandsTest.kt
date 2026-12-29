package ai.xianhuang.agent.task

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComparisonHandsTest {
    private val calls = mutableListOf<String>()
    private val hands = ComparisonHands(listOf(10, 11, 12), { calls += "begin:$it" }, { calls += "end:$it" })

    @Test
    fun `每块屏各自接管交回_重复点不重复换屏`() {
        assertTrue(hands.control(11, true))
        assertFalse(hands.control(11, true))
        assertTrue(hands.of(11)!!.value)
        assertFalse(hands.of(10)!!.value)
        assertEquals(11, hands.active)
        assertTrue(hands.control(11, false))
        assertNull(hands.active)
        assertEquals(listOf("begin:11", "end:11"), calls)
    }

    @Test
    fun `同一时刻只接管一块_接管另一块时先交回原来那块`() {
        hands.control(10, true)
        hands.control(12, true)
        assertFalse(hands.of(10)!!.value)
        assertTrue(hands.of(12)!!.value)
        assertEquals(listOf("begin:10", "end:10", "begin:12"), calls)
        hands.endAll()
        assertNull(hands.active)
        assertEquals("end:12", calls.last())
    }

    @Test
    fun `暂停卡上的继续交回正在接管的那块屏_其他屏不动`() {
        hands.control(11, true)
        assertTrue(hands.resumeHandsBack(recording = false))
        assertNull(hands.active)
        assertEquals(listOf("begin:11", "end:11"), calls)
        // 没有屏在接管:「继续」照旧放开关卡,这里不动
        assertFalse(hands.resumeHandsBack(recording = false))
        assertEquals(2, calls.size)
    }

    @Test
    fun `录制路书时继续不交回`() {
        hands.control(12, true)
        assertFalse(hands.resumeHandsBack(recording = true))
        assertEquals(12, hands.active)
    }

    @Test
    fun `接管交回只回调谁在操作_同一块重复点不重复回调`() {
        // begin/end 只用来切换谁在操作(画面跟手、子任务读屏),不换屏;重复点不能再触发一次
        hands.control(10, true); hands.control(10, true); hands.control(10, false); hands.control(10, false)
        assertEquals(listOf("begin:10", "end:10"), calls)
    }

    @Test
    fun `不认识的屏不理`() {
        assertFalse(hands.control(99, true))
        assertNull(hands.of(99))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `接管着的那块屏的子任务等到交回_别的屏不等`() = runTest {
        hands.control(11, true)
        assertFalse(hands.awaitFree(10))
        var waited = false
        val wait = async { hands.awaitFree(11) { waited = true } }
        runCurrent()
        assertTrue(waited)
        assertFalse(wait.isCompleted)
        hands.control(11, false)
        runCurrent()
        assertTrue(wait.await())
    }
}
