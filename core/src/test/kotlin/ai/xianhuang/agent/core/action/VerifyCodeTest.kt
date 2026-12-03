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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.1.2 验证卡:开着「允许晃儿发送验证码」时点了获取验证码,对话里问验证码从哪来(填写 / 本次读短信 / 以后都读短信)。
 * 没有用户这一次的选择绝不读短信;以后都允许记成 [VerifyCode.SMS_READ],系统授权记成应用「短信」。
 */
class VerifyCodeTest {
    // ---------- 纯判定 ----------

    @Test fun extractsTheCodeNearTheCue() {
        assertEquals("482913", VerifyCode.extract("【淘宝】验证码 482913，5 分钟内有效，请勿泄露。"))
        assertEquals("7731", VerifyCode.extract("您的登录校验码是7731。如非本人操作请忽略。客服 95188"))
        assertEquals("120056", VerifyCode.extract("Your verification code is 120056"))
        // 金额、没有验证码字样的不算
        assertNull(VerifyCode.extract("您尾号 5028 的账户支出 128.50 元"))
        assertEquals("664120", VerifyCode.extract("订单 2026 已支付 ¥3200 元，验证码 664120"))
    }

    @Test fun typedCodeMustLookLikeACode() {
        assertEquals("482913", VerifyCode.typed(" 482 913 "))
        assertNull(VerifyCode.typed("好的"))
        assertNull(VerifyCode.typed("123"))
        assertNull(VerifyCode.typed("123456789"))
    }

    @Test fun newestCodeAfterSendTimeOnly() {
        val sms = listOf(VerifyCode.Sms("验证码 111111", 1_000), VerifyCode.Sms("验证码 222222", 20_000), VerifyCode.Sms("你好", 30_000))
        assertEquals("222222", VerifyCode.newest(sms, sinceMs = 18_000))
        assertNull(VerifyCode.newest(sms.take(1), sinceMs = 18_000))
    }

    @Test fun cardAnswers() {
        val p = Prompt()
        assertEquals(CodeAnswer.ReadOnce, p.answerOf("本次允许读短信", readOffered = true))
        assertEquals(CodeAnswer.ReadAlways, p.answerOf("以后都允许读短信", readOffered = true))
        assertNull("读短信没给出时不认", p.answerOf("本次允许读短信", readOffered = false))
        assertEquals(CodeAnswer.Typed("5521"), p.answerOf("5521", readOffered = true))
        assertNull(p.answerOf("填写验证码", readOffered = true))
    }

    private class Prompt : CodePrompt {
        override fun title(hit: AskFirst.Hit) = "验证码已发送"
        override fun detail(hit: AskFirst.Hit) = ""
        override val fill = "填写验证码"
        override val readOnce = "本次允许读短信"
        override val readAlways = "以后都允许读短信"
        override val typeHint = "请输入收到的验证码"
    }

