package ai.xianhuang.agent.cap.phone.a11y

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 截图、认字前副屏没画面时先等一会儿,不立刻放弃。 */
class FrameWaitTest {
    private class Clock { var now = 0L; var sleeps = 0 }

    @Test fun usableFrameReturnsAtOnceWithoutWaiting() = runTest {
        val c = Clock()
        assertTrue(FrameWait.awaitUsable({ c.now }, { c.now += it; c.sleeps++ }, { false }))
        assertEquals(0, c.sleeps)
    }

    /** 刚挪过来的副屏头几百毫秒还没有第一帧,接着出黑的过渡帧,然后有画面:等到它,不回「看不到」。 */
    @Test fun waitsThroughNoFrameAndBlackFramesUntilAPictureArrives() = runTest {
        val c = Clock()
        val black = { when { c.now < 300 -> null; c.now < 900 -> true; else -> false } }
        assertTrue(FrameWait.awaitUsable({ c.now }, { c.now += it }, black))
        assertTrue("waited ${c.now}", c.now in 900..(900 + FrameWait.POLL_MS))
    }

    /** 一直黑(防截屏窗口)或一直没帧:到时限照旧放弃,不无限等。 */
    @Test fun givesUpAfterTheCapWhenTheScreenStaysBlackOrEmpty() = runTest {
        for (state in listOf<Boolean?>(true, null)) {
            val c = Clock()
            assertFalse(FrameWait.awaitUsable({ c.now }, { c.now += it }, { state }))
            assertTrue("waited ${c.now}", c.now >= FrameWait.WAIT_MS && c.now <= FrameWait.WAIT_MS + FrameWait.POLL_MS)
        }
    }
}
