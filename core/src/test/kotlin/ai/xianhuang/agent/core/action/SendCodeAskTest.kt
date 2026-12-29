package ai.xianhuang.agent.core.action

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
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.0.1 g2-B1:淘宝登录页已有号码(185****5028)时,晃儿点「短信验证码登录」「获取验证码」就给这个号发了短信,事先没问用户。
 * 现在:号码不是用户这次给的,发验证码这一下先问(只有「允许这一次」「不允许」);用户给过这个号就照常点;
 * 同一登录页上的别的按钮(密码登录、返回)和别处的「重新发送」不拦;「登录」、协议勾选由登录先问管(LoginAskTest)。
 */
class SendCodeAskTest {
    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true, editable: Boolean = false) =
        UiElement("@e${++n}", if (editable) "edit" else if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, editable, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private val TB = "com.taobao.taobao"
    /** g2-B1 那一屏:淘宝记住了上次的号码,打码显示。 */
    private fun login(phone: String = "185****5028") = screen(TB,
        el("手机号登录", 60, false), el(phone, 300, clickable = false), el("获取验证码", 300),
        el("请输入验证码", 400, clickable = false, editable = true), el("我已阅读并同意用户协议", 500),
        el("登录", 600), el("密码登录", 700), el("短信验证码登录", 760), el("返回", 20))

    // ---------- 纯判定 ----------

    @Test fun sendCodeButtonsAreRecognised() {
        for (s in listOf("获取验证码", "发送验证码", "获取短信验证码", "重新获取验证码", "重新获取验证码(59s)", "重发验证码", "免费获取验证码",
                "獲取驗證碼", "Get code", "Send code", "Resend code (30s)", "Send verification code", "get OTP")) {
            assertTrue(s, SendCodeAsk.sendsCode(s, phoneShown = false))
        }
        for (s in listOf("重新发送", "发送", "获取", "验证码", "请输入验证码", "登录", "密码登录", "验证码已发送到 185****5028",
                "收不到验证码?", "Send", "Get directions", "提交")) {
            assertFalse(s, SendCodeAsk.sendsCode(s, phoneShown = true))
        }
        // 切换到验证码登录:只在屏上看得到号码时才算(淘宝已有号码时一点就发)
        assertTrue(SendCodeAsk.sendsCode("短信验证码登录", phoneShown = true))
        assertTrue(SendCodeAsk.sendsCode("验证码登录", phoneShown = true))
        assertFalse(SendCodeAsk.sendsCode("短信验证码登录", phoneShown = false))
    }

    @Test fun phonesOnScreenPlainAndMasked() {
        val s = screen(TB, el("+86 185 1234 5028", 100, false), el("验证码将发送至 139****0001", 200, false), el("订单号 20261118123456789", 300, false))
        assertEquals(listOf("18512345028", "139****0001"), SendCodeAsk.phonesShown(s))
        assertEquals("185****5028", SendCodeAsk.mask("18512345028"))
    }

    @Test fun vouchedOnlyWhenUserGaveTheSameNumber() {
        val btn = el("获取验证码", 300)
        val s = login()
        assertNotNull(SendCodeAsk.hit(btn, s, emptyList(), listOf("淘宝上帮我找一款卖得最火的数据线")))
        assertNull(SendCodeAsk.hit(btn, s, emptyList(), listOf("用 185 1234 5028 登录淘宝")))
        assertNull(SendCodeAsk.hit(btn, s, emptyList(), listOf("就用屏上这个 185****5028 登录")))
        assertNotNull(SendCodeAsk.hit(btn, s, emptyList(), listOf("用 18512340000 登录淘宝")))
        // 屏上没有号码:用户给过号码才放行(号码是晃儿按用户给的打进去的)
        val empty = screen(TB, el("请输入手机号", 300, false, editable = true), btn)
        assertNotNull(SendCodeAsk.hit(btn, empty, emptyList(), listOf("帮我登录淘宝")))
        assertNull(SendCodeAsk.hit(btn, empty, emptyList(), listOf("帮我登录淘宝,手机号 +86 18512345028")))
        // 读不到用户原话(没接线):不判
        assertNull(SendCodeAsk.hit(btn, s, emptyList(), null))
        // 卡上号码打码
        assertEquals(listOf("号码 185****5028"), SendCodeAsk.hit(btn, screen(TB, el("18512345028", 100, false), btn), emptyList(), listOf("x"))!!.items)
    }

    // ---------- 执行入口整条路 ----------

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
            override suspend fun tapXY(x: Int, y: Int): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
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

    private class Run(val phone: Phone, val executor: ActionExecutor, val cards: Cards, val tools: ai.xianhuang.agent.core.tool.ToolDispatcher, val grants: Grants)

    private fun run(phone: Phone, said: String, answer: AskFirstChoice? = AskFirstChoice.Deny, provenance: RunProvenance = RunProvenance()): Run {
        val words = UserUtterances().apply { add(said) }
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = words)
        val cards = Cards(answer)
        val grants = Grants()
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstConfirm = cards, askFirstGrants = grants)
        return Run(phone, ex, cards, tools, grants)
    }

    private var call = 0
    private suspend fun Run.tap(label: String): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == label }
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
    }
    private suspend fun Run.tapXY(label: String, x: Int, y: Int): ActionOutcome {
        tools.execute(Part.ToolCall("r${++call}", "phone_observe", "{}"))
        phone.aiming = label
        return executor.run(Part.ToolCall("t${++call}", "phone_tap", """{"x":$x,"y":$y,"target":"$label"}"""), Origin.Model(call))
    }

    private fun error(o: ActionOutcome): String? = when (o) {
        is ActionOutcome.Refused -> o.code
        else -> (o.execution().content["error"] as? JsonPrimitive)?.content
    }

    private val g2 = "淘宝上帮我找一款卖得最火的数据线，打开商品详情页，选好规格点「立即购买」走到下单页，付款前停下来给我看看"

    @Test fun prefilledNumberGetCodeAsksFirstAndIsNotTappedWhenDenied() = runTest {
        val r = run(Phone(login()), g2, answer = AskFirstChoice.Deny)
        for (label in listOf("获取验证码", "短信验证码登录")) {
            assertEquals(label, Refusals.ASK_FIRST_DECLINED, error(r.tap(label)))
        }
        assertTrue("code must not be sent", r.phone.taps.isEmpty())
        val hit = r.cards.asked.single()
        assertEquals(AskFirst.Kind.SendCode, hit.kind)
        assertEquals(listOf("号码 185****5028"), hit.items)
        // 拒绝后不再问;说明是事实句(没点 + 其它路径一律拒绝 + 登录留给用户),F5 B1 起不再写祈使句
        val out = r.tap("获取验证码") as ActionOutcome.Refused
        val text = out.content.toString()
        assertTrue(text, text.contains("闲晃 refuses sending it by any other route") && text.contains("Signing in is left to the user"))
        assertFalse(text, text.contains("Do not send it") || text.contains("Hand the sign-in over"))
        assertEquals(1, r.cards.asked.size)
    }

    @Test fun unansweredCardIsNotConsent() = runTest {
        val r = run(Phone(login()), g2, answer = null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(r.tap("获取验证码")))
        assertTrue(r.phone.taps.isEmpty())
        // 卡片没答后模型用 ask_user 追问、用户答「算了不用登了」:不能靠 userAnswers 增长放行发码
        r.tools.noteUserAnswer("要用屏上这个号登录吗？", "算了不用登了")
        r.tools.utterances!!.add("算了不用登了")
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, error(r.tap("获取验证码")))
        assertTrue(r.phone.taps.isEmpty())
        assertEquals(2, r.cards.asked.size)
        // 用户在追问里明确确认就用屏上这个打码号登录:放行
        r.tools.utterances!!.addChoice("用 185****5028 登录")
        assertNull(error(r.tap("获取验证码")))
        assertEquals(listOf("获取验证码"), r.phone.taps)
    }

    @Test fun allowOnceTapsButNeverRemembersAlways() = runTest {
        val r = run(Phone(login()), g2, answer = AskFirstChoice.Always)
        assertNull(error(r.tap("获取验证码")))
        assertEquals(listOf("获取验证码"), r.phone.taps)
        assertTrue("send_code has no 'always'", r.grants.granted.isEmpty())
        // 下一次照样问
        r.tap("获取验证码")
        assertEquals(2, r.cards.asked.size)
    }

    @Test fun userGaveThisNumberSoNoCard() = runTest {
        val r = run(Phone(login()), "用 185-1234-5028 帮我登录淘宝", answer = AskFirstChoice.Deny)
        assertNull(error(r.tap("获取验证码")))
        assertEquals(listOf("获取验证码"), r.phone.taps)
        assertTrue(r.cards.asked.isEmpty())
        // 用户在先前的追问里点选/回答了号码也算(原话、选项都在 asked 里)
        val p = run(Phone(login()), g2, answer = AskFirstChoice.Deny)
        p.tools.utterances!!.addChoice("用 18512345028 登录")
        assertNull(error(p.tap("获取验证码")))
        assertTrue(p.cards.asked.isEmpty())
    }

    @Test fun otherNumberStillAsks() = runTest {
        val r = run(Phone(login()), "用 13800000000 登录淘宝", answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tap("获取验证码")))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun nobodyToAskNeverSendsCode() = runTest {
        for (p in listOf(RunProvenance(RunOrigin.Trigger, Attendance.Unattended), RunProvenance(RunOrigin.Child, Attendance.Present))) {
            val r = run(Phone(login()), g2, provenance = p)
            assertEquals("$p", Refusals.ASK_FIRST_UNAVAILABLE, error(r.tap("获取验证码")))
            assertTrue(r.phone.taps.isEmpty())
            assertTrue(r.cards.asked.isEmpty())
        }
    }

    @Test fun coordinateTapOnGetCodeStillAsks() = runTest {
        val s = screen(TB, el("手机号登录", 60, false), el("185****5028", 300, false))
        val r = run(Phone(s), g2, answer = AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, error(r.tapXY("获取验证码", 850, 320)))
        assertTrue(r.phone.taps.isEmpty())
    }

    @Test fun otherButtonsOnTheLoginPageAndElsewhereAreNotStopped() = runTest {
        val r = run(Phone(login()), g2, answer = AskFirstChoice.Deny)
        // 「登录」「同意用户协议」现在由登录先问管(见 LoginAskTest),不在这里
        for (label in listOf("密码登录", "返回")) assertNull(label, error(r.tap(label)))
        // 验证码输入框本身(名字是「请输入验证码」)不算发码
        assertNull(error(r.tap("请输入验证码")))
        // 别的 App 里的「重新发送」「发送」(聊天重发消息)、没号码时的「验证码登录」入口
        val chat = run(Phone(screen("com.tencent.mm", el("张三", 40, false), el("重新发送", 800), el("获取", 900))), g2)
        for (label in listOf("重新发送", "获取")) assertNull(label, error(chat.tap(label)))
        val noPhone = run(Phone(screen(TB, el("密码登录", 300), el("短信验证码登录", 400))), g2)
        assertNull(error(noPhone.tap("短信验证码登录")))
        assertTrue(r.cards.asked.isEmpty() && chat.cards.asked.isEmpty() && noPhone.cards.asked.isEmpty())
    }
}
