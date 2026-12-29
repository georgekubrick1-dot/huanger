package ai.xianhuang.agent.cap.phone.shell

import java.io.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test

class CommandProcessOutputTest {
    private class FinishedProcess(private val finish: Boolean = true, private val interruptWait: Boolean = false) : Process() {
        val closes = AtomicInteger()
        val destroys = AtomicInteger()
        override fun getInputStream() = object : ByteArrayInputStream("complete".toByteArray()) { override fun close() { closes.incrementAndGet() } }
        override fun getErrorStream() = object : ByteArrayInputStream(byteArrayOf()) { override fun close() { closes.incrementAndGet() } }
        override fun getOutputStream() = object : ByteArrayOutputStream() { override fun close() { closes.incrementAndGet() } }
        override fun waitFor() = 0
        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            if (interruptWait) throw InterruptedException("wait interrupted")
            return finish
        }
        override fun exitValue() = 0
        override fun destroy() { destroys.incrementAndGet() }
        override fun destroyForcibly(): Process { destroy(); return this }
    }

    @Test fun cleanEofAndTimeoutUseSameLifecycleAndAlwaysClean() {
        for (finished in listOf(true, false)) {
            val p = FinishedProcess(finished)
            val (code, output) = collectCommandOutput(p, 8192, 1, 2000)
            assertEquals(if (finished) 0 else -1, code)
            assertEquals(!finished, output.contains("[output truncated]"))
            assertTrue(output.startsWith("complete"))
            assertTrue(p.closes.get() >= 3)
            assertTrue(p.destroys.get() >= 1)
        }
    }

    @Test fun interruptedWaitForCleansAndPreservesInterrupt() {
        val p = FinishedProcess(interruptWait = true)
        try {
            collectCommandOutput(p, 8192, 1, 2000)
            fail("must throw")
        } catch (_: InterruptedException) {
            assertTrue(Thread.currentThread().isInterrupted)
            assertTrue(p.closes.get() >= 3); assertTrue(p.destroys.get() >= 1)
        } finally { Thread.interrupted() }
    }

    @Test fun interruptedJoinPreservesInterruptAndClosesEveryStream() {
        val reading = CountDownLatch(1)
        val joining = CountDownLatch(1)
        val readerStopped = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closes = AtomicInteger()
        val destroys = AtomicInteger()
        val interrupted = AtomicBoolean()
        val propagated = AtomicBoolean()
        val input = object : InputStream() {
            override fun read(): Int = error("bulk required")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.countDown()
                try { release.await() } catch (_: InterruptedException) { readerStopped.countDown(); throw IOException("interrupted") }
                return -1
            }
            override fun close() { closes.incrementAndGet(); throw IOException("close failure must not skip other streams") }
        }
        val p = object : Process() {
            override fun getInputStream() = input
            override fun getErrorStream() = object : ByteArrayInputStream(byteArrayOf()) { override fun close() { closes.incrementAndGet() } }
            override fun getOutputStream() = object : ByteArrayOutputStream() { override fun close() { closes.incrementAndGet() } }
            override fun waitFor() = 0
            override fun waitFor(timeout: Long, unit: TimeUnit): Boolean { check(reading.await(2, TimeUnit.SECONDS)); return true }
            override fun exitValue() = 0
            override fun destroy() { destroys.incrementAndGet() }
            override fun destroyForcibly(): Process { destroy(); return this }
        }
        val caller = Thread {
            try { collectCommandOutput(p, 8192, 2, 60_000, beforeJoin = { joining.countDown() }) }
            catch (_: InterruptedException) { propagated.set(true); interrupted.set(Thread.currentThread().isInterrupted) }
        }
        try {
            caller.start()
            assertTrue(joining.await(2, TimeUnit.SECONDS))
            caller.interrupt()
            caller.join(2000)
            assertFalse(caller.isAlive)
            assertTrue(propagated.get()); assertTrue(interrupted.get())
            assertTrue(destroys.get() >= 1)
            assertTrue(closes.get() >= 3)
            assertTrue(readerStopped.await(2, TimeUnit.SECONDS))
        } finally { release.countDown(); caller.interrupt(); caller.join(2000) }
    }
}
