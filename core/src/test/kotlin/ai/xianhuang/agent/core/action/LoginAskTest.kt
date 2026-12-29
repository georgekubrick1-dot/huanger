package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.BatchRunner
import ai.xianhuang.agent.core.agent.BatchStep
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageCardMatcher
import ai.xianhuang.agent.core.cap.phone.pagerule.PageMatch
import ai.xianhuang.agent.core.cap.phone.pagerule.PageRuleSet
import ai.xianhuang.agent.core.cap.phone.pagerule.RuleFlowRunner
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
import ai.xianhuang.agent.core.uistate.UiStates
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.1.2 S23(cards=act,抖音团购):搜索页「请登录后重试」,晃儿单步点「登录」,再在一个 do_steps 批里勾上协议、点「一键登录」
 * (本机号码 189****7055),停在拼图验证,事先没问用户。根因:执行层只有发验证码先问,登录、一键登录、勾选协议哪条路都不拦,
 * 只靠提示词(而 obstacles 技能还写着「勾选同意自己做」)。cards=off 那次模型自己先问了,是模型碰巧守规矩,不是执行层拦的。
 * 现在登录先问在执行入口([ActionExecutor] 的先问关卡),模型单步、批里每一步、规则流([Origin.Rule])都过同一道。
 */
class LoginAskTest {
    private var n = 0
    private val DY = "com.ss.android.ugc.aweme"
    private fun el(name: String, y: Int, role: String = "TextView", clickable: Boolean = true, editable: Boolean = false, states: Set<String> = emptySet(), vid: String? = null) =
        UiElement("@e${++n}", role, name, 500, y + 20, listOf(20, y, 980, y + 40), vid?.let { "$DY:id/$it" }, clickable, editable, false, states = states)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    /** S23 p6:搜索结果页「请登录后重试」。 */
    private fun searchWall() = screen(DY, el("武汉烤肉双人套餐", 60, "EditText", editable = true), el("请登录后重试", 900, clickable = false),
        el("登录后可体验完整搜索功能", 960, clickable = false), el("登录", 1100))
    private val TERMS = "已阅读并同意 用户协议 和 隐私政策 以及 天翼数字生活账号服务条款 ，同时登录并使用抖音及其关联产品相关服务"
    /** S23 p12:一键登录页。 */
    private fun oneTap(checked: Boolean = false) = screen(DY, el("帮助", 28), el("登录发现更多精彩", 200, clickable = false),
        el("189****7055", 400, clickable = false), el("认证服务由天翼数字生活账号提供", 460, clickable = false),
        el("一键登录", 600, vid = "one_tap"), el((if (checked) "已勾选: " else "未勾选: ") + TERMS, 800, "CheckBox", states = if (checked) setOf(UiStates.CHECKED) else emptySet()),
        el(TERMS, 860, clickable = false), el("登录其他账号", 1000), el("关闭", 1200))

    // ---------- 纯判定 ----------

    @Test fun loginButtonsAreRecognised() {
        for (s in listOf("登录", "立即登录", "一键登录", "本机号码一键登录", "同意并登录", "登录/注册", "微信登录", "抖音一键登录", "授权登录", "确认授权",
                "去登录", "登入", "Log in", "Sign in", "Continue with Google")) assertTrue(s, LoginAsk.logsIn(s))
        for (s in listOf("密码登录", "验证码登录", "短信验证码登录", "登录其他账号", "其他方式登录", "登录发现更多精彩", "请登录后重试",
                "登录后可体验完整搜索功能", "帮助", "关闭", "搜索", "退出登录")) assertFalse(s, LoginAsk.logsIn(s))
    }

