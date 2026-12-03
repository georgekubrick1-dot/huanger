package ai.xianhuang.agent.task

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B4:多屏比价时某块屏黑屏(App 禁止截屏),用户点「拉到主屏」——
 * 只停这一屏的子任务、别的屏照常;一次只能拉一个;交回后 App 挪回原屏才放子任务走,子任务要先重新读屏。
 */
class ComparisonGrabTest {
    private val calls = mutableListOf<String>()
    private val hands = ComparisonHands(listOf(10, 11, 12), { calls += "begin:$it" }, { calls += "end:$it" })

    @Test
    fun `拉到主屏只暂停这一屏_别的屏照常`() = runTest {
        assertTrue(hands.grab(11) { true })
        assertEquals(11, hands.grabbed)
        assertEquals(11, hands.active)
        assertTrue(hands.onMain(11)!!.value)
        assertFalse(hands.onMain(10)!!.value)
        // 别的屏不等
        assertFalse(hands.awaitFree(10))
        assertFalse(hands.awaitFree(12))
        var held = false
        val wait = async { hands.awaitFree(11) { held = true } }
        runCurrent()
        assertTrue(held)
        assertFalse(wait.isCompleted)
        wait.cancel()
        assertEquals(listOf("begin:11"), calls)
    }

    @Test
    fun `同时只能拉一个_第二个不拉也不接管`() = runTest {
        assertTrue(hands.grab(10) { true })
        var moved = false
        assertFalse(hands.grab(12) { moved = true; true })
        assertFalse(moved)
        assertEquals(10, hands.grabbed)
        assertEquals(10, hands.active)
        assertFalse(hands.of(12)!!.value)
        // 交回了但还没挪回完:仍然不能拉别的
        hands.control(10, false)
        assertFalse(hands.grab(12) { true })
        hands.returned(10)
        assertTrue(hands.grab(12) { true })
        assertEquals(12, hands.grabbed)
    }

    @Test
    fun `交回后等挪回原屏才继续_等过的要重新读屏`() = runTest {
        hands.grab(11) { true }
        val wait = async { hands.awaitFree(11) }
        runCurrent()
        // 点「交回」:接管结束,但 App 还在挪回途中,子任务继续停着
        hands.control(11, false)
        runCurrent()
        assertFalse(wait.isCompleted)
        assertEquals(listOf("begin:11", "end:11"), calls)
        // 挪回原屏(或兜底重开)完成
        hands.returned(11)
        runCurrent()
        assertTrue("等过,子任务要先重新读屏", wait.await())
        assertNull(hands.grabbed)
        assertFalse(hands.awaitFree(11))
    }

    @Test
    fun `挪不动就当没拉_这一屏马上交回`() = runTest {
        assertFalse(hands.grab(11) { false })
        assertNull(hands.grabbed)
        assertNull(hands.active)
        assertEquals(listOf("begin:11", "end:11"), calls)
        // 挪任务抛错也一样
        assertFalse(hands.grab(11) { error("shell died") })
        assertNull(hands.grabbed)
        assertTrue(hands.grab(11) { true })
    }

    @Test
    fun `拉之前先停子任务_挪的时候子任务已经在等`() = runTest {
        val gate = CompletableDeferred<Unit>()
        var waitingWhenMoving = false
        val g = async { hands.grab(12) { waitingWhenMoving = hands.of(12)!!.value; gate.await(); true } }
        runCurrent()
        assertTrue(waitingWhenMoving)
        gate.complete(Unit)
        assertTrue(g.await())
    }

    @Test
    fun `不认识的屏不拉`() = runTest {
        assertFalse(hands.grab(99) { true })
        assertNull(hands.onMain(99))
        assertTrue(calls.isEmpty())
    }

    @Test
    fun `正在做的一步做完才挪_不在动作做一半时拉走`() = runTest {
        // 子任务这一步刚过关卡、正在点按
        assertFalse(hands.enter(11))
        var moved = false
        val g = async { hands.grab(11) { moved = true; true } }
        runCurrent()
        // 已经接管(子任务不会再开始新的一步),但这一步没做完,先不挪
        assertTrue(hands.of(11)!!.value)
        assertFalse(moved)
        // 这一步做完、要去问模型了
        hands.idle(11)
        runCurrent()
        assertTrue(moved)
        assertTrue(g.await())
        // 下一步在关卡前停住,交回 + 挪回后才继续,且要先重新读屏
        val next = async { hands.enter(11) }
        runCurrent()
        assertFalse(next.isCompleted)
        hands.control(11, false)
        hands.returned(11)
        runCurrent()
        assertTrue(next.await())
    }

    @Test
    fun `空闲时点拉主屏马上挪`() = runTest {
        var moved = false
        assertTrue(hands.grab(10) { moved = true; true })
        assertTrue(moved)
    }

    @Test
    fun `这一步卡住太久就不等了照样挪`() = runTest {
        hands.enter(12)
        var moved = false
        val g = async { hands.grab(12, settleMs = 1_000) { moved = true; true } }
        runCurrent()
        assertFalse(moved)
        testScheduler.advanceTimeBy(1_001)
        runCurrent()
        assertTrue(moved)
        assertTrue(g.await())
    }

    @Test
    fun `子任务结束也算空了_拉主屏不白等`() = runTest {
        hands.enter(10)
        hands.idle(10)
        var moved = false
        assertTrue(hands.grab(10) { moved = true; true })
        assertTrue(moved)
    }
}
