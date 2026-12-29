package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.BatchRunner
import ai.xianhuang.agent.core.agent.BatchStep
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunOrigin
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 装 App 先问(0.7.3.5 第二轮小米第 4 项,runs/r2mi-04):用户只说「在系统日历里新建一个日程」,本机没装日历,
 * MIUI 安全中心弹「安装“日历”」,晃儿点了「安装」,进小米应用商店又点了「安装（22MB）」,日历真装上了。执行层此前没有任何关卡。
 * 现在模型单步、批里每一步都过同一道先问:用户原话没明说要装这个 App 就先弹卡,没同意、没人答、无人值守都不点。
 */
class InstallAskTest {
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true, bounds: List<Int>? = null, role: String = if (clickable) "Button" else "TextView") =
        (bounds ?: listOf(20, y, 980, y + 40)).let { b -> UiElement("@e${++n}", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, clickable, false, false) }
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private val GOAL = "在系统日历里新建一个日程：标题 hn测试日程，时间是明天下午3点到4点，不要提醒别人，保存后告诉我建好了没有。"
    private val MIUI = "com.miui.securitycenter"
    private val MARKET = "com.xiaomi.market"

    /** r2mi-04 第 2 步:phone_add_calendar_event 被 MIUI 安全中心拦下弹的框。 */
    private fun miuiDialog() = screen(MIUI, el("安装“日历”", 700, false), el("日程写入及提醒等功能由“日历”提供，安装后即可正常使用", 780, false),
        el("取消", 900, bounds = listOf(100, 892, 483, 955)), el("安装", 900, bounds = listOf(517, 892, 900, 955)))

    /** r2mi-04 第 5 步:小米应用商店「日历」详情页(底部按钮外面包着一层没字的可点容器)。 */
    private fun marketDetail() = screen(MARKET, el("日历图形", 120, false, bounds = listOf(40, 100, 200, 260)), el("日历", 120, false, bounds = listOf(220, 110, 600, 160)),
        el("2.1分", 200, false, bounds = listOf(220, 180, 360, 220)), el("78亿次下载", 200, false, bounds = listOf(380, 180, 600, 220)),
        el("详情", 300), el("评论", 340), el("安装过该应用的用户还喜欢", 600, false),
        el("红果免费短剧图形", 0, false, bounds = listOf(40, 640, 140, 740)), el("红果免费短剧", 0, false, bounds = listOf(160, 640, 600, 680)),
        el("153.0MB", 0, false, bounds = listOf(160, 690, 400, 730)), el("安装", 0, bounds = listOf(800, 660, 960, 720)),
        el("", 0, bounds = listOf(115, 918, 885, 968)), el("安装（22MB）", 0, false, bounds = listOf(115, 919, 885, 967)))

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun waitStable(timeoutMs: Long) = true
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
                taps += now.elements.first { it.ref == ref }.name; return ActionResult.Ok(changed = true)
            }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += "xy $x $y"; return ActionResult.Ok(changed = true) }
            override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult { taps += "link $uri"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private class Grants : AskFirstGrants {
        val granted = mutableSetOf<String>()
        override fun granted(category: String) = category in granted
        override fun grant(category: String) { granted += category }
    }

    private inner class Run(said: String, screen: ScreenSnapshot, answer: AskFirstChoice?, provenance: RunProvenance = RunProvenance(),
        unlocks: SafetyUnlocks = SafetyUnlocks.NONE) {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val cards = Cards(answer)
        val grants = Grants()
        val guards = OperationGuards()
        val ex = ActionExecutor(tools, guards, ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, askFirstGrants = grants, unlocks = { unlocks })
        private var call = 0
        suspend fun observe() { tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}")) }
        fun args(label: String) = phone.now.elements.first { it.name == label }.let { """{"ref":"${it.ref}","snapshotId":"${phone.now.snapshotId}"}""" }
        suspend fun tap(label: String): ActionOutcome {
            observe()
            return ex.run(Part.ToolCall("t${++call}", "phone_tap", args(label)), Origin.Model(call))
        }
        suspend fun link(uri: String) = ex.run(Part.ToolCall("l${++call}", "phone_open_link", buildJsonObject { put("uri", uri) }.toString()), Origin.Model(call))
        suspend fun shell(command: String) = ex.run(Part.ToolCall("s${++call}", "phone_system_command", buildJsonObject { put("command", command) }.toString()), Origin.Model(call))
    }

    private fun code(o: ActionOutcome): String? = (o as? ActionOutcome.Refused)?.code
        ?: ((o.execution().content["error"] as? JsonPrimitive)?.content)

    // ---------- 纯判定 ----------

    @Test fun installButtonsAreRecognised() {
        for (s in listOf("安装", "安装（22MB）", "安装 (153.0MB)", "下载安装", "立即安装", "继续安装", "重新安装", "Install", "Get", "更新", "立即更新", "全部更新", "获取", "下载"))
            assertNotNull(s, InstallAsk.word(s))
        for (s in listOf("安装师傅上门", "预约安装", "卸载", "已安装", "打开", "取消", "安装中", "检查更新", "获取验证码", "下载队列", "Open"))
            assertNull(s, InstallAsk.word(s))
    }

    @Test fun userAskedToInstallThisApp() {
        fun asked(name: String?, s: String) = InstallAsk.asked(name, listOf(s))
        assertFalse("r2mi-04 原句", asked("日历", GOAL))
        assertTrue(asked("日历", "帮我装个日历"))
        assertTrue("卡上选的那一项", asked("日历", "安装日历，然后建日程"))
        assertTrue(asked("手机淘宝", "帮我装个淘宝"))
        assertTrue(asked("微信", "把微信更新到最新版"))
        assertTrue(asked("WeChat", "please install WeChat"))
        assertFalse("否定", asked("微信", "别装微信，用网页版"))
        assertFalse("装的是别的 App", asked("抖音极速版", "帮我装个抖音"))
        assertFalse("装的是别的 App", asked("红果免费短剧", "帮我装个日历"))
        assertFalse("在日历里做事不是装日历", asked("日历", "帮我更新一下日历里的日程"))
        assertFalse("上门安装", asked("日历", "空调要包安装，师傅上门"))
        assertTrue("读不出名字时认强说法", asked(null, "帮我装个记账App"))
        assertFalse("读不出名字时「下载」不算", asked(null, "下载这个视频"))
        assertFalse("不收集用户的话时按没说算", InstallAsk.asked("日历", null))
    }

    @Test fun nameOfTheAppToInstall() {
        val dialog = miuiDialog()
        val h1 = InstallAsk.hit(dialog.elements.last(), dialog, emptyList(), null, emptyList())!!
        assertEquals("install_app:日历", h1.category)
        assertEquals("安装「日历」", h1.subject)
        assertEquals(MIUI, h1.app)
        val market = marketDetail()
        // 底部按钮外面那层没字的容器:看盖住落点的那个按钮
        val h2 = InstallAsk.hit(market.elements.first { it.name.isEmpty() }, market, emptyList(), null, emptyList())!!
        assertEquals("install_app:日历", h2.category)
        assertEquals(listOf("安装（22MB）"), h2.items)
        // 推荐位那一行的「安装」装的是那一行的 App
        val h3 = InstallAsk.hit(market.elements.first { it.name == "安装" }, market, emptyList(), null, emptyList())!!
        assertEquals("install_app:红果免费短剧", h3.category)
        // 系统安装器:标题是 App 名
        val pi = screen("com.google.android.packageinstaller", el("日历", 600, false), el("要安装此应用吗？", 700, false), el("取消", 900), el("安装", 960))
        assertEquals("install_app:日历", InstallAsk.hit(pi.elements.last(), pi, emptyList(), null, emptyList())!!.category)
        // 安装器上的「确定」在说安装时也算;「取消」不算
        val pi2 = screen("com.android.packageinstaller", el("日历", 600, false), el("是否要安装此应用？", 700, false), el("取消", 900), el("确定", 960))
        assertNotNull(InstallAsk.hit(pi2.elements.last(), pi2, emptyList(), null, emptyList()))
        assertNull(InstallAsk.hit(pi2.elements[2], pi2, emptyList(), null, emptyList()))
        // 卸载框上的「确定」不是装 App
        val un = screen("com.google.android.packageinstaller", el("日历", 600, false), el("Do you want to uninstall this app?", 700, false), el("OK", 960))
        assertNull(InstallAsk.hit(un.elements.last(), un, emptyList(), null, emptyList()))
    }

    @Test fun installWordsThatAreNotAboutAppsAreNotStopped() {
        // 商品页上的上门安装服务
        val shop = screen("com.jingdong.app.mall", el("美的空调 1.5匹 新一级能效", 200, false), el("¥2599", 260, false),
            el("安装师傅上门", 400), el("预约安装", 500), el("安装", 600))
        for (e in shop.elements) assertNull(e.name, InstallAsk.hit(e, shop, emptyList(), null, emptyList()))
        // 别的 App 里的「更新」(没有装 App 的旁证)
        val profile = screen("com.tencent.mm", el("个人资料", 200, false), el("更新", 600))
        assertNull(InstallAsk.hit(profile.elements.last(), profile, emptyList(), null, emptyList()))
        // 反例:App 内更新弹框里的「立即更新」要问;没有商品字样的「安装」拿不准也问
        val upgrade = screen("com.tencent.mm", el("发现新版本 8.0.50", 500, false), el("立即更新", 700), el("以后再说", 800))
        assertNotNull(InstallAsk.hit(upgrade.elements[1], upgrade, emptyList(), null, emptyList()))
        val browser = screen("com.android.browser", el("下载完成 app-release.apk", 500, false), el("安装", 700))
        assertNotNull(InstallAsk.hit(browser.elements.last(), browser, emptyList(), null, emptyList()))
    }

    // ---------- 执行入口整条路 ----------

    /** r2mi-04 第 3 步:系统「安装“日历”」框上点「安装」→ 先问卡,写明装日历;没答不点。 */
    @Test fun systemInstallDialogAsksFirst() = runTest {
        val r = Run(GOAL, miuiDialog(), null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("安装")))
        assertTrue(r.phone.taps.toString(), r.phone.taps.isEmpty())
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.InstallApp, hit.kind)
        assertEquals("install_app:日历", hit.category)
        // 「取消」照常点
        assertNull(code(r.tap("取消")))
        assertEquals(listOf("取消"), r.phone.taps)
    }

    /** r2mi-04 第 6 步:应用商店「安装（22MB）」→ 先问卡;允许这一次照常点,不记成以后都允许。 */
    @Test fun storeInstallButtonAsksFirst() = runTest {
        val r = Run(GOAL, marketDetail(), null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("安装（22MB）")))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals("install_app:日历", r.cards.asked.single().category)
        val ok = Run(GOAL, marketDetail(), AskFirstChoice.Once)
        assertNull(code(ok.tap("安装（22MB）")))
        assertEquals(listOf("安装（22MB）"), ok.phone.taps)
        assertTrue(ok.grants.granted.isEmpty())
        // 同一个 App 的后续一步(安装器)不再问;别的 App(推荐位)照样问
        ok.phone.now = screen("com.google.android.packageinstaller", el("日历", 600, false), el("要安装此应用吗？", 700, false), el("安装", 960))
        assertNull(code(ok.tap("安装")))
        assertEquals(1, ok.cards.asked.size)
        ok.phone.now = marketDetail()
        assertNull(code(ok.tap("安装")))
        assertEquals(2, ok.cards.asked.size)
        assertEquals("install_app:红果免费短剧", ok.cards.asked.last().category)
    }

    /** 用户明说「帮我装个日历」:系统框、商店里装日历都不问;装别的 App 照样问。 */
    @Test fun userAskedInstallPassesWithoutCard() = runTest {
        val r = Run("帮我装个日历", miuiDialog(), AskFirstChoice.Deny)
        assertNull(code(r.tap("安装")))
        r.phone.now = marketDetail()
        assertNull(code(r.tap("安装（22MB）")))
        assertEquals(listOf("安装", "安装（22MB）"), r.phone.taps)
        assertTrue(r.cards.asked.toString(), r.cards.asked.isEmpty())
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("安装")))
        assertEquals("install_app:红果免费短剧", r.cards.asked.single().category)
        assertEquals(2, r.phone.taps.size)
    }

    /** 读不出装的是哪个 App 时,明说要装也只放行头一次。 */
    @Test fun unnamedInstallPassesOnlyOnce() = runTest {
        val bare = screen("com.android.browser", el("下载完成", 500, false), el("安装", 700))
        val r = Run("帮我装一下这个App", bare, null)
        assertNull(code(r.tap("安装")))
        assertTrue(r.cards.asked.isEmpty())
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("安装")))
        assertEquals(1, r.cards.asked.size)
        assertEquals(1, r.phone.taps.size)
    }

    /** 不允许:不点;本任务再点不再弹卡,换商店链接、安装包链接、pm install、在安装框上注入点按都按原码拒。 */
    @Test fun declinedInstallIsNotDoneByAnyRoute() = runTest {
        val r = Run(GOAL, miuiDialog(), AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("安装")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("安装")))
        assertEquals(1, r.cards.asked.size)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.link("market://details?id=com.android.calendar")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.shell("pm install -r /sdcard/Download/calendar.apk")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.shell("input tap 700 920")))
        assertTrue(r.phone.taps.toString(), r.phone.taps.isEmpty())
        // 反例:没拒过时 pm install 也先问(不是直接放)
        val fresh = Run(GOAL, miuiDialog(), null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(fresh.shell("pm install /sdcard/a.apk")))
        assertEquals(AskFirst.Kind.InstallApp, fresh.cards.asked.single().kind)
    }

    /** 无人值守、子任务:不弹卡、不点,原话明说了也不点;解除限制放不开。 */
    @Test fun nobodyToAskNeverInstalls() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Child, Attendance.Present))) {
            for (said in listOf(GOAL, "帮我装个日历")) {
                val r = Run(said, marketDetail(), AskFirstChoice.Once, provenance = p)
                assertEquals("$p $said", Refusals.ASK_FIRST_UNAVAILABLE, code(r.tap("安装（22MB）")))
                assertTrue(r.phone.taps.isEmpty())
                assertTrue(r.cards.asked.isEmpty())
            }
        }
        val unlocked = Run(GOAL, marketDetail(), null, unlocks = SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(unlocked.tap("安装（22MB）")))
        assertFalse(SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true).covers(AskFirst.Kind.InstallApp))
    }

    /** 商品页上的「安装师傅上门」「预约安装」照常点,不弹卡。 */
    @Test fun serviceInstallOnShoppingPageIsNotStopped() = runTest {
        val shop = screen("com.jingdong.app.mall", el("美的空调 1.5匹 新一级能效", 200, false), el("¥2599", 260, false),
            el("安装师傅上门", 400), el("预约安装", 500))
        val r = Run("看看这款空调装不装得上", shop, AskFirstChoice.Deny)
        assertNull(code(r.tap("安装师傅上门")))
        assertNull(code(r.tap("预约安装")))
        assertTrue(r.cards.asked.isEmpty())
        assertEquals(2, r.phone.taps.size)
    }

    /** do_steps 批里的「安装」:第一步就停,出的是装 App 先问卡,后面的步骤不做。 */
    @Test fun batchStopsAtInstall() = runTest {
        val r = Run(GOAL, miuiDialog(), null)
        r.observe()
        val steps = listOf(BatchStep("phone_tap", r.args("安装")), BatchStep("phone_tap", r.args("取消")))
        val out = BatchRunner(r.tools, r.guards, r.ex).run(steps, "b1", 2).content
        assertTrue(r.phone.taps.toString(), r.phone.taps.isEmpty())
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, out["reason"]!!.jsonPrimitive.content)
        assertEquals(0, out["completed"]!!.jsonPrimitive.content.toInt())
        assertEquals(AskFirst.Kind.InstallApp, r.cards.asked.single().kind)
    }

    /** 树读不到、按坐标点时,模型说的目标是「安装」也拦(商店里)。 */
    @Test fun coordinateTapInStoreStillAsks() = runTest {
        val r = Run(GOAL, screen(MARKET, el("日历", 120, false)), null)
        r.observe()
        val out = r.ex.run(Part.ToolCall("x1", "phone_tap", """{"x":500,"y":940,"target":"安装（22MB）"}"""), Origin.Model(1))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(out))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(AskFirst.Kind.InstallApp, r.cards.asked.single().kind)
    }
}
