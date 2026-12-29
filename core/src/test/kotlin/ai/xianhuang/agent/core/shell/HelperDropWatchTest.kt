package ai.xianhuang.agent.core.shell

import ai.xianhuang.agent.core.shell.HelperDropWatch.Kind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 手机助手掉线后的提示(0.7.0.2 任务组回归 3):USB 起的助手停了马上提示,重连失败等一阵再提示,回来了撤掉。 */
@OptIn(ExperimentalCoroutinesApi::class)
class HelperDropWatchTest {
    private val usbStopped = BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped)

    @Test
    fun planFollowsWhyTheHelperIsGone() {
        assertEquals(Kind.RunUsbCommand to 0L, HelperDropWatch.plan(usbStopped))
        assertEquals(Kind.Reconnect to HelperDropWatch.RETRY_GRACE_MS, HelperDropWatch.plan(BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed)))
        assertEquals(Kind.Reconnect to HelperDropWatch.RETRY_GRACE_MS, HelperDropWatch.plan(BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked)))
        // 配对阶段、没 Wi-Fi、Wi-Fi 不允许、还没设置、连接中、运行中都不算「掉线」
        listOf(
            BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode), BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi),
            BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed), BuiltinShellStatus.NotPaired,
            BuiltinShellStatus.WirelessDebuggingOff, BuiltinShellStatus.Connecting, BuiltinShellStatus.Running,
        ).forEach { assertNull(it.toString(), HelperDropWatch.plan(it)) }
    }

    private class Sink {
        val posted = mutableListOf<Kind>()
        var cancelled = 0
    }

    @Test
    fun usbHelperStoppedNotifiesOnceWhenAppIsInBackground() = runTest {
        val status = MutableStateFlow<BuiltinShellStatus>(BuiltinShellStatus.Running)
        val sink = Sink()
        val job = launch { HelperDropWatch.run(status, { false }, { sink.posted += it }, { sink.cancelled++ }, wait = { kotlinx.coroutines.delay(it) }) }
        runCurrent()
        assertEquals(emptyList<Kind>(), sink.posted)
        status.value = BuiltinShellStatus.Connecting
        runCurrent()
        status.value = usbStopped
        runCurrent()
        assertEquals(listOf(Kind.RunUsbCommand), sink.posted)
        // 同一次掉线不重复发
        status.value = BuiltinShellStatus.Connecting
        runCurrent()
        status.value = usbStopped
        runCurrent()
        assertEquals(listOf(Kind.RunUsbCommand), sink.posted)
        // 助手回来:撤掉
        status.value = BuiltinShellStatus.Running
        runCurrent()
        assertEquals(1, sink.cancelled)
        // 又掉线:再通知一次
        status.value = usbStopped
        runCurrent()
        assertEquals(listOf(Kind.RunUsbCommand, Kind.RunUsbCommand), sink.posted)
        job.cancel()
    }

    @Test
    fun noNotificationWhileAppIsOnScreenBecauseTheBannerAlreadySaysIt() = runTest {
        val status = MutableStateFlow<BuiltinShellStatus>(usbStopped)
        val sink = Sink()
        val job = launch { HelperDropWatch.run(status, { true }, { sink.posted += it }, { sink.cancelled++ }) }
        advanceUntilIdle()
        assertEquals(emptyList<Kind>(), sink.posted)
        job.cancel()
    }

    @Test
    fun reconnectFailureOnlyNotifiesAfterTheWatchdogHadTimeToRecover() = runTest {
        val failed = BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed)
        val status = MutableStateFlow<BuiltinShellStatus>(BuiltinShellStatus.Running)
        val sink = Sink()
        val job = launch { HelperDropWatch.run(status, { false }, { sink.posted += it }, { sink.cancelled++ }) }
        runCurrent()
        status.value = failed
        runCurrent()
        advanceTimeBy(HelperDropWatch.RETRY_GRACE_MS - 1)
        assertEquals(emptyList<Kind>(), sink.posted)
        // 看门狗重试期间在「连接中」和「失败」之间来回:等的时间从最后一次失败重新算,不会提前弹
        status.value = BuiltinShellStatus.Connecting
        runCurrent()
        status.value = failed
        runCurrent()
        advanceTimeBy(HelperDropWatch.RETRY_GRACE_MS - 1)
        assertEquals(emptyList<Kind>(), sink.posted)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(Kind.Reconnect), sink.posted)
        // 重试里连上了:撤掉
        status.value = BuiltinShellStatus.Running
        runCurrent()
        assertEquals(1, sink.cancelled)
        job.cancel()
    }

    @Test
    fun reconnectThatSucceedsInsideTheGraceNeverNotifies() = runTest {
        val status = MutableStateFlow<BuiltinShellStatus>(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed))
        val sink = Sink()
        val job = launch { HelperDropWatch.run(status, { false }, { sink.posted += it }, { sink.cancelled++ }) }
        advanceTimeBy(30_000)
        status.value = BuiltinShellStatus.Running
        advanceTimeBy(120_000)
        runCurrent()
        assertEquals(emptyList<Kind>(), sink.posted)
        assertEquals(0, sink.cancelled)
        assertEquals(150_000L, currentTime)
        job.cancel()
    }
}
