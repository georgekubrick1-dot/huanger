package ai.xianhuang.agent.about

import ai.xianhuang.agent.core.adb.ConnectCandidates
import ai.xianhuang.agent.core.shell.BuiltinShellFailure
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.KeyInjection
import ai.xianhuang.agent.core.shell.PairingChannelHealth
import ai.xianhuang.agent.core.shell.PairingDiscovery
import ai.xianhuang.agent.core.shell.RecoveryCapability
import ai.xianhuang.agent.core.shell.RecoveryConsent
import ai.xianhuang.agent.core.shell.SetupStep
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.ChatGptSignInFailureRecord
import ai.xianhuang.agent.settings.SystemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsTest {
    private val now = 1_790_000_000_000L
    private val skKey = "sk-" + "live1234567890abcdefABCDEF"
    private val googleKey = "AIza" + "SyA1b2C3d4E5f6G7h8I9j0K1l2M3n4O5p6"
    private val googleAuthKey = "AQ." + "Ab8RN6Lq_x-Zt3VwP0kJ9sYcH2mE4uFgD7aB"
    private val ghToken = "ghp_" + "abcdefghijklmnopqrstuvwxyz0123456789"

    private val status = SystemStatus(
        sdkInt = 34, builtinShell = BuiltinShellStatus.Failed(BuiltinShellFailure.ConnectFailed),
        accessibility = AccessibilityState.On, notificationsAllowed = true,
        developerOptions = true, wirelessDebugging = true, usbDebugging = true, restrictedSettings = false,
    )

    private fun snapshot(
        shell: BuiltinShellStatus = status.builtinShell,
        discovery: PairingDiscovery = PairingDiscovery.Found(37123),
        confirmed: Set<SetupStep> = setOf(SetupStep.WirelessDebugging),
        lastError: String? = "AdbConnectionException(CONNECT_FAILED): failed to connect to /192.168.1.23:37451 (port 37451) key=$skKey",
        providers: List<DiagnosticsSnapshot.Provider> = listOf(
            DiagnosticsSnapshot.Provider("OpenAiCompat", "https://api.deepseek.com/v1", 5),
            DiagnosticsSnapshot.Provider("Gemini", "https://generativelanguage.googleapis.com/v1beta?key=$googleKey", null),
        ),
        runs: List<DiagnosticsSnapshot.Run> = listOf(
            DiagnosticsSnapshot.Run(now - 12 * 60_000, "failed", "model_error", null, 4, "deepseek-chat"),
            DiagnosticsSnapshot.Run(now - 3 * 3_600_000, "succeeded", null, "done", 11, "deepseek-chat"),
            DiagnosticsSnapshot.Run(now - 2 * 86_400_000, "cancelled", null, null, 2, ""),
        ),
        wirelessSetting: Boolean? = true,
        installer: String? = "com.android.packageinstaller",
        connect: ConnectCandidates? = ConnectCandidates(property = 0, mdns = 2, cache = 1, connected = false),
    ) = DiagnosticsSnapshot(
        generatedAtMs = now,
        app = DiagnosticsSnapshot.App("0.1.7", "cfa4380", installer, "System (zh-Hans)"),
        device = DiagnosticsSnapshot.Device("Google", "Pixel 8", "14", 34, listOf("arm64-v8a", "armeabi-v7a"), "Ready", rom = "Google, skin unknown"),
        setup = status.copy(builtinShell = shell).setupInputs(discovery, repair = false, confirmed = confirmed),
        phone = DiagnosticsSnapshot.Phone(
            accessibility = status.accessibility, wirelessDebuggingSetting = wirelessSetting,
            connect = connect,
            pairingChannels = mapOf("pairing_alert" to 4), attentionChannelImportance = 2, wifiConnected = true, lastError = lastError,
        ),
        recovery = DiagnosticsSnapshot.Recovery(
            RecoveryConsent(applied = setOf(RecoveryCapability.BatteryWhitelist), declined = setOf(RecoveryCapability.RestoreAfterReboot)),
            writeSecureSettings = false, ignoringBatteryOptimizations = true, lastRestore = "NotRecovered", lastUpdateRestore = "Restored",
        ),
        models = DiagnosticsSnapshot.Models(
            providers = providers,
            main = DiagnosticsSnapshot.RoleModel("deepseek-chat", "https://api.deepseek.com/v1"),
            vision = null,
            light = DiagnosticsSnapshot.RoleModel("deepseek-chat", "https://api.deepseek.com/v1"),
            chatGptSignedIn = false,
        ),
        runs = runs,
        update = DiagnosticsSnapshot.Update("Done", "0.1.8", "0.1.8"),
    )

    /** 冷启动一节:总耗时、距进程启动、最慢几步(慢的在前);移植自上游 Mika 278a9bcc2。 */
    @Test
    fun coldStartShowsTotalAndSlowestSteps() {
        val startup = StartupReport(
            640, 900,
            listOf("lushu migration" to 3L, "capsule" to 210L, "run recovery" to 95L, "realtime" to 150L).map { (n, ms) -> StartupReport.Step(n, ms) },
        )
        val t = Diagnostics.render(snapshot().copy(startup = startup))
        assertTrue(t, t.contains("[Cold start]\nonCreate: 640 ms\nsince process start: 900 ms\n" +
            "slowest steps: capsule 210 ms, realtime 150 ms, run recovery 95 ms, lushu migration 3 ms"))
        assertFalse(Diagnostics.render(snapshot()).contains("[Cold start]"))
    }

    /** 荣耀上 USB 调试关着时 adbd 不运行:诊断里直接点出来,免得只看到「连不上」。 */
    @Test
    fun honorWithUsbDebuggingOffIsCalledOut() {
        val off = snapshot().let { s -> s.copy(setup = s.setup.copy(usbDebugging = false)) }
        assertTrue(Diagnostics.render(off).contains("USB debugging: off\n"))
        val honor = off.copy(device = off.device.copy(manufacturer = "HONOR", model = "LSA-AN00"))
        assertTrue(Diagnostics.render(honor).contains("USB debugging: off (Honor: adbd stops with it, wireless debugging unusable)"))
        val honorOn = snapshot().let { it.copy(device = it.device.copy(manufacturer = "HONOR")) }
        assertTrue(Diagnostics.render(honorOn).contains("USB debugging: on\n"))
    }

    @Test
    fun sectionsInStableOrderAndShort() {
        val t = Diagnostics.render(snapshot())
        assertTrue(t.startsWith(Diagnostics.HEADER + "\n"))
        val sections = t.lines().filter { it.startsWith("[") }
        assertEquals(listOf("[App]", "[Device]", "[Phone control]", "[Recovery]", "[Models]", "[Recent runs]", "[Update]"), sections)
        assertTrue(t.contains("version: 0.1.7 (build cfa4380)"))
        assertTrue(t.contains("installer: com.android.packageinstaller"))
        assertTrue(t.contains("model: Google Pixel 8"))
        assertTrue(t.contains("android: 14 (SDK 34)"))
        assertTrue(t.contains("rom: Google, skin unknown"))
        assertTrue(t.contains("abi: arm64-v8a, armeabi-v7a"))
        assertTrue(t.contains("arm64 sandbox: supported (Ready)"))
        assertTrue(t.contains("update available: 0.1.8"))
    }

    /** 语音转文字一段:选择、自带识别的情况、手机上登记的识别服务(组件名、开不开放、要的权限);在模型之后。 */
    @Test
    fun speechSectionListsRecognitionServices() {
        val speech = DiagnosticsSnapshot.Speech(
            choice = "auto", systemAvailable = true, onDevice = false, silent = true, remembered = null,
            services = listOf("com.example.voice/.Recognizer (not exported) needs android.permission.BIND_VOICE_INTERACTION"),
        )
        val t = Diagnostics.render(snapshot().copy(speech = speech))
        val sections = t.lines().filter { it.startsWith("[") }
        assertEquals(listOf("[App]", "[Device]", "[Phone control]", "[Recovery]", "[Models]", "[Speech]", "[Recent runs]", "[Update]"), sections)
        assertTrue(t, t.contains("speech to text: auto"))
        assertTrue(t, t.contains("built-in recognition: present, marked no response"))
        assertTrue(t, t.contains("recognition services: 1\n- com.example.voice/.Recognizer (not exported) needs android.permission.BIND_VOICE_INTERACTION"))
    }

    /** 引导页那几项来自同一个状态机:失败在连接一步,用户确认过无线调试。 */
    @Test
    fun phoneControlReadsTheSetupFlow() {
        val t = Diagnostics.render(snapshot())
        assertTrue(t, t.contains("helper: Failed (reason=ConnectFailed, fix=Retry)"))
        assertTrue(t, t.contains("setup: phase=Failed, current=6 Connect"))
        assertTrue(t, t.contains("steps: 1 Done, 2 Done, 3 Done, 4 Done, 5 Done, 6 Failed\n"))
        assertTrue(t, t.contains("confirmed by user: 4 WirelessDebugging"))
        assertTrue(t, t.contains("wireless debugging: on"))
        assertTrue(t, t.contains("accessibility: on (bound)"))
        assertTrue(t, t.contains("pairing service: found"))
        assertTrue(t, t.contains("connect service: cached 1, property 0, mDNS 2 candidates; scan: not run; manual: no; none connected"))
        assertTrue(t, t.contains("pairing channel: Ready (pairing_alert=high)"))
        assertTrue(t, t.contains("attention channel: low"))
        assertTrue(t, t.contains("Wi-Fi: connected"))
        assertTrue(t, t.contains("last error: AdbConnectionException(CONNECT_FAILED)"))
    }

    /** 扫过本机、用户填过端口:只写个数和有没有填,不写端口号。 */
    @Test
    fun connectServiceShowsScanAndManualWithoutPortNumbers() {
        val c = ConnectCandidates(0, 0, 0, connected = true, scanned = true, scanOpen = 2, scanAdb = 1, manual = true)
        val t = Diagnostics.render(snapshot(connect = c))
        assertTrue(t, t.contains("connect service: cached 0, property 0, mDNS 0 candidates; scan: 2 open, 1 adb; manual: yes; connected"))
        assertTrue(t, Diagnostics.render(snapshot(connect = null)).contains("connect service: not tried in this session"))
    }

    @Test
    fun notPairedAndUnreadableSwitch() {
        val t = Diagnostics.render(snapshot(shell = BuiltinShellStatus.NotPaired, discovery = PairingDiscovery.Searching, confirmed = emptySet(), lastError = null, wirelessSetting = null, installer = null))
        assertTrue(t, t.contains("helper: NotPaired"))
        assertTrue(t, t.contains("wireless debugging: unreadable"))
        assertTrue(t, t.contains("pairing service: searching"))
        assertTrue(t, t.contains("confirmed by user: none"))
        assertTrue(t, t.contains("last error: none"))
        assertTrue(t, t.contains("installer: unknown"))
    }

    /** 配对通知频道被关掉:报的是引导页同一份状态,停在配对一步时还写出通知的问题。 */
    @Test
    fun pairingChannelOff() {
        val snap = snapshot(shell = BuiltinShellStatus.NotPaired, discovery = PairingDiscovery.Searching, confirmed = emptySet())
        val off = snap.copy(
            setup = snap.setup.copy(pairingChannel = PairingChannelHealth.Off, accessibility = false, accessibilityPassed = true),
            phone = snap.phone.copy(pairingChannels = mapOf("pairing_alert" to 0)),
        )
        val t = Diagnostics.render(off)
        assertTrue(t, t.contains("pairing channel: Off (pairing_alert=off)"))
        assertTrue(t, t.contains("pairing notification issue: ChannelOff"))
        val none = Diagnostics.render(snap.copy(phone = snap.phone.copy(pairingChannels = emptyMap())))
        assertTrue(none, none.contains("pairing channel: Ready (not created)"))
    }

    /** 不带 Key、令牌、邮箱、IP、端口:哪怕它们藏在地址、出错信息里。 */
    @Test
    fun noSecretsAddressesOrPorts() {
        val t = Diagnostics.render(
            snapshot(
                lastError = "pair failed: Bearer abcdefgh12345678 for me@example.com at 10.0.0.7:5555 via [fe80::1c2b:3a4d] token=$ghToken $googleAuthKey $googleKey",
                providers = listOf(
                    DiagnosticsSnapshot.Provider("OpenAiCompat", "https://alice%40example.com:$skKey@api.example.org/v1?api_key=$skKey", 3),
                    DiagnosticsSnapshot.Provider("OpenAiCompat", "http://192.168.1.10:11434/v1", 2),
                    DiagnosticsSnapshot.Provider("Gemini", "https://generativelanguage.googleapis.com/v1beta?key=$googleAuthKey", null),
                ),
            ),
        )
        for (secret in listOf(skKey, googleKey, googleAuthKey, ghToken, "abcdefgh12345678", "me@example.com", "alice", "10.0.0.7", "5555", "192.168.1.10", "11434", "fe80", "37123", "api_key")) {
            assertFalse("$secret leaked:\n$t", t.contains(secret))
        }
        assertTrue(t, t.contains("- OpenAiCompat api.example.org (3 models listed)"))
        assertTrue(t, t.contains("- OpenAiCompat <ip> (2 models listed)"))
        assertTrue(t, t.contains("- Gemini generativelanguage.googleapis.com"))
    }

    @Test
    fun defaultErrorNeverShowsIpOrPort() {
        val t = Diagnostics.render(snapshot())
        assertFalse(t, t.contains("192.168.1.23"))
        assertFalse(t, t.contains("37451"))
        assertFalse(t, t.contains(skKey))
        assertTrue(t, t.contains("key=***"))
    }

    /** 最近的运行:相对时间、结局、失败类别、步数、模型;没有目标和回答。 */
    @Test
    fun recentRuns() {
        val t = Diagnostics.render(snapshot())
        assertTrue(t, t.contains("- 12m ago: failed (model_error), 4 steps, deepseek-chat"))
        assertTrue(t, t.contains("- 3h ago: succeeded, judged done, 11 steps, deepseek-chat"))
        assertTrue(t, t.contains("- 2d ago: cancelled, 2 steps\n"))
        assertTrue(Diagnostics.render(snapshot(runs = emptyList())).contains("[Recent runs]\nnone\n"))
    }

    @Test
    fun modelsAndRecovery() {
        val t = Diagnostics.render(snapshot())
        assertTrue(t, t.contains("providers: 2"))
        assertTrue(t, t.contains("- OpenAiCompat api.deepseek.com (5 models listed)"))
        assertTrue(t, t.contains("main: deepseek-chat @ api.deepseek.com"))
        assertTrue(t, t.contains("vision: off"))
        assertTrue(t, t.contains("ChatGPT sign-in: no"))
        assertTrue(t, t.contains("battery whitelist: on, applied"))
        assertTrue(t, t.contains("restore after reboot: off by user, not applied"))
        assertTrue(t, t.contains("write secure settings: not granted"))
        assertTrue(t, t.contains("battery optimization: unrestricted"))
        assertTrue(t, t.contains("last reboot restore: NotRecovered"))
        assertTrue(t, t.contains("last update restore: Restored"))
    }

    /** 内置助手拉起闲晃的记录、启动时无障碍服务的问题:有就写何时、几次,没有写 never / ok。 */
    @Test
    fun helperRestoresAndAccessibilityLoss() {
        val base = snapshot()
        val none = Diagnostics.render(base)
        assertTrue(none, none.contains("restored by helper: never"))
        assertTrue(none, none.contains("accessibility on start: ok"))
        val t = Diagnostics.render(base.copy(recovery = base.recovery.copy(
            helperRestores = ai.xianhuang.agent.core.shell.HelperRestoreReport(now - 3 * 60_000, 2, now - 60_000),
            lastA11yLoss = ai.xianhuang.agent.core.shell.A11yLossRecord(ai.xianhuang.agent.core.shell.A11yLoss.Removed, now - 2 * 3_600_000),
        )))
        assertTrue(t, t.contains("restored by helper: 3m ago, 2 recently, backed off 1m ago"))
        assertTrue(t, t.contains("accessibility on start: removed 2h ago"))
    }

    /** 最近一次 ChatGPT 登录失败:写类别、错误代码和说明;说明里像令牌的串遮住。 */
    @Test
    fun chatGptSignInFailureShowsCodeWithoutTokens() {
        val jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ1c2VyLTEyMzQ1Njc4OTAifQ.c2lnbmF0dXJlLWJ5dGVzLWhlcmUtMTIzNDU2Nzg5MA"
        val base = snapshot()
        val failure = ChatGptSignInFailureRecord(now - 5 * 60_000, "CodeExpired", "invalid_grant", "CodeExpired: invalid_grant — bad code token=$jwt")
        val t = Diagnostics.render(base.copy(models = base.models.copy(chatGptLastFailure = failure)))
        assertTrue(t, t.contains("ChatGPT last sign-in failure: 5m ago: CodeExpired (code invalid_grant) — CodeExpired: invalid_grant — bad code"))
        assertFalse(t, t.contains("eyJ"))
        assertFalse("没有失败就不写这一行", Diagnostics.render(base).contains("last sign-in failure"))
    }

    /**
     * 0.7.3.8(13r 续期撞车):服务端拒绝续期而退出登录时,诊断信息里写一行为什么退的(HTTP 码、错误码、原因、
     * 离拿到令牌多久、在途没结果的续期挂了多久),脱敏不能把它遮掉;没被这样退出过就不写。
     */
    @Test
    fun serverSignOutShowsWhyWithoutTokens() {
        val base = snapshot()
        val d = ai.xianhuang.agent.core.biz.BizSession.SignOutDiag(
            atMs = now - 3 * 60_000, cause = ai.xianhuang.agent.core.biz.BizSession.SignOutDiag.REJECTED, httpStatus = 401,
            errorCode = "REFRESH_TOKEN_INVALID", reason = null, sinceIssuedMs = 840_000, unansweredForMs = 3_000)
        val t = Diagnostics.render(base.copy(lastSignOut = d))
        assertTrue(t, t.contains("last sign-out by server: 3m ago: refresh_rejected, http 401, code REFRESH_TOKEN_INVALID, " +
            "issued 840 s before, unanswered refresh 3 s"))
        assertFalse("没被服务端登出过就不写这一行", Diagnostics.render(base).contains("last sign-out by server"))
    }

    /** 脱敏不误伤:时间、版本号、型号里的数字照写。 */
    @Test
    fun sanitizeKeepsTimesAndVersions() {
        assertEquals("at 12:30:05 v0.1.7 SDK 34 Pixel 8", Diagnostics.sanitize("at 12:30:05 v0.1.7 SDK 34 Pixel 8"))
        assertEquals("<ip> and <ip>", Diagnostics.sanitize("1.2.3.4 and 127.0.0.1:37000"))
        assertEquals("password: ***", Diagnostics.sanitize("password: hunter2"))
    }

    /**
     * 0.7.3.5 真机回归 P3:四段的版本号(0.7.3.4)和 IP 一个样子,「version:」一行被写成 `<ip>`。
     * 这一版和查到的新版的版本号原样留着(正文别处出现也一样);真正的地址、带端口的照旧抹掉。
     */
    @Test
    fun fourPartAppVersionIsNotTakenForAnIp() {
        val base = snapshot(lastError = "0.7.3.4 failed to connect to /192.168.1.23:37451, retry 10.0.0.7, peer 0.7.3.4:5555")
        val t = Diagnostics.render(base.copy(
            app = base.app.copy(versionName = "0.7.3.4", build = "8db30d1"),
            update = DiagnosticsSnapshot.Update("Done", "0.7.3.5", "0.7.3.5"),
        ))
        assertTrue(t, t.contains("version: 0.7.3.4 (build 8db30d1)\n"))
        assertTrue(t, t.contains("latest seen: 0.7.3.5\n"))
        assertTrue(t, t.contains("update available: 0.7.3.5\n"))
        assertTrue(t, t.contains("last error: 0.7.3.4 failed to connect to /<ip>, retry <ip>, peer <ip>\n"))
        for (address in listOf("192.168.1.23", "37451", "10.0.0.7", "5555")) assertFalse("$address leaked:\n$t", t.contains(address))
        // 没有新版时只认这一版的;别的四段数字(哪怕长得像版本号)还是当地址
        val alone = Diagnostics.render(base.copy(app = base.app.copy(versionName = "0.7.3.4"), update = DiagnosticsSnapshot.Update("Done", null, null)))
        assertTrue(alone, alone.contains("version: 0.7.3.4 (build cfa4380)\n"))
        assertFalse(alone, alone.contains("192.168.1.23"))
    }

    @Test
    fun sanitizeKeepsOnlyTheGivenVersions() {
        assertEquals("<ip> <ip>", Diagnostics.sanitize("0.7.3.4 1.2.3.4"))
        assertEquals("0.7.3.4 <ip>", Diagnostics.sanitize("0.7.3.4 1.2.3.4", listOf("0.7.3.4")))
        // 带端口的是地址,不是版本号
        assertEquals("v 0.7.3.4 from <ip> and <ip>", Diagnostics.sanitize("v 0.7.3.4 from 0.7.3.4:8080 and 10.0.0.1", listOf("0.7.3.4")))
        // 版本号带后缀(小米渠道包 0.7.3.4-mi):认其中那四段
        assertEquals("version: 0.7.3.4-mi, <ip>", Diagnostics.sanitize("version: 0.7.3.4-mi, 192.168.0.1", listOf("0.7.3.4-mi")))
        // 三段的版本号本来就不受影响
        assertEquals("0.7.3 <ip>", Diagnostics.sanitize("0.7.3 10.1.1.1", listOf("0.7.3")))
    }

    @Test
    fun relativeTime() {
        assertEquals("just now", Diagnostics.ago(10_000))
        assertEquals("59m ago", Diagnostics.ago(59 * 60_000L))
        assertEquals("47h ago", Diagnostics.ago(47 * 3_600_000L))
        assertEquals("3d ago", Diagnostics.ago(3 * 86_400_000L))
        assertEquals("just now", Diagnostics.ago(-5_000))
    }

    /** 按键被系统以缺注入权限拒绝(移植 Mika #1213):诊断信息里有一行写明;助手没连着时如实说问不到。 */
    @Test
    fun keyInjectionDenialShowsInPhoneControl() {
        val snap = snapshot()
        val denied = Diagnostics.render(snap.copy(phone = snap.phone.copy(keyInjection = KeyInjection.diagnostics(KeyInjection.DENIED))))
        assertTrue(denied, denied.contains("key injection: DENIED by Android (helper lacks INJECT_EVENTS"))
        val offline = Diagnostics.render(snap.copy(phone = snap.phone.copy(keyInjection = KeyInjection.diagnostics(null))))
        assertTrue(offline, offline.contains("key injection: unknown (helper not connected)"))
        assertTrue(KeyInjection.diagnostics(KeyInjection.NOT_GRANTED).contains("lacks INJECT_EVENTS"))
        assertEquals("ok", KeyInjection.diagnostics(KeyInjection.OK))
    }
}
