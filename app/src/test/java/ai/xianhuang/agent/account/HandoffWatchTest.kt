package ai.xianhuang.agent.account

import ai.xianhuang.agent.realtime.RealtimeEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 旧手机安全中心的授权卡片实时出现(0.7.0.3):事件、重连补刷、兜底轮询都会刷新;取失败不闪没;批准/拒绝马上摘掉。 */
@OptIn(ExperimentalCoroutinesApi::class)
class HandoffWatchTest {
    private fun pending(id: String) = E2eSync.PendingHandoff(id, "kid", "pk", "fp", "123456", "Xiaomi 15", 1L, 2L)

    private class Server { @Volatile var current: E2eSync.PendingHandoff? = null; @Volatile var fail = false; var calls = 0 }

    private fun watch(s: Server, pollMs: Long = 5_000L) = HandoffWatch(
        fetch = { s.calls++; if (s.fail) Result.failure(RuntimeException("net")) else Result.success(s.current) }, pollMs = pollMs,
    )

    @Test fun cardAppearsRightAfterTheRequestedEventWithoutLeavingThePage() {
        val s = Server(); val w = watch(s); val events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 8)
        val scope = TestScope()
        val job = scope.launch { w.run(events) }
        scope.runCurrent()
        assertNull(w.pending.value)
        s.current = pending("a")
        events.tryEmit(RealtimeEvent.SyncHandoff("requested", "a", "kid"))
        scope.runCurrent()
        assertEquals("a", w.pending.value?.id)
        job.cancel()
    }

    @Test fun pollingCatchesAMissedPushAndResyncCatchesUpAfterReconnect() {
        val s = Server(); val w = watch(s); val events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 8)
        val scope = TestScope()
        val job = scope.launch { w.run(events) }
        scope.runCurrent()
        s.current = pending("b")
        scope.advanceTimeBy(5_001); scope.runCurrent()
        assertEquals("兜底轮询", "b", w.pending.value?.id)
        s.current = pending("c")
        events.tryEmit(RealtimeEvent.Resync)
        scope.runCurrent()
        assertEquals("重连补刷", "c", w.pending.value?.id)
        job.cancel()
    }

    @Test fun networkFailureKeepsTheCardAndApprovedOrRejectedRemovesIt() {
        val s = Server(); val w = watch(s); val events = MutableSharedFlow<RealtimeEvent>(extraBufferCapacity = 8)
        val scope = TestScope()
        s.current = pending("d")
        val job = scope.launch { w.run(events) }
        scope.runCurrent()
        assertEquals("d", w.pending.value?.id)
        s.fail = true
        scope.advanceTimeBy(5_001); scope.runCurrent()
        assertEquals("取失败不闪没", "d", w.pending.value?.id)
        s.fail = false; s.current = null
        events.tryEmit(RealtimeEvent.SyncHandoff("rejected", "d", "kid"))
        scope.runCurrent()
        assertNull("已拒绝马上摘掉", w.pending.value)
        s.current = pending("e")
        events.tryEmit(RealtimeEvent.SyncHandoff("requested", "e", "kid"))
        scope.runCurrent()
        s.current = pending("f")
        events.tryEmit(RealtimeEvent.SyncHandoff("approved", "e", "kid"))
        scope.runCurrent()
        assertEquals("approved 事件后重新取,拿到新的那条", "f", w.pending.value?.id)
        job.cancel()
    }
}
