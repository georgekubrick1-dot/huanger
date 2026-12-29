package ai.xianhuang.agent.core.mcp

import ai.xianhuang.agent.core.remote.RemoteStatus
import ai.xianhuang.agent.core.remote.RemoteTask
import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.GateReason
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.gate.ConfirmationRequest
import ai.xianhuang.agent.core.risk.IrrevAction
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSummary
import ai.xianhuang.agent.core.remote.RemoteTaskService
import ai.xianhuang.agent.core.remote.RunExportLookup
import ai.xianhuang.agent.core.remote.RunExportRecord
import ai.xianhuang.agent.core.remote.RunExportSource
import ai.xianhuang.agent.core.replay.Anchors
import ai.xianhuang.agent.core.replay.Selector
import kotlinx.serialization.json.add

class McpTaskToolsTest {
    private val fake = FakeRemoteTasks()
    private val tools = McpTaskTools(fake)

    private fun args(vararg pairs: Pair<String, Any?>) = buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                is String -> put(k, v)
                is Int -> put(k, v)
                is Boolean -> put(k, v)
                null -> put(k, kotlinx.serialization.json.JsonNull)
            }
        }
    }

    private suspend fun call(name: String, a: JsonObject) = tools.call(name, a)

    private suspend fun rejects(name: String, a: JsonObject, contains: String) {
        try {
            call(name, a)
            fail("expected an error for $a")
        } catch (e: McpTaskTools.ToolError) {
            assertTrue("${e.message} should mention $contains", e.message!!.contains(contains))
        }
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun toolListHasTheHighLevelToolsAndTheReadOnlyTrace() {
        val names = tools.definitions().map { it.jsonObject.str("name") }
        assertEquals(listOf("huanger_run_task", "huanger_task_status", "huanger_wait_task", "huanger_answer", "huanger_steer_task", "huanger_cancel_task", "huanger_list_tasks", "huanger_task_trace"), names)
        val trace = tools.definitions().first { it.jsonObject.str("name") == McpTaskTools.TRACE }.jsonObject
        assertTrue(trace["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertFalse(trace["annotations"]!!.jsonObject["openWorldHint"]!!.jsonPrimitive.boolean)
        assertEquals(listOf("task_id"), trace["inputSchema"]!!.jsonObject["required"]!!.jsonArray.map { it.jsonPrimitive.content })
        tools.definitions().forEach { t ->
            val schema = t.jsonObject["inputSchema"]!!.jsonObject
            assertEquals("object", schema.str("type"))
            assertTrue(schema["required"] is JsonArray)
        }
    }

    @Test fun runTaskValidatesArguments() = runTest {
        rejects(McpTaskTools.RUN, args("goal" to "hi", "request_id" to null), "request_id")
        rejects(McpTaskTools.RUN, args("goal" to "hi", "request_id" to "not-a-uuid"), "request_id")
        rejects(McpTaskTools.RUN, args(), "goal")
        rejects(McpTaskTools.RUN, args("goal" to "   "), "goal")
        rejects(McpTaskTools.RUN, args("goal" to 5), "goal must be a string")
        rejects(McpTaskTools.RUN, args("goal" to "x".repeat(McpTaskTools.MAX_GOAL + 1)), "too long")
        // 只能接着电脑自己开的对话,手机上的对话编号不收
        rejects(McpTaskTools.RUN, args("goal" to "hi", "conversation" to "3f2c1d7e-0000-4000-8000-000000000000"), "conversation")
        rejects(McpTaskTools.RUN, args("goal" to "hi", "conversation" to "mcp-../../x"), "earlier MCP task")
        assertTrue(fake.tasks.isEmpty())
    }

    @Test fun runTaskStartsAndReturnsIdRightAway() = runTest {
        val r = call(McpTaskTools.RUN, args("goal" to "open Settings and tell me the Android version"))
        assertEquals("t1", r.str("task_id"))
        assertEquals(RemoteStatus.STARTING, r.str("status"))
        assertTrue(McpTaskTools.isConversation(r.str("conversation")!!))
        val again = call(McpTaskTools.RUN, args("goal" to "and the build number", "conversation" to r.str("conversation")))
        assertEquals(r.str("conversation"), again.str("conversation"))
    }

    @Test fun refusedStartIsAToolError() = runTest {
        fake.refuse = "Computer access is off"
        rejects(McpTaskTools.RUN, args("goal" to "x"), "Computer access is off")
    }

    @Test fun statusNeedsAKnownTaskId() = runTest {
        rejects(McpTaskTools.STATUS, args(), "task_id")
        rejects(McpTaskTools.STATUS, args("task_id" to "nope"), "No MCP task")
    }

    @Test fun stateMapping() {
        fun status(s: TaskState?) = RemoteStatus.describe(RemoteTask("t", "mcp-x", "g", 0, s))
        assertEquals("starting", status(null).str("status"))
        status(TaskState.Running(3, "phone_tap", narration = "Opening About phone")).let {
            assertEquals("running", it.str("status")); assertEquals("Opening About phone", it.str("progress")); assertEquals("3", it.str("step"))
        }
        assertEquals("paused", status(TaskState.Held(GateReason("waiting_unlock"))).str("status"))
        // 排在开始队列里的不是暂停:报 queued,点继续也不会开始
        status(TaskState.Held(GateReason.queued("Queued: 1 task ahead"))).let {
            assertEquals("queued", it.str("status")); assertEquals("queued", it.str("waiting_for")); assertEquals("Queued: 1 task ahead", it.str("progress"))
        }
        assertEquals("waiting_on_phone", status(TaskState.Held(GateReason("waiting_user", "Pick the app", needsYou = true))).str("status"))
        status(TaskState.WaitingInput("Which account?", listOf("Work", "Home"))).let {
            assertEquals("waiting_for_answer", it.str("status"))
            assertEquals("Which account?", it.str("question"))
            assertEquals(2, it["options"]!!.jsonArray.size)
            assertTrue(it["answerable"]!!.jsonPrimitive.boolean)
        }
        status(TaskState.Succeeded("Android 15", verified = true)).let {
            assertEquals("done", it.str("status")); assertEquals("Android 15", it.str("answer")); assertEquals("true", it.str("verified"))
        }
        status(TaskState.Failed("No network", FailKind.Environment)).let {
            assertEquals("failed", it.str("status")); assertEquals("No network", it.str("reason")); assertEquals("environment", it.str("failure_kind"))
        }
        assertEquals("cancelled", status(TaskState.Cancelled).str("status"))
    }

    @Test fun confirmationAndHandoverMustBeDoneOnThePhone() {
        val confirm = RemoteStatus.describe(RemoteTask("t", "mcp-x", "g", 0,
            TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "Shop", "1 item", "¥25", "com.example.shop"))))
        assertEquals("waiting_on_phone", confirm.str("status"))
        assertEquals("confirmation", confirm.str("waiting_for"))
        assertFalse(confirm["answerable"]!!.jsonPrimitive.boolean)
        assertTrue(confirm.str("note")!!.contains("on the phone"))
        val takeover = RemoteStatus.describe(RemoteTask("t", "mcp-x", "g", 0, TaskState.WaitingTakeover("payment", "Please pay")))
        assertEquals("waiting_on_phone", takeover.str("status"))
        assertEquals("hand_to_user", takeover.str("waiting_for"))
        assertFalse(takeover["answerable"]!!.jsonPrimitive.boolean)
    }

    /** 0.7.2.7:电脑交来的任务也走付款开关;付款卡、免密 / 先用后付、授权框这类先问卡(confirm)只能在手机上答,电脑看不到选项、答不了。 */
    @Test fun askFirstCardsMustBeAnsweredOnThePhone() {
        val pay = RemoteStatus.describe(RemoteTask("t", "mcp-x", "g", 0,
            TaskState.WaitingInput("付款 ¥55", listOf("确认付款", "不付了"), confirm = true)))
        assertEquals("waiting_on_phone", pay.str("status"))
        assertEquals("confirmation", pay.str("waiting_for"))
        assertFalse(pay["answerable"]!!.jsonPrimitive.boolean)
        assertNull(pay["options"]); assertNull(pay["question"])
        assertEquals("waiting_for_answer", RemoteStatus.of(TaskState.WaitingInput("哪个账号?", listOf("工作", "家里"))))
    }

    @Test fun askFirstCardCannotBeAnsweredRemotely() = runTest {
        call(McpTaskTools.RUN, args("goal" to "buy it"))
        fake.set("t1", TaskState.WaitingInput("付款 ¥55", listOf("确认付款", "不付了"), confirm = true))
        rejects(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to "确认付款"), "on the phone")
    }

    @Test fun answerOnlyGoesToAnOpenQuestion() = runTest {
        call(McpTaskTools.RUN, args("goal" to "buy it"))
        fake.set("t1", TaskState.WaitingConfirmation(ConfirmationRequest(IrrevAction.order, "Shop", "1 item", "¥25", "com.example.shop")))
        rejects(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to "yes"), "cannot be answered over MCP")
        fake.set("t1", TaskState.WaitingTakeover("payment", "Please pay"))
        rejects(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to "yes"), "huanger_wait_task")
        fake.set("t1", TaskState.Running(1, "x"))
        rejects(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to "yes"), "not waiting")
        assertTrue("nothing may reach the task", fake.answers.isEmpty())

        fake.set("t1", TaskState.WaitingInput("Which size?"))
        rejects(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to " "), "text")
        val r = call(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to " M "))
        assertEquals("true", r.str("accepted"))
        assertEquals(listOf("t1" to "M"), fake.answers)
    }

    @Test fun closedQuestionPointsToTheStatusTool() = runTest {
        val closing = object : ai.xianhuang.agent.core.remote.RemoteTasks by fake {
            override fun answer(id: String, text: String) = false
        }
        val closingTools = McpTaskTools(closing)
        closingTools.call(McpTaskTools.RUN, args("goal" to "x"))
        fake.set("t1", TaskState.WaitingInput("Which size?"))
        try {
            closingTools.call(McpTaskTools.ANSWER, args("task_id" to "t1", "text" to "M"))
            fail("expected an error")
        } catch (e: McpTaskTools.ToolError) {
            assertEquals("The question is no longer open; check huanger_task_status.", e.message)
        }
    }

    @Test fun cancelLeavesFinishedTasksAlone() = runTest {
        call(McpTaskTools.RUN, args("goal" to "x"))
        fake.set("t1", TaskState.Running(1, "x"))
        assertEquals("true", call(McpTaskTools.CANCEL, args("task_id" to "t1")).str("cancelled"))
        fake.set("t1", TaskState.Succeeded("ok"))
        assertEquals("false", call(McpTaskTools.CANCEL, args("task_id" to "t1")).str("cancelled"))
        assertEquals(listOf("t1"), fake.cancelled)
    }

    @Test fun listValidatesLimitAndPutsNewestFirst() = runTest {
        call(McpTaskTools.RUN, args("goal" to "a"))
        call(McpTaskTools.RUN, args("goal" to "b"))
        val list = call(McpTaskTools.LIST, args())["tasks"]!!.jsonArray
        assertEquals(listOf("b", "a"), list.map { it.jsonObject.str("goal") })
        assertEquals(1, call(McpTaskTools.LIST, args("limit" to 1))["tasks"]!!.jsonArray.size)
        rejects(McpTaskTools.LIST, args("limit" to 0), "limit")
        rejects(McpTaskTools.LIST, args("limit" to "3"), "limit must be an integer")
    }

    @Test fun waitReturnsOnStatusChangeNotOnProgressNotes() = runTest {
        call(McpTaskTools.RUN, args("goal" to "x"))
        fake.set("t1", TaskState.Running(1, "a"))
        var result: JsonObject? = null
        launch { result = call(McpTaskTools.WAIT, args("task_id" to "t1", "timeout_s" to 20)) }
        advanceTimeBy(2_000)
        fake.set("t1", TaskState.Running(2, "b"))
        advanceTimeBy(2_000)
        assertEquals(null, result)
        fake.set("t1", TaskState.WaitingInput("Which one?"))
        advanceTimeBy(1_000)
        assertEquals("waiting_for_answer", result!!.str("status"))
        assertEquals("true", result!!.str("changed"))
    }

    @Test fun waitIsBoundedAndValidated() = runTest {
        call(McpTaskTools.RUN, args("goal" to "x"))
        fake.set("t1", TaskState.Running(1, "a"))
        rejects(McpTaskTools.WAIT, args("task_id" to "t1", "timeout_s" to 0), "timeout_s")
        rejects(McpTaskTools.WAIT, args("task_id" to "t1", "timeout_s" to McpTaskTools.MAX_WAIT_S + 1), "timeout_s")
        val start = testScheduler.currentTime
        val r = call(McpTaskTools.WAIT, args("task_id" to "t1", "timeout_s" to 3))
        assertEquals("false", r.str("changed"))
        assertEquals("running", r.str("status"))
        assertTrue(testScheduler.currentTime - start in 3_000..3_500)
        // 已经结束的立刻返回
        fake.set("t1", TaskState.Succeeded("done"))
        val t0 = testScheduler.currentTime
        assertEquals("done", call(McpTaskTools.WAIT, args("task_id" to "t1")).str("status"))
        assertEquals(t0, testScheduler.currentTime)
    }

    @Test fun waitReturnsTheLastSeenStatusWhenTheTaskDisappears() = runTest {
        call(McpTaskTools.RUN, args("goal" to "x"))
        fake.set("t1", TaskState.Running(1, "a"))
        launch { kotlinx.coroutines.delay(1_000); fake.tasks.remove("t1") }
        val r = call(McpTaskTools.WAIT, args("task_id" to "t1", "timeout_s" to 10))
        assertEquals("running", r.str("status"))
        assertEquals("false", r.str("changed"))
        assertTrue(testScheduler.currentTime < 10_000)
    }

    @Test fun conversationIdsAreRecognisable() {
        assertTrue(McpTaskTools.isConversation(McpTaskTools.newConversation()))
        assertFalse(McpTaskTools.isConversation("mcp-"))
        assertFalse(McpTaskTools.isConversation("mcp-3F2C1D7E-0000-4000-8000-000000000000"))
        assertFalse(McpTaskTools.isConversation(JsonPrimitive("x").content))
    }

    @Test fun steeringIsAMutatingToolAndUsesTheSharedValidation() = runTest {
        val definition = tools.definitions().first { it.jsonObject.str("name") == McpTaskTools.STEER }.jsonObject
        assertFalse(definition["annotations"]!!.jsonObject["readOnlyHint"]!!.jsonPrimitive.boolean)
        assertTrue(definition["annotations"]!!.jsonObject["openWorldHint"]!!.jsonPrimitive.boolean)
        call(McpTaskTools.RUN, args("goal" to "read"))
        fake.set("t1", TaskState.Running(1, "reading"))
        rejects(McpTaskTools.STEER, args("task_id" to "t1", "text" to 2), "text must be a string")
        rejects(McpTaskTools.STEER, args("task_id" to "t1", "text" to " "), "text")
        val r = call(McpTaskTools.STEER, args("task_id" to "t1", "text" to "only today"))
        assertEquals("t1", r.str("task_id"))
        assertEquals("s1", r.str("message_id"))
        assertEquals("true", r.str("accepted"))
        assertEquals("received", call(McpTaskTools.STATUS, args("task_id" to "t1"))["steers"]!!.jsonArray.single().jsonObject.str("state"))
        fake.set("t1", TaskState.WaitingTakeover("payment", "Use phone"))
        rejects(McpTaskTools.STEER, args("task_id" to "t1", "text" to "approve"), "cannot be answered over MCP")
        assertEquals(1, fake.steered.size)
    }

    // ---------- huanger_task_trace ----------

    private val key = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2"
    private val runId = "20261130-120000-abc123"
    private val conv = "mcp-11111111-1111-1111-1111-111111111111"
    private val exports = HashMap<String, RunExportLookup>()
    private val source = object : RunExportSource { override fun load(id: String) = exports[id] ?: RunExportLookup.Missing }
    private val traced = McpTaskTools(RemoteTaskService(fake, records = source))

    private fun sel(name: String) = Selector("button", name, "id/$name", listOf(0, 0, 10, 10), 0)
    private fun record(ended: Boolean = true, extra: List<RunEvent> = emptyList()): RunExportRecord {
        val events = mutableListOf<RunEvent>(
            RunEvent.TaskStarted(1, "打开设置看版本", "m", origin = "mcp"),
            RunEvent.ModelReply(2, 1, "先打开设置", "phone_launch_app", "{\"package\":\"com.android.settings\"}", 1, 1, 0),
            RunEvent.ActionTarget(3, 1, "phone_launch_app", "{\"package\":\"com.android.settings\"}", null,
                Anchors(null, emptyList()), Anchors("com.android.settings", listOf("设置")), true, callId = "c1"),
            RunEvent.ToolResult(4, 1, "phone_launch_app", "{\"ok\":true,\"currentApp\":\"com.android.settings\"}", true, null, callId = "c1"),
            RunEvent.Media(5, 1, 1, "设置"),
            RunEvent.ActionTarget(6, 2, "phone_type_text", "{\"ref\":\"@e3\",\"text\":\"key $key\"}", sel("搜索"),
                Anchors("com.android.settings", listOf("设置")), Anchors("com.android.settings", listOf("搜索")), true, callId = "c2"),
            RunEvent.ToolResult(7, 2, "phone_type_text", "{\"ok\":true,\"secret\":false,\"note\":\"token $key\"}", true, null, callId = "c2"),
            RunEvent.Observed(8, 2, "屏幕 " + "长".repeat(2000)),
        )
        events += extra
        if (ended) events += listOf(
            RunEvent.TaskEnded(9, "succeeded", "Android 15"),
            RunEvent.OutcomeJudged(10, "done", "答了版本号", "light"),
            RunEvent.State(11, "direction_check", "reached:true"),
            RunEvent.State(12, "playway_learn", "skipped:too_few_ui_steps"),
            RunEvent.State(13, "lushu_share_offer", "none"),
        )
        val summary = events.fold(RunSummary(runId, "打开设置看版本", startedAtMs = 1)) { s, e -> s.with(e) }
            .let { if (ended) it.copy(endedAtMs = 13) else it }
        return RunExportRecord("t1", conv, runId, summary, events)
    }

    @Test fun traceGivesHeaderVerdictsRouteStatesAndRedactedSteps() = runTest {
        exports["t1"] = RunExportLookup.Found(record())
        val r = traced.call(McpTaskTools.TRACE, args("task_id" to "t1"))
        val text = r.toString()
        assertEquals("t1", r.str("task_id")); assertEquals(conv, r.str("conversation")); assertEquals(runId, r.str("run_id"))
        assertEquals("false", r.str("partial"))
        assertFalse("key must be redacted: $text", text.contains(key))
        assertEquals(1, r["screenshots_omitted"]!!.jsonPrimitive.content.toInt())
        assertFalse(text.contains("\"media\""))
        val v = r["verdict"]!!.jsonObject
        assertEquals("succeeded", v["ended"]!!.jsonObject.str("outcome"))
        assertEquals("done", v["judged"]!!.jsonObject.str("outcome"))
        assertEquals("reached", v["goal_judge"]!!.jsonObject.str("stage"))
        assertEquals("true", v["goal_judge"]!!.jsonObject.str("achieved"))
        val route = r["route"]!!.jsonArray.map { it.jsonObject.str("name") to it.jsonObject.str("detail") }
        assertEquals(listOf("direction_check" to "reached:true", "playway_learn" to "skipped:too_few_ui_steps", "lushu_share_offer" to "none"), route)
        val steps = r["events"]!!.jsonArray.map { it.jsonObject }.filter { it.str("kind") == "step" }
        assertEquals(listOf("phone_launch_app", "phone_type_text"), steps.map { it.str("tool") })
        assertEquals("搜索", steps[1]["target"]!!.jsonObject.str("name"))
        assertTrue(steps[1].str("input")!!.startsWith("key "))
        assertEquals("true", steps[0]["result"]!!.jsonObject.str("ok"))
        // 读屏文字截短
        assertTrue(r["events"]!!.jsonArray.first { it.jsonObject.str("kind") == "observed" }.jsonObject.str("text")!!.length < 400)
    }

    @Test fun traceValidatesArguments() = runTest {
        exports["t1"] = RunExportLookup.Found(record())
        suspend fun bad(a: JsonObject, contains: String) = try {
            traced.call(McpTaskTools.TRACE, a); fail("expected error for $a")
        } catch (e: McpTaskTools.ToolError) { assertTrue("${e.message} / $contains", e.message!!.contains(contains)) }
        bad(args(), "task_id")
        bad(args("task_id" to " "), "task_id")
        bad(args("task_id" to 3), "task_id must be a string")
        bad(args("task_id" to "t1", "max_events" to 0), "max_events")
        bad(args("task_id" to "t1", "max_events" to 2001), "max_events")
        bad(args("task_id" to "t1", "max_events" to "5"), "max_events must be an integer")
        bad(args("task_id" to "t1", "offset" to -1), "offset")
        bad(buildJsonObject { put("task_id", "t1"); put("kinds", "step") }, "kinds must be an array")
        bad(buildJsonObject { put("task_id", "t1"); put("kinds", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive(1)) }) }, "kinds must be an array")
        bad(buildJsonObject { put("task_id", "t1"); put("kinds", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("Bad Kind!")) }) }, "kinds")
        bad(args("task_id" to "nope"), "No remote task or run record")
        exports["gone"] = RunExportLookup.Gone("gone", runId)
        bad(args("task_id" to "gone"), "no longer available")
        // 没接导出源:说清楚
        try { McpTaskTools(fake).call(McpTaskTools.TRACE, args("task_id" to "t1")); fail() }
        catch (e: McpTaskTools.ToolError) { assertTrue(e.message!!, e.message!!.contains("not available on this phone")) }
    }

    @Test fun traceFiltersAndPagesWithNext() = runTest {
        val many = (0 until 30).map { RunEvent.State(100L + it, "probe_$it", "x") }
        exports["t1"] = RunExportLookup.Found(record(extra = many))
        val first = traced.call(McpTaskTools.TRACE, args("task_id" to "t1", "max_events" to 10))
        assertEquals("true", first.str("truncated")); assertEquals("10", first.str("next")); assertEquals(10, first["events"]!!.jsonArray.size)
        val total = first.str("total")!!.toInt()
        val rest = traced.call(McpTaskTools.TRACE, args("task_id" to "t1", "max_events" to 2000, "offset" to 10))
        assertEquals("false", rest.str("truncated")); assertEquals("null", rest["next"].toString())
        assertEquals(total - 10, rest["events"]!!.jsonArray.size)
        // 判定和路线不分页,每页都给全
        assertEquals(3, rest["route"]!!.jsonArray.size)
        val onlySteps = traced.call(McpTaskTools.TRACE, buildJsonObject {
            put("task_id", "t1"); put("kinds", kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive("step")) })
        })
        assertEquals(2, onlySteps["events"]!!.jsonArray.size)
        assertTrue(onlySteps["events"]!!.jsonArray.all { it.jsonObject.str("kind") == "step" })
        // 字数上限也会截断
        val huge = (0 until 400).map { RunEvent.State(200L + it, "big_$it", "x".repeat(450)) }
        exports["t1"] = RunExportLookup.Found(record(extra = huge))
        val capped = traced.call(McpTaskTools.TRACE, args("task_id" to "t1", "max_events" to 2000))
        assertEquals("true", capped.str("truncated"))
        assertTrue(capped["events"]!!.jsonArray.toString().length <= McpTaskTrace.MAX_CHARS)
    }

    @Test fun tracePartialRunHasNoVerdictYet() = runTest {
        exports["t1"] = RunExportLookup.Found(record(ended = false))
        val r = traced.call(McpTaskTools.TRACE, args("task_id" to "t1"))
        assertEquals("true", r.str("partial"))
        assertTrue(r["verdict"]!!.jsonObject.isEmpty())
        exports["t2"] = RunExportLookup.Found(RunExportRecord("t2", conv, null, null, emptyList()))
        val empty = traced.call(McpTaskTools.TRACE, args("task_id" to "t2"))
        assertEquals("true", empty.str("partial")); assertEquals("null", empty["run_id"].toString())
        assertEquals(0, empty["events"]!!.jsonArray.size)
    }
}
