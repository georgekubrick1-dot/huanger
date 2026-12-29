package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.cap.sandbox.FakeSandbox
import ai.xianhuang.agent.core.cap.web.FakeWebPort
import ai.xianhuang.agent.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 少用的工具不随组给:load_tools 的说明里列名字,加载后全文追加在末尾,前面的字节不变。 */
class DeferredToolsTest {
    private var seq = 0
    private fun call(name: String, args: String = "{}") = Part.ToolCall("d${++seq}", name, args)
    private fun all() = toolDispatcher(FakeScreen(), web = FakeWebPort(), sandbox = FakeSandbox(), workspace = { "w" })

    @Test fun deferredToolsAreListedNotSent() = runTest {
        val d = all()
        d.expand("phone"); d.expand("web")
        val now = d.offeredNow()
        val names = now.map { it.name }
        assertTrue("phone_gesture" in d.deferrableNames() && "web_upload" in d.deferrableNames())
        assertFalse("phone_gesture" in names || "web_upload" in names || "skill_save" in names)
        val catalog = now.single { it.name == "load_tools" }.description
        assertTrue("- phone_gesture: " in catalog && "- web_upload: " in catalog)
    }

    @Test fun loadingAppendsAtTheEndOnly() = runTest {
        val d = all()
        d.expand("phone")
        val before = d.offeredNow()
        val r = d.execute(call("load_tools", """{"names":["phone_gesture","nope"]}""")).content
        assertEquals("true", r["ok"]!!.jsonPrimitive.content)
        val after = d.offeredNow()
        assertEquals(before, after.take(before.size))
        assertEquals(listOf("phone_gesture"), after.drop(before.size).map { it.name })
        // 再加载一次不重复
        d.execute(call("load_tools", """{"names":["phone_gesture"]}"""))
        assertEquals(after, d.offeredNow())
    }

    @Test fun calledWithoutLoadingStillRunsAndLoads() = runTest {
        val d = all()
        d.expand("web")
        d.execute(call("web_downloads"))
        assertTrue("web_downloads" in d.offeredNow().map { it.name })
    }

