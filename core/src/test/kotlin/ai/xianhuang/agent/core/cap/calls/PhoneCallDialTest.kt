package ai.xianhuang.agent.core.cap.calls

import ai.xianhuang.agent.core.action.ConfirmDecision
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.gate.DeclareResult
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.testing.Screen
import ai.xianhuang.agent.core.testing.ScriptedScreen
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 记下拨了什么的假电话。号码都是虚构的示例号。 */
private class FakePhone(var busy: String? = null, val result: String = """{"ok":true,"status":"completed","connected":true}""") : PhoneCallPort {
    val dialed = mutableListOf<Pair<String, PhoneCallTask>>()
    override fun unavailable() = busy
    override fun emergency(number: String) = number == "999"
    override suspend fun dial(number: String, task: PhoneCallTask, conversationId: String?, wait: Boolean): JsonObject {
        dialed += number to task
        return Json.parseToJsonElement(result).jsonObject
    }
    override suspend fun state() = buildJsonObject { put("ok", true); put("phase", "idle") }
    override suspend fun hangup() = buildJsonObject { put("ok", true) }
    override suspend fun takeover() = buildJsonObject { put("ok", true) }
}

private const val NUMBER = "13800138000"
private const val SAID = "给张同学打电话确认到岗时间，电话 138 0013 8000"
private const val PARTLY_ANSWERED = """{"ok":true,"status":"completed","connected":true,"durationSec":100,"answers":[
    {"question":"您在上一家门店带过多少人的班组？","status":"answered","points":"带了 8 个人"},
    {"question":"库存盘点是您本人负责吗？","status":"unconfirmed","points":"回答含糊","quote":"看情况吧，不太好说。"},
    {"question":"两周内能到岗吗？","status":"answered","points":"可以"}],"callId":"c-1"}"""
private const val NO_ANSWER = """{"ok":true,"status":"no_answer","connected":false,"durationSec":0,"answers":[
    {"question":"两周内能到岗吗？","status":"unconfirmed","points":"电话没有接通，没有问到"}],"callId":"c-2"}"""
private var seq = 0
private fun dial(number: String = NUMBER, goal: String = "确认到岗时间", question: String = "两周内能到岗吗？") = ModelReply(
    listOf(Part.ToolCall("c${++seq}", "phone_call_dial", """{"number":"$number","goal":"$goal","questions":["$question"]}""")),
    StopReason.ToolUse, null)

private fun FakeModel.result(i: Int): JsonObject =
    Json.parseToJsonElement(requests[i].last { it.role == Role.Tool }.parts.filterIsInstance<Part.ToolResult>().first().content).jsonObject
private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

@OptIn(ExperimentalCoroutinesApi::class)
class PhoneCallDialTest {
    private fun loop(m: FakeModel, phone: FakePhone, gate: ConfirmationGate = ConfirmationGate()) = AgentLoop(
        m, toolDispatcher(ScriptedScreen(listOf(Screen("com.home", emptyList()))), utterances = UserUtterances(), phoneCalls = phone),
        "BASE", maxSteps = 20, confirmations = gate)

    @Test fun targetsAcceptOrdinaryNumbersOnly() {
        assertEquals(NUMBER, CallTargets.dialable("138-0013-8000"))
        assertEquals(NUMBER, CallTargets.dialable("138 0013 8000"))
        assertNull("带 * # 的是服务代码", CallTargets.dialable("*#06#"))
        assertNull(CallTargets.dialable("**21*13800138000#"))
        assertNull("太短", CallTargets.dialable("10086"))
        assertNull(CallTargets.dialable("没有号码"))
        assertTrue(CallTargets.saidByUser(NUMBER, listOf(SAID)))
        assertFalse("用户没说过的号码", CallTargets.saidByUser("13900139000", listOf(SAID)))
        assertFalse(CallTargets.saidByUser(NUMBER, null))
    }

    @Test fun confirmAppConstantsAgree() {
        assertEquals(CALL_CONFIRM_APP, ConfirmDecision.CALL_CONFIRM)
    }

    @Test fun cardCarriesNumberAndQuestions() {
        val r = CallTargets.request(NUMBER, PhoneCallTask("确认到岗时间", listOf("两周内能到岗吗？", "接受轮班吗？")))
        assertEquals(IrrevAction.other, r.action)
        assertEquals(NUMBER, r.target)
        assertEquals("确认到岗时间\n1. 两周内能到岗吗？\n2. 接受轮班吗？", r.content)
        assertEquals(CALL_CONFIRM_APP, r.app)
    }

