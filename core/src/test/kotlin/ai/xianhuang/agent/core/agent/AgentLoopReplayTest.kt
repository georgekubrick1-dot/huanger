package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.replay.Events
import ai.xianhuang.agent.core.replay.MemRoutes
import ai.xianhuang.agent.core.replay.Notes
import ai.xianhuang.agent.core.replay.PagedScreen
import ai.xianhuang.agent.core.replay.RouteMatcher
import ai.xianhuang.agent.core.replay.ui
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.verify.Verifier
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ai.xianhuang.agent.core.assembly.toolDispatcher

class AgentLoopReplayTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("m${++seq}", name, args)), StopReason.ToolUse, null)
    private fun text(s: String) = ModelReply(listOf(Part.Text(s)), StopReason.EndTurn, null)
    private val finish = text("写好了,屏上有新笔记")
    private val pick = """{"route": 1, "slots": ["今天天气不错"]}"""
    private val pass = """{"checks": [{"criterion": "t", "status": "met", "quote": "新笔记"}], "verdict": "pass", "reason": "屏上有"}"""
    private val goal = "在备忘录里写今天天气不错"

    private class Run(val sink: Events, val main: FakeModel, val store: MemRoutes, val screen: ScreenPort)

    private fun run(
        screen: ScreenPort = Notes.screen(), store: MemRoutes = MemRoutes(Notes.route()), main: FakeModel = FakeModel(finish),
        matcher: ChatModel = FakeModel(text(pick)), flags: SpeedFlags = SpeedFlags(replay = true), verifier: Verifier? = null,
        task: String = goal,
        /** 交出回答后判的结局(产品里在结果交给用户之后才判);路线只在办成时记成功。 */
        outcome: RunOutcome = RunOutcome.Done,
    ): Run {
        val sink = Events()
        runBlocking {
            val agent = AgentLoop(main, toolDispatcher(screen), "BASE", sink = sink, flags = flags, verifier = verifier,
                routes = RouteMatcher(matcher, store, null))
            agent.run(task)
            agent.noteOutcome(outcome)
        }
        return Run(sink, main, store, screen)
    }

    /** 交还时补进对话的全部文字:说明、以及读屏那对调用的结果。 */
    private fun firstPrompt(r: Run) = r.main.requests.first().drop(1).flatMap { it.parts }.joinToString("") {
        when (it) {
            is Part.Text -> it.text
            is Part.ToolResult -> it.content
            else -> ""
        }
    }

    @Test fun goalsThatNameTheWebAreNotReplayed() {
        val matcher = FakeModel(text(pick))
        val r = run(matcher = matcher, task = "用网页$goal")
        assertTrue(r.sink.all.filterIsInstance<RunEvent.Replay>().isEmpty())
        assertTrue(matcher.requests.isEmpty())
    }

    @Test fun divergedHandsBackWithSummaryAndFullScreen() {
        val s = Notes.screen()
        s.pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false))
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("1 of 3 steps were run automatically, following a way that worked before"))
        assertTrue(msg, msg.contains("1. phone_launch_app com.notes"))
        assertTrue(msg, msg.contains("Step 2 expected"))
        assertTrue(msg, msg.contains("请先登录"))
        // 带着一份全量读屏(编号与 snapshotId),模型可直接接着做
        assertTrue(msg, msg.contains("\"snapshotId\"") && msg.contains("\"ref\":\"@e4\""))
        // 读屏是一对调用与结果(助手的调用在前,结果紧跟),各家接口的配对要求都满足
        val h = r.main.requests.first().withoutRuntime()
        val callAt = h.indexOfFirst { m -> m.role == Role.Assistant && m.parts.any { it is Part.ToolCall && it.id == "replay_handback" && it.name == "phone_list_elements" } }
        assertTrue(callAt > 0)
        assertEquals("replay_handback", (h[callAt + 1].parts.single() as Part.ToolResult).callId)
        assertEquals(callAt + 2, h.size)
        assertEquals(listOf(true, false), r.sink.all.filterIsInstance<RunEvent.Replay>().map { it.matched })
        assertEquals(1, r.store.m["r1"]!!.consecutiveMisses)
        assertFalse(r.store.m["r1"]!!.disabled)
    }

    @Test fun executedButUnchangedStepToldToModel() {
        val s = Notes.screen().apply { links.clear() }
        val msg = firstPrompt(run(screen = s))
        assertTrue(msg, msg.contains("Step 2 was run, but the expected change did not show"))
    }

    @Test fun unreadableHandbackScreenStillContinues() {
        val s = Notes.screen().apply { failReads = true }
        val r = run(screen = s)
        val msg = firstPrompt(r)
        assertTrue(msg, msg.contains("The current screen could not be read"))
        assertEquals("succeeded", r.sink.all.filterIsInstance<RunEvent.TaskEnded>().single().outcome)
    }

    @Test fun completedStillRequiresAnAnswer() {
        // 走完了也要模型自己回答;回答核实过才算路线的一次成功:这个回答引用的「新笔记」读到过(字面核对对上了,不用另请核查)
        val ok = run(main = FakeModel(text("写好了,在「新笔记」里")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(firstPrompt(ok).contains("All steps of the earlier way of doing this were run"))
        assertEquals(1, ok.main.requests.size)
        assertTrue(ok.sink.all.none { it is RunEvent.Verifier })
        assertEquals(1, ok.store.m["r1"]!!.successes)

        val gaveUp = run(main = FakeModel(call("end_not_done", """{"message":"没写上"}""")), verifier = Verifier(FakeModel(text(pass)), null))
        assertTrue(gaveUp.sink.all.none { it is RunEvent.Verifier })
        assertEquals(0, gaveUp.store.m["r1"]!!.successes)

        // 回答里没有可核对的值、也没请核查:判下来办成就记成功(学习看结局,不看核查)
        assertEquals(1, run().store.m["r1"]!!.successes)
        // 核对过却没对上(退回一次后仍标成未确认):不记成功
        val doubtful = run(main = FakeModel(text("写好了,在「旧草稿 42 号」里"), text("写好了,在「旧草稿 42 号」里")))
        assertEquals(0, doubtful.store.m["r1"]!!.successes)
    }

    @Test fun routeSuccessOnlyWhenJudgedDone() {
        // 回答核实过,但判下来只办了一部分、没办成或没判成:都不记成功
        for (o in listOf(RunOutcome.Partial, RunOutcome.NotPossible, RunOutcome.Unknown)) {
            val r = run(main = FakeModel(text("写好了,在「新笔记」里")), verifier = Verifier(FakeModel(text(pass)), null), outcome = o)
            assertEquals(o.wire, 0, r.store.m["r1"]!!.successes)
        }
    }

    @Test fun twoMissesAtSameStepDisableRoute() {
        val store = MemRoutes(Notes.route())
        fun broken() = Notes.screen().apply { pages["home"] = listOf(ui("@e4", "text", "请先登录", listOf(0, 0, 999, 60), clickable = false)) }
        run(screen = broken(), store = store)
        assertFalse(store.m["r1"]!!.disabled)
        run(screen = broken(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        // 停用之后不再是候选:匹配模型不会被调用
        val m = FakeModel()
        run(store = store, matcher = m)
        assertTrue(m.requests.isEmpty())
    }

    @Test fun replayOffNoMatcherCall() {
        val m = FakeModel()
        val r = run(matcher = m, flags = SpeedFlags.OFF)
        assertTrue(m.requests.isEmpty())
        assertTrue(r.sink.all.none { it is RunEvent.Replay })
        assertTrue((r.screen as PagedScreen).typed.isEmpty())
    }

    @Test fun noModelCallsDuringReplay() {
        val s = Notes.screen()
        var typedWhenFirstAsked: List<String>? = null
        // 主模型一被调用就记下当时端口收到的输入:回放全程不碰主模型
        val main = object : ChatModel by FakeModel() {
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (typedWhenFirstAsked == null) typedWhenFirstAsked = s.typed.toList()
                return finish
            }
        }
        val sink = Events()
        val matcher = FakeModel(text(pick))
        runBlocking {
            AgentLoop(main, toolDispatcher(s), "BASE", sink = sink, flags = SpeedFlags(replay = true),
                routes = RouteMatcher(matcher, MemRoutes(Notes.route()), null)).run(goal)
        }
        assertEquals(listOf("今天天气不错"), typedWhenFirstAsked)
        assertEquals(1, matcher.requests.size)
        val firstReply = sink.all.indexOfFirst { it is RunEvent.ModelReply }
        assertTrue(sink.all.withIndex().filter { it.value is RunEvent.Replay }.all { it.index < firstReply })
    }

    @Test fun tm4ReplayLookupRecordsMissFullAndNoneInUsageStats() {
        // 1. 开局开了 replay 但本机无匹配路线:记 replay_lookup,UsageStats v2 上报 replay=miss
        val missRun = run(store = MemRoutes(), matcher = FakeModel(text("""{"route": 0}""")))
        assertTrue(missRun.sink.all.any { it is RunEvent.State && it.name == ai.xianhuang.agent.core.rules.ReplayUse.EVENT })
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.MISS, ai.xianhuang.agent.core.rules.ReplayUse.of(missRun.sink.all))
        val missBody = ai.xianhuang.agent.core.rules.UsageStats.body(missRun.sink.all, "test", 150, { _, _ -> false }, v2 = true)!!
        assertEquals("miss", missBody["replay"]!!.toString().trim('"'))

        // 2. 回放完整走完:尽管记了 replay_lookup,UsageStats v2 仍报 replay=full
        val fullRun = run()
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.FULL, ai.xianhuang.agent.core.rules.ReplayUse.of(fullRun.sink.all))

        // 3. 回放关着:不记 replay_lookup,UsageStats v2 报 replay=none
        val noneRun = run(flags = SpeedFlags.OFF)
        assertTrue(noneRun.sink.all.none { it is RunEvent.State && it.name == ai.xianhuang.agent.core.rules.ReplayUse.EVENT })
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.NONE, ai.xianhuang.agent.core.rules.ReplayUse.of(noneRun.sink.all))
    }

    @Test fun tm4SegmentHandoffReplayLookupRecordsMiss() = runBlocking {
        val events = mutableListOf<RunEvent>()
        val tools = toolDispatcher(Notes.screen())
        val replay = RouteReplay(
            RouteMatcher(FakeModel(text("""{"route": 0}""")), MemRoutes(), null),
            tools,
            gate = {},
            show = {},
            emit = { events += it },
            clock = { 100L },
        )
        val segs = listOf(
            TaskSegment(1, "app1", "甲", listOf("com.app1"), "先在甲查"),
            TaskSegment(2, "app2", "乙", listOf("com.app2"), "再去乙查"),
        )
        val handoff = SegmentHandoff(
            segs, lushu = null, replay = replay, replayOn = true,
            ctx = ContextBuilder(), tools = tools.index, emit = { events += it }, clock = { 200L },
        )
        val executor = ai.xianhuang.agent.core.action.ActionExecutor(
            tools, ai.xianhuang.agent.core.guard.OperationGuards(), null, {},
            ai.xianhuang.agent.core.action.ActionRecorder(Events()),
        )
        val entered = handoff.enter("com.app2", mutableListOf(), executor, StepTrack())
        assertTrue(entered != null && !entered.replayed)
        assertTrue(events.any { it is RunEvent.State && it.name == ai.xianhuang.agent.core.rules.ReplayUse.EVENT })
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.MISS, ai.xianhuang.agent.core.rules.ReplayUse.of(events))
    }

    @Test fun tm4DisallowedAppReportsNoneWhileAllowedAppWithoutRouteReportsMiss() = runBlocking {
        // R6-6: 不在回放放行表的 App 不应发 replay_lookup（报 none）；在放行表但无路线才报 miss
        val allowPkg: (String) -> Boolean = { it == "com.autonavi.minimap" }
        val eventsDisallowed = mutableListOf<RunEvent>()
        val tools = toolDispatcher(Notes.screen())
        val replayDisallowed = RouteReplay(
            RouteMatcher(FakeModel(text("""{"route": 0}""")), MemRoutes(), null, allow = { false }, allowPackage = allowPkg),
            tools, gate = {}, show = {}, emit = { eventsDisallowed += it }, clock = { 100L },
        )
        val segs = listOf(
            TaskSegment(1, "xianyu", "闲鱼", listOf("com.taobao.idlefish"), "查闲鱼二手键盘"),
            TaskSegment(2, "amap", "高德地图", listOf("com.autonavi.minimap"), "查去机场路线"),
        )
        val executor = ai.xianhuang.agent.core.action.ActionExecutor(
            tools, ai.xianhuang.agent.core.guard.OperationGuards(), null, {},
            ai.xianhuang.agent.core.action.ActionRecorder(Events()),
        )
        val handoffDisallowed = SegmentHandoff(
            segs, lushu = null, replay = replayDisallowed, replayOn = true,
            ctx = ContextBuilder(), tools = tools.index, emit = { eventsDisallowed += it }, clock = { 200L },
        )
        handoffDisallowed.enter("com.taobao.idlefish", mutableListOf(), executor, StepTrack())
        assertTrue("未放行 App 不得记 replay_lookup", eventsDisallowed.none { it is RunEvent.State && it.name == ai.xianhuang.agent.core.rules.ReplayUse.EVENT })
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.NONE, ai.xianhuang.agent.core.rules.ReplayUse.of(eventsDisallowed))

        val eventsAllowed = mutableListOf<RunEvent>()
        val replayAllowed = RouteReplay(
            RouteMatcher(FakeModel(text("""{"route": 0}""")), MemRoutes(), null, allow = { false }, allowPackage = allowPkg),
            tools, gate = {}, show = {}, emit = { eventsAllowed += it }, clock = { 100L },
        )
        val handoffAllowed = SegmentHandoff(
            segs, lushu = null, replay = replayAllowed, replayOn = true,
            ctx = ContextBuilder(), tools = tools.index, emit = { eventsAllowed += it }, clock = { 200L },
        )
        handoffAllowed.enter("com.autonavi.minimap", mutableListOf(), executor, StepTrack())
        assertTrue("放行 App 无路线时须记 replay_lookup", eventsAllowed.any { it is RunEvent.State && it.name == ai.xianhuang.agent.core.rules.ReplayUse.EVENT })
        assertEquals(ai.xianhuang.agent.core.rules.ReplayUse.MISS, ai.xianhuang.agent.core.rules.ReplayUse.of(eventsAllowed))
    }

    private fun busy() = Notes.screen().let { s -> object : ScreenPort by s {
        override suspend fun openApp(packageName: String, cold: Boolean) = ActionResult.Failed("app_in_use_by_user")
    } }

    // 环境原因不算对不上,偶尔几次路线不停用;同一步一直卡住到上限才停用,并记下这一笔
    @Test fun blockedStepsDisableOnlyAfterTheirOwnLimit() {
        val store = MemRoutes(Notes.route())
        val limit = RouteReplay.ROUTE_BLOCKED_TO_DISABLE
        repeat(limit - 1) { run(screen = busy(), store = store) }
        val r = store.m["r1"]!!
        assertFalse(r.disabled); assertEquals(0, r.consecutiveMisses); assertEquals(limit - 1, r.consecutiveBlocked)
        val last = run(screen = busy(), store = store)
        assertTrue(store.m["r1"]!!.disabled)
        assertEquals(listOf("r1"), last.sink.all.filterIsInstance<RunEvent.State>().filter { it.name == RouteReplay.DISABLED_EVENT }.map { it.detail })
    }

    // 卡住之间有一次走过去了:卡住的次数重新算
    @Test fun blockedCountResetsWhenReplayGetsPast() {
        val store = MemRoutes(Notes.route())
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        run(store = store)
        repeat(RouteReplay.ROUTE_BLOCKED_TO_DISABLE - 1) { run(screen = busy(), store = store) }
        assertFalse(store.m["r1"]!!.disabled)
    }
}