    // ---------- 执行入口 ----------

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), null, clickable, false, false)
    private fun login() = ScreenSnapshot("s${++n}", "com.taobao.taobao",
        listOf(el("185****5028", 300, false), el("获取验证码", 360), el("登录", 600)), 1080, 2400)

    private class Phone(var now: ScreenSnapshot) {
        val taps = mutableListOf<String>()
        var aiming: String? = null
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = now
            override suspend fun peek() = now
            override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += aiming!!; return ActionResult.Ok(changed = true) }
        }
    }

    private class Card(val answer: CodeAnswer?) : CodeCard {
        val asked = mutableListOf<Boolean>()
        override suspend fun ask(hit: AskFirst.Hit, readOffered: Boolean): CodeAnswer? { asked += readOffered; return answer }
    }

    private class Sms(var allowed: Boolean, val grantOnRequest: Boolean, val inbox: List<VerifyCode.Sms>) : SmsReader {
        var requests = 0; var reads = 0
        override fun granted() = allowed
        override suspend fun request(): Boolean { requests++; allowed = grantOnRequest; return allowed }
        override suspend fun since(sinceMs: Long, waitMs: Long): List<VerifyCode.Sms> { reads++; return inbox }
    }

    private class Grants : AskFirstGrants {
        val granted = mutableSetOf<String>()
        val system = mutableListOf<String>()
        override fun granted(category: String) = category in granted
        override fun grant(category: String) { granted += category }
        override fun recordSystemGrant(app: String?, permission: String, scope: AskFirst.GrantScope, byHuanger: String) { system += "$app|$permission|$scope|$byHuanger" }
    }

    private val code = listOf(VerifyCode.Sms("【淘宝】验证码 482913", Long.MAX_VALUE / 2))

    private suspend fun tap(card: Card, sms: Sms?, grants: Grants = Grants(), unlocks: SafetyUnlocks = SafetyUnlocks(secrets = true),
                            provenance: RunProvenance = RunProvenance()): Pair<Phone, ActionOutcome> {
        val phone = Phone(login())
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add("帮我登录淘宝") })
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = provenance, askFirstGrants = grants, unlocks = { unlocks }, codeCard = card, sms = sms)
        tools.execute(Part.ToolCall("r1", "phone_observe", "{}"))
        val e = phone.now.elements.first { it.name == "获取验证码" }
        phone.aiming = e.name
        return phone to ex.run(Part.ToolCall("t1", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(1))
    }

    private fun note(o: ActionOutcome): JsonObject? = (o as? ActionOutcome.Ran)?.content?.get("verification_code") as? JsonObject
    private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.content

    @Test fun typedCodeComesBackWithoutReadingSms() = runTest {
        val sms = Sms(allowed = true, grantOnRequest = true, inbox = code)
        val (phone, out) = tap(Card(CodeAnswer.Typed("5521")), sms)
        assertEquals(listOf("获取验证码"), phone.taps)
        val v = note(out)!!
        assertEquals("user", v.s("source")); assertEquals("5521", v.s("code"))
        assertEquals("用户选了填写就不读短信", 0, sms.reads)
    }

    @Test fun readOnceAsksPermissionReadsAndRecordsSystemGrant() = runTest {
        val sms = Sms(allowed = false, grantOnRequest = true, inbox = code)
        val grants = Grants()
        val (_, out) = tap(Card(CodeAnswer.ReadOnce), sms, grants)
        assertEquals(1, sms.requests)
        assertEquals("482913", note(out)!!.s("code"))
        assertTrue(grants.granted.isEmpty())
        assertEquals(listOf("短信|sms_read|Always|once"), grants.system)
    }

    @Test fun readAlwaysIsRememberedAndNextTimeNoCard() = runTest {
        val grants = Grants()
        val card = Card(CodeAnswer.ReadAlways)
        tap(card, Sms(allowed = true, grantOnRequest = true, inbox = code), grants)
        assertEquals(setOf(VerifyCode.SMS_READ), grants.granted)
        val card2 = Card(null)
        val (_, out) = tap(card2, Sms(allowed = true, grantOnRequest = true, inbox = code), grants)
        assertTrue(card2.asked.isEmpty())
        assertEquals("482913", note(out)!!.s("code"))
    }

    @Test fun permissionDeniedOrNoAnswerGivesNoCode() = runTest {
        val denied = Sms(allowed = false, grantOnRequest = false, inbox = code)
        assertEquals("sms_permission_denied", note(tap(Card(CodeAnswer.ReadOnce), denied).second)!!.s("error"))
        assertEquals(0, denied.reads)
        val sms = Sms(allowed = true, grantOnRequest = true, inbox = code)
        val v = note(tap(Card(null), sms).second)!!
        assertEquals("no_answer", v.s("error")); assertNull(v.s("code"))
        assertEquals("没答就不读短信", 0, sms.reads)
    }

    @Test fun noCardWhenSwitchOffUnattendedOrNoSmsReaderOffersOnlyTyping() = runTest {
        // 开关关着:照旧走发验证码先问(这里没接先问卡,不弹验证卡)
        val off = Card(CodeAnswer.ReadOnce)
        tap(off, Sms(true, true, code), unlocks = SafetyUnlocks.NONE)
        assertTrue(off.asked.isEmpty())
        val unattended = Card(CodeAnswer.ReadOnce)
        tap(unattended, Sms(true, true, code), provenance = RunProvenance(RunOrigin.Trigger, Attendance.Unattended))
        assertTrue(unattended.asked.isEmpty())
        val noReader = Card(CodeAnswer.Typed("8080"))
        tap(noReader, null)
        assertEquals(listOf(false), noReader.asked)
    }
}
