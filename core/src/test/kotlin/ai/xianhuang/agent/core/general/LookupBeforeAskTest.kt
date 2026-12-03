package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.agenda.MemoryAgendaStore
import ai.xianhuang.agent.core.agent.AgentLoop
import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.general.LookupBeforeAsk.Kind
import ai.xianhuang.agent.core.memory.MemoryKind
import ai.xianhuang.agent.core.memory.MemorySource
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.memory.memStore
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.Outcome
import ai.xianhuang.agent.core.tool.ToolDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.6.16.2 先查再问:问用户是最后一个迫不得已的事。
 * 现场一:赶车任务直接出决策卡「发车时间大概几点?」,没读安排、记忆、之前几轮,也没去常用的携程看订单。
 * 现场二:叫车任务出决策卡「外卖那单付款成功了吗?」,没看外卖订单状态、也没看支付通知。
 */
class LookupBeforeAskTest {
    private val manual = MemorySource("manual", atMs = 1)
    private var seq = 0

    /** 有安排、记忆、手机屏幕的一套工具(和真机产品路径同样的信息源)。 */
    private fun tools(preference: String? = "用户常用携程买火车票"): ToolDispatcher {
        val mem = memStore().apply { preference?.let { add(MemoryKind.preference, it, listOf("携程"), manual).getOrThrow() } }
        return toolDispatcher(FakeScreen(), memory = mem, utterances = UserUtterances().apply { add("明早赶动车，帮我算几点起床") },
            conversationId = "c1", agendaStore = MemoryAgendaStore())
    }

    private suspend fun ToolDispatcher.call(name: String, args: String) = execute(Part.ToolCall("c${++seq}", name, args), ActionPass())
    private suspend fun ToolDispatcher.ask(q: String, opts: String = """["7:00","8:00","9:00"]""") = call("ask_user", """{"prompt":"$q","options":$opts}""")

    /** 读到一屏订单页(真机上是 phone_observe 读到的)。 */
    private fun ToolDispatcher.sawScreen(text: String, pkg: String) {
        ctx.evidence.observe(Observation(ObsKind.Read, text, source = "phone", place = Place.app(pkg)))
    }

    @Test fun classifiesQuestionsThatCanBeLookedUp() {
        for (q in listOf("外卖那单付款成功了吗？", "票出了没？", "订单现在什么状态？", "你已经付款了吗？")) assertEquals(q, Kind.Status, LookupBeforeAsk.kind(q))
        for (q in listOf("发车时间大概几点？", "你坐哪趟车？", "航班几点起飞？", "从哪个站出发？")) assertEquals(q, Kind.Booked, LookupBeforeAsk.kind(q))
        for (q in listOf("送到哪个地址？", "会议是几点？", "明天几点到公司？")) assertEquals(q, Kind.Fact, LookupBeforeAsk.kind(q))
        // 用户自己的选择、要不要继续,不是查得到的事
        for (q in listOf("要在几点提醒你？", "选哪家？", "要不要继续？", "你想吃辣的还是不辣的？", "发给哪个张伟?")) assertNull(q, LookupBeforeAsk.kind(q))
    }

    /** 赶车:安排、之前几轮、订单都没查就问发车时间 → 退回去先查,不出决策卡;退回里列出没查的。 */
    @Test fun trainDepartureIsNotAskedBeforeLookingUp() = runBlocking {
        val t = tools()
        val r = t.ask("发车时间大概几点？")
        assertNull(r.outcome)
        assertEquals(LookupBeforeAsk.ERROR, r.content["error"]!!.jsonPrimitive.content)
        val unchecked = (r.content["unchecked"] as JsonArray).map { (it as JsonPrimitive).content }
        // 记忆块已在上下文(偏好全量注入)时不要求另查记忆;这里分发器单测没有循环,记忆也算没查
        assertTrue(unchecked.toString(), unchecked.containsAll(listOf("agenda", "memory", "order")))
        assertTrue("提示说明偏好不是订单证据", "not proof of an order" in r.content["message"]!!.jsonPrimitive.content)
    }

    /** 查过安排、记忆、订单页(携程订单读到了)确实还缺时,照常问;退回只有一次。 */
    @Test fun askingIsAllowedAfterTheSourcesWereChecked() = runBlocking {
        val t = tools()
        assertTrue(t.call("plan_add", """{"op":"list"}""").content["ok"]!!.jsonPrimitive.content == "true")
        t.call("memory_search", """{"query":"携程 火车票"}""")
        t.sawScreen("携程旅行 全部订单\n暂无火车票订单", "ctrip.android.view")
        val r = t.ask("发车时间大概几点？")
        assertTrue(r.outcome.toString(), r.outcome is Outcome.Input)
    }

