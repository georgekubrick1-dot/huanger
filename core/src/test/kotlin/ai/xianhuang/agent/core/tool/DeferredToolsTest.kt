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

    @Test fun unknownNamesOnlyFail() = runTest {
        val r = all().execute(call("load_tools", """{"names":["nope"]}""")).content
        assertEquals("false", r["ok"]!!.jsonPrimitive.content)
    }
}
