package ai.xianhuang.agent.takeover

import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.tool.HandBack
import ai.xianhuang.agent.core.tool.HandBackOutcome
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 前台模式(Agent 屏就是主屏 display 0)下的「我来处理 → 已完成，交回」(0.6.14 荣耀 S2 路径 B):
 * 系统拒绝把任务「挪到它当前所在的屏」,以前 handOver 落到 MoveToMainFailed、退回等待,看起来点了没反应。
 */
class TakeoverForegroundTest {
    private val port = TakeoverControllerTest.FakePort()
    private lateinit var takeover: Takeover

    private fun test(body: suspend TestScope.() -> Unit) = runTest {
        takeover = Takeover(port, backgroundScope) { testScheduler.currentTime }
        body()
    }

    private val waiting = TaskState.WaitingTakeover("other", "请确认 WLAN")

    @Test
    fun foregroundHandOverGoesStraightToHandedOverWithoutMoving() = test {
        port.onMain = true
        // 设置就在主屏上;真机上挪它会抛 IllegalArgumentException
        port.displays[1] = 0
        port.moveToMainOk = false
        takeover.onState(waiting)
        assertTrue(takeover.handOver())
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
        assertNull(takeover.problem.value)
        // 不挪、不动声音
        assertTrue(port.log.isEmpty())
        assertEquals("a.app", port.watching)
    }

    @Test
    fun foregroundHandOverWorksWhenHuangerItselfIsOnTop() = test {
        port.onMain = true
        // 用户在闲晃对话页上点的:主屏顶上是闲晃自己的任务
        port.displays.clear()
        port.displays[25] = 0
        port.packages[25] = "xianhuang.mobile.dev"
        port.displays[1] = 0
        port.moveToMainOk = false
        takeover.onState(waiting)
        assertTrue(takeover.handOver())
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
        assertFalse(port.log.any { it.startsWith("toMain") })
    }

    @Test
    fun foregroundHandBackResumesTheTaskWithoutMovingBack() = test {
        port.onMain = true
        port.displays[1] = 0
        takeover.onState(waiting)
        takeover.handOver()
        port.activity = HandoverActivity(2, "WLAN")
        testScheduler.advanceTimeBy(5_000)
        assertTrue(takeover.handBack())
        // 交回后任务继续:Agent 收到「完成」,App 留在主屏(前台模式本来就在那)
        assertEquals(listOf("resume:complete"), port.log)
        assertEquals(HandBack(HandBackOutcome.complete, durationMs = 5_000, inputCount = 2, stoppedAt = "WLAN"), port.results.single())
        assertEquals(0, port.displays[1])
        assertEquals(Takeover.Stage.None, takeover.stage.value)
        assertNull(port.watching)
        // 循环往下走(Running),下一次接管照常
        takeover.onState(TaskState.Running(6, "phone_observe"))
        takeover.onState(TaskState.WaitingTakeover("other", "再确认一次"))
        assertEquals(Takeover.Stage.Waiting, takeover.stage.value)
        assertTrue(takeover.handOver())
    }

    @Test
    fun foregroundSkipAndSupersedeDoNotMoveBack() = test {
        port.onMain = true
        port.displays[1] = 0
        takeover.onState(waiting)
        takeover.handOver()
        assertTrue(takeover.supersede("我已经弄好了，你继续"))
        assertEquals(listOf("resume:skipped"), port.log)
        assertNull(takeover.problem.value)
    }

    @Test
    fun foregroundRepeatedTapsHandOverOnce() = test {
        port.onMain = true
        port.displays[1] = 0
        takeover.onState(waiting)
        assertTrue(takeover.handOver())
        assertFalse(takeover.handOver())
        assertFalse(takeover.handOver())
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
    }

    /** 副屏模式下任务其实已经在主屏(用户自己拉过去了):不再挪,当成挪好了。 */
    @Test
    fun taskAlreadyOnMainCountsAsMoved() = test {
        port.displays[1] = 0
        port.moveToMainOk = false
        takeover.onState(waiting)
        assertTrue(takeover.handOver())
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
        assertFalse(port.log.any { it.startsWith("toMain") })
    }

    /** 真挪不动时:留在等待,problem 如实给出(卡片据此写一句),运行日志也记一笔。 */
    @Test
    fun failedMoveIsReportedNotSilent() = test {
        port.moveToMainOk = false
        takeover.onState(waiting)
        assertFalse(takeover.handOver())
        assertEquals(Takeover.Stage.Waiting, takeover.stage.value)
        assertEquals(Takeover.Problem.MoveToMainFailed, takeover.problem.value)
        assertTrue(port.notes.any { it.contains("move to main failed") })
    }

    /** 卡片据 handedInPlace 选那句:前台模式没挪屏为 true(不说「已把这个 App 放到主屏」),交回后复位;副屏模式挪了屏为 false。 */
    @Test
    fun handedInPlaceTellsTheCardWhetherTheAppWasMoved() = test {
        port.onMain = true
        port.displays[1] = 0
        takeover.onState(waiting)
        assertFalse(takeover.handedInPlace.value)
        assertTrue(takeover.handOver())
        assertTrue(takeover.handedInPlace.value)
        assertTrue(takeover.handBack())
        assertFalse(takeover.handedInPlace.value)

        // 副屏模式:挪到主屏交给用户
        port.onMain = false
        port.displays[1] = TakeoverControllerTest.AGENT
        port.moveToMainOk = true
        takeover.onState(TaskState.Running(6, "phone_observe"))
        takeover.onState(TaskState.WaitingTakeover("other", "再确认一次"))
        assertTrue(takeover.handOver())
        assertEquals(Takeover.Stage.HandedOver, takeover.stage.value)
        assertFalse(takeover.handedInPlace.value)
    }
}
