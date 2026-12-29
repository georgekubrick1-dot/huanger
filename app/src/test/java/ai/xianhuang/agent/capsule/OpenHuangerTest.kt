package ai.xianhuang.agent.capsule

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** 悬浮大窗「回到闲晃」(0.7.1,r2-chat 问题 1):回桌面后系统切换保护期内第一次拉起会被丢,没起来就隔一会儿再拉,起来了就停。 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenHuangerTest {
    @Test fun stopsAsSoonAsHuangerIsInFront() = runTest {
        val visible = MutableStateFlow(false)
        val tries = mutableListOf<Int>()
        val o = OpenHuanger(this, visible, { tries += it; if (it == 0) visible.value = true; true })
        o.open()
        advanceUntilIdle()
        assertEquals(listOf(0), tries)
    }

    @Test fun retriesWhileTheFirstLaunchWasSwallowed() = runTest {
        val visible = MutableStateFlow(false)
        val tries = mutableListOf<Int>()
        // vivo 上第一次被系统吞掉,第二次才起来
        val o = OpenHuanger(this, visible, { tries += it; if (it == 1) visible.value = true; true })
        o.open()
        runCurrent()
        assertEquals(listOf(0), tries)
        advanceTimeBy(OpenHuanger.RETRY_MS[0] + 1)
        runCurrent()
        assertEquals(listOf(0, 1), tries)
        advanceUntilIdle()
        assertEquals("起来了就不再拉", listOf(0, 1), tries)
    }

    @Test fun givesUpAfterTheRetryWindow() = runTest {
        val visible = MutableStateFlow(false)
        val tries = mutableListOf<Int>()
        val o = OpenHuanger(this, visible, { tries += it; false })
        o.open()
        advanceUntilIdle()
        assertEquals((0..OpenHuanger.RETRY_MS.size).toList(), tries)
        // 盖过系统回桌面后约 5 秒的切换保护
        assert(OpenHuanger.RETRY_MS.sum() > 5_000L)
    }

    @Test fun alreadyInFrontLaunchesOnceToSwitchConversation() = runTest {
        val visible = MutableStateFlow(true)
        val tries = mutableListOf<Int>()
        OpenHuanger(this, visible, { tries += it; true }).open()
        advanceUntilIdle()
        assertEquals(listOf(0), tries)
    }

    @Test fun tappingAgainRestartsTheSequence() = runTest {
        val visible = MutableStateFlow(false)
        val tries = mutableListOf<Int>()
        val o = OpenHuanger(this, visible, { tries += it; false })
        o.open()
        runCurrent()
        o.open()
        runCurrent()
        assertEquals(listOf(0, 0), tries)
        visible.value = true
        advanceUntilIdle()
        assertEquals(listOf(0, 0), tries)
    }
}
