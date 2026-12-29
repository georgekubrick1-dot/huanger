package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.trigger.ScheduleAdmin
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

/** 先问用户(ADR 0030):系统权限框的允许、系统开关、删提醒的判定表,和执行层的三个选项。 */
class AskFirstTest {
    private fun el(name: String, id: String? = null, role: String = "button", states: Set<String> = emptySet(), b: List<Int> = listOf(100, 800, 900, 880)) =
        UiElement("@e${name.hashCode() and 0xffff}", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, id, true, false, false, states = states)

    private fun dialog(pkg: String?, vararg buttons: UiElement, prompt: String = "要允许“百度地图”获取此设备的位置信息吗？", system: Boolean = false) =
        ScreenSnapshot("s1", pkg, listOf(el(prompt, role = "text", b = listOf(50, 300, 950, 400))) + buttons, 1080, 2400,
            windows = if (system) listOf(UiWindowTree(1, "system", 5, null, pkg, true, true, emptyList())) else emptyList())

    // ---------- 判定表:各家授权框 × 允许类 / 拒绝类 ----------

    /** (厂商, 包, 按钮文字, resource-id, 该不该拦)。 */
    private val table = listOf(
        Row("原生", "com.android.permissioncontroller", "使用应用时允许", "com.android.permissioncontroller:id/permission_allow_foreground_only_button", true),
        Row("原生", "com.android.permissioncontroller", "仅限这一次", "com.android.permissioncontroller:id/permission_allow_one_time_button", true),
        Row("原生", "com.android.permissioncontroller", "不允许", "com.android.permissioncontroller:id/permission_deny_button", false),
        Row("谷歌", "com.google.android.permissioncontroller", "While using the app", "com.google.android.permissioncontroller:id/permission_allow_foreground_only_button", true),
        Row("谷歌", "com.google.android.permissioncontroller", "Don't allow", "com.google.android.permissioncontroller:id/permission_deny_button", false),
        Row("MIUI/HyperOS", "com.lbe.security.miui", "仅在使用中允许", "com.lbe.security.miui:id/permission_allow_foreground_only_button", true),
        Row("MIUI/HyperOS", "com.lbe.security.miui", "始终允许", null, true),
        Row("MIUI/HyperOS", "com.lbe.security.miui", "拒绝", null, false),
        Row("ColorOS", "com.oplus.securitypermission", "使用时允许", null, true),
        Row("ColorOS", "com.coloros.securitypermission", "仅本次允许", null, true),
        Row("ColorOS", "com.oplus.securitypermission", "禁止", null, false),
        Row("OriginOS", "com.vivo.permissionmanager", "仅使用期间允许", null, true),
        Row("OriginOS", "com.vivo.permissionmanager", "本次允许", "com.vivo.permissionmanager:id/vivo_permission_allow", true),
        Row("OriginOS", "com.vivo.permissionmanager", "不允许", null, false),
        Row("MagicOS", "com.hihonor.permissioncontroller", "仅使用期间允许", null, true),
        Row("MagicOS", "com.hihonor.permissioncontroller", "允许", null, true),
        Row("MagicOS", "com.hihonor.permissioncontroller", "禁止", null, false),
        Row("EMUI", "com.huawei.permissioncontroller", "始终允许", null, true),
        Row("Flyme", "com.flyme.permissioncontroller", "允许", null, true),
        Row("Flyme", "com.flyme.permissioncontroller", "拒绝且不再询问", null, false),
        Row("三星", "com.samsung.android.permissioncontroller", "Allow only while using the app", null, true),
        // 0.6.17.1 7101 AOSP(没有 resource-id 的按钮):表里没有的改词靠授权框上的兜底认
        Row("原生", "com.android.permissioncontroller", "仅在使用中允许", null, true),
        Row("原生", "com.android.permissioncontroller", "本次使用允许", null, true),
        Row("原生", "com.android.permissioncontroller", "使用期间都允许", null, true),
        Row("原生", "com.android.permissioncontroller", "拒绝", null, false),
        Row("原生", "com.android.permissioncontroller", "不允许且不再询问", null, false),
    )
    private data class Row(val os: String, val pkg: String, val text: String, val id: String?, val gated: Boolean)

