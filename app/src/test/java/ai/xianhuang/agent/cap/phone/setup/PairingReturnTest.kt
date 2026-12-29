package ai.xianhuang.agent.cap.phone.setup

import ai.xianhuang.agent.cap.phone.a11y.GrantReturn
import ai.xianhuang.agent.cap.phone.setup.PairingReturn.Hold
import ai.xianhuang.agent.cap.phone.setup.PairingReturn.Plan
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.task.PhoneUseAsk
import ai.xianhuang.agent.task.TaskGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 0.7.3.4 红米全新安装回归 R1:配对是在系统「无线调试」页做完的,闲晃没被拉回前台,等开通的任务却马上接着做,
 * 正好要用「设置」时连着被「应用正被用户占用」挡回来。配上后先回闲晃,任务等用户离开系统设置再接着做。
 */
class PairingReturnTest {
    @get:Rule val texts = ChineseTexts()

    private val settings = setOf("com.android.settings")
    private val inSettings = setOf("com.android.settings")
    private val elsewhere = setOf("com.tencent.mm")

    @Test fun pullsBackWhenPairingFinishedOnTheSystemSettingsPage() {
        // 红米 R1:无障碍读的码,配上时用户还在「无线调试」页
        assertEquals(Plan.LaunchThenBack, PairingReturn.plan(appInFront = false, serviceConnected = true, onMain = inSettings, settings = settings, honor = false))
    }

    @Test fun leavesTheUserAloneWhenAlreadyBackOrGoneElsewhere() {
        // 分屏、在引导页里填的码:闲晃本来就在前台
        assertEquals(Plan.Stay, PairingReturn.plan(appInFront = true, serviceConnected = true, onMain = inSettings, settings = settings, honor = false))
        assertEquals(Plan.Stay, PairingReturn.plan(appInFront = true, serviceConnected = false, onMain = emptySet(), settings = settings, honor = false))
        // 无障碍连着时系统放行后台拉起:用户已经去了别的 App、或读不到窗口,就不把人拽回来
        assertEquals(Plan.Stay, PairingReturn.plan(appInFront = false, serviceConnected = true, onMain = elsewhere, settings = settings, honor = false))
        assertEquals(Plan.Stay, PairingReturn.plan(appInFront = false, serviceConnected = true, onMain = emptySet(), settings = settings, honor = false))
    }

    @Test fun honorIsLaunchedButNeverBackedOutOfWirelessDebugging() {
        // 荣耀从「无线调试」退回开发者选项会在没插线时关掉 USB 调试,助手跟着停:只拉起,不替用户按返回
        assertEquals(Plan.Launch, PairingReturn.plan(appInFront = false, serviceConnected = true, onMain = inSettings, settings = settings, honor = true))
        assertEquals(GrantReturn.Step.GiveUp, GrantReturn.next("com.android.settings", "xianhuang.mobile", settings, backs = 0, maxBacks = 0))
        // 拉起成功照样认得出已经回来
        assertEquals(GrantReturn.Step.Done, GrantReturn.next("xianhuang.mobile", "xianhuang.mobile", settings, backs = 0, maxBacks = 0))
    }

    @Test fun withoutAccessibilityOnlyAPlainLaunchIsSent() {
        // 配对时无障碍被系统断开、码是在通知里填的:看不到窗口也按不了返回;普通拉起在用户去了别的 App 时系统自己会拦
        assertEquals(Plan.Launch, PairingReturn.plan(appInFront = false, serviceConnected = false, onMain = emptySet(), settings = settings, honor = false))
        assertEquals(Plan.Launch, PairingReturn.plan(appInFront = false, serviceConnected = false, onMain = emptySet(), settings = settings, honor = true))
    }

    @Test fun taskResumesAtOnceWhenSystemSettingsIsNotOnTheMainScreen() {
        // 已经回到闲晃的人、去了别的 App 的人、读不到主屏窗口(无障碍没连着):都不等
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = false, waitedMs = 0, connecting = true, runningForMs = null))
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = false, waitedMs = 0, connecting = false, runningForMs = 0))
        assertFalse(PairingReturn.inSettings(emptySet(), settings))
        assertFalse(PairingReturn.inSettings(setOf("xianhuang.mobile"), settings))
        assertTrue(PairingReturn.inSettings(setOf("com.tencent.mm", "com.android.settings"), settings))
    }

    @Test fun taskWaitsQuietlyWhileBeingPulledBackThenTellsTheUser() {
        // 配对一开始任务就算「开通好了」(状态不再是没配对),这时助手还在连、闲晃还没被拉回:先等着,不说话
        assertEquals(Hold.Wait, PairingReturn.holdStep(inSettings = true, waitedMs = 0, connecting = true, runningForMs = null))
        assertEquals(Hold.Wait, PairingReturn.holdStep(inSettings = true, waitedMs = 3_000, connecting = false, runningForMs = 0))
        assertEquals(Hold.Wait, PairingReturn.holdStep(inSettings = true, waitedMs = 9_000, connecting = false, runningForMs = PairingReturn.HOLD_GRACE_MS - 1))
        // 连上好几秒了还在系统设置里:这台机上没拉回来,明说
        assertEquals(Hold.Hint, PairingReturn.holdStep(inSettings = true, waitedMs = 9_000, connecting = false, runningForMs = PairingReturn.HOLD_GRACE_MS))
        // 用户一离开设置就接着做
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = false, waitedMs = 60_000, connecting = false, runningForMs = 55_000))
    }

    @Test fun failedPairingGoesOnAsBeforeAndNeverClaimsPhoneControlIsOn() {
        // 配对码不对、连不上:助手既没连上也没在连。提示「已开通」不属实;照旧往下走,由后面报助手没连上
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = true, waitedMs = 2_000, connecting = false, runningForMs = null))
        // 还在连时不管等了多久都不提示(只等,到上限为止)
        assertEquals(Hold.Wait, PairingReturn.holdStep(inSettings = true, waitedMs = 60_000, connecting = true, runningForMs = null))
    }

    @Test fun holdIsBoundedSoATaskIsNeverStuckBehindAMisreadScreen() {
        val max = PairingReturn.HOLD_MAX_MS
        assertEquals(Hold.Hint, PairingReturn.holdStep(inSettings = true, waitedMs = max - 1, connecting = false, runningForMs = max - 1))
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = true, waitedMs = max, connecting = false, runningForMs = max))
        assertEquals(Hold.Go, PairingReturn.holdStep(inSettings = true, waitedMs = max, connecting = true, runningForMs = null))
    }

    @Test fun graceCoversTheLaunchAndEveryBackPress() {
        // 提示要晚于拉回的全过程(拉起后第一次看 + 每次返回后再看),正常被拉回时用户看不到这句
        assertTrue(PairingReturn.HOLD_GRACE_MS > GrantReturn.FIRST_CHECK_MS + GrantReturn.MAX_BACKS * GrantReturn.CHECK_DELAY_MS)
    }

    @Test fun hintAsksTheUserToComeBackAndContinuesByItself() {
        val reason = TaskGate.userStep(PhoneUseAsk.returnHint)
        assertEquals("手机操作已开通。回到闲晃或离开系统设置，晃儿就接着做", reason.why)
        // 「需要你」但没有「继续」按钮:离开设置后自己接着做
        assertTrue(reason.needsYou)
        assertFalse(reason.resumable)
    }
}
