package ai.xianhuang.agent.core.cap.sandbox

import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.assembly.knownTools
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.SubActions
import ai.xianhuang.agent.core.tool.ToolExecution
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SandboxPhoneCommandTest {
    @Test fun commandPhoneCallsUseSubActionAndAllowlist() = runTest {
        val sandbox = FakeSandbox()
        val runner = SandboxTools(sandbox, { "task" }, false)
        val index = knownTools()
        val calls = mutableListOf<Part.ToolCall>()
        val sub = SubActions { call ->
            calls += call
            ToolExecution(buildJsonObject { put("ok", true); put("value", "from-screen") })
        }
        runner.runCommand(Args(RunCommand.def, buildJsonObject { put("command", "huanger phone query '{}'" ) }), "task", "parent", sub, index)
        assertEquals(1, sandbox.offlineRuns)
        assertEquals(1, sandbox.runs.size)
        val phone = sandbox.phoneHandler
        assertNotNull(phone)
        val result = phone!!.call("query", buildJsonObject { put("text", "设置") })
        assertEquals("true", result["ok"]!!.jsonPrimitive.content)
        assertEquals("from-screen", result["value"]!!.jsonPrimitive.content)
        assertEquals("phone_query", calls.single().name)
        assertEquals("parent.phone1", calls.single().id)
        assertEquals("设置", (kotlinx.serialization.json.Json.parseToJsonElement(calls.single().argsJson) as JsonObject)["text"]!!.jsonPrimitive.content)

        val denied = phone.call("outside_tool", JsonObject(emptyMap()))
        assertEquals("unknown_phone_command", denied["error"]!!.jsonPrimitive.content)
        assertEquals(1, calls.size)
    }

    /** 联网关:脚本和命令都走强制断网的入口。 */
    @Test fun bundledScriptAndCommandUseOfflineLaunchWhenPreferenceIsOff() = runTest {
        val sandbox = FakeSandbox(SandboxStatus.Ready(false))
        val runner = scriptRunner(sandbox, network = false)
        runner.runCommand(Args(RunCommand.def, buildJsonObject { put("command", "true") }), "task", "parent", sub, knownTools())
        assertEquals(2, sandbox.offlineRuns)
        assertEquals(0, sandbox.onlineRuns)
        assertEquals(2, sandbox.runs.size)
        assertNotNull(sandbox.phoneHandler)
    }

    /** 联网开:脚本和命令都走联网入口,不走强制断网。 */
    @Test fun bundledScriptAndCommandUseNetworkLaunchWhenPreferenceIsOn() = runTest {
        val sandbox = FakeSandbox(SandboxStatus.Ready(true))
        val runner = scriptRunner(sandbox, network = true)
        runner.runCommand(Args(RunCommand.def, buildJsonObject { put("command", "true") }), "task", "parent", sub, knownTools())
        assertEquals(0, sandbox.offlineRuns)
        assertEquals(2, sandbox.onlineRuns)
        assertNotNull(sandbox.phoneHandler)
    }

    /** 设置每次执行时读:同一个 runner 里拨了开关,下一条命令就换入口。 */
    @Test fun preferenceIsReadOnEveryLaunch() = runTest {
        val sandbox = FakeSandbox(SandboxStatus.Ready(false))
        val runner = SandboxTools(sandbox, { "task" }, false)
        fun cmd() = Args(RunCommand.def, buildJsonObject { put("command", "true") })
        runner.runCommand(cmd(), "task", "p", sub, knownTools())
        sandbox.status = SandboxStatus.Ready(true)
        runner.runCommand(cmd(), "task", "p", sub, knownTools())
        sandbox.status = SandboxStatus.Ready(false)
        runner.runCommand(cmd(), "task", "p", sub, knownTools())
        assertEquals(2, sandbox.offlineRuns)
        assertEquals(1, sandbox.onlineRuns)
    }

    private val sub = SubActions { ToolExecution(buildJsonObject { put("ok", true) }) }

    private suspend fun scriptRunner(sandbox: FakeSandbox, network: Boolean): SandboxTools {
        val script = java.io.File(sandbox.skillsDir, "skills/report/scripts/local.py")
        script.parentFile.mkdirs()
        script.writeText("print('local')")
        sandbox.manifests["skills/report"] = listOf(ai.xianhuang.agent.core.knowledge.ScriptEntry("scripts/local.py", runnable = true))
        val runner = SandboxTools(sandbox, { "task" }, false)
        val r = runner.runScript(Args(RunBundledScript.def, buildJsonObject {
            put("source", "skills/report"); put("script", "scripts/local.py")
        }), "task", network, "script-parent", sub, knownTools())
        assertEquals(if (network) "on" else "off", r.content["network"]!!.jsonPrimitive.content)
        return runner
    }

    @Test fun toolsDeclareWhetherSandboxCanCallThem() = runTest {
        val sandbox = FakeSandbox()
        val runner = SandboxTools(sandbox, { "task" }, false)
        val calls = mutableListOf<String>()
        val sub = SubActions { call -> calls += call.name; ToolExecution(buildJsonObject { put("ok", true) }) }
        runner.runCommand(Args(RunCommand.def, buildJsonObject { put("command", "huanger phone find '{}'") }), "task", "parent", sub, knownTools())
        val phone = sandbox.phoneHandler!!
        val opened = listOf("find", "extract", "dialog", "wait", "event", "gesture", "system_command", "query", "tap", "type", "key", "launch", "dump")
        for (op in opened) assertEquals(op, "true", phone.call(op, JsonObject(emptyMap()))["ok"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("phone_find", "phone_extract", "phone_dialog", "phone_wait", "phone_event", "phone_gesture", "phone_system_command",
                "phone_query", "phone_tap", "phone_type_text", "phone_press_key", "phone_launch_app", "phone_list_elements"),
            calls,
        )
        calls.clear()
        for (op in listOf("screenshot", "describe", "find_visually", "web_tap", "run_command", "finish")) {
            assertEquals(op, "unknown_phone_command", phone.call(op, JsonObject(emptyMap()))["error"]!!.jsonPrimitive.content)
        }
        assertEquals(emptyList<String>(), calls)
    }
}
