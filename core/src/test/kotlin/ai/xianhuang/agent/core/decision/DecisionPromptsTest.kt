package ai.xianhuang.agent.core.decision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** prompts/decision/ 的读法;测试用的三份题在 src/test/resources/prompts/decision/。 */
class DecisionPromptsTest {
    @Test fun readsChoiceInFileOrderAndFillsPlaceholders() {
        val q = DecisionPrompts.choice("test_choice", "app" to "淘宝")
        assertEquals("Which page is 淘宝 showing?", q.instructions)
        assertEquals(listOf("home", "search", "other"), q.options.keys.toList())
        assertEquals("A search page with an input box.", q.options["search"])
    }

    @Test fun missingPlaceholderFails() {
        try { DecisionPrompts.choice("test_choice"); fail() } catch (_: IllegalStateException) {}
    }

    @Test fun readsNoulAndScore() {
        val n = DecisionPrompts.question("test_noul") as DecisionQuestion.Noul
        assertEquals("The screen says the order was placed.", n.yes)
        assertEquals("Anything else.", n.no)
        val s = DecisionPrompts.question("test_score") as DecisionQuestion.Score
        assertEquals(listOf("Not started.", "Halfway.", "Done."), s.levels)
        assertTrue(DecisionPrompts.question("test_choice", "app" to "x") is DecisionQuestion.Choice)
    }

    /** state 写法:场景说明在 state 的第一个字段,后面是这次的材料;材料里不能再带 scenario。 */
    @Test fun stateStylePutsTheScenarioFirst() {
        val s = DecisionPrompts.state("message_route", kotlinx.serialization.json.buildJsonObject { put("task", kotlinx.serialization.json.JsonPrimitive("t")) })
        assertEquals(listOf("scenario", "task"), s.keys.toList())
        assertTrue(s.getValue("scenario").toString().startsWith("\"A phone assistant"))
        try { DecisionPrompts.state("message_route", kotlinx.serialization.json.buildJsonObject { put("scenario", kotlinx.serialization.json.JsonPrimitive("x")) }); fail() } catch (_: IllegalArgumentException) {}
        try { DecisionPrompts.state("test_choice", kotlinx.serialization.json.JsonObject(emptyMap())); fail() } catch (_: IllegalStateException) {}
    }

    /** 正式的问题文件(src/main/resources/prompts/decision/ 下除 README 外的每一份)都读得出来,选项名合规。 */
    @Test fun everyShippedQuestionParses() {
        val dir = File("src/main/resources/prompts/decision")
        for (f in dir.listFiles().orEmpty().filter { it.isFile && it.name != "README.md" }) {
            val name = f.nameWithoutExtension
            val keys = DecisionPrompts.entries(name).keys
            assertTrue("$name has no instructions", "instructions" in keys)
            keys.filter { it.startsWith("option.") }.forEach { k ->
                assertTrue("$name: bad option name $k", Regex("option\\.[a-z0-9_]+").matches(k))
            }
        }
        assertNull(dir.listFiles().orEmpty().firstOrNull { it.isFile && it.extension != "md" })
    }
}
