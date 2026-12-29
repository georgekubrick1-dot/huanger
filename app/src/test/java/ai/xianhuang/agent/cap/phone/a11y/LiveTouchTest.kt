package ai.xianhuang.agent.cap.phone.a11y

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 活的拖动里的那只手(复验3 s23_sd2、13r_sd1、honor_sd2):任务被停止后拖动不再接着走,当场发取消收手;
 * 无论怎么结束,按下过就一定以抬手或取消收尾。
 */
class LiveTouchTest {
    private val sent = mutableListOf<Triple<Int, Int, Int>>()
    private var clock = 0L
    private var stopAt = Long.MAX_VALUE
    private var cancelGoesOut = true

    private fun hand() = LiveTouch(
        send = { a, x, y, _ -> sent += Triple(a, x, y); a != LiveTouch.CANCEL || cancelGoesOut },
        now = { clock },
        pause = { clock += it },
        stopped = { clock >= stopAt },
        capture = { null },
    )

    private val actions get() = sent.map { it.first }

    @Test fun aFinishedDragEndsWithOneUp() = runTest {
        val h = hand()
        h.down(100, 100); h.rest(300); h.moveTo(500, 900, 320); h.up()
        h.release()
        assertEquals(LiveTouch.DOWN, actions.first())
        assertEquals(listOf(LiveTouch.UP), actions.filter { it == LiveTouch.UP || it == LiveTouch.CANCEL })
        assertEquals(Triple(LiveTouch.UP, 500, 900), sent.last())
        assertFalse(h.aborted)
    }

    @Test fun stoppingWhileMovingCancelsAtOnceWhereTheFingerIs() = runTest {
        val h = hand()
        h.down(100, 100)
        stopAt = 160
        try { h.moveTo(900, 100, 1_600); fail("the script must not go on") } catch (e: CancellationException) { }
        // 停在 160ms:最多再过一步(16ms)就收手,不走完剩下的 1.4 秒
        assertTrue(clock <= 176)
        val last = sent.last()
        assertEquals(LiveTouch.CANCEL, last.first)
        assertTrue("cancel goes out where the finger actually is, not at the destination: $last", last.second in 100..200)
        assertFalse(LiveTouch.UP in actions)
        assertTrue(h.aborted)
        val n = sent.size
        h.release()
        try { h.up() } catch (e: CancellationException) { }
        assertEquals(n, sent.size)
    }

    @Test fun stoppingWhileHoldingCancelsWithinOneHoldStep() = runTest {
        val h = hand()
        h.down(300, 400)
        stopAt = 250
        try { h.rest(2_500); fail("the script must not go on") } catch (e: CancellationException) { }
        assertTrue(clock <= 300)
        assertEquals(Triple(LiveTouch.CANCEL, 300, 400), sent.last())
    }

    @Test fun stoppedBeforeTheScriptLetsGoDoesNotDrop() = runTest {
        val h = hand()
        h.down(300, 400); h.moveTo(600, 400, 160)
        stopAt = clock
        try { h.up(); fail("a stopped task must not drop") } catch (e: CancellationException) { }
        assertEquals(Triple(LiveTouch.CANCEL, 600, 400), sent.last())
        assertFalse(LiveTouch.UP in actions)
    }

    @Test fun stoppedBeforeThePressSendsNothing() = runTest {
        val h = hand()
        stopAt = 0
        try { h.down(1, 1); fail("no press after a stop") } catch (e: CancellationException) { }
        h.release()
        assertTrue(sent.isEmpty())
        assertFalse(h.everDown)
    }

    @Test fun aScriptThatThrowsStillLetsGo() = runTest {
        val h = hand()
        h.down(10, 20)
        h.release()
        assertEquals(listOf(LiveTouch.DOWN, LiveTouch.CANCEL), actions)
    }

    @Test fun whenTheCancelDoesNotGoOutTheFingerIsLifted() = runTest {
        cancelGoesOut = false
        val h = hand()
        h.down(10, 20)
        h.release()
        assertEquals(listOf(LiveTouch.DOWN, LiveTouch.CANCEL, LiveTouch.UP), actions)
    }
}
