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
        var quietFor = emptySet<LocationPurpose>()
        override fun quiet(purpose: LocationPurpose) = purpose in quietFor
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

    /** 授权页按在等的那一次请求的用途说话;并发的几个共用一个框,按最先来的说;没有在等的是通用说法。 */
    @Test fun purposeOfThePendingRequestIsKeptForThePrompt() = runTest(StandardTestDispatcher()) {
        val gate = LocationPermissionGate(FakeHost())
        assertEquals(LocationPurpose.General, gate.purpose)
        val page = async { gate.request(interactive = true, purpose = LocationPurpose.Places) }
        runCurrent()
        assertEquals(LocationPurpose.Places, gate.purpose)
        val task = async { gate.request(interactive = true, purpose = LocationPurpose.Task) }
        runCurrent()
        assertEquals(LocationPurpose.Places, gate.purpose)
        gate.answer(PermissionAnswer.Denied)
        assertEquals(listOf(PermissionAnswer.Denied, PermissionAnswer.Denied), listOf(page.await(), task.await()))
        assertEquals(LocationPurpose.General, gate.purpose)
        // 不说用途的请求是通用说法
        val plain = async { gate.request(interactive = true) }
        runCurrent()
        assertEquals(LocationPurpose.General, gate.purpose)
        gate.answer(PermissionAnswer.Granted)
        plain.await()
    }

    /** 页面自己要位置、用户已经说过两次不用(host.quiet):不拉授权页、不发通知,直接按没给算;别的用途照问。 */
    @Test fun quietPurposeIsNotAskedAgain() = runTest(StandardTestDispatcher()) {
        val host = FakeHost(visible = false).apply { quietFor = setOf(LocationPurpose.Places) }
        val gate = LocationPermissionGate(host)
        assertEquals(PermissionAnswer.Denied, gate.request(interactive = true, purpose = LocationPurpose.Places))
        assertEquals(0, host.prompts)
        assertEquals(0, host.notices)
        assertFalse(gate.waiting)
        val task = async { gate.request(interactive = true, purpose = LocationPurpose.Task) }
        runCurrent()
        assertEquals(1, host.prompts)
        // 正有别的请求在问时,页面的请求搭它的结果,不另弹
        val page = async { gate.request(interactive = true, purpose = LocationPurpose.Places) }
        runCurrent()
        assertEquals(1, host.prompts)
        assertFalse(page.isCompleted)
        gate.answer(PermissionAnswer.Granted)
        assertEquals(PermissionAnswer.Granted, task.await())
        assertEquals(PermissionAnswer.Granted, page.await())
    }

    /** 授权页等「在等的那一次请求有结果」:超时后说明框随页面关掉靠它;没有在等的请求时立刻说没有。 */
    @Test fun settledWaitsForTheAnswerOrTheTimeout() = runTest(StandardTestDispatcher()) {
        val gate = LocationPermissionGate(FakeHost(), timeoutMs = 60_000)
        assertFalse(gate.settled())
        val r = async { gate.request(interactive = true) }
        runCurrent()
        val page = async { gate.settled() }
        advanceTimeBy(59_000)
        assertFalse(page.isCompleted)
        advanceUntilIdle()
        assertEquals(PermissionAnswer.Denied, r.await())
        assertTrue(page.await())
        // 用户答了也一样
        val next = async { gate.request(interactive = true) }
        runCurrent()
        val again = async { gate.settled() }
        runCurrent()
        assertFalse(again.isCompleted)
        gate.answer(PermissionAnswer.Granted)
        next.await()
        assertTrue(again.await())
    }

    @Test fun answerWithNothingPendingOnlyClearsNotice() {
        val host = FakeHost()
        LocationPermissionGate(host).answer(PermissionAnswer.Granted)
        assertEquals(1, host.cancels)
    }
}
