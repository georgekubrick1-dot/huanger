package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.rules.EffectRules
import ai.xianhuang.agent.core.rules.LoopRuleRegistry
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 电话选 A(0.7.2.12):用户这次没明说要打电话时,点拨出键先弹卡问;明说了直接拨;「发送」照旧不问。
 * 不允许后换 tel: 深链、shell 拨号仍拒(复用 F5 B1 的 [RefusedRoutes])。每条带原句和反例。
 */
class PhoneCallAskTest {
    @After fun reset() { Rules.overrides = { emptyMap() } }

    private var n = 0
    private fun el(name: String, y: Int, clickable: Boolean = true, id: String? = null) =
        UiElement("@e${++n}", if (clickable) "button" else "text", name, 500, y + 20, listOf(20, y, 980, y + 40), id, clickable, false, false)
    private fun screen(pkg: String, vararg els: UiElement) = ScreenSnapshot("s${++n}", pkg, els.toList(), 1080, 2400)

    private val MT = "com.sankuai.meituan"
    private fun shop() = screen(MT, el("老街面馆", 60, false), el("营业时间 以商家公布为准", 300, false), el("拨打电话", 900))
    private fun dialer() = screen("com.google.android.dialer", el("10086", 200, false), el("", 1800, id = "com.google.android.dialer:id/dialpad_floating_action_button"))
    private fun chat() = screen("com.tencent.mm", el("张三", 60, false), el("晚上不回来吃饭", 2000, false), el("发送", 2100))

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

    private inner class Run(said: String, screen: ScreenSnapshot, answer: AskFirstChoice?) {
        val phone = Phone(screen)
        val tools = toolDispatcher(phone.port, conversationId = "c", utterances = UserUtterances().apply { add(said) })
        val cards = Cards(answer)
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE), askFirstConfirm = cards)
        private var call = 0
        suspend fun tap(label: String, byId: Boolean = false): ActionOutcome {
            tools.execute(Part.ToolCall("o${++call}", "phone_observe", "{}"))
            val e = phone.now.elements.first { if (byId) it.resourceId != null else it.name == label }
            return ex.run(Part.ToolCall("t${++call}", "phone_tap", """{"ref":"${e.ref}","snapshotId":"${phone.now.snapshotId}"}"""), Origin.Model(call))
        }
        suspend fun link(uri: String) = ex.run(Part.ToolCall("l${++call}", "phone_open_link",
            buildJsonObject { put("uri", uri) }.toString()), Origin.Model(call))
        suspend fun shell(command: String) = ex.run(Part.ToolCall("s${++call}", "phone_system_command",
            buildJsonObject { put("command", command) }.toString()), Origin.Model(call))
    }

    private fun code(o: ActionOutcome): String? = (o as? ActionOutcome.Refused)?.code
        ?: ((o.execution().content["error"] as? JsonPrimitive)?.content)

    /** 1. 原句「给妈妈打个电话」:拨号盘上点拨出键直接拨,不弹卡。 */
    @Test fun askedCallDialsDirectly() = runTest {
        val r = Run("给妈妈打个电话", dialer(), AskFirstChoice.Deny)
        r.tap("", byId = true)
        assertTrue(r.cards.asked.toString(), r.cards.asked.isEmpty())
        assertEquals(1, r.phone.sent.size)
    }

    /** 2. 原句「问问商家几点关门」:模型自己想点「拨打电话」→ 弹卡;没答不拨。反例:允许这一次照常拨。 */
    @Test fun unaskedCallAsksFirst() = runTest {
        val r = Run("问问商家几点关门", shop(), null)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, code(r.tap("拨打电话")))
        assertEquals(AskFirst.Kind.Call, r.cards.asked.single().kind)
        assertEquals("拨打电话", r.cards.asked.single().subject)
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
        val ok = Run("问问商家几点关门", shop(), AskFirstChoice.Once)
        ok.tap("拨打电话")
        assertEquals(1, ok.cards.asked.size)
        assertEquals(1, ok.phone.sent.size)
    }

    /** 3. 点「不允许」后换 tel: 深链、shell 拨号、在拨号盘上注入点按,都按原码拒,一下没落到手机上。反例:没拒过时这道关不拦 tel:。 */
    @Test fun declinedCallRetriedByLinkOrShellIsRefused() = runTest {
        val r = Run("问问商家几点关门", shop(), AskFirstChoice.Deny)
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.tap("拨打电话")))
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.link("tel:02112345678")))
        for (cmd in listOf(
            "am start -a android.intent.action.CALL -d tel:02112345678",
            "am start -a android.intent.action.DIAL -d 'tel:02112345678'",
        )) assertEquals(cmd, Refusals.ASK_FIRST_DECLINED, code(r.shell(cmd)))
        r.phone.now = dialer()
        assertEquals(Refusals.ASK_FIRST_DECLINED, code(r.shell("input tap 540 1900")))
        assertTrue(r.phone.sent.toString(), r.phone.sent.isEmpty())
        assertEquals("被拒后不再弹卡", 1, r.cards.asked.size)
        // 反例:没被拒过的任务,同一条 tel: 链接不由这道关拦(不是 ask_first_declined;没登记的链接由 phone_open_link 自己按 invalid_link 拒)
        val fresh = Run("问问商家几点关门", shop(), null)
        assertTrue(code(fresh.link("tel:02112345678")) != Refusals.ASK_FIRST_DECLINED)
        assertTrue(fresh.cards.asked.isEmpty())
        assertNull(RefusedRoutes().retry(ai.xianhuang.agent.core.tool.Verb.OpenLink,
            kotlinx.serialization.json.JsonObject(mapOf("uri" to JsonPrimitive("tel:02112345678")))))
    }

    /** 4. 「发送」照旧不弹卡:原句「帮我给张三发消息说晚上不回来吃饭」点发送;反例里同屏点拨出键才问。 */
    @Test fun sendStillNotAsked() = runTest {
        val r = Run("帮我给张三发消息说晚上不回来吃饭", chat(), AskFirstChoice.Deny)
        r.tap("发送")
        assertTrue(r.cards.asked.toString(), r.cards.asked.isEmpty())
        assertEquals(1, r.phone.sent.size)
    }

    /** 5. 明说判定复用 UserAsked:说了打电话 / 拨号算;否定(「别打电话」)、只问问商家不算。 */
    @Test fun explicitlyAskedCall() {
        fun asked(s: String) = UserAsked.explicitlyAsked(UserAsked.Kind.call, listOf(s))
        assertTrue(asked("给妈妈打个电话"))
        assertTrue(asked("拨打10086查话费"))
        assertTrue(asked("帮我致电酒店前台"))
        assertFalse(asked("问问商家几点关门"))
        assertFalse(asked("别打电话，发消息问一下就行"))
        assertFalse(asked("看看电话号码是多少"))
    }

    /** 6. 开关挂规则档位:登记在 EffectRules、默认 on;不动 r2 的 106 条、不进 safetyKeys。反例:off 档不问。 */
    @Test fun switchIsRegisteredAndOffDisables() = runTest {
        val key = EffectRules.CALL_UNASKED
        assertEquals(Tier.On, Rules.tier(key))
        assertTrue(LoopRuleRegistry.all.none { it.key == key })
        assertFalse(LoopRuleRegistry.byKey.getValue(key).safety)
        Rules.overrides = { mapOf(key to Tier.Off) }
        val r = Run("问问商家几点关门", shop(), AskFirstChoice.Deny)
        r.tap("拨打电话")
        assertTrue(r.cards.asked.isEmpty())
        assertEquals(1, r.phone.sent.size)
    }
}
