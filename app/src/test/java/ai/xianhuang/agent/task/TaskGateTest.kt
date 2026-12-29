package ai.xianhuang.agent.task

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.agent.TaskState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TaskGateTest {
    @get:Rule val texts = ChineseTexts()

    private val locked = MutableStateFlow(false)
    private val shellUp = MutableStateFlow(true)
    private var moveBackCalls = 0
    private var moveBackResult = true
    private var moveBackFailure: ai.xianhuang.agent.core.gate.TargetAppRestoreFailed? = null
    private var continueWhenLocked = true
    private val gate = TaskGate(locked, shellUp, continueWhenLocked = { continueWhenLocked }) { moveBackCalls++; moveBackFailure?.let { throw it }; moveBackResult }
    private val reported = mutableListOf<TaskState?>()

    @Test
    fun passesImmediatelyWhenNothingBlocks() = runTest {
        gate.pass { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
    }

    @Test
    fun nonInteractiveWaitsForUnlockThenResumesByItself() = runTest {
        locked.value = LockState.Reading(interactive = false, keyguardLocked = false, deviceLocked = false).locked
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())

        locked.value = LockState.Reading(interactive = true, keyguardLocked = true, deviceLocked = true).locked // 亮屏但还在锁屏界面
        runCurrent()
        assertFalse(passed)
        locked.value = LockState.Reading(interactive = true, keyguardLocked = false, deviceLocked = false).locked
        runCurrent()
        assertTrue(passed)
        assertEquals(null, reported.last())
    }

    @Test
    fun movedAwayPausesUntilUserContinuesThenMovesBack() = runTest {
        gate.resume() // 暂停之前的「继续」不算数
        gate.onTaskMovedAway()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY)), reported.last())
        assertEquals(0, moveBackCalls)

        gate.resume()
        runCurrent()
        assertTrue(passed)
        assertEquals(1, moveBackCalls)

        // 挪回来之后不再暂停
        reported.clear()
        gate.pass { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
    }

    /** 用户在借出的页面上动手:不论哪种屏都停下,点「继续」当场放行;之前的「继续」不算,也不挪任何东西。 */
    @Test
    fun userOnPagePausesAnyStepUntilContinue() = runTest {
        gate.onUserOnPage()
        assertTrue(gate.userOnPagePending)
        var passed = false
        launch { gate.pass({ false }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.USER_ON_PAGE)), reported.last())
        gate.resume()
        runCurrent()
        assertTrue(passed)
        assertFalse(gate.userOnPagePending)
        assertEquals(0, moveBackCalls)
        // 还没走到关卡就点了继续:不再停
        gate.onUserOnPage()
        gate.resume()
        reported.clear()
        gate.pass { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
    }

    // 移植 Mika #840:恢复不了(不是挪不动)时不再停在「挪不回去」,原因抛给调用方交模型,之后的步骤不再被挡
    @Test
    fun restoreFailureStopsPausingAndIsThrownToTheCaller() = runTest {
        moveBackFailure = ai.xianhuang.agent.core.gate.TargetAppRestoreFailed("com.chat", "Could not reopen com.chat.")
        gate.onTaskMovedAway()
        var thrown: Throwable? = null
        launch { try { gate.pass { reported += it } } catch (e: ai.xianhuang.agent.core.gate.TargetAppRestoreFailed) { thrown = e } }
        runCurrent()
        gate.resume()
        runCurrent()
        assertEquals("com.chat", (thrown as ai.xianhuang.agent.core.gate.TargetAppRestoreFailed).packageName)
        assertEquals(1, moveBackCalls)
        assertEquals(null, reported.last())
        // 已经不算「被挪走」:下一步直接过,不再问一遍
        moveBackFailure = null
        reported.clear()
        gate.pass { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
        assertEquals(1, moveBackCalls)
    }

    @Test
    fun failedMoveBackStaysPaused() = runTest {
        moveBackResult = false
        gate.onTaskMovedAway()
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        gate.resume()
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.MOVE_BACK_FAILED)), reported.last())

        moveBackResult = true
        gate.resume()
        runCurrent()
        assertTrue(passed)
    }

    @Test
    fun helperLossPausesUntilBackAndUserContinues() = runTest {
        shellUp.value = false
        var passed = false
        launch { gate.pass { reported += it }; passed = true }
        runCurrent()
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.SHELL_DOWN)), reported.last())

        gate.resume() // 助手还没恢复:继续无效
        runCurrent()
        assertFalse(passed)

        shellUp.value = true
        runCurrent()
        assertFalse(passed) // 恢复了也要等用户点继续
        gate.resume()
        runCurrent()
        assertTrue(passed)
    }

    @Test
    fun movedAwayMeansOnMainAndNotOnAgentDisplay() {
        assertTrue(DeviceStateWatcher.isMovedAway(agentTop = 5, mainTop = 7, taskId = 7))
        assertFalse(DeviceStateWatcher.isMovedAway(agentTop = 7, mainTop = 3, taskId = 7))
        // Agent 自己关掉了 App:不在任何屏最上面,不算被拿走
        assertFalse(DeviceStateWatcher.isMovedAway(agentTop = -1, mainTop = 3, taskId = 7))
        assertFalse(DeviceStateWatcher.isMovedAway(agentTop = -1, mainTop = -1, taskId = -1))
    }

    @Test
    fun continueTappedRightAsPauseIsShownIsNotLost() = runTest {
        gate.onTaskMovedAway()
        var passed = false
        // 通知一显示「已暂停」用户就点了继续:点击发生在 setWaiting 回调期间
        launch {
            gate.pass { reported += it; if (it is TaskState.Held && moveBackCalls == 0) gate.resume() }
            passed = true
        }
        runCurrent()
        assertTrue(passed)
        assertEquals(1, moveBackCalls)
    }

    @Test
    fun exposesPendingMoveForImmediateNotice() {
        assertFalse(gate.movedAwayPending)
        gate.onTaskMovedAway()
        assertTrue(gate.movedAwayPending)
    }

    @Test
    fun continueTappedAfterMoveDetectedButBeforeGateCounts() = runTest {
        // 发现被挪走后通知立即显示暂停;用户在 Agent 走到 gate 之前就点了继续
        gate.onTaskMovedAway()
        gate.resume()
        gate.pass { reported += it }
        assertEquals(1, moveBackCalls)
        assertEquals(null, reported.last())
    }

    /** 0.7.3.8 β(J §6-8):到关卡之前已经点过「继续」,到关卡时不再显示一次暂停,直接挪回接着做。 */
    @Test
    fun continueTappedBeforeTheGateDoesNotShowThePauseAgain() = runTest {
        gate.onTaskMovedAway()
        assertTrue(gate.movedAwayAwaitingResume)
        gate.resume()
        // 点过「继续」:卡不再挂着,手上那一步还在做(还没挪回)
        assertFalse(gate.movedAwayAwaitingResume)
        assertTrue(gate.movedAwayPending)
        gate.pass { reported += it }
        assertEquals(1, moveBackCalls)
        assertEquals(listOf<TaskState?>(null), reported)
        assertFalse(gate.movedAwayPending)
    }

    /** 0.7.3.8 β(J §6-1):读屏一类的步骤只在被挪走时停(读黑屏白读);锁屏、助手掉线不挡读屏。 */
    @Test
    fun readsWaitOnlyWhileMovedAway() = runTest {
        locked.value = true
        shellUp.value = false
        gate.passMovedAway({ true }) { reported += it }
        assertEquals(emptyList<TaskState?>(), reported)
        shellUp.value = true
        locked.value = false
        gate.onTaskMovedAway()
        var passed = false
        launch { gate.passMovedAway({ true }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.MOVED_AWAY)), reported.last())
        gate.resume()
        runCurrent()
        assertTrue(passed)
        assertEquals(1, moveBackCalls)
        assertEquals(null, reported.last())
        // 网页上的读屏不管挪没挪走
        gate.onTaskMovedAway()
        reported.clear()
        gate.passMovedAway({ false }) { reported += it }
        assertEquals(emptyList<TaskState?>(), reported)
    }

    /** 网页、沙箱上的步骤不需要内置助手,也不会被挪到主屏:只看锁屏。 */
    @Test
    fun shellAndMovedAwayOnlyCheckedForPhoneSteps() = runTest {
        shellUp.value = false
        gate.onTaskMovedAway()
        gate.pass({ false }) { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
        var passed = false
        launch { gate.pass({ true }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.paused(TaskGate.SHELL_DOWN)), reported.last())
        // 锁屏照样挡网页的步骤
        reported.clear()
        locked.value = true
        var webPassed = false
        launch { gate.pass({ false }) { reported += it }; webPassed = true }
        runCurrent()
        assertFalse(webPassed)
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())
        locked.value = false
        runCurrent()
        assertTrue(webPassed)
        coroutineContext.cancelChildren()
    }

    /** 主屏熄了或锁着(系统整体睡没睡都一样,移植 Mika #1413 + 6d8cd3fdc):可信后台虚拟屏上的步骤照常放行,主屏 / 网页 / 非可信屏的步骤照旧等解锁。 */
    @Test
    fun screenOffDoesNotHoldStepsOnIndependentBackgroundDisplay() = runTest {
        locked.value = true
        gate.pass({ true }, { true }) { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)

        reported.clear()
        var mainPassed = false
        launch { gate.pass({ true }, { false }) { reported += it }; mainPassed = true }
        runCurrent()
        assertFalse(mainPassed)
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())
        locked.value = false
        runCurrent()
        assertTrue(mainPassed)
    }

    /** 实验功能「锁屏后继续」关着:后台屏上的步骤也和主屏一样等解锁(0.7.0.3 的行为);重新打开后下一轮就放行。 */
    @Test
    fun switchOffHoldsBackgroundDisplayStepsUntilUnlock() = runTest {
        continueWhenLocked = false
        locked.value = true
        var passed = false
        launch { gate.pass({ true }, { true }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertEquals(TaskState.Held(TaskGate.LOCKED), reported.last())
        locked.value = false
        runCurrent()
        assertTrue(passed)
        assertEquals(null, reported.last())

        // 开关开着:同样的熄屏状态直接放行
        continueWhenLocked = true
        locked.value = true
        reported.clear()
        gate.pass({ true }, { true }) { reported += it }
        assertEquals(listOf<TaskState?>(null), reported)
    }

    /** 开关关着不影响主屏熄屏的判定:无密码只熄主屏(系统没睡)时主屏步骤照样等,不往黑着的主屏注入。 */
    @Test
    fun switchOffStillHoldsMainStepsWhenOnlyMainScreenIsOff() = runTest {
        continueWhenLocked = false
        locked.value = true
        var passed = false
        launch { gate.pass({ true }, { false }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        locked.value = false
        runCurrent()
        assertTrue(passed)
    }

    /** 等着的时候这一步换了屏(比如被挪回主屏、开始在主屏打字):每轮重读,换成主屏就照旧等解锁。 */
    @Test
    fun offMainIsReadEachRound() = runTest {
        locked.value = true
        var offMain = false
        var passed = false
        launch { gate.pass({ true }, { offMain }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        offMain = true
        locked.value = false
        runCurrent()
        assertTrue(passed)
    }

    @Test
    fun blockRule() {
        assertFalse(TaskGate.blocksStep(locked = false, offMain = false))
        assertFalse(TaskGate.blocksStep(locked = false, offMain = true))
        assertTrue(TaskGate.blocksStep(locked = true, offMain = false))
        assertFalse(TaskGate.blocksStep(locked = true, offMain = true))
    }

    /** 只有同时自成一组、不受锁屏的屏才算;主屏和非可信屏不算。 */
    @Test
    fun onlyOwnGroupAlwaysUnlockedDisplaysAreIndependent() {
        val own = 1 shl 8
        val unlocked = 1 shl 9
        assertTrue(OffMainDisplay.independent(own or unlocked or 1, own, unlocked))
        assertFalse(OffMainDisplay.independent(own, own, unlocked))
        assertFalse(OffMainDisplay.independent(unlocked, own, unlocked))
        assertFalse(OffMainDisplay.independent(0, own, unlocked))
    }

    /** 手机还没接上的头一步:不是前台模式、安卓 13 起算不受主屏影响(息屏时开始的任务能先建屏);接上之后按屏的实际读数。 */
    @Test fun firstStepBeforeThePhoneIsAttachedCountsAsOffMain() {
        assertTrue(OffMainDisplay.beforeFirstUse(acquired = false, foreground = false, sdk = 33))
        assertFalse(OffMainDisplay.beforeFirstUse(acquired = true, foreground = false, sdk = 36))
        assertFalse(OffMainDisplay.beforeFirstUse(acquired = false, foreground = true, sdk = 36))
        assertFalse(OffMainDisplay.beforeFirstUse(acquired = false, foreground = false, sdk = 32))
    }

    @Test
    fun backgroundDisplayThatWentOutWithTheMainScreenWaitsForUnlock() {
        val off = android.view.Display.STATE_OFF
        val doze = android.view.Display.STATE_DOZE
        val on = android.view.Display.STATE_ON
        val unknown = android.view.Display.STATE_UNKNOWN
        // S23:主屏打盹,后台屏同步灭了
        assertTrue(OffMainDisplay.wentOutWithMain(doze, off))
        assertTrue(OffMainDisplay.wentOutWithMain(off, doze))
        // 自成一组的屏:主屏熄着它还亮着
        assertFalse(OffMainDisplay.wentOutWithMain(off, on))
        // 主屏亮着、状态读不到时不下结论
        assertFalse(OffMainDisplay.wentOutWithMain(on, off))
        assertFalse(OffMainDisplay.wentOutWithMain(off, unknown))
        assertFalse(OffMainDisplay.wentOutWithMain(unknown, off))
    }

    @Test
    fun readsWaitForUnlockWhenTheBackgroundDisplayWentDark() = runTest {
        locked.value = true
        var passed = false
        launch { gate.passMovedAway({ true }, dark = { true }) { reported += it }; passed = true }
        runCurrent()
        assertFalse(passed)
        assertTrue(reported.last() is TaskState.Held)
        locked.value = false
        runCurrent()
        assertTrue(passed)
        assertEquals(null, reported.last())
        // 屏还亮着(自成一组)时锁屏不挡读屏
        reported.clear()
        locked.value = true
        gate.passMovedAway({ true }, dark = { false }) { reported += it }
        assertEquals(emptyList<TaskState?>(), reported)
    }
}