    @Test fun languageFollowsTheQuestionsUnlessGiven() {
        assertEquals(PhoneCallTask.LANG_ZH, PhoneCallTask.inferLanguage("确认到岗时间", listOf("两周内能到岗吗？")))
        assertEquals(PhoneCallTask.LANG_EN, PhoneCallTask.inferLanguage("Phone screen for a forklift operator", listOf("Can you work nights?")))
        assertEquals("夹着英文词的中文任务仍是中文", PhoneCallTask.LANG_ZH, PhoneCallTask.inferLanguage("确认 offer", listOf("接受 base 吗？")))
        val card = CallTargets.request(NUMBER, PhoneCallTask("Phone screen", listOf("Can you work nights?"), language = PhoneCallTask.LANG_EN))
        assertTrue(card.content, card.content!!.endsWith("(English call / 用英语通话)"))
    }

    @Test fun englishCallCarriesItsLanguageToThePhone() = runTest {
        val phone = FakePhone()
        val call = { ModelReply(listOf(Part.ToolCall("e${++seq}", "phone_call_dial",
            """{"number":"$NUMBER","goal":"Phone screen for a forklift operator","questions":["Can you work nights?"]}""")), StopReason.ToolUse, null) }
        val l = loop(FakeModel(call(), call(), answerReply("done")), phone)
        val run = async { l.run("Call the forklift candidate at 138 0013 8000 and screen them in English") }
        advanceUntilIdle()
        l.answerConfirmation(true)
        run.await()
        assertEquals(PhoneCallTask.LANG_EN, phone.dialed.single().second.language)
    }

    @Test fun unknownLanguageIsRejected() = runTest {
        val phone = FakePhone()
        val call = ModelReply(listOf(Part.ToolCall("f${++seq}", "phone_call_dial",
            """{"number":"$NUMBER","goal":"确认到岗时间","questions":["两周内能到岗吗？"],"language":"fr"}""")), StopReason.ToolUse, null)
        val m = FakeModel(call, answerReply("done"))
        loop(m, phone).run(SAID)
        assertEquals("invalid_arguments", m.result(1).s("error"))
        assertTrue(phone.dialed.isEmpty())
    }

    @Test fun dialsOnlyAfterTheUserApprovesThisCall() = runTest {
        val phone = FakePhone()
        val m = FakeModel(dial(), dial(), answerReply("打完了"))
        val l = loop(m, phone)
        val run = async { l.run(SAID) }
        advanceUntilIdle()
        val waiting = l.state.value as TaskState.WaitingConfirmation
        assertEquals(NUMBER, waiting.request.target)
        assertFalse("每一通都问,不提供「本次任务内都允许」", waiting.taskWide)
        assertTrue("同意前不拨", phone.dialed.isEmpty())
        l.answerConfirmation(true)
        run.await()
        assertEquals(listOf(NUMBER), phone.dialed.map { it.first })
        // 同意后回给模型的话要说清电话还没拨(真机上模型拿到通用的那句后没有再拨)
        assertEquals("true", m.result(1).s("approved"))
        assertEquals("false", m.result(1).s("dialed"))
        assertEquals("phone_call_dial", m.result(1).s("next"))
        assertEquals("completed", m.result(2).s("status"))
    }

