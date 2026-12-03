package ai.xianhuang.agent.location

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationPermissionGateTest {
    private class FakeHost(var granted: Boolean = false, var visible: Boolean = true) : LocationPermissionHost {
        var prompts = 0
        var notices = 0
        var cancels = 0
        val noticeUp get() = notices > cancels
        override fun granted() = granted
        override fun foreground() = visible
        override fun launchPrompt() { prompts++ }
        override fun showNotice() { notices++ }
        override fun cancelNotice() { cancels++ }
    }

    @Test fun alreadyGrantedPassesWithoutAsking() = runTest {
        val host = FakeHost(granted = true)
        assertEquals(PermissionAnswer.Granted, LocationPermissionGate(host).request(interactive = true))
        assertEquals(PermissionAnswer.Granted, LocationPermissionGate(host).request(interactive = false))
        assertEquals(0, host.prompts)
        assertEquals(0, host.notices)
    }

    @Test fun nonInteractiveRunsNeverPromptOrNotify() = runTest {
        val host = FakeHost(visible = false)
        assertEquals(PermissionAnswer.Denied, LocationPermissionGate(host).request(interactive = false))
        assertEquals(0, host.prompts)
        assertEquals(0, host.notices)
    }

    @Test fun foregroundPromptsDirectlyAndWaitsForGrant() = runTest(StandardTestDispatcher()) {
        val host = FakeHost(visible = true)
        val gate = LocationPermissionGate(host)
        val r = async { gate.request(interactive = true) }
        runCurrent()
        assertEquals(1, host.prompts)
        assertEquals(0, host.notices)
        assertTrue(gate.waiting)
        assertFalse(r.isCompleted)
        gate.answer(PermissionAnswer.Granted)
        assertEquals(PermissionAnswer.Granted, r.await())
        assertFalse(gate.waiting)
    }

    @Test fun concurrentRequestsShareOnePrompt() = runTest(StandardTestDispatcher()) {
        val host = FakeHost(visible = false)
        val gate = LocationPermissionGate(host)
        val all = List(3) { async { gate.request(interactive = true) } }
        runCurrent()
        assertEquals(1, host.prompts)
        assertEquals(1, host.notices)
        gate.answer(PermissionAnswer.Denied)
        assertEquals(List(3) { PermissionAnswer.Denied }, all.awaitAll())
        assertFalse(host.noticeUp)
    }

    @Test fun backgroundTriesLaunchAndPostsNoticeRemovedOnAnswer() = runTest(StandardTestDispatcher()) {
        val host = FakeHost(visible = false)
        val gate = LocationPermissionGate(host)
        val r = async { gate.request(interactive = true) }
        runCurrent()
        assertEquals(1, host.prompts)
        assertTrue(host.noticeUp)
        gate.answer(PermissionAnswer.Granted)
        assertEquals(PermissionAnswer.Granted, r.await())
        assertFalse(host.noticeUp)
    }

    @Test fun timeoutCountsAsDeniedAndRemovesNotice() = runTest(StandardTestDispatcher()) {
        val host = FakeHost(visible = false)
        val gate = LocationPermissionGate(host, timeoutMs = 60_000)
        val r = async { gate.request(interactive = true) }
        advanceTimeBy(59_000)
        assertFalse(r.isCompleted)
        advanceUntilIdle()
        assertEquals(PermissionAnswer.Denied, r.await())
        assertFalse(host.noticeUp)
        assertFalse(gate.waiting)
        // 超时后才到的回答不影响下一次:下一次重新问
        gate.answer(PermissionAnswer.Granted)
        val next = async { gate.request(interactive = true) }
        runCurrent()
        assertEquals(2, host.prompts)
        gate.answer(PermissionAnswer.Blocked)
        assertEquals(PermissionAnswer.Blocked, next.await())
    }

    @Test fun deniedAndBlockedArePassedThrough() = runTest(StandardTestDispatcher()) {
        val host = FakeHost()
        val gate = LocationPermissionGate(host)
        val denied = async { gate.request(interactive = true) }
        runCurrent()
        gate.answer(PermissionAnswer.Denied)
        assertEquals(PermissionAnswer.Denied, denied.await())
        val blocked = async { gate.request(interactive = true) }
        runCurrent()
        gate.answer(PermissionAnswer.Blocked)
        assertEquals(PermissionAnswer.Blocked, blocked.await())
    }

    @Test fun answerWithNothingPendingOnlyClearsNotice() {
        val host = FakeHost()
        LocationPermissionGate(host).answer(PermissionAnswer.Granted)
        assertEquals(1, host.cancels)
    }
}