    /** 0.7.3.7 C1:目录里每个少用工具后面写上必填参数(不加载就直接调的参数错 28.2%);没有必填的不写。 */
    @Test fun catalogNamesTheRequiredArguments() = runTest {
        val d = all()
        d.expand("phone"); d.expand("web")
        val catalog = d.offeredNow().single { it.name == "load_tools" }.description
        val withRequired = d.definitions().filter { it.name in d.deferrableNames() }
        assertTrue(withRequired.isNotEmpty())
        for (spec in withRequired) {
            val line = catalog.lines().firstOrNull { it.startsWith("- ${spec.name}: ") } ?: continue
            val schema = kotlinx.serialization.json.Json.parseToJsonElement(spec.parametersJsonSchema) as kotlinx.serialization.json.JsonObject
            val required = (schema["required"] as? kotlinx.serialization.json.JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
            if (required.isEmpty()) assertFalse(line, "(required:" in line)
            else assertTrue(line, line.endsWith("(required: ${required.joinToString(", ")})"))
        }
        assertTrue(catalog, catalog.lines().any { "(required: " in it })
    }

    /** 0.7.3.7 C1:开局以后工具表每变一次记 tools_changed(加了、去了、换成全文的工具名)。 */
    @Test fun midRunToolChangesAreReported() = kotlinx.coroutines.test.runTest {
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        val step = ai.xianhuang.agent.core.model.ModelReply(listOf(call("load_tools", """{"names":["phone_gesture"]}""")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null)
        ai.xianhuang.agent.core.agent.AgentLoop(ai.xianhuang.agent.core.agent.FakeModel(step, ai.xianhuang.agent.core.testing.answerReply("好")), all(), "B",
            sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
            .run("打开手机看看")
        val changed = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().filter { it.name == "tools_changed" }.map { it.detail }
        assertTrue(changed.toString(), changed.any { it.startsWith("added=") && "phone_gesture" in it.substringBefore(";") })
    }

    /**
     * 0.7.3.8 C1 第二步:主模型接受未声明的工具调用时,加载的工具全文作为一条上下文进历史,工具表开局以后不变
     * (不记 tools_changed,请求开头不断),照样能调;不接受的模型(默认)照旧把全文追加进工具表。
     */
    @Test fun loadedToolsGoIntoHistoryWhenTheModelAcceptsUndeclaredCalls() = runTest {
        suspend fun run(undeclared: Boolean): Pair<ai.xianhuang.agent.core.agent.FakeModel, List<ai.xianhuang.agent.core.record.RunEvent>> {
            val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
            fun step(c: Part.ToolCall) = ai.xianhuang.agent.core.model.ModelReply(listOf(c), ai.xianhuang.agent.core.model.StopReason.ToolUse, null)
            val model = ai.xianhuang.agent.core.agent.FakeModel(step(call("load_tools", """{"names":["phone_event"]}""")),
                step(call("phone_event", """{"kind":"any","timeoutMs":1}""")), ai.xianhuang.agent.core.testing.answerReply("好"),
                undeclaredToolCalls = undeclared)
            ai.xianhuang.agent.core.agent.AgentLoop(model, all(), "B",
                sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
                .run("打开手机看看")
            return model to events
        }
        fun states(events: List<ai.xianhuang.agent.core.record.RunEvent>, name: String) =
            events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.State>().filter { it.name == name }.map { it.detail }
        val (model, events) = run(undeclared = true)
        assertEquals(1, model.offeredSpecs.distinct().size)
        assertFalse("phone_event" in model.offeredTools.last())
        assertTrue(states(events, "tools_changed").toString(), states(events, "tools_changed").isEmpty())
        assertTrue(states(events, "tools_in_history").any { "phone_event" in it })
        val second = model.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        assertTrue(second, "### phone_event" in second && "Parameters (JSON Schema)" in second)
        assertTrue(events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ToolResult>().any { it.tool == "phone_event" })
        // 默认(没核实过的接口):照旧加进工具表
        val (old, oldEvents) = run(undeclared = false)
        assertTrue("phone_event" in old.offeredTools.last())
        assertTrue(states(oldEvents, "tools_changed").any { "phone_event" in it })
        assertTrue(states(oldEvents, "tools_in_history").isEmpty())
    }

    /** 进了历史的工具全文:发给不接受未声明调用的模型(如轻量模型)时补进它的工具表,接受的模型不补。 */
    @Test fun modelsThatNeedDeclarationsStillGetTheFullTextInTheirToolList() = runTest {
        val stub = ai.xianhuang.agent.core.model.ToolSpec("web_group", "Entry; call to open.", "{}")
        val full = ai.xianhuang.agent.core.model.ToolSpec("web_group", "Full text.", """{"type":"object"}""")
        val late = ai.xianhuang.agent.core.model.ToolSpec("phone_event", "Wait for an event.", """{"type":"object"}""")
        for (undeclared in listOf(false, true)) {
            val model = ai.xianhuang.agent.core.agent.FakeModel(ai.xianhuang.agent.core.testing.answerReply("好"), undeclaredToolCalls = undeclared)
            val caller = ai.xianhuang.agent.core.agent.ModelCaller(model, all(), null, ai.xianhuang.agent.core.agent.SpeedFlags.OFF,
                ai.xianhuang.agent.core.agent.RetryPolicy.NONE, {}, { 0 }).apply { reset("") }
            caller.historySpecs = listOf(full, late)
            caller.ask(listOf(ai.xianhuang.agent.core.model.Message(ai.xianhuang.agent.core.model.Role.User, listOf(Part.Text("看看")), ai.xianhuang.agent.core.model.Author.User)), listOf(stub), step = 1)
            assertEquals(if (undeclared) listOf(stub) else listOf(full, late), model.offeredSpecs.single())
        }
    }

    /**
     * 0.7.3.8 二轮回归 N11:加载后第一次调手势,paths 常少写一层。目录那一句(load_tools 里、加载前模型只看得到它)写出完整的嵌套形状,
     * 加载后的全文开头就是这一句。
     */
    @Test fun gestureShapeIsSpelledOutWhereTheModelFirstSeesIt() = runTest {
        val d = all()
        d.expand("phone")
        val catalog = d.offeredNow().single { it.name == "load_tools" }.description
        val line = catalog.lines().single { it.startsWith("- phone_gesture: ") }
        assertTrue(line, "[[[x,y]" in line && line.substringBefore(" (required").endsWith("."))
        val full = d.definitions().single { it.name == "phone_gesture" }.description
        assertTrue(full, "[[[x,y]" in full)
    }

    /**
     * 0.7.3.8 二轮回归 N11:工具全文进历史时,load_tools 不能说「已在你的工具表里」(表里没有,全文在后面那条上下文里);
     * 那条上下文里先放这次点名加载的工具,再放随组展开的(加载手势时整组手机工具一起进来,手势排在二十几条之后)。
     */
    @Test fun inHistoryTheLoadedToolComesFirstAndTheNoteDoesNotPointAtTheToolList() = runTest {
        val d = all()
        val fake = ai.xianhuang.agent.core.agent.FakeModel(
            ai.xianhuang.agent.core.model.ModelReply(listOf(call("load_tools", """{"names":["phone_gesture"]}""")), ai.xianhuang.agent.core.model.StopReason.ToolUse, null),
            ai.xianhuang.agent.core.testing.answerReply("好"), undeclaredToolCalls = true)
        // 和真机(s23_row25-fx_r1)一样:加载手势的那一步手机组也展开了,整组二十几条和手势一起进历史
        val model = object : ai.xianhuang.agent.core.model.ChatModel by fake {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>) =
                fake.complete(system, messages, tools).also { if (fake.requests.size == 1) d.expand("phone") }
        }
        val events = mutableListOf<ai.xianhuang.agent.core.record.RunEvent>()
        ai.xianhuang.agent.core.agent.AgentLoop(model, d, "B",
            sink = object : ai.xianhuang.agent.core.record.RunSink { override fun event(e: ai.xianhuang.agent.core.record.RunEvent) { events += e } })
            .run("在屏上画个对勾")
        val loaded = events.filterIsInstance<ai.xianhuang.agent.core.record.RunEvent.ToolResult>().single { it.tool == "load_tools" }.resultJson
        assertFalse(loaded, "tool list" in loaded)
        val second = fake.requests[1].flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString("\n") { it.text }
        val defs = Regex("(?m)^### (\\w+)$").findAll(second).map { it.groupValues[1] }.toList()
        assertTrue(defs.toString(), defs.size > 5 && defs.first() == "phone_gesture")
    }

    @Test fun unknownNamesOnlyFail() = runTest {
        val r = all().execute(call("load_tools", """{"names":["nope"]}""")).content
        assertEquals("false", r["ok"]!!.jsonPrimitive.content)
    }
}