    /** 偏好≠订单证据:记忆里有「常用携程」、查过记忆和安排,但没读到任何订单页,还是不让直接问发车时间。 */
    @Test fun aPreferenceIsNotOrderEvidence() = runBlocking {
        val t = tools()
        t.call("plan_add", """{"op":"list"}""")
        t.call("memory_search", """{"query":"携程"}""")
        // 只打开了携程首页(有「行程」入口),没进订单、行程详情
        t.sawScreen("携程旅行 首页\n酒店 机票 火车票\n行程 我的", "ctrip.android.view")
        val r = t.ask("发车时间大概几点？")
        assertNull(r.outcome)
        assertEquals(listOf("order"), (r.content["unchecked"] as JsonArray).map { (it as JsonPrimitive).content })
    }

    /** 总控补的现场:没看订单状态之前不允许问「付款成功了吗」;读到订单页上的状态后就不必退回。 */
    @Test fun paymentStatusIsNotAskedBeforeReadingTheOrder() = runBlocking {
        val t = tools(preference = null)
        val r = t.ask("外卖那单付款成功了吗？", """["已付款成功","还没付款"]""")
        assertNull(r.outcome)
        assertEquals("status", r.content["kind"]!!.jsonPrimitive.content)
        assertTrue((r.content["unchecked"] as JsonArray).any { (it as JsonPrimitive).content == "order" })

        val t2 = tools(preference = null)
        t2.sawScreen("美团外卖 订单详情\n商家已接单 预计 07:45 送达\n已支付 ¥32.5", "com.sankuai.meituan")
        assertTrue(t2.ask("外卖那单付款成功了吗？", """["已付款成功","还没付款"]""").outcome is Outcome.Input)
    }

    /** 等到的支付通知也算查过订单状态。 */
    @Test fun aWatchedNotificationCountsAsReadingTheOrder() {
        val l = LookupBeforeAsk.Ledger()
        l.noted(ai.xianhuang.agent.core.tool.Verb.PhoneEvent, kotlinx.serialization.json.JsonObject(emptyMap()), ok = true)
        assertTrue(l.has(LookupBeforeAsk.Source.Order))
        // 失败的调用不算查过
        val l2 = LookupBeforeAsk.Ledger()
        l2.noted(ai.xianhuang.agent.core.tool.Verb.MemorySearch, kotlinx.serialization.json.JsonObject(emptyMap()), ok = false)
        assertTrue(!l2.has(LookupBeforeAsk.Source.Memory))
    }

    /** 非出行同样适用:点餐问地址、问会议时间,先查安排和记忆。 */
    @Test fun appliesOutsideTravel() = runBlocking {
        val t = tools(preference = "用户公司地址是张江高科 8 号")
        val addr = t.ask("送到哪个地址？", """["公司","家"]""")
        assertNull(addr.outcome)
        val t2 = tools(preference = null)
        assertNull(t2.ask("会议是几点？", """["9:00","10:00"]""").outcome)
        // 查过安排和记忆后可以问
        val t3 = tools(preference = null)
        t3.call("plan_add", """{"op":"list"}""")
        t3.call("memory_search", """{"query":"会议"}""")
        assertTrue(t3.ask("会议是几点？", """["9:00","10:00"]""").outcome is Outcome.Input)
    }

    /** 用户自己的选择照常问,不退回。 */
    @Test fun choicesAreAskedDirectly() = runBlocking {
        assertTrue(tools().ask("选哪家？", """["A","B"]""").outcome is Outcome.Input)
    }

    /**
     * 主循环里:第一次问被退回、记运行事件 lookup_before_ask,不出卡;模型不查又问第二次时照常出卡(只退回一次,不卡死)。
     * 记忆块已放进上下文的算查过记忆。
     */
    @Test fun loopBouncesOnceAndRecordsAnEvent() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val mem = memStore().apply { add(MemoryKind.preference, "用户常用携程买火车票", listOf("携程"), manual).getOrThrow() }
        val said = UserUtterances()
        val t = toolDispatcher(FakeScreen(), memory = mem, utterances = said, conversationId = "c1", agendaStore = MemoryAgendaStore())
        fun ask(id: String) = ModelReply(listOf(Part.ToolCall(id, "ask_user", """{"prompt":"发车时间大概几点？","options":["7:00","8:00"]}""")), StopReason.ToolUse, null)
        val loop = AgentLoop(FakeModel(ask("q1"), ask("q2"), ai.xianhuang.agent.core.testing.answerReply("好了"), ai.xianhuang.agent.core.testing.answerReply("好了")),
            t, "B", memory = mem, sink = sink)
        val run = async { loop.run("明早赶动车，帮我算几点起床") }
        val waiting = withTimeout(5_000) { loop.state.first { it is TaskState.WaitingInput } } as TaskState.WaitingInput
        assertEquals("发车时间大概几点？", waiting.prompt)
        val bounce = events.filterIsInstance<RunEvent.State>().filter { it.name == "lookup_before_ask" }
        assertEquals(1, bounce.size)
        // 记忆块已在上下文:没查的只剩安排、订单
        assertTrue(bounce.single().detail, bounce.single().detail.startsWith("booked:") && "memory" !in bounce.single().detail && "agenda" in bounce.single().detail)
        loop.answerInput("8:00")
        run.await()
        Unit
    }
}
