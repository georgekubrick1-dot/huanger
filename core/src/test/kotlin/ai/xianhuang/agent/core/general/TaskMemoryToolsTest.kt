package ai.xianhuang.agent.core.general

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.memory.TaskMemory
import ai.xianhuang.agent.core.memory.TaskMemoryIndex
import ai.xianhuang.agent.core.memory.TaskMemoryPersistence
import ai.xianhuang.agent.core.memory.TaskMemoryStep
import ai.xianhuang.agent.core.memory.TaskMemoryStore
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.tool.ActionPass
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class TaskMemoryToolsTest {
    private class Mem(val items: List<TaskMemory>) : TaskMemoryPersistence {
        override fun load() = items
        override fun save(items: List<TaskMemory>) {}
    }

    private val day = { d: String -> LocalDate.parse(d).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 3_600_000 }
    private val coffee = TaskMemory("t1", "在美团点瑞幸拿铁", "办成：点了拿铁", listOf("com.sankuai.meituan"), emptyList(), day("2026-11-01"),
        listOf(TaskMemoryStep(day("2026-11-01"), "打开 App · 美团"), TaskMemoryStep(day("2026-11-01") + 60_000, "点按 · 美团(对外发出)")))
    private val ticket = TaskMemory("t2", "查明天去上海的高铁", "办成：G1 08:00 有票", listOf("com.MobileTicket"), listOf("www.12306.cn"), day("2026-11-10"),
        listOf(TaskMemoryStep(day("2026-11-10"), "打开网页 · www.12306.cn")))
    private val store = TaskMemoryStore(Mem(listOf(coffee, ticket)))

    private fun tools(s: TaskMemoryStore? = store) = toolDispatcher(FakeScreen(), taskMemory = s)
    private fun call(name: String, args: String) = runBlocking { tools().execute(Part.ToolCall("x", name, args), ActionPass()).content }

    @Test fun offeredOnlyWithStore() {
        val names = tools().definitions().map { it.name }
        assertTrue(TASK_MEMORY_SEARCH in names && TASK_MEMORY_READ in names)
        val none = tools(null).definitions().map { it.name }
        assertFalse(TASK_MEMORY_SEARCH in none || TASK_MEMORY_READ in none)
    }

    @Test fun searchListsNewestFirstWithoutSteps() {
        val all = call(TASK_MEMORY_SEARCH, "{}")["tasks"] as JsonArray
        assertEquals(listOf("t2", "t1"), all.map { (it as JsonObject)["id"]!!.jsonPrimitive.content })
        assertEquals(JsonPrimitive(1), (all[0] as JsonObject)["steps"])
        val byWord = call(TASK_MEMORY_SEARCH, """{"query":"拿铁 美团"}""")["tasks"] as JsonArray
        assertEquals(listOf("t1"), byWord.map { (it as JsonObject)["id"]!!.jsonPrimitive.content })
        val byApp = call(TASK_MEMORY_SEARCH, """{"app":"com.MobileTicket"}""")["tasks"] as JsonArray
        assertEquals(1, byApp.size)
        val since = call(TASK_MEMORY_SEARCH, """{"since":"2026-11-05"}""")["tasks"] as JsonArray
        assertEquals(listOf("t2"), since.map { (it as JsonObject)["id"]!!.jsonPrimitive.content })
    }

    @Test fun searchExplainsEmptyAndBadDate() {
        val none = call(TASK_MEMORY_SEARCH, """{"query":"火锅"}""")
        assertEquals(0, (none["tasks"] as JsonArray).size)
        assertTrue(none.containsKey("message"))
        val bad = call(TASK_MEMORY_SEARCH, """{"since":"昨天"}""")
        assertEquals("since_invalid", bad["error"]!!.jsonPrimitive.content)
    }

    @Test fun readGivesStepsAndRejectsUnknownId() {
        val r = call(TASK_MEMORY_READ, """{"id":"t1"}""")
        val steps = r["steps"] as JsonArray
        assertEquals(2, steps.size)
        assertEquals("点按 · 美团(对外发出)", (steps[1] as JsonObject)["did"]!!.jsonPrimitive.content)
        assertEquals("not_found", call(TASK_MEMORY_READ, """{"id":"zzz"}""")["error"]!!.jsonPrimitive.content)
    }

    @Test fun indexMatchesSitesAndStepsCaseInsensitively() {
        val idx = TaskMemoryIndex(listOf(coffee, ticket))
        assertEquals(listOf("t2"), idx.search("12306", null, null, 10).map { it.id })
        assertEquals(listOf("t2"), idx.search("WWW.12306", null, null, 10).map { it.id })
        assertEquals(1, idx.search("", null, null, 1).size)
    }
}
