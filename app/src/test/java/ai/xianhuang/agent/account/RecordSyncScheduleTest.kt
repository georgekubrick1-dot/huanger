package ai.xianhuang.agent.account

import org.junit.Assert.*
import org.junit.Test

class RecordSyncScheduleTest {
    private var t = 1_000_000L
    private val saved = ArrayList<Set<String>>()
    private val s = RecordSyncSchedule({ t }) { saved += it }

    @Test fun noActivityMeansNothingDue() {
        assertNull(s.nextAt())
        assertTrue(s.due().isEmpty())
        t += 10 * 60_000
        assertTrue(s.due().isEmpty())
    }

    @Test fun quietThirtySecondsAfterLastChange() {
        s.touched("c")
        t += 29_999
        assertTrue(s.due().isEmpty())
        t += 1
        assertEquals(listOf("c"), s.due())
    }

    @Test fun ongoingStepsKeepPostponing() {
        s.started("c")
        repeat(20) { t += 10_000; s.touched("c"); assertTrue("执行中还有新步骤就不同步", s.due().isEmpty()) }
        assertEquals(t + RecordSyncSchedule.QUIET_MS, s.nextAt())
    }

    @Test fun stopTriggersImmediately() {
        s.started("c"); t += 5_000; s.touched("c")
        assertTrue(s.due().isEmpty())
        s.stopped("c")
        assertEquals(listOf("c"), s.due())
    }

    @Test fun newRunCancelsEarlierStop() {
        s.stopped("c")
        s.started("c")
        assertTrue(s.due().isEmpty())
    }

    @Test fun successClearsUnlessChangedMeanwhile() {
        s.stopped("c")
        val token = s.begin("c")
        s.touched("c") // 同步途中又有变化
        s.succeeded("c", token)
        assertEquals(listOf("c"), s.pendingIds())
        val again = s.begin("c")
        s.succeeded("c", again)
        assertTrue(s.pendingIds().isEmpty())
        assertNull(s.nextAt())
    }

    @Test fun failureBacksOffDoubling() {
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 80_000L), (1..4).map { RecordSyncSchedule.backoffMs(it) })
        assertEquals(30 * 60_000L, RecordSyncSchedule.backoffMs(20))
        s.stopped("c")
        s.failed("c")
        assertTrue(s.due().isEmpty())
        t += 10_000
        assertEquals(listOf("c"), s.due())
        s.failed("c")
        t += 19_999
        assertTrue(s.due().isEmpty())
        t += 1
        assertEquals(listOf("c"), s.due())
    }

    @Test fun retryAfterOverridesBackoff() {
        s.stopped("c")
        s.failed("c", retryAfterMs = 60_000)
        t += 59_999
        assertTrue(s.due().isEmpty())
        t += 1
        assertEquals(listOf("c"), s.due())
        assertEquals(0, s.failures("c"))
    }

    @Test fun syncNowIgnoresBackoff() {
        s.stopped("c"); s.failed("c")
        assertTrue(s.due().isEmpty())
        s.syncNow("c")
        assertEquals(listOf("c"), s.due())
    }

    @Test fun pendingSetPersistedOnlyWhenItChanges() {
        s.touched("a"); s.touched("a"); s.touched("a")
        assertEquals(listOf(setOf("a")), saved)
        s.stopped("b")
        assertEquals(setOf("a", "b"), saved.last())
        s.forget("a")
        assertEquals(setOf("b"), saved.last())
    }

    @Test fun restoredAreDueImmediatelyOldestFirst() {
        s.touched("x")
        s.restore(listOf("a", "b"))
        assertEquals(listOf("a", "b"), s.due())
    }
}
