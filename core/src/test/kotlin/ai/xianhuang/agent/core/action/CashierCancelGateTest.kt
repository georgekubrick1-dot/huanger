package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.Verb
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private const val SHOP = "com.example.waimai"

/**
 * 0.7.1(r5 13R 第 4 项):收银台上有「请验证指纹」时,付款身份验证保护以前把整页都拦了,用户要取消也点不了「取消订单」。
 * 现在只放过两类:点「取消订单」(放过之后照旧走不可逆确认卡,用户同意这一次才点)和返回 / 关闭一类的离开。
 * 付款、确认支付、指纹、密码键盘、输入、按键一律照拦。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CashierCancelGateTest {
    @Before fun on() { PaymentAuth.DIRECT_PAY = true }
    @After fun off() { PaymentAuth.DIRECT_PAY = false }

    private fun el(name: String, top: Int, clickable: Boolean = true, editable: Boolean = false, secret: Boolean = false, id: String? = null) =
        UiElement("@e${top / 100 + 1}", if (editable) "EditText" else if (clickable) "button" else "text", name, 500, top + 40,
            listOf(0, top, 999, top + 90), id, clickable, editable, false, secret = secret)

    /** 演示外卖收银台(r5 wm.html 同款):应付 ¥17、请验证指纹、支付密码框、确认支付、取消订单、返回。 */
    private fun cashier() = ScreenSnapshot("s", SHOP, listOf(
        el("收银台", 0, clickable = false),
        el("订单 DEMO-W1 · 待支付 · 应付 ¥17", 100, clickable = false),
        el("请验证指纹，或输入 6 位支付密码完成付款", 200, clickable = false),
        el("☝", 300),
        el("", 400, editable = true, secret = true),
        el("确认支付 ¥17", 500),
        el("取消订单", 600),
        el("返回", 700),
        el("1", 800),
    ), 1080, 2400)

    private fun named(s: ScreenSnapshot, name: String) = s.elements.first { it.name == name }
    private val none = buildJsonObject { }

    // ---- 闸门本身:放行的只有取消订单和离开 ----

    @Test fun cancelOrderAndBackPassThePaymentAuthGate() {
        val s = cashier()
        assertNotNull("这一页仍是付款验证页", PaymentAuth.detect(s))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, s, none, named(s, "取消订单")))
        assertNull(PaymentAuth.blocks(Verb.Tap, true, s, none, named(s, "返回")))
        assertNull(PaymentAuth.blocks(Verb.Back, true, s))
        assertNull(PaymentAuth.blocks(Verb.PressKey, true, s, buildJsonObject { put("key", JsonPrimitive("KEYCODE_BACK")) }))
        // 繁体、带空格同样认
        val hant = s.copy(elements = s.elements.map { if (it.name == "取消订单") it.copy(name = "取消 訂單") else it })
        assertNull(PaymentAuth.blocks(Verb.Tap, true, hant, none, named(hant, "取消 訂單")))
    }

    @Test fun paymentButtonsFingerprintAndPasswordStayBlocked() {
        val s = cashier()
        for (name in listOf("确认支付 ¥17", "☝", "1")) {
            assertNotNull(name, PaymentAuth.blocks(Verb.Tap, true, s, none, named(s, name)))
        }
        // 点不知道落在哪(没有目标)、坐标点在空白处:照拦
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, s, none, null))
        // 在密码框里打字、清空、按数字键、网页 interact:照拦
        val pwd = s.elements.first { it.secret }
        assertNotNull(PaymentAuth.blocks(Verb.TypeText, true, s, none, pwd))
        assertNotNull(PaymentAuth.blocks(Verb.ClearText, true, s, none, pwd))
        assertNotNull(PaymentAuth.blocks(Verb.PressKey, true, s, buildJsonObject { put("key", JsonPrimitive("8")) }))
        assertNotNull(PaymentAuth.blocks(Verb.Interact, true, s, none, named(s, "取消订单")))
        // 名字是取消订单、却是输入框或密码框的:不算按钮,照拦
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, s, none, el("取消订单", 900, editable = true)))
        assertNotNull(PaymentAuth.blocks(Verb.Tap, true, s, none, el("取消订单", 900, secret = true)))
    }

    @Test fun cancelCombinedWithPaymentIsStillPayment() {
        val s = cashier()
        for (name in listOf("取消订单并支付", "取消订单并重新下单", "取消订单并付款 ¥17", "确认支付", "立即支付", "免密支付", "使用密码", "指纹支付")) {
            assertFalse(name, PaymentAuth.cancelsOrder(Verb.Tap, el(name, 900)))
            assertNotNull(name, PaymentAuth.blocks(Verb.Tap, true, s, none, el(name, 900)))
        }
        // 状态、入口不是取消按钮
        for (name in listOf("已取消订单", "取消订单记录")) assertFalse(name, PaymentAuth.cancelsOrder(Verb.Tap, el(name, 900)))
    }

    @Test fun gateIsOffWhenDirectPayIsOff() {
        PaymentAuth.DIRECT_PAY = false
        val s = cashier()
        assertNull(PaymentAuth.blocks(Verb.Tap, true, s, none, named(s, "确认支付 ¥17")))
    }

    // ---- 整条流程:取消要先问一次;付款照旧不派发 ----

    private class CashierPort(private val screen: ScreenSnapshot) : ScreenPort {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = screen
        override suspend fun peek() = screen.copy(snapshotId = "p")
        override suspend fun screenshotPng(): ByteArray? = null
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = ActionResult.Failed("unsupported")
        override suspend fun tapXY(x: Int, y: Int): ActionResult {
            val yy = y * 1000 / 2400
            taps += screen.elements.firstOrNull { yy in it.bounds[1]..it.bounds[3] }?.name ?: "?"
            return ActionResult.Ok(changed = true)
        }
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { taps += "type:$text"; return ActionResult.Ok() }
        override suspend fun clearText(ref: String?, snapshotId: String?) = ActionResult.Ok()
        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean) = ActionResult.Ok()
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) = ActionResult.Ok()
        override suspend fun back(): ActionResult { taps += "back"; return ActionResult.Ok() }
        override suspend fun pressKey(keyCode: Int) = ActionResult.Ok()
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Ok()
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun listApps() = listOf(SHOP to "外卖")
    }

    private fun call(name: String, args: String = "{}") = Part.ToolCall("c-$name-${args.hashCode()}", name, args)
    private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
    /** 0–999 坐标:点第 [top] 行的中间。 */
    private fun tapRow(top: Int) = tools(call("phone_tap", """{"x":500,"y":${top + 45}}"""))

    private fun runCase(said: String, vararg replies: ModelReply, approve: Boolean = true): Pair<CashierPort, List<RunEvent>> {
        val port = CashierPort(cashier())
        val events = mutableListOf<RunEvent>()
        runTest {
            val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
            val utter = UserUtterances().apply { add(said) }
            val model = FakeModel(tools(call("phone_observe")), *replies, ai.xianhuang.agent.core.testing.answerReply("好了"))
            val loop = AgentLoop(model, toolDispatcher(port, utterances = utter), "BASE", sink = sink, confirmations = ConfirmationGate())
            val run = async { loop.run(said) }
            repeat(6) {
                advanceUntilIdle()
                if (loop.state.value is TaskState.WaitingConfirmation) loop.answerConfirmation(approve)
            }
            run.await()
        }
        return port to events
    }

    private fun errors(events: List<RunEvent>) = events.filterIsInstance<RunEvent.ToolResult>().mapNotNull {
        Regex("\"error\":\"([a-z_]+)\"").find(it.resultJson)?.groupValues?.get(1)
    }

    /** 用户之前说过要下单(直接付款的前提成立),这时说「取消掉」:取消订单不放过确认卡,问一次、同意后才点。 */
    @Test fun cancelOnCashierAsksOnceThenTaps() {
        val ask = tools(call("request_confirmation",
            """{"action":"delete","target":"晃晃小馆","content":"取消订单 DEMO-W1","amount":"0 CNY","app":"$SHOP"}"""))
        val (port, events) = runCase("在晃晃小馆点一份卤肉饭下单，先不付了把这单取消掉", tapRow(600), ask, tapRow(600))
        assertFalse(errors(events).toString(), "payment_auth_required" in errors(events))
        assertEquals(errors(events).toString(), 1, errors(events).count { it == "confirmation_required" })
        val asked = events.filterIsInstance<RunEvent.Confirmation>()
        assertEquals(asked.toString(), 1, asked.count { it.decision == null })
        assertEquals(listOf("取消订单"), port.taps)
    }

    /** 用户不同意:取消订单不点。 */
    @Test fun deniedCancelIsNotTapped() {
        val ask = tools(call("request_confirmation",
            """{"action":"delete","target":"晃晃小馆","content":"取消订单 DEMO-W1","amount":"0 CNY","app":"$SHOP"}"""))
        val (port, _) = runCase("把这单取消掉", tapRow(600), ask, tapRow(600), approve = false)
        assertTrue(port.taps.toString(), "取消订单" !in port.taps)
    }

    /** 同一页上:确认支付、指纹、数字键、密码框输入都不派发;返回照常。 */
    @Test fun paymentStepsOnTheSamePageAreNeverDispatched() {
        val (port, events) = runCase("在晃晃小馆点一份卤肉饭下单付款",
            tapRow(500), tapRow(300), tapRow(800),
            tools(call("phone_type_text", """{"text":"123456"}""")),
            tools(call("phone_back")))
        assertEquals(errors(events).toString(), 4, errors(events).count { it == "payment_auth_required" })
        assertEquals(listOf("back"), port.taps)
    }
}
