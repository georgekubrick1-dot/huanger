package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.*
import org.junit.Test

class InputDispatchSessionTest {
    @Test fun cancellationDuringRemoteSleepStopsMoveButAllowsOneRelease() {
        var allowed = true
        val s = InputDispatchSession { allowed }
        var downs = 0; var moves = 0; var ups = 0
        if (s.beforeSend(false)) downs++
        allowed = false // elapsed remote sleep
        if (s.beforeSend(false)) moves++
        if (s.beforeSend(true)) ups++
        assertEquals(1, downs); assertEquals(0, moves); assertEquals(1, ups)
        assertTrue(s.stopped)
    }
    @Test fun asciiCancellationAndDeadCallbackHaveNoLaterCharacters() {
        var callbacks = 0
        val s = InputDispatchSession { if (++callbacks == 1) true else throw IllegalStateException("dead callback") }
        var chars = 0
        repeat(4) { if (s.beforeSend(false)) chars++ }
        assertEquals(1, chars); assertEquals(2, callbacks)
        assertTrue(s.stopped); assertTrue(s.attempted)
    }
    @Test fun denialBeforeDownDoesNotAuthorizeReleaseOrReplay() {
        val s = InputDispatchSession { false }
        assertFalse(s.beforeSend(false)); assertFalse(s.beforeSend(true))
        assertFalse(s.attempted)
    }
    @Test fun concurrentRequestsRestoreAndDoNotLeakCallbacks() {
        val ready = java.util.concurrent.CountDownLatch(2)
        val go = java.util.concurrent.CountDownLatch(1)
        val good = java.util.concurrent.atomic.AtomicInteger()
        val failures = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val threads = listOf(true, false).map { allowed -> Thread {
            try {
                val own = InputDispatchSession { allowed }
                InputDispatchSessions.withSession(own) {
                    ready.countDown(); check(go.await(2, java.util.concurrent.TimeUnit.SECONDS))
                    assertSame(own, InputDispatchSessions.current())
                    assertEquals(allowed, own.beforeSend(false))
                }
                assertNull(InputDispatchSessions.current())
                good.incrementAndGet()
            } catch (t: Throwable) { failures.set(t) }
        } }
        try {
            threads.forEach { it.start() }
            assertTrue(ready.await(2, java.util.concurrent.TimeUnit.SECONDS)); go.countDown()
            threads.forEach { it.join(2000); assertFalse(it.isAlive) }
            failures.get()?.let { throw it }
            assertEquals(2, good.get())
            try { InputDispatchSessions.withSession(InputDispatchSession { true }) { error("body failed") } } catch (_: IllegalStateException) { }
            assertNull(InputDispatchSessions.current())
        } finally { go.countDown(); threads.forEach { it.interrupt(); it.join(2000) } }
    }
    @Test fun releaseOnlyMatchesAttemptedDownTokenAndOnlyOnce() {
        val s = InputDispatchSession { true }
        assertTrue(s.beforeSend(false, 10))
        assertFalse(s.beforeSend(true, 20))
        assertTrue(s.beforeSend(true, 10))
        assertFalse(s.beforeSend(true, 10))
    }

    @Test fun stableSuccessChecksEveryNewEvent() {
        var callbacks = 0
        val s = InputDispatchSession { callbacks++; true }
        repeat(3) { assertTrue(s.beforeSend(false)) }
        assertTrue(s.beforeSend(true))
        assertEquals(3, callbacks)
    }
}