    @Test fun declineDialsNothing() = runTest {
        val phone = FakePhone()
        val m = FakeModel(dial(), answerReply("没有打"))
        val l = loop(m, phone)
        val run = async { l.run(SAID) }
        advanceUntilIdle()
        assertTrue(l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(false)
        run.await()
        assertTrue(phone.dialed.isEmpty())
    }

    @Test fun approvalDoesNotCarryToADifferentCall() = runTest {
        val phone = FakePhone()
        // 同意的是「确认到岗时间」;模型接着换了要问的事:要重新问用户,不沿用上一次的同意
        val m = FakeModel(dial(), dial(question = "期望薪资多少？"), answerReply("停"))
        val l = loop(m, phone)
        val run = async { l.run(SAID) }
        advanceUntilIdle()
        l.answerConfirmation(true)
        advanceUntilIdle()
        assertTrue("换了问题要再问一次", l.state.value is TaskState.WaitingConfirmation)
        assertTrue(phone.dialed.isEmpty())
        l.answerConfirmation(false)
        run.await()
        assertTrue(phone.dialed.isEmpty())
    }

    @Test fun secondCallAsksAgain() = runTest {
        val phone = FakePhone()
        val m = FakeModel(dial(), dial(), dial(), answerReply("打了一通"))
        val l = loop(m, phone)
        val run = async { l.run(SAID) }
        advanceUntilIdle()
        l.answerConfirmation(true)
        advanceUntilIdle()
        assertEquals(1, phone.dialed.size)
        assertTrue("同一个号码再拨也要再同意", l.state.value is TaskState.WaitingConfirmation)
        l.answerConfirmation(false)
        run.await()
        assertEquals(1, phone.dialed.size)
    }

    @Test fun refusesNumbersTheUserDidNotGive() = runTest {
        val phone = FakePhone()
        val m = FakeModel(dial(number = "13900139000"), dial(number = "112"), dial(number = "*#06#"), answerReply("没有打"))
        loop(m, phone).run(SAID)
        assertTrue(phone.dialed.isEmpty())
        assertEquals("number_not_from_user", m.result(1).s("error"))
        assertEquals("false", m.result(2).s("ok"))
        assertEquals("false", m.result(3).s("ok"))
    }

    @Test fun emergencyNumbersAreRefusedEvenWhenTheUserSaidThem() = runTest {
        val phone = FakePhone()
        val m = FakeModel(dial(number = "110"), answerReply("没有打"))
        loop(m, phone).run("帮我打 110")
        assertTrue(phone.dialed.isEmpty())
        assertEquals("false", m.result(1).s("ok"))
    }

    @Test fun callResultBecomesAFactForTheCheckers() {
        val r = Json.parseToJsonElement("""{"ok":true,"status":"completed","connected":true,"durationSec":94,
            "answers":[{"question":"带过多少人？","status":"answered","points":"8 人","quote":"带过八个人"},
                       {"question":"库存盘点本人负责吗？","status":"unconfirmed","points":"回答含糊"}],
            "calleeQuestions":[{"question":"薪资多少？","answered":false}],"followUp":["回复薪资"],"conclusion":"一项待核实","recordingSaved":true}""").jsonObject
        val text = CallFacts.text(r)!!
        assertTrue(text, "是否接通:是" in text && "通话时长:94 秒" in text)
        assertTrue(text, "问题 1:带过多少人？ —— 已确认；8 人；原话「带过八个人」" in text)
        assertTrue(text, "问题 2:库存盘点本人负责吗？ —— 未确认" in text)
        assertTrue(text, "对方提问:薪资多少？(未答，待回复)" in text)
        assertTrue("没问清的写明了就能交回", "标「未确认」的问题没有问到确切回答，回答里逐题如实写明" in text)
        // 只弹了确认卡、还没拨的结果不记
        assertNull(CallFacts.text(Json.parseToJsonElement("""{"ok":true,"asked":true}""").jsonObject))
        assertNull(CallFacts.text(Json.parseToJsonElement("""{"ok":false,"error":"number_not_from_user"}""").jsonObject))
    }

    private fun endNotDone(msg: String) = ModelReply(listOf(Part.ToolCall("n${++seq}", "end_not_done",
        buildJsonObject { put("message", msg); put("subtype", "interaction_failed") }.toString())), StopReason.ToolUse, null)

    /** 三题问到两题,模型用 end_not_done 收尾(0.7.3.15 真机 interview-1、interview-3):问到的已经交回,不记成失败。 */
    @Test fun endingNotDoneAfterAPartlyAnsweredCallStillDelivers() = runTest {
        suspend fun end(result: String): TaskState {
            val phone = FakePhone(result = result)
            val l = loop(FakeModel(dial(), dial(), endNotDone("两项已确认，库存盘点未确认，没有重拨。")), phone)
            val run = async { l.run(SAID) }
            advanceUntilIdle()
            l.answerConfirmation(true)
            return run.await()
        }
        val partly = end(PARTLY_ANSWERED)
        assertTrue("got $partly", partly is TaskState.Succeeded)
        assertEquals("两项已确认，库存盘点未确认，没有重拨。", (partly as TaskState.Succeeded).answer)
        val missed = end(NO_ANSWER)
        assertTrue("没接通照旧是没办成: $missed", missed is TaskState.Failed)
        val all = end(PARTLY_ANSWERED.replace("unconfirmed", "answered"))
        assertTrue("题都问到了、是别的事没办成: $all", all is TaskState.Failed)
    }

    @Test fun offScreenGrantIsSingleUseAndScopedToCalls() {
        val call = CallTargets.request(NUMBER, PhoneCallTask("确认到岗时间", listOf("两周内能到岗吗？")))
        val gate = ConfirmationGate()
        assertEquals(DeclareResult.Pending, gate.declare(call, call.app)); gate.decide(true, 1)
        assertNull("别的 App 取不走", gate.takeOffScreen("com.other", 2))
        assertEquals(call, gate.takeOffScreen(CALL_CONFIRM_APP, 2))
        assertNull("用过即清", gate.takeOffScreen(CALL_CONFIRM_APP, 2))
        val order = ConfirmationRequest(IrrevAction.order, "订单", "下单", "¥25", "com.shop")
        assertEquals(DeclareResult.Pending, gate.declare(order, order.app)); gate.decide(true, 3)
        assertNull("下单的同意不能拿来拨号", gate.takeOffScreen(CALL_CONFIRM_APP, 4))
    }
}