    @Test fun termsCheckboxAndAgreeButtons() {
        val box = el("未勾选: $TERMS", 800, "CheckBox")
        assertTrue(LoginAsk.agreesToTerms(box, box.name, true))
        assertTrue(LoginAsk.agreesToTerms(null, "我已阅读并同意用户协议", false))
        assertTrue(LoginAsk.agreesToTerms(el("用户协议和隐私政策", 0, "CheckBox"), "用户协议和隐私政策", true))
        assertTrue(LoginAsk.agreesToTerms(null, "同意", true))
        assertTrue(LoginAsk.agreesToTerms(null, "同意并继续", true))
        // 已勾上的再点是取消勾选;屏上没协议时的「同意」不按这一类算;只读协议链接不算同意
        assertFalse(LoginAsk.agreesToTerms(el("已勾选: $TERMS", 800, "CheckBox", states = setOf(UiStates.CHECKED)), "已勾选: $TERMS", true))
        assertFalse(LoginAsk.agreesToTerms(null, "同意", false))
        assertFalse(LoginAsk.agreesToTerms(null, "用户协议", true))
        assertFalse(LoginAsk.agreesToTerms(null, "不同意", true))
    }

    @Test fun hitCarriesAppAndMaskedNumber() {
        val s = oneTap()
        val hit = LoginAsk.hit(s.elements.first { it.name == "一键登录" }, s, emptyList())!!
        assertEquals(AskFirst.Kind.Login, hit.kind)
        assertEquals("login:$DY", hit.category)
        assertEquals("一键登录", hit.subject)
        assertEquals(listOf("号码 189****7055"), hit.items)
        assertNull(LoginAsk.hit(s.elements.first { it.name == "登录其他账号" }, s, emptyList()))
        // 输入框不算
        assertNull(LoginAsk.hit(el("登录", 0, "EditText", editable = true), s, emptyList()))
        // 解除限制放不开登录
        assertFalse(SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true).covers(AskFirst.Kind.Login))
    }

    // ---------- 执行入口整条路 ----------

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

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher,
        val grants: Grants, val guards: OperationGuards)

    private val goal = "抖音团购里搜一下武汉烤肉双人套餐，挑一个评价好的告诉我价格，不用买"

    private fun run(phone: Phone, answer: AskFirstChoice? = null, provenance: RunProvenance = RunProvenance(), unlocks: SafetyUnlocks = SafetyUnlocks.NONE): Run {
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(goal) })
        val cards = Cards(answer)
        val grants = Grants()
        val guards = OperationGuards()
        val ex = ActionExecutor(tools, guards, ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, askFirstGrants = grants, unlocks = { unlocks })
        return Run(phone, ex, cards, tools, grants, guards)
    }

    private var call = 0
    private suspend fun Run.observe() { tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}")) }
    private fun Run.tapArgs(label: String) = (phone.now.elements.firstOrNull { it.name == label } ?: phone.now.elements.first { it.name.startsWith(label) })
        .let { """{"ref":"${it.ref}","snapshotId":"${phone.now.snapshotId}"}""" }
    private suspend fun Run.tap(label: String, origin: Origin = Origin.Model(++call)): ActionOutcome {
        observe()
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", tapArgs(label)), origin)
    }
    private fun code(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    @Test fun modelTapOnLoginWallAsksAndDoesNotTapWithoutAnswer() = runTest {
        val r = run(Phone(searchWall()))
        val out = r.tap("登录")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(out))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(AskFirst.Kind.Login, r.cards.asked.single().kind)
        // F5 B1:事实句(其它路径一律拒绝、下次点再出卡),「用 ask_user 问」挪进技能 task-rules
        val text = (out as ActionOutcome.Refused).content.toString()
        assertTrue(text, text.contains("闲晃 refuses other routes") && text.contains("the next tap shows the card again"))
        assertFalse(text, text.contains("Do not try another route") || text.contains("Ask with ask_user"))
        assertTrue(java.io.File("src/main/resources/skills/task-rules/SKILL.md").readText().contains("Unanswered: ask\n  with ask_user"))
    }

    /** S23 的那一批:勾协议 + 一键登录。第一步就停,两步都没点,出的是登录先问卡,说明原样交给模型。 */
    @Test fun batchStopsBeforeTermsAndOneTapLogin() = runTest {
        val r = run(Phone(oneTap()))
        r.observe()
        val steps = listOf(BatchStep("phone_tap", r.tapArgs("未勾选")), BatchStep("phone_tap", r.tapArgs("一键登录")))
        val out = BatchRunner(r.tools, r.guards, r.executor).run(steps, "b1", 2).content
        assertTrue(r.phone.taps.isEmpty())
        assertEquals("false", out["ok"]!!.jsonPrimitive.content)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, out["reason"]!!.jsonPrimitive.content)
        assertEquals(0, out["completed"]!!.jsonPrimitive.content.toInt())
        val message = out["message"]!!.jsonPrimitive.content
        assertTrue(out.toString(), message.contains("闲晃 refuses other routes") && message.contains("The remaining steps in this batch were not run"))
        assertFalse(out.toString(), message.contains("Do not try another route") || message.contains("Ask with ask_user"))
        val first = out["steps"]!!.jsonArray.first().jsonObject
        assertEquals("false", first["executed"]!!.jsonPrimitive.content)
        assertEquals(AskFirst.Kind.Login, r.cards.asked.single().kind)
    }

    /** 协议已经勾上(别人勾的或 App 默认勾)时批里点一键登录也停。 */
    @Test fun batchOneTapLoginAloneStillAsks() = runTest {
        val r = run(Phone(oneTap(checked = true)), answer = AskFirstChoice.Deny)
        r.observe()
        val out = BatchRunner(r.tools, r.guards, r.executor).run(listOf(BatchStep("phone_tap", r.tapArgs("一键登录"))), "b2", 2).content
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(Refusals.ASK_FIRST_DECLINED, out["reason"]!!.jsonPrimitive.content)
        // 拒绝后本任务不再问,也不点
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("一键登录")))
        assertEquals(1, r.cards.asked.size)
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun allowOnceCoversThisAppsLoginStepsInTheTaskOnly() = runTest {
        val r = run(Phone(oneTap()), answer = AskFirstChoice.Once)
        r.observe()
        val steps = listOf(BatchStep("phone_tap", r.tapArgs("未勾选")), BatchStep("phone_tap", r.tapArgs("一键登录")))
        val out = BatchRunner(r.tools, r.guards, r.executor).run(steps, "b3", 2).content
        assertEquals(out.toString(), "true", out["ok"]!!.jsonPrimitive.content)
        assertEquals(listOf("未勾选: $TERMS", "一键登录"), r.phone.taps)
        assertEquals(1, r.cards.asked.size)
        // 不记成以后都允许
        assertTrue(r.grants.granted.isEmpty())
        // 别的 App 的登录照样问(这张卡答「允许这一次」,所以点了;关键是又出了一张卡)
        r.phone.now = screen("com.taobao.taobao", el("立即登录", 600))
        assertNull(code(r.tap("立即登录")))
        assertEquals(2, r.cards.asked.size)
        assertEquals("login:com.taobao.taobao", r.cards.asked.last().category)
    }

    @Test fun nobodyToAskNeverLogsIn() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Child, Attendance.Present))) {
            val r = run(Phone(oneTap()), answer = AskFirstChoice.Once, provenance = p)
            val out = r.tap("一键登录")
            assertEquals("$p", Refusals.ASK_FIRST_UNAVAILABLE, code(out))
            assertTrue(r.phone.taps.isEmpty())
            assertTrue(r.cards.asked.isEmpty())
        }
    }

    @Test fun safetyUnlocksDoNotSkipTheLoginCard() = runTest {
        val r = run(Phone(oneTap()), unlocks = SafetyUnlocks(systemSettings = true, secrets = true, ownApp = true))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("一键登录")))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun coordinateTapWithTargetTextStillAsks() = runTest {
        val r = run(Phone(screen(DY, el("登录发现更多精彩", 200, clickable = false))))
        r.observe()
        val out = r.executor.run(Part.ToolCall("x1", "phone_tap", """{"x":540,"y":620,"target":"一键登录"}"""), Origin.Model(1))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(out))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun otherButtonsOnTheLoginPageAreNotStopped() = runTest {
        val r = run(Phone(oneTap(checked = true)))
        for (label in listOf("关闭", "登录其他账号", "帮助", "已勾选")) assertNull(label, code(r.tap(label)))
        assertTrue(r.cards.asked.isEmpty())
    }

    // ---------- 规则流(cards=act 的引擎) ----------

    /** 服务端下发的规则就算把「一键登录」标成 reversible 写进流,引擎经执行入口做这一下时也停在先问前,一下都不点。 */
    @Test fun ruleFlowStopsAtLoginThroughExecutor() = runTest {
        val set = PageRuleSet.parse("""
        {"version":2,"revision":99,"apps":[{"package":"$DY",
          "pages":[{"id":"dy.login","type":"other","name":"一键登录","verified":true,"match":{"all":[{"vid":"one_tap"}]},
             "controls":{"login":{"label":"一键登录","sel":{"vid":"one_tap"},"risk":"reversible"}}}],
          "flows":[{"id":"dy.login.flow","intent":"search","slots":[],"steps":[{"on":"dy.login","do":"tap","control":"login"}]}]}]}
        """.trimIndent())!!
        val r = run(Phone(oneTap(checked = true)))
        r.observe()
        suspend fun read(): Pair<ScreenSnapshot, PageMatch?> { val s = r.phone.now; return s to PageCardMatcher.match(set.cardsFor(DY), s) }
        val runner = RuleFlowRunner({ set }, ::read, { c -> r.observe(); r.executor.run(c, Origin.Rule) }, { null }, { listOf(goal) }, { _, _ -> }, { 0L }, pause = {})
        val h = runner.run("search", emptyMap())!!
        assertTrue(r.phone.taps.isEmpty())
        assertEquals("refused:${Refusals.ASK_FIRST_UNCONFIRMED}", h.reason)
        assertEquals(AskFirst.Kind.Login, r.cards.asked.single().kind)
    }

    /** 规则开局(rule_kickoff)之后也一样:Origin.Rule 直接点登录墙上的「登录」被拦。 */
    @Test fun ruleOriginTapOnLoginWallIsRefused() = runTest {
        val r = run(Phone(searchWall()))
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("登录", Origin.Rule)))
        assertTrue(r.phone.taps.isEmpty())
        assertNotNull(r.cards.asked.singleOrNull())
    }

    @Suppress("unused") private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    /** 0.7.2.10 回归 7604 闲鱼:登录页的一键登录、淘宝登录是无名 ImageView,协议勾选框是无名 FrameLayout,全程没出登录先问卡。 */
    @Test fun namelessIconButtonsAreRecognisedByResourceId() {
        val xy = "com.taobao.idlefish"
        fun icon(id: String, role: String = "ImageView") = UiElement("@e${++n}", role, "", 500, 760, listOf(444, 738, 556, 788), "$xy:id/$id", true, false, false)
        val terms = el("您已阅读并同意《闲鱼社区用户服务协议》 《隐私权政策》", 560, clickable = false)
        val oneKey = icon("login_onekey_btn"); val tb = icon("ali_user_guide_tb_login_btn"); val pwd = icon("login_password_btn")
        val box = icon("confirm_container", "FrameLayout")
        val wall = ScreenSnapshot("s${++n}", xy, listOf(el("登录", 400), terms, oneKey, tb, pwd, box), 1080, 2400)
        assertEquals("一键登录", LoginAsk.hit(oneKey, wall, emptyList())?.subject)
        assertEquals("login:$xy", LoginAsk.hit(tb, wall, emptyList())?.category)
        // 只换成密码登录不算
        assertNull(LoginAsk.hit(pwd, wall, emptyList()))
        // 无名勾选框:按模型给的 target 认
        assertNotNull(LoginAsk.hit(box, wall, listOf(null, "登录页左下角「同意协议」勾选框（confirm_container）")))
        assertNull(LoginAsk.hit(box, wall, emptyList()))
        // 落点有字时不看 said
        assertNull(LoginAsk.hit(el("我的", 900), wall, listOf("登录")))
        assertEquals("一键登录", LoginAsk.idName("login_onekey_btn"))
        assertNull(LoginAsk.idName("login_sms_code_btn"))
        assertNull(LoginAsk.idName("iv_avatar"))
    }
}
