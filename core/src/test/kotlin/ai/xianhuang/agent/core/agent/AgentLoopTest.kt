package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.guard.DIAGNOSTIC_VERBS
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelError
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.usage.UsagePurpose
import ai.xianhuang.agent.core.usage.UsageSource
import ai.xianhuang.agent.core.usage.metered
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.testing.ScriptedScreen
import ai.xianhuang.agent.core.testing.Screen
import ai.xianhuang.agent.core.testing.button
import ai.xianhuang.agent.core.testing.label
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.testing.verb
import ai.xianhuang.agent.core.assembly.toolDispatcher

/** 按脚本回复;脚本项是回复或要抛出的异常。 */
/** 当看图模型用时默认按定位准度已验证([groundingVerified]);没验证的情形单独测。 */
class FakeModel(vararg script: Any, private val repeatLast: Boolean = false, contextTokens: Int = 128_000, groundingVerified: Boolean = true,
    undeclaredToolCalls: Boolean = false) : ChatModel {
    override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = contextTokens, reasoning = false, groundingVerified = groundingVerified,
        undeclaredToolCalls = undeclaredToolCalls)
    private val script = script.toMutableList()
    val requests = mutableListOf<List<Message>>()
    val offeredTools = mutableListOf<List<String>>()
    var system: String? = null
    /** 每次请求的工具定义(名字、说明、参数),量常驻提示词有多大用。 */
    val offeredSpecs = mutableListOf<List<ToolSpec>>()

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
        this.system = system
        requests += messages
        offeredTools += tools.map { it.name }
        offeredSpecs += tools
        val next = if (repeatLast && script.size == 1) script[0] else script.removeAt(0)
        if (next is Throwable) throw next
        return next as ModelReply
    }
}

private var callSeq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("call${++callSeq}", name, args)
private fun reply(vararg parts: Part) = ModelReply(parts.toList(), StopReason.ToolUse, null)
private fun tools(vararg calls: Part.ToolCall) = reply(*calls)
private const val DONE = "done"
private fun finish(answer: String = DONE) = ai.xianhuang.agent.core.testing.answerReply(answer)

private fun Message.results() = parts.filterIsInstance<Part.ToolResult>()
private fun Part.ToolResult.json() = Json.parseToJsonElement(content).jsonObject
private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
/** 不抖动的重试:等待正好是退避的上限,虚拟时间可断言。 */
private val FIXED_RETRY = RetryPolicy(jitter = { 1.0 })

@OptIn(ExperimentalCoroutinesApi::class)
class AgentLoopTest {
    /** 只有手机、展开了手机一组之后的系统提示词:几组的入口、交给用户的规矩、手机一段(去掉没提供的工具那几行)。 */
    private fun collapsedPrompt(base: String) = listOf(
        base, ai.xianhuang.agent.core.capability.PromptEnv(setOf("phone_launch_app", "phone_home_screen", "phone_set_alarm", "load_tools"), false).gate(SystemPrompt.read("groups")),
    ).joinToString("\n\n")

    private fun phoneOpenedPrompt(base: String) = listOf(
        base, ai.xianhuang.agent.core.capability.PromptEnv(setOf("phone_launch_app", "phone_home_screen", "phone_set_alarm", "load_tools"), false).gate(SystemPrompt.read("groups")), SystemPrompt.read("handover"),
        SystemPrompt.read("phone").lines().filterNot { "<!-- needs: phone_open_link -->" in it || "<!-- needs: phone_find_visually -->" in it }.joinToString("\n"),
    ).joinToString("\n\n")

    private fun loop(
        model: ChatModel, screen: FakeScreen = FakeScreen(), maxSteps: Int = 60, vision: Boolean = false, sink: RunSink = RunSink.NONE,
        gate: suspend (setWaiting: (TaskState?) -> Unit) -> Unit = {},
    ) = AgentLoop(model, toolDispatcher(screen, vision), "BASE", maxSteps, gate, sink = sink, retry = FIXED_RETRY)

    /** 第一次问模型前记一次开局各段耗时,段名齐全、只记一次(移植 Mika #961;我们没有 stages 一段,多一段 spec)。 */
    @Test fun openingTimingRecordedOnceBeforeFirstCall() = runTest {
        val events = mutableListOf<RunEvent>()
        AgentLoop(FakeModel(tools(call("phone_list_apps")), finish("好了")), toolDispatcher(FakeScreen()), "BASE",
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("看看装了什么")
        val opening = events.filterIsInstance<RunEvent.State>().filter { it.name == AgentLoop.OPENING_STATE }
        assertEquals(1, opening.size)
        assertEquals(listOf("opening", "tools", "apps", "knowledge", "spec", "candidates", "context", "replay", "ask"),
            opening.single().detail.split(",").map { it.substringBefore("=") })
    }

    // 本任务 Token 上限:已报告的输入加输出到了,停在两步之间,像别的上限一样收尾汇报(收尾那一问放行)
    @Test fun taskTokenLimitClosesOutWithAReport() = runTest {
        val raw = FakeModel(tools(call("wait", """{"seconds":0.2}""")).copy(usage = ai.xianhuang.agent.core.model.Usage(3, 2)), finish("做到一半的汇报"))
        val model = raw.metered(UsageSource("p", "P", "m", UsagePurpose.Main), { _, _ -> })
        val events = mutableListOf<RunEvent>()
        val end = loop(model, sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run(RunSpec(RunId("budget"), "t", "test", tokenBudget = 5), RunInbox())
        assertTrue("$end", end is TaskState.Succeeded && "做到一半的汇报" in end.answer)
        assertEquals(2, raw.requests.size)
        assertEquals(5L, (events.first() as RunEvent.TaskStarted).tokenBudget)
        assertTrue(events.any { it is RunEvent.State && it.name == "token_limit" && it.detail == "5" })
        assertTrue(events.any { it is RunEvent.State && it.name == "closeout" && it.detail == "TokenLimit" })
        val notice = raw.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(notice, "points limit" in notice)
    }

    // 收尾那一问也交不出结果时:按 Token 上限落结局,不说成步数用完或模型出错
    @Test fun taskTokenLimitCloseoutWithoutAnAnswerEndsAsTokenLimit() = runTest {
        val raw = FakeModel(tools(call("wait", """{"seconds":0.2}""")).copy(usage = ai.xianhuang.agent.core.model.Usage(3, 2)), reply())
        val model = raw.metered(UsageSource("p", "P", "m", UsagePurpose.Main), { _, _ -> })
        val end = loop(model).run(RunSpec(RunId("budget"), "t", "test", tokenBudget = 5), RunInbox())
        assertTrue("$end", end is TaskState.Failed && end.kind == FailKind.TokenLimit)
    }

    // 不设上限时用多少都照常做
    @Test fun noTokenBudgetKeepsTheOldBehaviour() = runTest {
        val raw = FakeModel(tools(call("wait", """{"seconds":0.2}""")).copy(usage = ai.xianhuang.agent.core.model.Usage(3_000_000, 2_000_000)), finish())
        val model = raw.metered(UsageSource("p", "P", "m", UsagePurpose.Main), { _, _ -> })
        val events = mutableListOf<RunEvent>()
        val end = loop(model, sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run(RunSpec(RunId("free"), "t", "test"), RunInbox())
        assertTrue("$end", end is TaskState.Succeeded)
        assertNull((events.first() as RunEvent.TaskStarted).tokenBudget)
        assertTrue(events.none { it is RunEvent.State && it.name == "token_limit" })
    }

    // 服务商每日上限:请求前就拦下,一次也不发,不收尾(收尾也要发给同一家)
    @Test fun dailyTokenLimitStopsWithoutARequest() = runTest {
        val raw = FakeModel(finish())
        val model = raw.metered(UsageSource("p", "服务商甲", "m", UsagePurpose.Main), { _, _ -> }) {
            throw ModelError.DailyBudgetExceeded(it.providerName, 10_000, 10_000)
        }
        val end = loop(model).run("t")
        assertTrue("$end", end is TaskState.Failed && end.kind == FailKind.TokenLimit && "服务商甲" in end.reason)
        assertEquals(0, raw.requests.size)
    }

    @Test fun discussionToolProposalIsReplacedByDirectAnswer() = runTest {
        val main = FakeModel(tools(call("phone_list_apps")), finish("可以，先讨论具体流程。"))
        val judge = FakeModel(finish("DISCUSS"))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = judge,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("以后可以帮我把内容同步到公众号并发送，对吧？")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, main.requests.size)
        assertTrue(main.offeredTools.first().contains("phone_list_apps"))
        assertTrue(main.offeredTools.last().isEmpty())
        assertTrue(events.none { it is RunEvent.ToolResult })
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "intent_gate" && it.detail == "Discuss" })
    }

