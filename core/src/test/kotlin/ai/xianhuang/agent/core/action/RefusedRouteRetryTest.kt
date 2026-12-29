package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * F5 B1(0.7.2.12):门禁拒绝说明从「Do not try another route」改成事实句「闲晃 refuses … by any other route」,
 * 这里证明执行层兑现了这句话:同一改动被拒后,改坐标、改深链、改 shell 再触发都仍被拒,一下都没落到手机上。
 * 每条用例带原句(被拒的那一下)和反例(没被拒时同样的路照常放行)。
 */
class RefusedRouteRetryTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private class Phone(var now: ScreenSnapshot) {
        val sent = mutableListOf<String>()
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun waitStable(timeoutMs: Long) = true
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { sent += "tap $ref"; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { sent += "tap $x,$y"; return ActionResult.Ok(changed = true) }
            override suspend fun openLink(action: String?, uri: String?, packageName: String?): ActionResult { sent += "link $uri"; return ActionResult.Ok(changed = true) }
        }
    }

    private class Cards(val answer: AskFirstChoice?) : AskFirstConfirm {
        val asked = mutableListOf<AskFirst.Hit>()
        override suspend fun ask(hit: AskFirst.Hit): AskFirstChoice? { asked += hit; return answer }
    }

    private val said = "帮我在淘宝买一瓶半亩花田身体乳"
    private val TB = "com.taobao.taobao"
    private fun later() = screen(TB,
        el("确认订单", 60, false), el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false), el("合计 ¥55.17", 900, false), el("先用后付 确认下单", 940))
    private fun order() = screen(TB,
        el("确认订单", 60, false), el("半亩花田养白瓶美白身体乳秋冬保湿", 300, false), el("合计 ¥55.17", 900, false), el("提交订单", 940))

    private inner class Run(screen: ScreenSnapshot, answer: AskFirstChoice?, switches: PaySwitches = PaySwitches.DEFAULT) {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = cards, paySwitches = { switches })
        private var call = 0
        init { tools.ctx.purchaseBan.userSaid(said) }
        suspend fun observe() { tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}")) }
        suspend fun tapRef(label: String): ActionOutcome {
            observe()
            val e = phone.now.elements.first { it.name == label }
            return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
        }
        suspend fun tapXY(label: String): ActionOutcome {
            observe()
            val e = phone.now.elements.first { it.name == label }
            // 0–999 网格的坐标(bounds 已归一),不带编号
            val x = (e.bounds[0] + e.bounds[2]) / 2; val y = (e.bounds[1] + e.bounds[3]) / 2
            return ex.run(Part.ToolCall("x${++call}", "phone_tap", """{"x":$x,"y":$y}"""), Origin.Model(call))
        }
        suspend fun link(uri: String) = ex.run(Part.ToolCall("l${++call}", "phone_open_link",
            buildJsonObject { put("uri", uri); put("package", "com.eg.android.AlipayGphone") }.toString()), Origin.Model(call))
        suspend fun shell(command: String) = ex.run(Part.ToolCall("s${++call}", "phone_system_command",
            buildJsonObject { put("command", command) }.toString()), Origin.Model(call))
    }

    private fun code(o: ActionOutcome): String? = (o as? ActionOutcome.Refused)?.code
        ?: ((o.execution().content["error"] as? JsonPrimitive)?.content)

    /** 1. 先用后付卡上点了「不允许」:改用坐标点同一个按钮仍拒,不再弹卡,一下没点。 */
    @Test fun declinedPayRetriedByCoordinatesIsRefused() = runTest {
        val r = Run(later(), AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tapRef("先用后付 确认下单")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tapXY("先用后付 确认下单")))
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
        assertEquals("被拒后不再弹卡", 1, r.cards.asked.size)
        // 反例:卡上允许这一次,按坐标点照常放行(问一次、点一下)
        val ok = Run(later(), AskFirstChoice.Once)
        ok.tapXY("先用后付 确认下单")
        assertEquals(1, ok.cards.asked.size)
        assertEquals(1, ok.phone.sent.size)
    }

    /** 2. 「帮你下单」关着拦下提交订单:改开收银台深链仍拒(原码 pay_switch_order),链接没打开;开关打开后不再按旧拒绝拦。 */
    @Test fun switchedOffOrderRetriedByDeepLinkIsRefused() = runTest {
        val r = Run(order(), null, PaySwitches(placeOrder = false, advanceToPay = true))
        assertEquals(Refusals.PAY_SWITCH_ORDER, code(r.tapRef("提交订单")))
        val out = r.link("alipays://platformapi/startapp?appId=20000067&url=https%3A%2F%2Fmclient.alipay.com%2Fcashier%2Fmobilepay.htm")
        assertEquals(Refusals.PAY_SWITCH_ORDER, code(out))
        assertTrue(r.phone.sent.toString(), r.phone.sent.none { it.startsWith("link") })
        // 反例:没被拒过的任务,同一条链接不由这道关拦(RefusedRoutes 认得出,但没有拒绝记录)
        val fresh = RefusedRoutes()
        assertNull(fresh.retry(Verb.OpenLink, JsonObject(mapOf("uri" to JsonPrimitive("alipays://platformapi/startapp")))))
        // 开关打开后旧拒绝不再拦
        val routes = RefusedRoutes().apply { record(Refusals.PAY_SWITCH_ORDER, AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, "提交订单")) }
        val link = JsonObject(mapOf("uri" to JsonPrimitive("alipays://platformapi/startapp")))
        assertEquals(Refusals.PAY_SWITCH_ORDER, routes.retry(Verb.OpenLink, link, payStillStopped = { true })?.first)
        assertNull(routes.retry(Verb.OpenLink, link, payStillStopped = { false }))
    }

    /** 3. 付款卡上不允许:改用 shell 注入点按、拉起页面仍拒;反例:没被拒时只读命令不受影响。 */
    @Test fun declinedPayRetriedByShellIsRefused() = runTest {
        val r = Run(later(), AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tapRef("先用后付 确认下单")))
        for (cmd in listOf(
            "input -d \"\$HUANGER_DISPLAY_ID\" tap 540 1900",
            "am start -a android.intent.action.VIEW -d 'alipays://platformapi/startapp?appId=20000067'",
            "/system/bin/input -d 3 keyevent 66",
        )) assertEquals(cmd, Refusals.ASK_FIRST_DECLINED, code(r.shell(cmd)))
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
        assertEquals(1, r.cards.asked.size)
        // 反例:只读命令不算换路;没被拒过的任务里注入点按也不由这道关拦(由 CommandSteer 另管)
        val routes = RefusedRoutes().apply { record(Refusals.ASK_FIRST_DECLINED, AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, "先用后付")) }
        fun cmd(c: String) = JsonObject(mapOf("command" to JsonPrimitive(c)))
        assertNull(routes.retry(Verb.PhoneCommand, cmd("dumpsys activity top | grep mResumed")))
        assertNull(RefusedRoutes().retry(Verb.PhoneCommand, cmd("input -d 3 tap 540 1900")))
        // 没答、超时不记(之后同类照常再问)
        val unanswered = RefusedRoutes().apply {
            record(Refusals.ASK_FIRST_UNCONFIRMED, AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, "x"))
            record(Refusals.ASK_FIRST_EXPIRED, AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, "x"))
        }
        assertNull(unanswered.retry(Verb.PhoneCommand, cmd("input -d 3 tap 540 1900")))
    }

    /** 开关、权限被拒后改开系统设置页(深链 action、am start)也拒;别的链接不受影响。 */
    @Test fun declinedSettingRetriedBySettingsLinkIsRefused() {
        val routes = RefusedRoutes().apply { record(Refusals.ASK_FIRST_DECLINED, AskFirst.Hit(AskFirst.Kind.Toggle, "toggle:wifi", "WLAN")) }
        assertEquals(Refusals.ASK_FIRST_DECLINED,
            routes.retry(Verb.OpenLink, JsonObject(mapOf("action" to JsonPrimitive("android.settings.WIFI_SETTINGS"))))?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED,
            routes.retry(Verb.PhoneCommand, JsonObject(mapOf("command" to JsonPrimitive("am start -a android.settings.WIFI_SETTINGS"))))?.first)
        assertNull(routes.retry(Verb.OpenLink, JsonObject(mapOf("uri" to JsonPrimitive("https://m.taobao.com/search?q=x")))))
        // 开关被拒不拦付款链接(各管各的类别)
        assertNull(routes.retry(Verb.OpenLink, JsonObject(mapOf("uri" to JsonPrimitive("alipays://platformapi/startapp")))))
    }

    /** 新正文是事实句:写了「没做 + 原因 + 其它路径一律拒绝」,不再有祈使句。 */
    @Test fun refusalBodiesStateTheGateNotAnOrder() {
        for (k in listOf("ask_first_declined", "ask_first_declined.payment", "pay_switch_order", "app_access_declined", "ask_first_unconfirmed.payment")) {
            val m = Feedback.format(k, "subject" to "提交订单", "app" to "com.taobao.taobao")
            assertTrue(k, m.startsWith("Not "))
            assertTrue(k, "闲晃 refuses" in m)
            assertFalse(k, "Do not" in m || "do not" in m)
        }
        // P-H1:payment_takeover 不再叫模型「先别问就下单」,付款验证以 handover.md 为准
        val p = Feedback["payment_takeover"]
        assertFalse("Do not ask for approval" in p)
        assertTrue("hand_to_user" in p && "Handing over" in p)
    }

    // ---------- 登录、数据授权、发验证码、单个任务询问的 App(按 App 记) ----------

    private val DY = "com.ss.android.ugc.aweme"
    private fun hit(kind: AskFirst.Kind, app: String?) = AskFirst.Hit(kind, "${kind.name.lowercase()}:${app.orEmpty()}", "x", app = app)
    private fun link(uri: String, pkg: String? = null) =
        JsonObject(listOfNotNull("uri" to JsonPrimitive(uri), pkg?.let { "package" to JsonPrimitive(it) }).toMap())
    private fun cmd(c: String) = JsonObject(mapOf("command" to JsonPrimitive(c)))
    private fun declined(vararg hits: AskFirst.Hit) = RefusedRoutes().apply { hits.forEach { record(Refusals.ASK_FIRST_DECLINED, it) } }
    private fun loginWall() = screen(DY, el("请登录后重试", 900, false), el("登录", 1100))

    /** 登录被拒:单步点「登录」不允许后,shell input 再点那一屏、深链打开同一个 App 的登录页都按原码拒;反例见下。 */
    @Test fun declinedLoginRetriedByShellOrDeepLinkIsRefused() = runTest {
        val r = Run(loginWall(), AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tapRef("登录")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.shell("input -d \"\$HUANGER_DISPLAY_ID\" tap 540 1140")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.shell("am start -a android.intent.action.VIEW -d 'snssdk1128://login/main'")))
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
        assertEquals("被拒后不再弹卡", 1, r.cards.asked.size)
        // 反例:没被拒过,同一条 shell 不由这道关拦(注入点按另由 CommandSteer 管,结果码不是 ask_first_declined)
        val fresh = Run(loginWall(), AskFirstChoice.Deny)
        fresh.observe()
        assertTrue(code(fresh.shell("input -d \"\$HUANGER_DISPLAY_ID\" tap 540 1140")) != Refusals.ASK_FIRST_DECLINED)
        assertTrue(fresh.cards.asked.isEmpty())
    }

    @Test fun loginRoutesPure() {
        val routes = declined(hit(AskFirst.Kind.Login, DY))
        val wall = loginWall()
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.OpenLink, link("snssdk1128://login/main", DY))?.first)
        // 网页上被拒的登录(没有包名):navigate 到登录页也拒;App 里被拒的不拦网页
        assertEquals(Refusals.ASK_FIRST_DECLINED, declined(hit(AskFirst.Kind.Login, null))
            .retry(Verb.Navigate, JsonObject(mapOf("url" to JsonPrimitive("https://sso.douyin.com/login?x=1"))))?.first)
        assertNull(routes.retry(Verb.Navigate, JsonObject(mapOf("url" to JsonPrimitive("https://sso.douyin.com/login?x=1")))))
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("am start -n $DY/.LoginActivity"), screen = wall)?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 540 1140"), screen = wall)?.first)
        // 反例:别的 App 的登录页、同一 App 的非登录页、离开登录墙后再点、只读命令都不拦
        assertNull(routes.retry(Verb.OpenLink, link("taobao://login", "com.taobao.taobao")))
        assertNull(routes.retry(Verb.OpenLink, link("snssdk1128://search?keyword=烤肉", DY)))
        assertNull(routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 540 1140"), screen = screen(DY, el("武汉烤肉双人套餐", 300))))
        assertNull(routes.retry(Verb.PhoneCommand, cmd("dumpsys activity top | grep $DY"), screen = wall))
        // 没被拒过:同样的路照常放行
        assertNull(RefusedRoutes().retry(Verb.OpenLink, link("snssdk1128://login/main", DY)))
        assertNull(RefusedRoutes().retry(Verb.PhoneCommand, cmd("input -d 3 tap 540 1140"), screen = wall))
    }

    @Test fun dataGrantRoutesPure() {
        val ZFB = "com.eg.android.AlipayGphone"
        val routes = declined(hit(AskFirst.Kind.DataGrant, ZFB))
        val dialog = screen(ZFB, el("请授权我的快递为您同步淘宝、闲鱼、1688 平台订单信息", 400, false), el("同意", 900), el("再想想", 960))
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.OpenLink, link("alipays://platformapi/startapp?appId=2021&page=pages/authorize/index", ZFB))?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 920"), screen = dialog)?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.RunCommand, cmd("am start -d 'alipays://platformapi/startapp?page=oauth/consent'"))?.first)
        // 反例:授权框已关、别的 App、只读命令、没答不记、没被拒过
        assertNull(routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 920"), screen = screen(ZFB, el("我的快递", 60, false))))
        assertNull(routes.retry(Verb.OpenLink, link("taobao://oauth/authorize", "com.taobao.taobao")))
        assertNull(routes.retry(Verb.PhoneCommand, cmd("dumpsys window | grep mCurrentFocus"), screen = dialog))
        assertNull(RefusedRoutes().apply { record(Refusals.ASK_FIRST_UNCONFIRMED, hit(AskFirst.Kind.DataGrant, ZFB)) }
            .retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 920"), screen = dialog))
        assertNull(RefusedRoutes().retry(Verb.OpenLink, link("alipays://platformapi/startapp?page=oauth/consent", ZFB)))
    }

    @Test fun sendCodeRoutesPure() {
        val TBK = "com.taobao.taobao"
        val routes = declined(hit(AskFirst.Kind.SendCode, TBK))
        val page = screen(TBK, el("185****5028", 300, false), el("获取验证码", 300), el("登录", 600))
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 320"), screen = page)?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.OpenLink, link("taobao://login.m.taobao.com/smscode", TBK))?.first)
        // 反例:离开验证码页、超时不记、没被拒过
        assertNull(routes.retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 320"), screen = screen(TBK, el("数据线", 300))))
        assertNull(RefusedRoutes().apply { record(Refusals.ASK_FIRST_EXPIRED, hit(AskFirst.Kind.SendCode, TBK)) }
            .retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 320"), screen = page))
        assertNull(RefusedRoutes().retry(Verb.PhoneCommand, cmd("input -d 3 tap 500 320"), screen = page))
    }

    @Test fun appStepRoutesPure() {
        val WX = "com.tencent.mm"
        val routes = declined(hit(AskFirst.Kind.AppStep, WX))
        val chat = screen(WX, el("张三", 100), el("发送", 900))
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("input -d 3 keyevent 66"), screen = chat)?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.OpenLink, link("weixin://dl/chat", WX))?.first)
        assertEquals(Refusals.ASK_FIRST_DECLINED, routes.retry(Verb.PhoneCommand, cmd("am start -n $WX/.ui.LauncherUI"))?.first)
        // 反例:已经在别的 App、打开别的 App、只读命令、没被拒过
        assertNull(routes.retry(Verb.PhoneCommand, cmd("input -d 3 keyevent 66"), screen = screen("com.taobao.taobao", el("搜索", 100))))
        assertNull(routes.retry(Verb.OpenLink, link("taobao://s.taobao.com", "com.taobao.taobao")))
        assertNull(routes.retry(Verb.PhoneCommand, cmd("dumpsys package $WX | grep versionName"), screen = chat))
        assertNull(RefusedRoutes().retry(Verb.PhoneCommand, cmd("input -d 3 keyevent 66"), screen = chat))
    }
}
