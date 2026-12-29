package ai.xianhuang.agent.account

import ai.xianhuang.agent.cap.phone.a11y.SplashSkipGate
import ai.xianhuang.agent.memory.DreamRuntime
import ai.xianhuang.agent.task.TriggerRuntime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * 同意《隐私政策》之前,自己在后台运行、读屏或处理个人信息的能力一律不运行;同意后按原来的设置启动(审核红线,官网包、商店包一样)。
 * 撤回、退出登录照现有隐私契约:撤回是关掉各功能自己的开关;退出登录、注销都不算撤回;清除数据后重新同意。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyGateTest {
    private val official = false
    private val store = true

    @Test fun officialPackageBeforeTheFirstLoginHasNotAgreed() {
        assertFalse(PrivacyGate.decide(official, popupAgreed = false, loginAgreed = false) { false })
    }

    @Test fun officialPackageAgreesByLoggingIn() {
        // 登录页勾了协议才登得上:登录成功记下的同意,以及升级上来正登录着(还没记过)的,都算同意
        assertTrue(PrivacyGate.decide(official, popupAgreed = false, loginAgreed = true) { false })
        assertTrue(PrivacyGate.decide(official, popupAgreed = false, loginAgreed = false) { true })
    }

    @Test fun signingOutDoesNotWithdrawConsent() {
        // 退出登录、注销账号不算撤回同意:官网包登录时记下的、商店包弹窗点过的,都还在
        assertTrue(PrivacyGate.decide(official, popupAgreed = false, loginAgreed = true) { false })
        assertTrue(PrivacyGate.decide(store, popupAgreed = true, loginAgreed = false) { false })
    }

    @Test fun storePackageOnlyTrustsItsOwnPopup() {
        // 从官网包覆盖安装成商店包:还登录着、官网包也记过同意,商店包的弹窗没点之前仍算没同意;也不去读账号
        var readAccount = false
        assertFalse(PrivacyGate.decide(store, popupAgreed = false, loginAgreed = true) { readAccount = true; true })
        assertFalse(readAccount)
        assertTrue(PrivacyGate.decide(store, popupAgreed = true, loginAgreed = false) { false })
    }

    @Test fun clearedAppDataAsksAgain() {
        assertFalse(PrivacyGate.decide(official, popupAgreed = false, loginAgreed = false) { false })
        assertFalse(PrivacyGate.decide(store, popupAgreed = false, loginAgreed = false) { false })
    }

    @Test fun backgroundWorkStartsOnlyAfterConsentAndOnlyOnce() = runTest {
        val gate = MutableStateFlow(false)
        var starts = 0
        val job = PrivacyGate.launchWhenGranted(this, gate) { starts++ }
        runCurrent()
        assertEquals("没同意不启动", 0, starts)
        gate.value = true
        runCurrent()
        assertEquals("同意后启动", 1, starts)
        gate.value = false
        gate.value = true
        runCurrent()
        assertEquals("只启动一次", 1, starts)
        assertTrue(job.isCompleted)
    }

    @Test fun alreadyAgreedStartsRightAway() = runTest {
        var starts = 0
        PrivacyGate.launchWhenGranted(this, MutableStateFlow(true)) { starts++ }
        runCurrent()
        assertEquals(1, starts)
    }

    @Test fun splashSkipDoesNotReadTheScreenBeforeConsent() {
        var readSwitch = false
        assertFalse(SplashSkipGate.allowed(true, consented = { false }, switchOn = { readSwitch = true; true }, denied = { false }, sensitiveUi = { false }))
        assertFalse("没同意就不往下判断", readSwitch)
        assertTrue(SplashSkipGate.allowed(true, consented = { true }, switchOn = { true }, denied = { false }, sensitiveUi = { false }))
        // 同意之后撤回这一项 = 关掉开关(或在应用访问里禁掉那个 App)
        assertFalse(SplashSkipGate.allowed(true, consented = { true }, switchOn = { false }, denied = { false }, sensitiveUi = { false }))
        assertFalse(SplashSkipGate.allowed(true, consented = { true }, switchOn = { true }, denied = { true }, sensitiveUi = { false }))
        // 个人数据还没解开时连同意都不读(账号状态还不准)
        var readConsent = false
        assertFalse(SplashSkipGate.allowed(false, consented = { readConsent = true; true }, switchOn = { true }, denied = { false }, sensitiveUi = { false }))
        assertFalse(readConsent)
    }

    @Test fun dreamIsNeitherScheduledNorRunBeforeConsent() {
        assertFalse(DreamRuntime.wantsPeriodicJob(storeLite = false, switchOn = true, consented = false))
        assertTrue(DreamRuntime.wantsPeriodicJob(storeLite = false, switchOn = true, consented = true))
        assertFalse("关掉开关就撤了", DreamRuntime.wantsPeriodicJob(storeLite = false, switchOn = false, consented = true))
        assertFalse("精简商店包照旧不排", DreamRuntime.wantsPeriodicJob(storeLite = true, switchOn = true, consented = true))
        val zone = ZoneId.of("Asia/Shanghai")
        val now = 1_765_500_000_000L
        assertFalse(DreamRuntime.autoRunAllowed(consented = false, switchOn = true, lastRunDay = null, now = now, zone = zone))
        assertTrue(DreamRuntime.autoRunAllowed(consented = true, switchOn = true, lastRunDay = null, now = now, zone = zone))
    }

    @Test fun scheduledTasksDoNotFireBeforeConsent() {
        var readOwner = false
        assertEquals(TriggerRuntime.FireSkip.NoConsent, TriggerRuntime.fireSkip(false, { false }, { readOwner = true; true }))
        assertFalse(readOwner)
        assertNull(TriggerRuntime.fireSkip(false, { true }, { true }))
        assertEquals("退出登录后不是这个账号的照旧不跑", TriggerRuntime.FireSkip.NotOwner, TriggerRuntime.fireSkip(false, { true }, { false }))
        assertEquals(TriggerRuntime.FireSkip.Quit, TriggerRuntime.fireSkip(true, { true }, { true }))
    }

    /** 各个入口确实接上了:开机 / 更新后恢复、无障碍自动修复、同意那一刻补排定期整理、弹窗同意通知到。 */
    @Test fun entryPointsAskTheGate() {
        fun src(path: String) = File("src/main/java/ai/xianhuang/agent/$path").readText()
        val boot = src("setup/BootRestoreReceiver.kt")
        assertTrue(boot.indexOf("PrivacyGate.granted(context)") in 0 until boot.indexOf("super.onReceive(context, intent)"))
        assertTrue(src("cap/phone/a11y/ScreenAccessibility.kt").contains("consented = { ai.xianhuang.agent.account.PrivacyGate.granted(app) }"))
        val dream = src("memory/DreamRuntime.kt")
        assertTrue(dream.contains("wantsPeriodicJob(ai.xianhuang.agent.BuildConfig.STORE, on, ai.xianhuang.agent.account.PrivacyGate.granted(app))"))
        assertTrue(dream.contains("autoRunAllowed(ai.xianhuang.agent.account.PrivacyGate.granted(app)"))
        assertTrue(src("task/TriggerRuntime.kt").contains("{ ai.xianhuang.agent.account.PrivacyGate.granted(context) }"))
        val app = src("HuangerApp.kt")
        assertTrue(app.contains("PrivacyGate.launchWhenGranted(scope, privacyGranted) { runCatching { phone.recovery.start() } }"))
        assertEquals("recovery 只在同意后启动", 1, Regex("""phone\.recovery\.start\(\)""").findAll(app).count())
        assertTrue(app.contains("privacyGranted.drop(1).collect { runCatching { memory.dream.reschedule() } }"))
        assertTrue(app.contains("PrivacyGate.recordLoginAgreement(this@HuangerApp)"))
        assertTrue(src("ui/PrivacyConsent.kt").contains("ai.xianhuang.agent.account.PrivacyGate.changed()"))
    }
}