    // 判断不出意图(判断模型和兜底的主模型都没给出三个词之一)时照主模型原来的决定执行,不改成文字回答
    @Test fun unclearIntentKeepsProposedTool() = runTest {
        val main = FakeModel(tools(call("phone_list_apps")), finish("我觉得是要操作"), finish())
        val judge = FakeModel(finish("maybe"))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = judge,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("帮我看看装了哪些 App")
        assertTrue(end is TaskState.Succeeded)
        assertTrue(events.filterIsInstance<RunEvent.State>().any { it.name == "intent_gate" && it.detail == "unavailable" })
        assertTrue(events.any { it is RunEvent.ToolResult })
        assertEquals(1, judge.requests.size)
    }

    @Test fun currentLookupStillUsesTool() = runTest {
        val main = FakeModel(tools(call("phone_list_apps")), finish())
        val judge = FakeModel(finish("READ"))
        val events = mutableListOf<RunEvent>()
        val end = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = judge,
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } })
            .run("现在看看装了哪些 App")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, main.requests.size)
        assertTrue(events.any { it is RunEvent.ToolResult && it.tool == "phone_list_apps" })
    }

    @Test fun discussionSkipsMatchingReplayBeforeAnyAction() = runTest {
        val goal = "以后打开备忘录看看，对吧？"
        val route = ai.xianhuang.agent.core.replay.Route("discussion", goal, 0, emptyList(), emptyMap(), emptyList(), lastUsedMs = 0)
        val store = object : ai.xianhuang.agent.core.replay.RouteStore {
            override fun all() = listOf(route)
            override fun put(r: ai.xianhuang.agent.core.replay.Route) = Unit
            override fun remove(id: String) = Unit
            override fun clear() = Unit
            override fun count() = 1
        }
        val picker = FakeModel(finish("{\"route\":1,\"slots\":[]}"))
        val main = FakeModel(finish("可以先讨论。"))
        val judge = FakeModel(finish("DISCUSS"))
        val events = mutableListOf<RunEvent>()
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", intentJudge = judge,
            routes = ai.xianhuang.agent.core.replay.RouteMatcher(picker, store, null),
            flags = SpeedFlags(replay = true),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(goal)
        assertTrue(picker.requests.isEmpty())
        assertTrue(events.none { it is RunEvent.Replay || it is RunEvent.ToolResult })
        assertEquals(1, main.requests.size)
    }

    @Test fun phoneRunRequeriesAcrossScreensAndRecordsEachAction() = runTest {
        val screen = ScriptedScreen(listOf(
            Screen("com.example.app", listOf(button("@e1", "群聊"))),
            Screen("com.example.app", listOf(button("@e1", "消息"))),
            Screen("com.example.app", listOf(label("@e1", "完成"))),
        ))
        var screenshots = 0
        val port = object : ScreenPort by screen {
            override suspend fun screenshotPng(): ByteArray? { screenshots++; return byteArrayOf(1) }
        }
        val events = mutableListOf<RunEvent>()
        val model = FakeModel(reply(call("phone_run", """{"commands":[{"op":"tap","targetText":"群聊"},{"op":"tap","targetText":"消息"}]}""")), finish())
        val end = AgentLoop(model, toolDispatcher(port, inlineScreen = true, recordFrames = true), "BASE", sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
        }).run("打开消息")
        assertTrue(end is TaskState.Succeeded)
        assertEquals(2, model.requests.size)
        assertEquals(2, screen.calls.size)
        assertEquals(0, screenshots)
        assertEquals(2, events.filterIsInstance<RunEvent.ToolResult>().count { it.source == "script" && it.tool == "phone_tap" })
        assertEquals("true", model.requests[1].withoutRuntime().last().results().single().json().s("ok"))
    }

    @Test fun lightStepsOffAlwaysMain() = runTest {
        val main = FakeModel(tools(call("phone_observe")), tools(call("phone_observe")), tools(call("phone_observe")), finish())
        val light = FakeModel()
        val r = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", router = ModelRouter(main, light)).run("t")
        assertTrue(r is TaskState.Succeeded)
        assertEquals(0, light.requests.size)
        assertEquals(4, main.requests.size)
    }

    @Test fun inlineScreenPromptOnlyWhenFlagOn() = runTest {
        val off = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(off, toolDispatcher(FakeScreen()), SystemPrompt.identity()).run("t")
        assertEquals(phoneOpenedPrompt(gatedIdentity()), off.seenPrompt())
        assertTrue("Do not call observe after every" !in off.seenPrompt())
        // 手机一组还收着时没有屏,也就没有动作自带屏幕的说明
        val collapsed = FakeModel(finish())
        AgentLoop(collapsed, toolDispatcher(FakeScreen(), inlineScreen = true), SystemPrompt.identity(), flags = SpeedFlags(inlineScreen = true)).run("t")
        assertTrue("Do not call observe after every" !in collapsed.seenPrompt())
        val on = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(on, toolDispatcher(FakeScreen(), inlineScreen = true), SystemPrompt.identity(),
            flags = SpeedFlags(inlineScreen = true)).run("t")
        assertTrue(on.seenPrompt().startsWith(gatedIdentity()))
        assertTrue("already includes the screen after the action (`screen`: only elements that appeared, disappeared or changed" in on.seenPrompt())
        assertTrue("Do not call observe after every action" in on.seenPrompt())
    }

    @Test fun stuckGuardSeesInlineScreens() = runTest {
        // 不 observe,反复点同一处、画面一直不变:靠动作结果带的屏幕也能认出没进展
        val m = FakeModel(*Array(8) { reply(call("phone_back")) }, finish())
        AgentLoop(m, toolDispatcher(FakeScreen(), inlineScreen = true), "BASE", flags = SpeedFlags(inlineScreen = true)).run("t")
        val seen = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(seen.any { "no_progress" in it })
        // 开关关着、也不 observe:动作自己报的效果(no_effect)也认得出没进展
        val off = FakeModel(*Array(8) { reply(call("phone_back")) }, finish())
        AgentLoop(off, toolDispatcher(FakeScreen()), "BASE").run("t")
        val offSeen = off.requests.last().flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(offSeen.any { "no_progress" in it })
        assertTrue(offSeen.all { "\"kind\":\"no_effect\"" in it || "ok\":true" !in it })
    }

    @Test fun visibleScreensListsUnprunedReads() {
        val calls = listOf(Part.ToolCall("a", "phone_observe", "{}"), Part.ToolCall("b", "phone_tap", "{}"), Part.ToolCall("c", "phone_back", "{}"), Part.ToolCall("d", "phone_observe", "{}"))
        val results = listOf(
            Part.ToolResult("a", """{"ok":true,"snapshotId":"s1","elements":"${HistoryPruner.OMITTED}"}""", false),
            Part.ToolResult("b", """{"ok":true,"screen":{"snapshotId":"s2","full":false,"added":[]}}""", false),
            Part.ToolResult("c", """{"ok":true,"screen":"${HistoryPruner.OMITTED}"}""", false),
            Part.ToolResult("d", """{"ok":true,"snapshotId":"s4","elements":[]}""", false),
        )
        val h = calls.zip(results).flatMap { (c, r) -> listOf(Message(Role.Assistant, listOf(c), Author.Huanger), Message(Role.Tool, listOf(r), Author.Huanger)) }
        assertEquals(setOf("s2", "s4"), visibleReads(h))
    }

    @Test fun batchCountsAsOneStepButEachActionGuarded() = runTest {
        val backs = { n: Int -> call("do_steps", """{"steps":[${List(n) { """{"tool":"phone_back","args":{}}""" }.joinToString(",")}]}""") }
        val m = FakeModel(reply(backs(3)), finish())
        val r = AgentLoop(m, toolDispatcher(FakeScreen().apply { result = ActionResult.Ok(changed = true) }), "BASE", maxSteps = 2, flags = SpeedFlags(batchSteps = true)).run("t")
        // 整批对步数上限只算一步
        assertTrue(r is TaskState.Succeeded)
        // 一次多步跟着有屏幕的组走:手机一组收着时不给,批里的手机动作展开它之后才有
        assertTrue("do_steps" !in m.offeredTools.first())
        assertTrue("do_steps" in m.offeredTools[1])
        val result = m.requests[1].withoutRuntime().last().results().single().json()
        assertEquals("true", result.s("ok"))
        // 跨批累计相同动作也可继续执行
        val m2 = FakeModel(reply(backs(5)), reply(backs(5)), reply(backs(5)), finish())
        val r2 = AgentLoop(m2, toolDispatcher(FakeScreen().also { it.result = ActionResult.Ok(changed = true) }), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue(r2 is TaskState.Succeeded)
        assertEquals(4, m2.requests.size)
    }

    @Test fun batchSubStepsNoticeRepeatedInputWithoutUiProgress() = runTest {
        val typing = call("do_steps", """{"steps":[{"tool":"phone_type_text","args":{"text":"咖啡"}},{"tool":"phone_back","args":{}}]}""")
        val again = call("do_steps", """{"steps":[{"tool":"phone_type_text","args":{"text":"咖啡"}},{"tool":"phone_back","args":{}}]}""")
        val m = FakeModel(reply(typing), reply(again), finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue(m.requests[1].withoutRuntime().last().results().single().json()["advice"] == null)
        assertTrue(m.requests[2].withoutRuntime().last().results().single().json()["advice"] != null)
    }

    @Test fun doStepsAbsentWhenFlagOff() = runTest {
        val m = FakeModel(reply(call("do_steps", """{"steps":[{"tool":"phone_back","args":{}},{"tool":"phone_back","args":{}}]}""")), finish())
        val s = FakeScreen()
        AgentLoop(m, toolDispatcher(s), SystemPrompt.identity()).run("t")
        assertTrue("do_steps" !in m.offeredTools.first())
        assertTrue("do_steps" !in m.seenPrompt())
        assertEquals("unknown_tool", m.requests[1].withoutRuntime().last().results().single().json().s("error"))
        assertTrue(s.calls.isEmpty())
        val on = FakeModel(reply(call("phone_observe")), finish())
        AgentLoop(on, toolDispatcher(FakeScreen()), SystemPrompt.identity(), flags = SpeedFlags(batchSteps = true)).run("t")
        assertTrue("give them in one do_steps call" in on.seenPrompt())
    }

    @Test fun completesWithTextAnswer() = runTest {
        val m = FakeModel(reply(Part.Thinking("t"), Part.Text("看一下"), call("phone_observe")), finish("找到了"))
        val l = loop(m)
        val r = l.run("帮我查")
        ai.xianhuang.agent.core.testing.assertAnswered("找到了", r)
        assertEquals(r, l.state.value)
        // 系统提示词开局定下不变;展开手机一组时它那段说明作为一条消息接进历史
        assertEquals(collapsedPrompt("BASE"), m.system)
        assertTrue(m.requests[1].any { isOpenedNote(it) && SystemPrompt.read("handover").take(60) in (it.parts.first() as Part.Text).text })
        val second = m.requests[1].withoutRuntime()
        assertEquals(Role.User, second[0].role)
        assertEquals("帮我查", (second[0].parts.single() as Part.Text).text)
        // 助手回复原样入历史(含 Thinking 与 ToolCall),然后是一条 Tool 消息。
        assertEquals(Role.Assistant, second[1].role)
        assertTrue(second[1].parts.any { it is Part.Thinking })
        assertEquals(Role.Tool, second[2].role)
        assertEquals("true", second[2].results().single().json().s("ok"))
    }

    @Test fun opaqueToolCallIsReplayed() = runTest {
        val c = Part.ToolCall("x1", "phone_observe", "{}", opaque = "sig")
        val m = FakeModel(reply(c), finish())
        loop(m).run("t")
        assertEquals(c, m.requests[1][1].parts.single())
        assertEquals("x1", m.requests[1][2].results().single().callId)
    }

    @Test fun stopsAtMaxSteps() = runTest {
        val m = FakeModel(tools(call("wait", """{"seconds":0.2}""")), repeatLast = true)
        val r = loop(m, maxSteps = 3).run("t")
        assertTrue(r is TaskState.Failed && "3" in r.reason && r.kind == FailKind.StepLimit)
        // 3 步 + 最后一轮收尾(模型还想 wait,不算数)
        assertEquals(4, m.requests.size)
    }

    private fun waits(n: Int) = (1..n).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray()

    @Test fun finalTurnOffersOnlyReportFailure() = runTest {
        val m = FakeModel(*waits(3), tools(call("end_not_done", """{"message":"查过搜索和主菜单,没有这个菜单"}""")))
        val r = loop(m, maxSteps = 3).run("t")
        assertEquals(TaskState.Failed("查过搜索和主菜单,没有这个菜单", FailKind.GaveUp), r)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        assertTrue(m.offeredTools.first().size > 2)
        val note = (m.requests.last().withoutRuntime().last().parts.single() as Part.Text).text
        assertTrue(note, "out of steps" in note && "in text" in note)
    }

    @Test fun finalTurnTextIsTheAnswer() = runTest {
        ai.xianhuang.agent.core.testing.assertAnswered("查过了,没找到", loop(FakeModel(*waits(3), finish("查过了,没找到")), maxSteps = 3).run("t"))
        // 最后一轮回了空话或又想调别的工具:算步数用完
        val empty = loop(FakeModel(*waits(3), reply(Part.Text(""))), maxSteps = 3).run("t")
        assertTrue("$empty", empty is TaskState.Failed && empty.kind == FailKind.StepLimit)
    }

    @Test fun finalTurnUnreadValueIsLabelledNotRetried() = runTest {
        // 最后一轮没有步数可退回了:没读到过的值直接标成未确认
        val m = FakeModel(*waits(3), finish("结果是 3.6"))
        val r = loop(m, maxSteps = 3).run("t")
        assertEquals(listOf("3.6"), (r as TaskState.Succeeded).unconfirmed)
        assertEquals(4, m.requests.size)
    }

    // 不带调用的回复就是回答,任务结束;不用再提醒
    @Test fun plainTextEndsTheTask() = runTest {
        val m = FakeModel(reply(Part.Text("我想想")), finish())
        ai.xianhuang.agent.core.testing.assertAnswered("我想想", loop(m).run("t"))
        assertEquals(1, m.requests.size)
    }

    @Test fun emptyTextIsNudgedOnceThenFails() = runTest {
        val m = FakeModel(reply(Part.Text("")), reply(Part.Text("  ")))
        val r = loop(m).run("t")
        assertEquals(StopRules.noAnswer(), r)
        val nudge = m.requests[1].withoutRuntime().last()
        assertEquals(Role.User, nudge.role)
        assertTrue("empty" in (nudge.parts.single() as Part.Text).text)
    }

    @Test fun toolTurnResetsEmptyNudge() = runTest {
        val m = FakeModel(reply(Part.Text("")), tools(call("phone_observe")), reply(Part.Text("")), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
    }

    @Test fun onlyFirstToolCallExecuted() = runTest {
        val s = FakeScreen()
        val m = FakeModel(tools(call("phone_tap", """{"x":500,"y":500}"""), call("phone_back")), finish())
        loop(m, s).run("t")
        assertEquals(listOf("tapXY 540 1201"), s.calls)
        val results = m.requests[1].withoutRuntime().last().results()
        assertEquals(2, results.size)
        assertEquals("parallel_tool_call_skipped", results[1].json().s("error"))
        assertTrue(results[1].isError)
        assertFalse(results[0].isError)
    }

    // 一次回复里两个只读可并行的查询(读手机状态)都做,不跳过第二个;点屏幕仍只做第一个(见上一条)
    @Test fun parallelReadOnlyCallsAllRun() = runTest {
        var reads = 0
        val src = ai.xianhuang.agent.core.general.DeviceStatusSource {
            reads++; ai.xianhuang.agent.core.general.DeviceStatusInfo(512_000_000_000, 460_000_000_000, 80, false, null, null, null, null, "wifi", "m", "14")
        }
        val m = FakeModel(tools(call("system_status"), call("system_status")), finish())
        val l = AgentLoop(m, toolDispatcher(FakeScreen(), deviceStatus = src), "BASE", retry = FIXED_RETRY)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("t"))
        assertEquals(2, reads)
        val results = m.requests[1].withoutRuntime().last().results()
        assertEquals(2, results.size)
        assertTrue(results.none { it.isError })
    }

    // 点名 App 的任务开局就展开手机组(缓存前缀第一步就定下);说了用网页的不展开
    @Test fun appTaskPreloadsPhoneGroup() = runTest {
        for ((task, want) in listOf("帮我在美团点个外卖" to true, "用网页看一下知乎热榜" to false, "今天几号" to false)) {
            val events = mutableListOf<RunEvent>()
            AgentLoop(FakeModel(finish()), toolDispatcher(FakeScreen()), "BASE", retry = FIXED_RETRY,
                sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(task)
            val pre = events.filterIsInstance<RunEvent.State>().any { it.name == "tools_preloaded" && it.detail == "phone" }
            assertEquals(task, want, pre)
        }
    }

    /**
     * 0.6.14 重测 A 组 OPPO(run 25qcl4、unw6xc):「帮我比一下京东和淘宝上 AirPods 的价格」模型第一步直接开京东,
     * tools_preloaded 只记了组,证明不了工具给没给。现在开局多记一条:开局给了全文的工具(含 loadedTools)、多副屏比价在不在、会不会拦串行。
     */
    @Test fun preloadEventRecordsLoadedToolsAndParallelCompare() = runTest {
        val host = ai.xianhuang.agent.core.child.PhoneComparisonHost { _, rs -> rs.mapIndexed { i, r ->
            ai.xianhuang.agent.core.child.PhoneComparisonResult(r.packageName, 20 + i,
                ai.xianhuang.agent.core.child.ChildResult(RunId("c$i"), ai.xianhuang.agent.core.child.ChildPhase.Completed, "ok")) } }
        fun details(task: String, withHost: Boolean): List<String> {
            val events = mutableListOf<RunEvent>()
            kotlinx.coroutines.runBlocking {
                AgentLoop(FakeModel(finish()), toolDispatcher(FakeScreen(), runSpec = RunSpec(RunId("p"), task, "conversation"),
                    phoneComparisonHost = host.takeIf { withHost }), "BASE", retry = FIXED_RETRY,
                    sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run(task)
            }
            return events.filterIsInstance<RunEvent.State>().filter { it.name == "tools_preloaded" }.map { it.detail }
        }
        // 开局 load 的少用工具(loadedTools)也进事件:闹钟这类按这句话预加载的
        val alarm = details("帮我设一个明早七点的闹钟", withHost = false).filter { it.startsWith("tools=") }
        assertTrue(alarm.toString(), alarm.any { it.substringAfter("tools=").substringBefore(";").isNotEmpty() })
        val compare = details("帮我比一下京东和淘宝上 AirPods 的价格", withHost = true)
        assertTrue(compare.toString(), "phone" in compare)
        val summary = compare.single { it.startsWith("tools=") }
        assertTrue(summary, summary.substringAfter("tools=").substringBefore(";").split(",").contains("phone_parallel_compare"))
        assertTrue(summary, summary.endsWith(";parallel_compare=offered,redirect"))

        // 没有多屏宿主:不给比价工具,也不拦串行
        val noHost = details("帮我比一下京东和淘宝上 AirPods 的价格", withHost = false).filter { it.startsWith("tools=") }
        assertTrue(noHost.toString(), noHost.none { "phone_parallel_compare," in it || "phone_parallel_compare;" in it || "redirect" in it })
        val oneApp = details("淘宝上这两款耳机哪个便宜：AirPods Pro 2 和 AirPods 4，只看不买", withHost = true).single { it.startsWith("tools=") }
        assertTrue(oneApp, oneApp.endsWith(";parallel_compare=offered"))
    }

    /**
     * 常驻提示词的 token 预算(CI 门槛):开局第一次请求的系统提示词 + 工具定义。纯聊天和点名 App 的手机任务各一档。
     * 0.7.2.7 询问卡(ask_user card=inquiry)占约 60 token,纯聊天档由 4,000 涨到 4,100。
     * 超了说明有人往常驻层塞了东西:能放进技能、按需展开的组或 load_tools 目录的就挪过去;确实要涨就改这里并在提交里写明原因。
     */
    @Test fun alwaysSentPromptStaysWithinTokenBudget() = runTest {
        for ((task, budget) in listOf("今天几号" to 4_250 /* 0.7.2.9 审查修订给开局工具补了付款/移交/结束的例外说明,约 +90 token */, "帮我在美团点个外卖" to 14_000)) {
            val m = FakeModel(finish())
            AgentLoop(m, toolDispatcher(FakeScreen()), SystemPrompt.identity(), retry = FIXED_RETRY).run(task)
            val specs = m.offeredSpecs.first()
            val tokens = TokenEstimate.of(m.system!!) + specs.sumOf { TokenEstimate.of(it.name + it.description + it.parametersJsonSchema) }
            println("always-sent [$task]: $tokens tokens (${specs.size} tools)")
            assertTrue("[$task] always-sent prompt $tokens tokens > budget $budget", tokens <= budget)
        }
    }

    // 计划存在任务里,之后每一步的运行时状态都带着(旧步骤压缩掉了也在)
    @Test fun planIsShownInLaterRuntimeState() = runTest {
        val m = FakeModel(tools(call("update_plan", """{"steps":[{"step":"比较三家","status":"done"},{"step":"下单","status":"in_progress"}]}""")), tools(call("wait", """{"seconds":0.2}""")), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
        val last = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().last { "runtime" in it.text }.text
        assertTrue(last, "[x] 比较三家" in last && "[>] 下单" in last)
    }

    // 0.6.17:每步的运行时状态带用户原话一段(长任务里原话离生成处越来越远);插话后是最新那句加原始要求
    @Test fun runtimeStateQuotesTheUsersRequestEveryStep() = runTest {
        val m = FakeModel(tools(call("wait", """{"seconds":0.1}""")), tools(call("wait", """{"seconds":0.1}""")), finish())
        val words = "帮我比较三家的价格,只看不买,预算两百以内,要今天能送到的"
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run(words))
        for (req in m.requests) {
            val state = req.flatMap { it.parts }.filterIsInstance<Part.Text>().last { "runtime" in it.text }.text
            assertTrue(state, "${ContextBuilder.REQUEST_HEADER}\n\"$words\"" in state)
        }
    }

    @Test fun unknownToolReturnsErrorToModel() = runTest {
        val m = FakeModel(tools(call("fly")), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
        val r = m.requests[1].withoutRuntime().last().results().single()
        assertTrue(r.isError)
        assertEquals("unknown_tool", r.json().s("error"))
    }

    @Test fun authErrorStopsWithReason() = runTest {
        val r = loop(FakeModel(ModelError.Auth())).run("t")
        assertTrue(r is TaskState.Failed && "API Key" in r.reason && r.kind == FailKind.Model)
    }

    @Test fun otherFatalModelErrorsFailWithoutRetry() = runTest {
        for (e in listOf(ModelError.QuotaExceeded(), ModelError.ModelNotFound(), ModelError.ContentRefused())) {
            val m = FakeModel(e, finish())
            val r = loop(m).run("t")
            assertTrue("$e", r is TaskState.Failed && (r as TaskState.Failed).reason.isNotBlank())
            assertEquals(1, m.requests.size)
        }
    }

    @Test fun rateLimitedFollowsRetryAfter() = runTest {
        val m = FakeModel(ModelError.RateLimited(5000), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertEquals(5000, currentTime)
    }

    // 一时的故障(限流、网络、5xx)共用一份重试次数,按指数退避等:1 s、2 s、4 s
    @Test fun transientErrorsShareBoundedBackoff() = runTest {
        val m = FakeModel(ModelError.RateLimited(null), ModelError.Network(), ModelError.Server(503), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertEquals(4, m.requests.size)
        assertEquals(7000, currentTime)

        val always = FakeModel(ModelError.Network(), ModelError.Network(), ModelError.Network(), ModelError.Network(), finish())
        val r = loop(always).run("t")
        assertTrue("$r", r is TaskState.Failed && r.kind == FailKind.Model)
        assertEquals(4, always.requests.size)
    }

    @Test fun serverErrorsRetryOnly5xx() = runTest {
        val down = FakeModel(ModelError.Server(500), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(down).run("t"))
        assertEquals(2, down.requests.size)

        val bad = FakeModel(ModelError.Server(400), finish())
        val r = loop(bad).run("t")
        assertTrue("$r", r is TaskState.Failed && "400" in r.reason)
        assertEquals(1, bad.requests.size)
    }

    // 每次重试都进运行记录:故障名、第几次、等了多久
    @Test fun retriesAreRecorded() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink {
            override fun event(e: RunEvent) { events += e }
            override fun media(mediaId: Int, png: ByteArray) = Unit
        }
        loop(FakeModel(ModelError.Server(502), ModelError.RateLimited(1500), finish()), sink = sink).run("t")
        val retries = events.filterIsInstance<RunEvent.State>().filter { it.name == "model_retry" }.map { it.detail }
        assertEquals(listOf("main server_502 #1 1000ms", "main rate_limited #2 1500ms"), retries)
    }

    // 退避等待中取消任务:不再发请求,任务按取消结束
    @Test fun cancelDuringBackoff() = runTest {
        val m = FakeModel(ModelError.Server(503), finish())
        val l = loop(m)
        val run = async { l.run("t") }
        runCurrent()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(1, m.requests.size)
    }

    @Test fun unexpectedModelExceptionFails() = runTest {
        val l = loop(FakeModel(IllegalStateException("boom")))
        val expected = StopRules.modelFailed(IllegalStateException("boom"))
        assertEquals(TaskState.Failed(StopRules.internalReason(IllegalStateException("boom")), FailKind.Model, FailureCode.Internal("boom")), expected)
        assertEquals(expected, l.run("t"))
        assertEquals(expected, l.state.value)
    }

    @Test fun rateLimitWaitIsCapped() = runTest {
        loop(FakeModel(ModelError.RateLimited(600_000), finish())).run("t")
        assertEquals(30_000, currentTime)
    }

    // 流式回复没收尾连接就断了:回复还没进历史、也没执行工具,原样重发;界面上那半截字在重试前就清掉
    @Test fun streamCutIsRetriedWithoutKeepingPartialText() = runTest {
        lateinit var l: AgentLoop
        val previews = mutableListOf<String?>()
        val requests = mutableListOf<List<Message>>()
        fun preview() = (l.state.value as? TaskState.Running)?.preview
        val model = object : StreamingChatModel {
            override val capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = error("应走流式")
            override suspend fun completeStreaming(
                system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
            ): ModelReply {
                requests += messages
                if (requests.size == 1) {
                    onText("半句")
                    previews += preview()
                    throw ModelError.StreamCut()
                }
                previews += preview()
                onText(DONE)
                return finish()
            }
        }
        l = AgentLoop(model, toolDispatcher(FakeScreen()), "BASE", retry = FIXED_RETRY, streamReplies = true)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("t"))
        assertEquals(listOf("半句", null), previews)
        assertEquals(2, requests.size)
        assertEquals(requests[0], requests[1])
        assertEquals(1000, currentTime)
    }

    @Test fun networkErrorRetriesAfterOneSecond() = runTest {
        val m = FakeModel(ModelError.Network(), finish())
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, loop(m).run("t"))
        assertEquals(1000, currentTime)
    }

    @Test fun reportFailureEndsFailedWithMessage() = runTest {
        val r = loop(FakeModel(tools(call("end_not_done", """{"message":"没有库存"}""")))).run("t")
        assertEquals(TaskState.Failed("没有库存", FailKind.GaveUp), r)
    }

    @Test fun givingUpInOpenAppIsNudgedToHandOverOnce() = runTest {
        val events = mutableListOf<RunEvent>()
        val m = FakeModel(
            tools(call("phone_launch_app", """{"package":"com.x"}""")),
            tools(call("end_not_done", """{"message":"发不出消息"}""")),
            tools(call("end_not_done", """{"message":"还是发不出消息"}""")),
        )
        val r = loop(m, sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("t")
        assertEquals(TaskState.Failed("还是发不出消息", FailKind.GaveUp), r)
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "handoff_nudged" })
        val nudge = m.requests[2].flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        assertTrue(nudge.toString(), nudge.any { "hand_to_user" in it })
    }

    @Test fun givingUpWithoutOpenScreenIsNotNudged() = runTest {
        val events = mutableListOf<RunEvent>()
        val r = loop(FakeModel(tools(call("end_not_done", """{"message":"没有库存"}"""))),
            sink = object : RunSink { override fun event(e: RunEvent) { events += e } }).run("t")
        assertEquals(TaskState.Failed("没有库存", FailKind.GaveUp), r)
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "handoff_nudged" })
    }

    @Test fun cancelEndsWithCancelled() = runTest {
        val l = loop(FakeModel(tools(call("hand_to_user", """{"reason":"other","message":"m"}"""))))
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
        assertEquals(TaskState.Cancelled, l.state.value)
    }

    @Test fun cancelDuringModelCall() = runTest {
        val hang = object : ChatModel {
            override val capabilities = Capabilities(true, false, 1000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply = awaitCancellation()
        }
        val l = loop(hang)
        val run = async { l.run("t") }
        advanceUntilIdle()
        l.cancel()
        assertEquals(TaskState.Cancelled, run.await())
    }

    @Test fun gateIsCalledBeforeWritingTools() = runTest {
        val s = FakeScreen()
        val open = CompletableDeferred<Unit>()
        var gates = 0
        val m = FakeModel(tools(call("phone_observe")), tools(call("phone_tap", """{"x":1,"y":1}""")), finish())
        val l = loop(m, s) { gates++; open.await() }
        val run = async { l.run("t") }
        advanceUntilIdle()
        // observe 不经过 gate;tap 前 gate 挂起,tap 尚未执行。
        assertEquals(1, gates)
        assertTrue(s.calls.isEmpty())
        open.complete(Unit)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals(1, s.calls.size)
        assertEquals(1, gates) // finish 不是写操作
    }

    @Test fun gateReportsWaitingUnlockThenRunning() = gateReports(TaskState.Held(GateReason("waiting_unlock")), clearWithNull = true)

    @Test fun gateReportsPausedAndRunningIsRestoredWithoutNull() = gateReports(TaskState.Held(GateReason("paused", "手机被拿走", resumable = true)), clearWithNull = false)

    /** 挂起期间对外是 gate 报告的状态;放行后(无论是否传 null)执行工具时已恢复 Running。 */
    private fun gateReports(waiting: TaskState, clearWithNull: Boolean) = runTest {
        val open = CompletableDeferred<Unit>()
        var stateDuringTap: TaskState? = null
        lateinit var l: AgentLoop
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun tapXY(x: Int, y: Int): ActionResult {
                stateDuringTap = l.state.value
                return ActionResult.Ok()
            }
        }
        val m = FakeModel(reply(Part.Text("点一下"), call("phone_tap", """{"x":1,"y":1}""")), finish())
        l = AgentLoop(m, toolDispatcher(screen), "B", gate = { setWaiting ->
            setWaiting(waiting)
            open.await()
            if (clearWithNull) setWaiting(null)
        })
        val run = async { l.run("t") }
        advanceUntilIdle()
        assertEquals(waiting, l.state.value)
        assertNull(stateDuringTap)
        open.complete(Unit)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, run.await())
        assertEquals(TaskState.Running(1, "点一下", "phone_tap", narration = "点一下"), stateDuringTap)
    }

    @Test fun repeatedTapWithProgressCanExceedOldStepLimit() = runTest {
        // 画面持续变化时，相同动作可超过旧的 60 步上限
        val s = FakeScreen().apply { result = ActionResult.Ok(changed = true) }
        val m = FakeModel(*(1..65).map { tools(call("phone_tap", """{"x":105,"y":106}""")) }.toTypedArray(), finish())
        loop(m, s, maxSteps = Int.MAX_VALUE).run("t")
        assertEquals(65, s.calls.size)
    }

    @Test fun typingTheSameQueryAgainSuggestsReportFailure() = runTest {
        val m = FakeModel(
            tools(call("phone_type_text", """{"text":"回溯"}""")), tools(call("phone_type_text", """{"text":"时光"}""")),
            tools(call("phone_type_text", """{"text":" 回溯 ","ref":"@e2","snapshotId":"s9"}""")), finish(),
        )
        loop(m).run("t")
        assertNull(m.requests[1].withoutRuntime().last().results().single().json()["advice"])
        assertNull(m.requests[2].withoutRuntime().last().results().single().json()["advice"])
        val again = m.requests[3].withoutRuntime().last().results().single().json()
        assertTrue(again.s("advice"), "回溯" in again.s("advice") && "end_not_done" in again.s("advice"))
    }

    @Test fun sameQueryInAnotherAppIsNotARepeat() = runTest {
        val pkgs = ArrayDeque(listOf("com.a", "com.b"))
        val s = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot() = ScreenSnapshot("s${pkgs.size}", pkgs.removeFirst(), emptyList(), 1080, 2400)
        }
        val m = FakeModel(
            tools(call("phone_observe")), tools(call("phone_type_text", """{"text":"天气"}""")),
            tools(call("phone_observe")), tools(call("phone_type_text", """{"text":"天气"}""")), finish(),
        )
        AgentLoop(m, toolDispatcher(s), "BASE").run("t")
        assertNull(m.requests[4].withoutRuntime().last().results().single().json()["advice"])
    }

    @Test fun repeatedPasswordIsNeverEchoedInAdvice() = runTest {
        val s = FakeScreen().apply { result = ActionResult.Ok(secret = true) }
        val m = FakeModel(tools(call("phone_type_text", """{"text":"pw123456"}""")), tools(call("phone_type_text", """{"text":"pw123456"}""")), finish())
        loop(m, s).run("t")
        assertNull(m.requests[2].withoutRuntime().last().results().single().json()["advice"])
    }

    @Test fun progressCheckSuggestsGivingUpHonestlyHalfwayThrough() = runTest {
        // 每步不同的等待,不会触发重复保护
        val m = FakeModel(*(1..20).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray())
        loop(m, maxSteps = 20).run("t")
        fun notes(i: Int) = m.requests[i].filter { it.role == Role.User }.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
        // requests[i] 是第 i+1 步发出的请求:用掉 10 步之前没有提醒,用掉 10 步、15 步时各出现一次
        assertTrue(notes(9).none { "end_not_done" in it })
        val half = notes(10).filter { "end_not_done" in it }
        assertEquals(1, half.size)
        assertTrue(half.single(), "10 of 20" in half.single())
        assertEquals(1, notes(14).count { "end_not_done" in it })
        assertEquals(2, notes(15).count { "end_not_done" in it })
    }

    @Test fun giveUpRemindersTellAnAnswerFromAFailure() = runTest {
        // 要的结果缺了要用的功能、条目或值是做不成;只有问「有没有」的题,App 的搜索明确说没有才是答案,直接回答并引用读到的原文
        fun separates(s: String) = "feature" in s && "end_not_done" in s && "yes/no question about whether something exists" in s && "definitive" in s
        val taps = mutableListOf<Any>()
        repeat(6) { taps += tools(call("phone_tap", """{"x":105,"y":106}""")) }
        taps += finish()
        val m = FakeModel(*taps.toTypedArray())
        loop(m, FakeScreen().apply { result = ActionResult.Ok(changed = true) }).run("t")
        assertNull(m.requests[6].withoutRuntime().last().results().single().json()["advice"])

        val typed = FakeModel(tools(call("phone_type_text", """{"text":"张三"}""")), tools(call("phone_type_text", """{"text":"张三"}""")), finish())
        loop(typed).run("t")
        assertNull(typed.requests[2].withoutRuntime().last().results().single().json()["advice"])

        val w = FakeModel(*(1..11).map { tools(call("wait", """{"seconds":${1 + it / 10.0}}""")) }.toTypedArray(), finish())
        loop(w, maxSteps = 20).run("t")
        val check = w.requests[10].filter { it.role == Role.User }.flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }
            .single { "Progress check" in it }
        assertTrue(check, separates(check))
    }

    @Test fun unchangedElementListTripsNoProgress() = runTest {
        // FakeScreen 每次返回相同元素:动作后再看画面不变即无进展。
        var i = 0
        val script = mutableListOf<Any>(tools(call("phone_observe")))
        repeat(12) {
            script += tools(call("phone_tap", """{"x":${(i++) * 80},"y":10}"""))
            script += tools(call("phone_observe"))
        }
        val r = loop(FakeModel(*script.toTypedArray())).run("t")
        assertTrue("$r", r is TaskState.Failed && "no_progress" in r.reason)
    }

    @Test fun visibleButUnreadableTreeStopsAfterThreeNoEffectTaps() = runTest {
        val s = object : ScreenPort by FakeScreen() {
            private val empty = ScreenSnapshot("visible", "com.example", emptyList(), 1080, 2400)
            override suspend fun snapshot() = empty
            override suspend fun peek() = empty
        }
        val m = FakeModel(*(1..4).map { tools(call("phone_tap", """{"x":500,"y":500,"target":"中间的开始按钮"}""")) }.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(s), "BASE", retry = FIXED_RETRY).run("t")
        assertTrue("$r", r is TaskState.Failed && r.kind == FailKind.Guard)
        assertTrue("$r", r is TaskState.Failed && "无法确认操作是否生效" in r.reason)
        // 0732 修法 H3:叫停后多一次只许写小结的收尾请求;收尾又调了操作工具 → 仍按守卫原因结束
        assertEquals(4, m.requests.size)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
    }

    /** 0732 修法 H3:守卫叫停后给模型一次只许写小结的机会,小结带出去;收尾提醒里说明是守卫叫停和原因。 */
    @Test fun guardStopGetsOneSummaryOnlyCloseout() = runTest {
        val s = object : ScreenPort by FakeScreen() {
            private val empty = ScreenSnapshot("visible", "com.example", emptyList(), 1080, 2400)
            override suspend fun snapshot() = empty
            override suspend fun peek() = empty
        }
        val summary = "点了三次开始按钮,画面都没变化,没能确认开始;停在首页。"
        val m = FakeModel(*(1..3).map { tools(call("phone_tap", """{"x":500,"y":500,"target":"中间的开始按钮"}""")) }.toTypedArray(), finish(summary))
        val r = AgentLoop(m, toolDispatcher(s), "BASE", retry = FIXED_RETRY).run("t")
        assertEquals(4, m.requests.size)
        val notice = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().map { it.text }.single { "operation guard stopped" in it }
        assertTrue(notice, "无法确认操作是否生效" in notice)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        // P1(R1-05):守卫叫停后的收尾回了文字也记受阻没办成(以前记成办完),那段话照样给用户看
        assertTrue("$r", r is TaskState.Failed && r.reason == summary && r.kind == FailKind.Guard && r.stop == StopKind.Guard)
    }

    @Test fun screenshotsFollowToolResultsWhenVisionOn() = runTest {
        val m = FakeModel(tools(call("phone_observe")), finish())
        loop(m, vision = true).run("t")
        val msgs = m.requests[1]
        assertEquals(Role.Tool, msgs[2].role)
        assertEquals(Role.User, msgs[3].role)
        assertTrue(msgs[3].parts.any { it is Part.Image })

        val noVision = FakeModel(tools(call("phone_observe")), finish())
        loop(noVision).run("t")
        assertEquals(3, noVision.requests[1].withoutRuntime().size)
    }

    @Test fun recalledScreenshotsAreSentAsImagesAndCountAsNew() = runTest {
        val recall = call("view_past_screens", """{"ids":[1]}""")
        val m = FakeModel(*Array(4) { tools(call("phone_observe")) }, tools(recall), finish())
        loop(m, vision = true).run("t")
        val msgs = m.requests[5].withoutRuntime()
        val at = msgs.indexOfFirst { it.parts.any { p -> p is Part.ToolResult && p.callId == recall.id } }
        val after = msgs[at + 1]
        assertEquals(Role.User, after.role)
        assertEquals(1, after.parts.count { it is Part.Image })
        assertTrue(after.parts.any { it is Part.Text && "earlier" in it.text })
        // 回看补发的那张是最新的画面,留着;裁剪线还没前移(5 次往返),之前读屏的图也都在
        assertEquals(4, msgs.take(at).sumOf { msg -> msg.parts.count { it is Part.Image } })

        val text = FakeModel(tools(call("phone_observe")), tools(call("view_past_screens", """{"ids":[1]}""")), finish())
        loop(text).run("t")
        val last = text.requests[2]
        assertTrue(last.none { msg -> msg.parts.any { it is Part.Image } })
        assertTrue("elementsText" in last.withoutRuntime().last().results().single().content)
        // 回看是只读的诊断类工具,不算动作
        assertTrue(verb("view_past_screens") in DIAGNOSTIC_VERBS)
    }

    @Test fun runningStateCarriesStepAndNote() = runTest {
        val seen = mutableListOf<TaskState>()
        lateinit var l: AgentLoop
        val inner = FakeModel(reply(Part.Text("打开设置"), call("phone_observe")), finish())
        val spy = object : ChatModel by inner {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                seen += l.state.value
                return inner.complete(system, messages, tools)
            }
        }
        l = AgentLoop(spy, toolDispatcher(FakeScreen()), "B")
        l.run("t")
        assertEquals(TaskState.Running(1, ""), seen[0])
        assertEquals(TaskState.Running(2, "打开设置"), seen[1])
    }

    private fun distinctWaits(n: Int, from: Int = 1) = (from until from + n).map { tools(call("wait", """{"seconds":${it / 10.0}}""")) }

    @Test fun contextTooLongRetriesOnceCompressed() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val script = distinctWaits(10) + ModelError.ContextTooLong() + distinctWaits(1, from = 11) + finish()
        val m = FakeModel(*script.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60, sink = sink).run("t")
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, r)
        // 第 11 次调用报超长,压得更狠后重试一次:留最近 6 次往返,之前的 4 次折成摘要
        assertEquals(13, m.requests.size)
        assertEquals(21, m.requests[10].withoutRuntime().size)
        val retried = m.requests[11].withoutRuntime()
        assertEquals(1 + 1 + 6 * 2, retried.size)
        val summary = retried[1].plainText()
        assertTrue(summary, summary.startsWith(ContextCompressor.HEADER) && "Step 4 wait(0.4) → applied" in summary && "Step 5 " !in summary)
        // 之后只追加:压缩的结果原样在前,多一次往返接在后面
        assertEquals(1 + 1 + 7 * 2, m.requests[12].withoutRuntime().size)
        assertEquals(retried, m.requests[12].withoutRuntime().take(retried.size))
        assertEquals(listOf(4), events.filterIsInstance<RunEvent.Compressed>().map { it.foldedSteps })

        // 压过还超长就失败,不再重试
        val again = FakeModel(*distinctWaits(10).toTypedArray(), ModelError.ContextTooLong(), ModelError.ContextTooLong())
        val failed = loop(again).run("t")
        assertTrue(failed is TaskState.Failed && failed.kind == FailKind.Model)
        assertEquals(12, again.requests.size)
    }

    @Test fun secondContextTooLongAfterAggressiveCompactionRecompacts() = runTest {
        // 狠压缩之后又跑了几步再次超长:从完整历史重新狠压一次再发,任务照常完成
        val script = distinctWaits(10) + ModelError.ContextTooLong() + distinctWaits(4, from = 11) + ModelError.ContextTooLong() +
            distinctWaits(1, from = 15) + finish()
        val m = FakeModel(*script.toTypedArray())
        val r = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60).run("t")
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, r)
        val overflowed = m.requests[15].withoutRuntime()
        val retried = m.requests[16].withoutRuntime()
        assertTrue("${retried.size} < ${overflowed.size}", retried.size < overflowed.size)
        val summary = retried[1].plainText()
        assertTrue(summary, summary.startsWith(ContextCompressor.HEADER) && "Step 8 " in summary && "Step 9 " !in summary)
    }

    @Test fun contextTooLongWithNothingToFoldFailsWithoutResending() = runTest {
        val m = FakeModel(*distinctWaits(3).toTypedArray(), ModelError.ContextTooLong(), finish())
        val r = loop(m).run("t")
        assertTrue(r is TaskState.Failed && r.kind == FailKind.Model)
        assertEquals(4, m.requests.size)
    }

    @Test fun compressedEventOnlyWhenFoldingChanges() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        // 上下文很小:基础提示词和工具定义就超出触发点,压到最轻也回不到触发点以下,每多一次往返就多折一步;
        // 之后一轮回了空话(被提醒一次),折叠数不变,不再记事件
        val m = FakeModel(*distinctWaits(13).toTypedArray(), reply(Part.Text("")), finish(), contextTokens = 100)
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", 60, sink = sink).run("t")
        assertEquals(15, m.requests.size)
        assertEquals((1..12).toList(), events.filterIsInstance<RunEvent.Compressed>().map { it.foldedSteps })
    }

    @Test fun longTaskStaysUnderBudget() = runTest {
        // 每次读屏约 6000 字;60 步,上下文 32000 token:每次发出的消息估算(乘还没校准时的比值)不超过可用窗口
        var n = 0
        val screen = object : ScreenPort by FakeScreen() {
            override suspend fun snapshot(): ScreenSnapshot {
                n++
                val els = (1..40).map { UiElement("@e$it", "text", "第${n}次读屏的第${it}项" + "字".repeat(140), 10, 10, listOf(0, 0, 9, 9), null, false, false, false) }
                return ScreenSnapshot("snap$n", "com.x", els, 1080, 2400)
            }
        }
        // 两种读屏交替,避免触发重复操作保护
        val script = (1..59).map { tools(call(if (it % 2 == 1) "phone_observe" else "phone_list_elements")) } + finish()
        val m = FakeModel(*script.toTypedArray(), contextTokens = 32_000)
        val l = AgentLoop(m, toolDispatcher(screen), "BASE", 60)
        ai.xianhuang.agent.core.testing.assertAnswered(DONE, l.run("长任务"))
        assertEquals(60, m.requests.size)
        val observation = m.requests[1][2].results().single().content
        assertTrue("observation should be about 6000+ chars, was ${observation.length}", observation.length >= 6000)
        val worst = m.requests.maxOf { TokenEstimate.of(it) }
        assertTrue("sent about $worst tokens", worst * ContextCompressor.UNCALIBRATED_SCALE <= ContextLimits.of(32_000).usable)
        // 只裁旧读屏已经超出预算(压缩器只在超出时才折叠),折叠后回到预算内
        assertTrue(m.requests.last().any { msg -> msg.plainText().startsWith(ContextCompressor.HEADER) })
    }

    @Test fun priorTurnsPrecedeTask() = runTest {
        val m = FakeModel(finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("再查一次", listOf(Turn("查天气", "晴", "succeeded")))
        val first = m.requests[0].withoutRuntime()
        assertEquals(2, first.size)
        assertEquals(Role.User, first[0].role)
        assertTrue("查天气" in (first[0].parts.single() as Part.Text).text)
        assertEquals("再查一次", (first[1].parts.single() as Part.Text).text)

        val none = FakeModel(finish())
        AgentLoop(none, toolDispatcher(FakeScreen()), "BASE").run("单独的任务")
        assertEquals(1, none.requests[0].withoutRuntime().size)
    }

    @Test fun loopIsAppendOnlyBelowTheThreshold() = runTest {
        val m = FakeModel(*Array(12) { tools(call("phone_observe")) }, finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("t")
        fun omitted(ms: List<Message>) = ms.flatMap { it.results() }.count { HistoryPruner.OMITTED in it.content }
        // 没越过压缩触发点:旧读屏一次也不裁,每次请求都是下一次的前缀
        assertTrue(m.requests.all { omitted(it) == 0 })
        m.requests.zipWithNext().forEach { (a, b) -> assertEquals(a, b.subList(0, a.size)) }
    }
}
