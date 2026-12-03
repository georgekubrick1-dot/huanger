package ai.xianhuang.agent.ui

import org.junit.Rule
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.core.shell.BuiltinShellFailure
import ai.xianhuang.agent.core.shell.BuiltinShellFix
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.core.shell.SetupStep
import ai.xianhuang.agent.core.shell.SetupSuspect
import ai.xianhuang.agent.settings.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSetupCopyTest {
    @get:Rule val texts = ChineseTexts()

    /** 给用户看的字里不出现这些技术说法(系统设置里本来就有的选项名除外,见下)。 */
    private val jargon = listOf("shell", "端口", "mDNS", "TLS", "Binder", "uid", "进程")

    private fun allText(): List<String> = buildList {
        add(PhoneSetupCopy.INTRO)
        SetupStep.entries.forEach { val c = PhoneSetupCopy.step(it); add(c.title); add(c.body); c.action?.let(::add); add(c.done); add(c.brief) }
        BuiltinShellFailure.entries.forEach { val f = PhoneSetupCopy.failure(it); add(f.title); add(f.body) }
        BuiltinShellFix.entries.forEach { add(PhoneSetupCopy.fixLabel(it)) }
        statuses.forEach { add(PhoneSetupCopy.statusLine(it)); add(PhoneSetupCopy.statusLine(it, usbDebugging = false)); add(PhoneSetupCopy.statusValue(it).first) }
        addAll(
            listOf(
                PhoneSetupCopy.SUCCESS_LINE, PhoneSetupCopy.UNPAIR_BODY, PhoneSetupCopy.SKIP_NOTE, PhoneSetupCopy.DEGRADED_LINE, PhoneSetupCopy.PORT_FOUND,
                PhoneSetupCopy.NEED_NOTIFICATIONS, PhoneSetupCopy.MANUAL_HINT, PhoneSetupCopy.NOTIFY_ENTER_TEXT,
                PhoneSetupCopy.NOTIFY_ENTER_TITLE, PhoneSetupCopy.NOTIFY_ACTION, PhoneSetupCopy.NOTIFY_INPUT_LABEL,
                PhoneSetupCopy.AUTO_READ_HINT, PhoneSetupCopy.RESTRICTED_GUIDE, PhoneSetupCopy.NOTIFY_WINDOW_FOUND,
                PhoneSetupCopy.NOTIFY_CODE_INVALID, PhoneSetupCopy.PAIRING_CHANNEL_OFF, PhoneSetupCopy.OPEN_PAIRING_CHANNEL,
                PhoneSetupCopy.PAIRING_LOWERED, PhoneSetupCopy.NOTIFY_DONE_TITLE, PhoneSetupCopy.NOTIFY_DONE_TEXT,
                PhoneSetupCopy.STEP_NOT_NEEDED, PhoneSetupCopy.APP_INFO, PhoneSetupCopy.BANNER_GATE_TITLE, PhoneSetupCopy.BANNER_GATE_RECHECK, PhoneSetupCopy.BANNER_GATE_WAIVE, PhoneSetupCopy.AUTO_READ_BANNER_FALLBACK, PhoneSetupCopy.TURNED_ON_NEXT,
                PhoneSetupCopy.REVISIT_BACK, PhoneSetupCopy.REVISIT_NOTE, PhoneSetupCopy.CONNECT_PORT_SUBMIT,
                PhoneSetupCopy.WIRELESS_NOT_DETECTED,
            ),
        )
        HelperRestart.entries.filter { it != HelperRestart.LocalTcp }.forEach { add(PhoneSetupCopy.successNote(it)); add(PhoneSetupCopy.usageNote(it)) }
        suspects.forEach { add(PhoneSetupCopy.suspect(it)); add(PhoneSetupCopy.goBackTo(it.step)) }
        addAll(PhoneSetupCopy.NOTIFY_GUIDE)
        BuiltinShellFailure.entries.forEach { add(PhoneSetupCopy.notifyRetry(it)) }
    }

    private val suspects = listOf(
        SetupSuspect(SetupStep.DeveloperOptions, unreadable = false),
        SetupSuspect(SetupStep.WirelessDebugging, unreadable = false),
        SetupSuspect(SetupStep.WirelessDebugging, unreadable = true),
    )

    private val statuses = listOf(
        BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff, BuiltinShellStatus.Connecting, BuiltinShellStatus.Running,
    ) + BuiltinShellFailure.entries.map { BuiltinShellStatus.Failed(it) }

    @Test fun honorWarnsBeforeLeavingUsbAndWirelessSteps() {
        for (step in listOf(SetupStep.UsbDebugging, SetupStep.WirelessDebugging)) {
            val body = PhoneSetupCopy.step(step, honor = true).body
            assertTrue(body, body.contains("荣耀"))
            assertTrue(body, body.contains("留在"))
            assertTrue(body, body.contains("上一级"))
            assertFalse(body, body.contains("不需要插数据线"))
            assertFalse(PhoneSetupCopy.step(step, honor = false).body.contains("荣耀"))
        }
        assertTrue(PhoneSetupCopy.step(SetupStep.WirelessDebugging, honor = true).body.contains("通知"))
    }

    @Test
    fun connectPortInputAcceptsOnlyValidPorts() {
        assertEquals(41235, ConnectPortInput.parse("41235"))
        assertEquals(41235, ConnectPortInput.parse(" 41 235 "))
        assertEquals(41235, ConnectPortInput.parse("４１２３５"))
        // 整段粘了「IP 地址和端口」也行
        assertEquals(41235, ConnectPortInput.parse("192.0.2.10:41235"))
        assertEquals(41235, ConnectPortInput.parse("192.0.2.10：41235"))
        assertEquals(1, ConnectPortInput.parse("1"))
        assertEquals(65535, ConnectPortInput.parse("65535"))
        for (bad in listOf("", " ", "0", "65536", "70000", "abc", "41a35", "-1", "192.0.2.10:")) assertNull(bad, ConnectPortInput.parse(bad))
    }

    /** 0.6.14 RC0 Reno10:端口框能打进 ab12x,提示还说「冒号后面的数字不对」。框里只留数字,提示直接说端口范围。 */
    @Test
    fun portFieldKeepsOnlyDigitsAndSaysTheRange() {
        assertEquals("12", ConnectPortInput.digits("ab12x"))
        assertEquals("", ConnectPortInput.digits("abc"))
        assertEquals("5555", ConnectPortInput.digits("5555"))
        assertEquals("41235", ConnectPortInput.digits("４１２３５"))
        assertEquals("41235", ConnectPortInput.digits(" 41 235 "))
        assertEquals("41235", ConnectPortInput.digits("192.0.2.10:41235"))
        assertEquals("1", ConnectPortInput.digits("-1"))
        // 最多 5 位:99999 能打出来(点连接时提示范围),再多打不进去
        assertEquals("99999", ConnectPortInput.digits("999999"))
        // 过滤后的字点连接时照样核对范围
        assertNull(ConnectPortInput.parse(ConnectPortInput.digits("99999")))
        assertNull(ConnectPortInput.parse(ConnectPortInput.digits("65536")))
        assertNull(ConnectPortInput.parse(ConnectPortInput.digits("0")))
        assertEquals(12, ConnectPortInput.parse(ConnectPortInput.digits("ab12x")))
        val hint = PhoneSetupCopy.PORT_OUT_OF_RANGE
        assertTrue(hint, hint.contains("1–65535"))
        assertFalse(hint, hint.contains("冒号"))
    }

    /** 端口范围提示 10 种界面语言都有,都写出 1 和 65535,不提冒号。 */
    @Test
    fun portRangeHintInEveryLanguage() {
        val res = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "src/main/res").isDirectory }.resolve("src/main/res")
        val dirs = res.listFiles()!!.filter { java.io.File(it, "strings_phone.xml").isFile }.map { it.name }.sorted()
        assertEquals(10, dirs.size)
        for (d in dirs) {
            val xml = java.io.File(res, "$d/strings_phone.xml").readText()
            val m = Regex("<string name=\"phone_port_out_of_range\">([^<]*)</string>").find(xml)
            assertTrue("$d 缺 phone_port_out_of_range", m != null)
            val t = m!!.groupValues[1]
            assertTrue("$d: $t", t.contains("1") && t.contains("65535"))
            assertFalse("$d: $t", t.contains("冒号") || t.contains("冒號") || t.contains("colon", ignoreCase = true))
        }
    }

    @Test
    fun reconnectOnlyWhenRetryingIsTheFix() {
        val reconnectable = statuses.filter { PhoneSetupCopy.canReconnect(it) }
        assertEquals(
            // 非本机地址修正后也可重试。
            listOf(BuiltinShellFailure.ConnectFailed, BuiltinShellFailure.NotLocal, BuiltinShellFailure.HelperStartFailed, BuiltinShellFailure.Unknown),
            reconnectable.map { (it as BuiltinShellStatus.Failed).reason },
        )
        reconnectable.forEach { s ->
            assertEquals(Fix.RetryPhoneHelper, StatusCopy.directFix(Problem.PhoneHelper(s)))
        }
        // 没配对要走引导;无线调试关着要先去打开;没 Wi-Fi 会自己恢复;配对失效要重新配对
        listOf(
            BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff, BuiltinShellStatus.Connecting,
            BuiltinShellStatus.Running, BuiltinShellStatus.Failed(BuiltinShellFailure.NoWifi),
            BuiltinShellStatus.Failed(BuiltinShellFailure.AuthorizationRevoked),
        ).forEach { assertFalse(PhoneSetupCopy.canReconnect(it)) }
    }

    @Test
    fun bannerAndFixForPhoneHelperProblem() {
        statuses.filter { it != BuiltinShellStatus.Running }.forEach { s ->
            val p = Problem.PhoneHelper(s)
            val fix = when {
                PhoneSetupCopy.canReconnect(s) -> Fix.RetryPhoneHelper
                // 这个 Wi-Fi 还没允许无线调试:直接去亲手打开一次
                s == BuiltinShellStatus.Failed(BuiltinShellFailure.WifiNotAllowed) -> Fix.OpenWirelessDebugging
                else -> Fix.OpenPhoneSetup
            }
            assertEquals(fix, StatusCopy.directFix(p))
            assertEquals(Fix.OpenPhoneSetup, StatusCopy.explain(p, "14").fix)
        }
    }

    @Test
    fun copyIsPlainChinese() {
        // 连不上时要用户照着「无线调试」页面填端口:只有这一句直说「端口」
        val portAllowed = PhoneSetupCopy.failure(BuiltinShellFailure.ConnectFailed).body
        allText().forEach { t ->
            assertTrue("empty copy", t.isNotBlank())
            jargon.forEach { j -> if (!(j == "端口" && t == portAllowed)) assertFalse("「$j」 in: $t", t.contains(j, ignoreCase = true)) }
            // 只有系统里那个选项名本身带 adb
            if (t.contains("adb")) assertTrue(t, t.contains("「停用 adb 授权超时功能」"))
        }
    }

    @Test
    fun localTcpCopyExplainsLimitsAndExternalActivation() {
        listOf(PhoneSetupCopy.successNote(HelperRestart.LocalTcp), PhoneSetupCopy.usageNote(HelperRestart.LocalTcp)).forEach { text ->
            assertTrue(text, text.contains("本机 TCP 端口"))
            assertTrue(text, text.contains("外部重新激活"))
            assertTrue(text, text.contains("安卓 11"))
            assertTrue(text, text.contains("不能安全地自动操作副屏"))
            assertFalse(text, text.contains("无线配对码"))
        }
    }

    @Test
    fun failuresAreDistinctAndActionable() {
        val titles = BuiltinShellFailure.entries.map { PhoneSetupCopy.failure(it).title }
        assertEquals(titles.size, titles.toSet().size)
        assertEquals("重新配对", PhoneSetupCopy.fixLabel(BuiltinShellStatus.Failed(BuiltinShellFailure.WrongCode).fix))
        assertEquals("重试", PhoneSetupCopy.fixLabel(BuiltinShellStatus.Failed(BuiltinShellFailure.HelperStartFailed).fix))
    }

    /** USB 命令起的助手停了:设置页、横幅都直说停了、再运行命令;不往无线调试引(有的手机根本没有)。 */
    @Test
    fun usbHelperStoppedSaysHowToStartItAgain() {
        val stopped = BuiltinShellStatus.Failed(BuiltinShellFailure.UsbHelperStopped)
        assertEquals("手机助手已停止", PhoneSetupCopy.failure(BuiltinShellFailure.UsbHelperStopped).title)
        val line = PhoneSetupCopy.statusLine(stopped)
        assertTrue(line, line.contains("USB 启动命令") && line.contains("再运行一次"))
        assertFalse(line, line.contains("无线调试"))
        assertEquals(BuiltinShellFix.RunUsbCommand, stopped.fix)
        assertEquals("复制", PhoneSetupCopy.fixLabel(stopped.fix))
        // 本来就是用命令起的:卡片说「再运行一次」,不说「打不开无线调试」
        val (againTitle, againBody) = PhoneSetupCopy.usbCard(HelperRestart.UsbCommand)
        assertEquals("再运行一次启动命令", againTitle)
        assertTrue(againBody.contains("重启后"))
        assertEquals(PhoneSetupCopy.USB_TITLE to PhoneSetupCopy.USB_BODY, PhoneSetupCopy.usbCard(HelperRestart.None))
        val banner = StatusCopy.banner(Problem.PhoneHelper(stopped))
        assertEquals("手机助手已停止", banner.title)
        assertEquals(line, banner.detail)
        assertEquals("这台手机打不开无线调试？改用电脑启动", PhoneSetupCopy.USB_TITLE)
        assertEquals("自定义端口", PhoneSetupCopy.USB_ASK)
        assertTrue(PhoneSetupCopy.USB_BODY.contains("数据线"))
        assertTrue(PhoneSetupCopy.USB_BODY.contains("重启后"))
    }

    /** USB 启动不承诺拔线后一定能用:成功页、设置页和重跑卡片都给出通用恢复办法。 */
    @Test
    fun usbCopyDoesNotPromiseUnplugSurvival() {
        listOf(
            PhoneSetupCopy.successNote(HelperRestart.UsbCommand),
            PhoneSetupCopy.usageNote(HelperRestart.UsbCommand),
            PhoneSetupCopy.usbCard(HelperRestart.UsbCommand).second,
        ).forEach { text ->
            assertTrue(text, text.contains("多数手机"))
            assertTrue(text, text.contains("拔掉数据线"))
            assertTrue(text, text.contains("再运行一次"))
            assertFalse(text, text.contains("拔掉数据线也会继续运行"))
        }
        // 无线调试路径的提示不受 USB 恢复说明影响
        assertFalse(PhoneSetupCopy.successNote(HelperRestart.Wireless).contains("拔掉数据线"))
        assertFalse(PhoneSetupCopy.usageNote(HelperRestart.Wireless).contains("拔掉数据线"))
    }

    /** 0.6.14 荣耀 Play7T S9:点了「我已经打开了」读到关着时照实说;没有无线调试的手机说清楚并给替代办法、能跳过。 */
    @Test
    fun wirelessCheckCopySaysWhatWasReadAndOffersAWayOut() {
        assertTrue(PhoneSetupCopy.WIRELESS_NOT_DETECTED.startsWith("还没检测到无线调试已打开"))
        val none = PhoneSetupCopy.WIRELESS_UNAVAILABLE
        assertTrue(none, none.contains("没有「无线调试」"))
        // 替代办法和界面上的按钮对得上,也能先跳过
        assertTrue(none, none.contains("「连接已激活的本机 ADB 端口」"))
        assertTrue(none, none.contains("跳过"))
        // 不说成已经打开
        assertFalse(none, none.contains(PhoneSetupCopy.step(SetupStep.WirelessDebugging).done))
    }

    /**
     * 0.6.17:无线调试一步说清「只要配置时连一次 Wi-Fi」,同时如实写出前提与例外(代码依据见 BuiltinShellEngine / WirelessDebuggingAutoOn):
     * 助手起来后不再需要无线调试,但 USB 调试关着时断 Wi-Fi 会停;重启、更新、助手掉了要再连一下 Wi-Fi 才能起来。
     */
    @Test
    fun wirelessStepSaysWifiOnlyForSetupWithHonestCaveats() {
        for (honor in listOf(false, true)) {
            val body = PhoneSetupCopy.step(SetupStep.WirelessDebugging, honor = honor).body
            assertTrue(body, body.contains("只要配置时连一次 Wi-Fi"))
            assertTrue(body, body.contains("不用连着 Wi-Fi 也能用"))
            assertTrue(body, body.contains("USB 调试") && body.contains("一直开着"))
        }
        assertEquals("只要配置时连一次 Wi-Fi,之后不用连着也能用", PhoneSetupCopy.step(SetupStep.WirelessDebugging).brief)
        val noWifi = PhoneSetupCopy.failure(BuiltinShellFailure.NoWifi).body
        assertTrue(noWifi, noWifi.contains("重启") && noWifi.contains("更新") && noWifi.contains("掉线"))
        assertTrue(noWifi, noWifi.contains("可以再关掉 Wi-Fi"))
        assertTrue(PhoneSetupCopy.statusLine(BuiltinShellStatus.Running, usbDebugging = false).contains("Wi-Fi 断开后会停止"))
    }

    @Test
    fun wirelessStepCaveatInEveryLanguage() {
        val res = generateSequence(java.io.File("").absoluteFile) { it.parentFile }.first { java.io.File(it, "src/main/res").isDirectory }.resolve("src/main/res")
        val dirs = res.listFiles()!!.filter { java.io.File(it, "strings_phone.xml").isFile }.map { it.name }.sorted()
        assertEquals(10, dirs.size)
        for (d in dirs) {
            val xml = java.io.File(res, "$d/strings_phone.xml").readText()
            for (name in listOf("phone_step_wireless_body", "phone_step_wireless_body_honor")) {
                val t = Regex("<string name=\"$name\">([^<]*)</string>").find(xml)?.groupValues?.get(1)
                assertTrue("$d 缺 $name", t != null)
                // 每种语言都提到 USB 调试这个前提(各语言里都带 USB 字样)
                assertTrue("$d/$name: $t", t!!.contains("USB"))
            }
        }
    }
}