    @Test fun permissionTableAcrossVendors() {
        for (r in table) {
            val b = el(r.text, r.id)
            val hit = AskFirst.permission(dialog(r.pkg, b), b)
            assertEquals("${r.os} ${r.text}", r.gated, hit != null)
            if (hit != null) {
                assertEquals(AskFirst.Kind.Permission, hit.kind)
                assertEquals("permission:location", hit.category)
                assertEquals("百度地图", hit.app)
            }
        }
    }

    /** 0.7.1.2 应用权限:按按钮认系统层档位;拒绝类先认,只写「允许」按始终允许记。 */
    @Test fun scopeOfReadsTheSystemTier() {
        assertEquals(AskFirst.GrantScope.WhileUsing, AskFirst.scopeOf("使用时允许", "com.android.permissioncontroller:id/permission_allow_foreground_only_button"))
        assertEquals(AskFirst.GrantScope.WhileUsing, AskFirst.scopeOf("仅在使用该应用期间允许", null))
        assertEquals(AskFirst.GrantScope.Once, AskFirst.scopeOf("仅限这一次", "com.android.permissioncontroller:id/permission_allow_one_time_button"))
        assertEquals(AskFirst.GrantScope.Once, AskFirst.scopeOf("本次运行允许", null))
        assertEquals(AskFirst.GrantScope.Always, AskFirst.scopeOf("始终允许", null))
        assertEquals(AskFirst.GrantScope.Always, AskFirst.scopeOf("允许", "com.android.permissioncontroller:id/permission_allow_button"))
        assertEquals(AskFirst.GrantScope.Deny, AskFirst.scopeOf("不允许", "com.android.permissioncontroller:id/permission_deny_button"))
        assertEquals(null, AskFirst.scopeOf(null, null))
    }

    @Test fun permissionKindGivesTheCategory() {
        val b = el("允许")
        val cam = AskFirst.permission(dialog("com.android.permissioncontroller", b, prompt = "要允许“微信”拍摄照片和录制视频吗？"), b)
        assertEquals("permission:camera", cam?.category)
        val other = AskFirst.permission(dialog("com.android.permissioncontroller", b, prompt = "要允许“X”做某件事吗？"), b)
        assertEquals("permission:any", other?.category)
    }

    /** 厂商安全中心的包不在表里:系统窗口 + 问句 + 允许类按钮才算;普通 App 里的「允许」不算。 */
    @Test fun unknownSecurityCenterIsRecognisedByWindowAndPrompt() {
        val b = el("始终允许")
        assertNotNull(AskFirst.permission(dialog("com.example.securitycenter", b, system = true), b))
        assertNull(AskFirst.permission(dialog("com.example.securitycenter", b, system = false), b))
        val inApp = el("允许")
        assertNull(AskFirst.permission(dialog("com.tencent.mm", inApp, prompt = "允许好友查看朋友圈"), inApp))
    }

    @Test fun permissionIdInsideAnyPackageMarksADialog() {
        val b = el("OK", "com.example.perm:id/permission_allow_button")
        assertNotNull(AskFirst.permission(dialog("com.example.perm", b), b))
    }

    // ---------- 系统开关 ----------

    private fun settings(pkg: String, label: String, on: Boolean) = ScreenSnapshot("s2", pkg, listOf(
        el(label, role = "text", b = listOf(40, 500, 700, 560)),
        el("", role = "android.widget.Switch", states = if (on) setOf(UiStates.CHECKED) else emptySet(), b = listOf(800, 500, 960, 560)),
    ), 1080, 2400)

    @Test fun toggleTable() {
        val rows = listOf(
            Triple("com.android.settings", "使用位置信息", "toggle:location"),
            Triple("com.android.settings", "蓝牙", "toggle:bluetooth"),
            Triple("com.android.settings", "WLAN", "toggle:wifi"),
            Triple("com.android.settings", "NFC", "toggle:nfc"),
            Triple("com.android.settings", "飞行模式", "toggle:airplane"),
            Triple("com.android.settings", "允许通知", "toggle:notifications"),
            Triple("com.android.settings", "无障碍", "toggle:accessibility"),
            Triple("com.miui.securitycenter", "显示悬浮窗", "toggle:overlay"),
            Triple("com.coloros.safecenter", "自启动", "toggle:battery"),
        )
        for ((pkg, label, cat) in rows) {
            val s = settings(pkg, label, false)
            val hit = AskFirst.toggle(s, s.elements[1])
            assertEquals(label, cat, hit?.category)
        }
        // 普通 App 里的开关不算
        val app = settings("com.tencent.mm", "蓝牙", false)
        assertNull(AskFirst.toggle(app, app.elements[1]))
    }

    @Test fun quickSettingsTiles() {
        val tile = el("蓝牙", role = "android.widget.Switch")
        val qs = ScreenSnapshot("q", "com.android.systemui", listOf(tile), 1080, 2400)
        assertEquals("toggle:bluetooth", AskFirst.toggle(qs, tile)?.category)
        val loc = el("位置信息")
        assertEquals("toggle:location", AskFirst.toggle(ScreenSnapshot("q", "com.miui.systemui", listOf(loc), 1080, 2400), loc)?.category)
        val clock = el("12:30")
        assertNull(AskFirst.toggle(ScreenSnapshot("q", "com.android.systemui", listOf(clock), 1080, 2400), clock))
    }

    // ---------- shell ----------

    /** 用命令卸载 App(编辑桌面,ADR 0081):没有系统确认框,每一次都先问;读、列包、安装不归这一类。 */
    @Test fun shellUninstallAsksFirstWithThePackage() {
        val rows = listOf(
            "pm uninstall com.example.app" to "com.example.app",
            "pm uninstall -k --user 0 com.example.app" to "com.example.app",
            "cmd package uninstall com.example.app" to "com.example.app",
            "cmd  package   uninstall --user 0 com.example.app" to "com.example.app",
            "pm uninstall-system-updates com.android.chrome" to "com.android.chrome",
            "echo hi; pm uninstall com.example.app && echo done" to "com.example.app",
        )
        for ((cmd, pkg) in rows) {
            val hit = AskFirst.shell(cmd)
            assertEquals(cmd, AskFirst.Kind.UninstallApp, hit?.kind)
            assertEquals(cmd, AskFirst.UNINSTALL_APP + pkg, hit?.category)
            assertEquals(cmd, pkg, hit?.app)
        }
        // 读不出包名也照样问
        assertEquals(AskFirst.Kind.UninstallApp, AskFirst.shell("pm uninstall \"\$PKG\"")?.kind)
        for (other in listOf("pm list packages", "pm path com.example.app", "dumpsys package com.example.app", "pm install /sdcard/a.apk",
            "echo uninstall", "cmd package list packages -3")) assertNull(other, AskFirst.shell(other))
        // 不能靠解除限制放开,也没有「以后都允许」
        assertFalse(SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true).covers(AskFirst.Kind.UninstallApp))
    }

    @Test fun clearingAndDisablingAppsByCommandAsksToo() {
        val rows = listOf(
            "pm clear com.example.app" to AskFirst.CLEAR_APP,
            "pm clear --user 0 com.example.app" to AskFirst.CLEAR_APP,
            "cmd package clear com.example.app" to AskFirst.CLEAR_APP,
            "pm disable com.example.app" to AskFirst.DISABLE_APP,
            "pm disable-user --user 0 com.example.app" to AskFirst.DISABLE_APP,
            "pm disable com.example.app/.MainActivity" to AskFirst.DISABLE_APP,
            "pm hide com.example.app" to AskFirst.DISABLE_APP,
            "pm suspend com.example.app" to AskFirst.DISABLE_APP,
            // 前面夹着记过「以后都允许」的开关,照样按动 App 的问
            "settings put global wifi_on 1; pm clear com.example.app" to AskFirst.CLEAR_APP,
        )
        for ((cmd, prefix) in rows) {
            val hit = AskFirst.shell(cmd)
            assertEquals(cmd, AskFirst.Kind.UninstallApp, hit?.kind)
            assertEquals(cmd, prefix + "com.example.app", hit?.category)
            assertEquals(cmd, "com.example.app", hit?.app)
        }
        // 一条命令动几个 App:卡上都列出来
        assertEquals("pm clear com.a.b; pm uninstall com.c.d", AskFirst.shell("pm clear com.a.b && pm uninstall com.c.d")!!.items.single())
        for (other in listOf("pm enable com.example.app", "pm unhide com.example.app", "pm unsuspend com.example.app",
            "pm list packages -d", "logcat -c", "clear", "pm trim-caches 1G")) assertNull(other, AskFirst.shell(other))
        // 强停只收起正在用的 App,数据都在、重开就好,界面上点「强行停止」也不问;停别的 App 由命令工具自己拒绝(PhoneCommand.boundary)
        assertNull(AskFirst.shell("am force-stop com.example.app"))
    }

    @Test fun shellCommandsThatChangeSettingsOrGrant() {
        val rows = listOf(
            "settings put secure location_mode 3" to "toggle:location",
            "settings put global bluetooth_on 1" to "toggle:bluetooth",
            "svc wifi enable" to "toggle:wifi",
            "svc data disable" to "toggle:mobile_data",
            "cmd location set-location-enabled true" to "toggle:location",
            "cmd connectivity airplane-mode enable" to "toggle:airplane",
            "cmd role add-role-holder android.app.role.SMS com.x" to "toggle:default_app",
            "pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION" to "permission:location",
            "appops set com.x CAMERA allow" to "permission:camera",
            "settings put secure enabled_accessibility_services a/b" to "toggle:accessibility",
        )
        for ((cmd, cat) in rows) assertEquals(cmd, cat, AskFirst.shell(cmd)?.category)
        for (read in listOf("settings get secure location_mode", "dumpsys package com.x", "pm list packages", "appops get com.x CAMERA",
            // 不带 enable/disable 的只报现在开没开(0.7.3.16:查一眼网络状态弹出「要拨飞行模式吗」)
            "cmd connectivity airplane-mode", "settings get global http_proxy; cmd connectivity airplane-mode; ip route", "cmd nfc status")) {
            assertNull(read, AskFirst.shell(read))
        }
    }

    // ---------- 删提醒 ----------

    @Test fun sandboxScriptsReachingAdbAreCaughtToo() {
        // 沙箱 run_command 里连本机 ADB 绕路改开关、授权限:同一张表认
        assertEquals("toggle:location", AskFirst.shell("adb -s 127.0.0.1:5555 shell settings put secure location_mode 3")?.category)
        assertEquals("permission:location", AskFirst.shell("adb shell pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION")?.category)
        assertEquals("toggle:bluetooth", AskFirst.shell("adb shell svc bluetooth enable")?.category)
        assertEquals(null, AskFirst.shell("adb shell settings get secure location_mode"))
    }

    @Test fun deletionOps() {
        fun a(op: String) = buildJsonObject { put("op", op) }
        assertNotNull(AskFirst.deletion(Verb.ScheduleTask, a("delete")))
        assertNotNull(AskFirst.deletion(Verb.PlanAdd, a("delete")))
        assertNotNull(AskFirst.deletion(Verb.DeliveryFollowup, a("cancel")))
        assertNotNull(AskFirst.deletion(Verb.DeliveryFollowup, a("off")))
        assertNull(AskFirst.deletion(Verb.ScheduleTask, a("list")))
        assertNull(AskFirst.deletion(Verb.ScheduleTask, a("pause")))
        assertNull(AskFirst.deletion(Verb.PlanAdd, a("add")))
    }

    // 0.7.2.12 c-money(拍板第 5 项):自己打的字不由词表下结论,交模型判断(见 CardReplyJudgeTest);只认按钮原字
    @Test fun typedWordsAreNotJudgedByAWordList() {
        fun c(a: String?) = AskFirst.choice(a, "允许这一次", "以后都允许晃儿删提醒", "不允许")
        assertEquals(AskFirstChoice.Once, c(" 允许这一次 "))
        assertEquals(AskFirstChoice.Always, c("以后都允许晃儿删提醒"))
        assertEquals(AskFirstChoice.Deny, c("不允许"))
        for (typed in listOf("不用问了，直接付", "别磨蹭，允许", "不要紧，继续", "不是这个号码，但可以发", "先别付", "不要", null, "", "好"))
            assertEquals(typed, null, c(typed))
    }

    // ---------- 执行层 ----------

    private class Grants(var smart: Boolean = false) : AskFirstGrants {
        val set = mutableSetOf<String>()
        override fun granted(category: String) = category in set
        override fun grant(category: String) { set += category }
        override fun smartGrant() = smart
        override fun setSmartGrant(on: Boolean) { smart = on }
        val system = mutableListOf<String>()
        override fun recordSystemGrant(app: String?, permission: String, scope: AskFirst.GrantScope, byHuanger: String) {
            system += "$app|$permission|$scope|$byHuanger"
        }
    }

    private class Asker(var answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    /** [landsOn]:点下去后屏幕换成它(授权框关了);null 时屏幕不动。 */
    private inner class Phone(val screen: ScreenSnapshot, val landsOn: ScreenSnapshot? = null) {
        var taps = 0
        var shown = screen
        private val fake = FakeScreen()
        val port = object : ScreenPort by fake {
            override suspend fun snapshot() = shown
            override suspend fun peek() = shown
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps++; landsOn?.let { shown = it }; return ActionResult.Ok() }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps++; landsOn?.let { shown = it }; return ActionResult.Ok() }
        }
    }

    private val allow = el("使用时允许", "com.android.permissioncontroller:id/permission_allow_foreground_only_button")
    private val deny = el("不允许", "com.android.permissioncontroller:id/permission_deny_button", b = listOf(100, 900, 900, 980))
    private val prompt = dialog("com.android.permissioncontroller", allow, deny)

    private fun executor(phone: Phone, asker: AskFirstConfirm?, grants: AskFirstGrants, provenance: RunProvenance = RunProvenance(),
                         admin: ScheduleAdmin? = null) =
        ActionExecutor(toolDispatcher(phone.port, conversationId = "c", scheduleAdmin = admin), OperationGuards(), null, gate = {},
            recorder = ActionRecorder(RunSink.NONE), autonomous = true, provenance = provenance, askFirstConfirm = asker, askFirstGrants = grants)

    private suspend fun ActionExecutor.tap(e: UiElement, id: String = "t") = run(Part.ToolCall(id, "phone_tap", """{"x":${e.centerX},"y":${e.centerY}}"""), Origin.Model(1))
    private fun error(o: ActionOutcome) = ((o as? ActionOutcome.Refused)?.content?.get("error") as? JsonPrimitive)?.content

    @Test fun onceAllowsOnlyThisTap() = runTest {
        // 每一下都真点到了框上(框关掉);App 又弹一次同一类授权框时要再问(落不到框上的见 AskFirstPermissionLandingTest)
        val closed = ScreenSnapshot("s2", "com.baidu.BaiduMap", listOf(el("搜索", null, b = listOf(0, 40, 999, 160))), 1080, 2400)
        val phone = Phone(prompt, landsOn = closed); val asker = Asker(AskFirstChoice.Once); val grants = Grants()
        val ex = executor(phone, asker, grants)
        assertTrue(ex.tap(allow) is ActionOutcome.Ran)
        phone.shown = prompt
        assertTrue(ex.tap(allow, "t2") is ActionOutcome.Ran)
        assertEquals(2, asker.asked.size)
        assertTrue(grants.set.isEmpty())
        assertEquals(2, phone.taps)
    }

    /**
     * 0.7.2.2:授权框卡上的第二项是「允许晃儿智能授权」:选了把总开关打开,这一下(地图 App 要位置)按智能授权放行,
     * 以后不再问;不记成按类别的「以后都允许」。换一种场景不需要的权限(微信要相机)照旧问,且卡上只剩两项。
     */
    @Test fun alwaysTurnsSmartGrantBackOn() = runTest {
        val phone = Phone(prompt); val asker = Asker(AskFirstChoice.Always); val grants = Grants(smart = false)
        val ex = executor(phone, asker, grants)
        assertTrue(ex.tap(allow) is ActionOutcome.Ran)
        assertTrue(grants.smart)
        assertTrue(grants.set.isEmpty())
        // 新任务(新的执行器)同一类不再问
        val again = executor(phone, asker, grants)
        assertTrue(again.tap(allow) is ActionOutcome.Ran)
        assertEquals(1, asker.asked.size)
        // 两次都记进「应用权限」:百度地图 · 位置 · 使用期间允许,晃儿凭智能授权
        assertEquals(listOf("百度地图|location|WhileUsing|smart", "百度地图|location|WhileUsing|smart"), grants.system)
        // 场景不需要的权限要另问
        val camera = dialog("com.android.permissioncontroller", allow, prompt = "要允许“微信”拍摄照片和录制视频吗？")
        val cameraAsker = Asker(AskFirstChoice.Once)
        executor(Phone(camera), cameraAsker, grants).tap(allow)
        assertEquals("permission:camera", cameraAsker.asked.single().category)
    }

    /** 关着时选「允许晃儿智能授权」、可这一下不归它管(微信要相机):总开关打开,这一下再问一次(允许这一次 / 不允许)。 */
    @Test fun smartChoiceOutsideScopeAsksOnceMore() = runTest {
        val camera = dialog("com.android.permissioncontroller", allow, prompt = "要允许“微信”拍摄照片和录制视频吗？")
        val answers = ArrayDeque(listOf(AskFirstChoice.Always, AskFirstChoice.Deny))
        val asked = mutableListOf<AskFirst.Hit>()
        val asker = AskFirstConfirm { h -> asked += h; answers.removeFirst() }
        val phone = Phone(camera); val grants = Grants(smart = false)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(executor(phone, asker, grants).tap(allow)))
        assertTrue(grants.smart)
        assertEquals(2, asked.size)
        assertEquals(0, phone.taps)
    }

    /** 智能授权开着:地图要位置不问直接点(记 smart);相机、明写「始终允许」、无人值守照旧。 */
    @Test fun smartGrantAllowsOnlyTheSceneMinimum() = runTest {
        val grants = Grants(smart = true)
        val asker = Asker(AskFirstChoice.Deny)
        assertTrue(executor(Phone(prompt), asker, grants).tap(allow) is ActionOutcome.Ran)
        assertTrue(asker.asked.isEmpty())
        assertEquals(listOf("百度地图|location|WhileUsing|smart"), grants.system)
        // 场景不需要:先问
        val camera = dialog("com.android.permissioncontroller", allow, prompt = "要允许“百度地图”拍摄照片和录制视频吗？")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(executor(Phone(camera), asker, grants).tap(allow)))
        // 明写「始终允许」:不是最小档,先问
        val always = el("始终允许", "com.android.permissioncontroller:id/permission_allow_always_button")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(executor(Phone(dialog("com.android.permissioncontroller", always)), asker, grants).tap(always)))
        // 认不出是哪个 App:先问
        val anon = dialog("com.android.permissioncontroller", allow, prompt = "要允许此应用获取此设备的位置信息吗？")
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(executor(Phone(anon), asker, grants).tap(allow)))
        // 无人值守:不做
        val unattended = executor(Phone(prompt), Asker(AskFirstChoice.Once), grants, RunProvenance(attendance = Attendance.Unattended))
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(unattended.tap(allow)))
        // shell 授权不归它管
        val shell = executor(Phone(prompt), Asker(null), grants).run(Part.ToolCall("s", "phone_system_command",
            """{"command":"pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION"}"""), Origin.Model(1))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(shell))
    }

    /** 旧版存下的「以后都允许晃儿替我点位置权限」:智能授权开着照旧算数(兼容),关掉就一起停、先问。 */
    @Test fun oldAlwaysGrantFollowsSmartSwitch() = runTest {
        val camera = dialog("com.android.permissioncontroller", allow, prompt = "要允许“微信”拍摄照片和录制视频吗？")
        val grants = Grants(smart = true).apply { set += "permission:camera" }
        val asker = Asker(null)
        assertTrue(executor(Phone(camera), asker, grants).tap(allow) is ActionOutcome.Ran)
        assertTrue(asker.asked.isEmpty())
        grants.smart = false
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(executor(Phone(camera), asker, grants).tap(allow)))
        assertEquals(1, asker.asked.size)
    }

    @Test fun denyStopsTheWholeCategoryInThisTask() = runTest {
        val phone = Phone(prompt); val asker = Asker(AskFirstChoice.Deny)
        val ex = executor(phone, asker, Grants())
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(ex.tap(allow)))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(ex.tap(allow, "t2")))
        assertEquals(1, asker.asked.size)
        assertEquals(0, phone.taps)
        // 拒绝类按钮照常点
        assertTrue(ex.tap(deny, "t3") is ActionOutcome.Ran)
        // 也不能改走 shell 授同一种权限
        val shell = ex.run(Part.ToolCall("s", "phone_system_command", """{"command":"pm grant com.baidu.BaiduMap android.permission.ACCESS_FINE_LOCATION"}"""), Origin.Model(2))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(shell))
    }

    @Test fun noAnswerOrNoCardRefusesAndAsksTheModelToAsk() = runTest {
        val phone = Phone(prompt)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(executor(phone, Asker(null), Grants()).tap(allow)))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(executor(phone, null, Grants()).tap(allow)))
        assertEquals(0, phone.taps)
    }

    @Test fun unattendedRunsNeverDoIt() = runTest {
        val phone = Phone(prompt); val asker = Asker(AskFirstChoice.Once)
        val ex = executor(phone, asker, Grants(), RunProvenance(attendance = Attendance.Unattended))
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, error(ex.tap(allow)))
        assertTrue(asker.asked.isEmpty())
    }

    @Test fun deletingAReminderNamesItAndWaitsForTheUser() = runTest {
        val plan = TriggerDefinition("56305b83", "other", "提醒喝水", 1794639648000, reminderText = "喝水")
        var removed = 0
        val admin = object : ScheduleAdmin {
            override fun list(threadId: String) = emptyList<TriggerDefinition>()
            override fun all() = listOf(plan)
            override fun setEnabled(threadId: String, id: String, enabled: Boolean) = false
            override fun remove(threadId: String, id: String) = false
            override fun removeAny(id: String): Boolean { removed++; return true }
            override fun reschedule(threadId: String, id: String, atMs: Long) = false
            override fun runNow(threadId: String, id: String) = false
        }
        val call = Part.ToolCall("d", "schedule_task", """{"op":"delete","triggerId":"56305b83"}""")
        val asker = Asker(AskFirstChoice.Deny)
        val denied = executor(Phone(prompt), asker, Grants(), admin = admin).run(call, Origin.Model(1))
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(denied))
        assertEquals(0, removed)
        assertEquals(AskFirst.DELETE_REMINDER, asker.asked.single().category)
        assertTrue(asker.asked.single().items.single().startsWith("喝水"))
        val grants = Grants()
        executor(Phone(prompt), Asker(AskFirstChoice.Always), grants, admin = admin).run(call, Origin.Model(1))
        assertEquals(1, removed)
        assertEquals(setOf(AskFirst.DELETE_REMINDER), grants.set)
    }

    /**
     * 0.6.16 B7(V2046A 淘宝):子任务自己进了系统「电话权限 · 手机淘宝」设置页。在设置页上点「允许」一行(名字为空的整行容器,
     * 字在里面)也是替 App 授权:执行层按先问用户拦,不是只改提示词;点「禁止」不拦,只读打开(返回、看)不拦。
     */
    @Test fun permissionSettingsPageAllowIsAskFirst() {
        val title = el("电话权限", role = "text", b = listOf(100, 100, 600, 160))
        val app = el("手机淘宝", role = "text", b = listOf(100, 200, 600, 260))
        val rowAllow = el("", role = "linearlayout", b = listOf(0, 400, 1080, 500))
        val allowText = el("允许", id = "com.android.permissioncontroller:id/allow_radio_button", role = "radiobutton", b = listOf(40, 420, 900, 480))
        val deny = el("禁止", id = "com.android.permissioncontroller:id/deny_radio_button", role = "radiobutton", b = listOf(40, 620, 900, 680))
        val back = el("返回", role = "imagebutton", b = listOf(0, 100, 90, 160))
        val s = ScreenSnapshot("s1", "com.android.permissioncontroller", listOf(title, app, rowAllow, allowText, deny, back), 1080, 2400)
        assertTrue(AskFirst.isPermissionSettings(s))
        assertEquals(AskFirst.Kind.Permission, AskFirst.permission(s, allowText)?.kind)
        assertEquals(AskFirst.Kind.Permission, AskFirst.permission(s, rowAllow)?.kind)
        assertNull(AskFirst.permission(s, deny))
        assertNull(AskFirst.permission(s, back))
        // vivo 的设置包里的权限页同样认
        val vivo = s.copy(packageName = "com.android.settings")
        assertEquals(AskFirst.Kind.Permission, AskFirst.permission(vivo, allowText)?.kind)
    }
}
