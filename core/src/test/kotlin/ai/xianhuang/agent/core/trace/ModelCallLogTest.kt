package ai.xianhuang.agent.core.trace

import ai.xianhuang.agent.core.agent.FakeModel
import ai.xianhuang.agent.core.agent.OutcomeJudge
import ai.xianhuang.agent.core.model.Author
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.Role
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.prompt.Prompts
import ai.xianhuang.agent.core.testing.answerReply
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 0721:开发者记录要记全每次模型调用(主循环和旁路),不截断、不打 ***;超限时先丢重复的读屏树。 */
class ModelCallLogTest {
    @get:Rule val temp = TemporaryFolder()

    private fun calls(dir: File) = dir.listFiles()!!.filter { it.name != "manifest.json" }.sortedBy { it.name }
        .map { Json.parseToJsonElement(it.readText()).jsonObject }
    private fun manifest(dir: File) = Json.parseToJsonElement(File(dir, "manifest.json").readText()).jsonObject

    @Test fun sideCallIsRecordedInFullWithItsRole() = runBlocking {
        val dir = temp.newFolder()
        val log = ModelCallLog(dir)
        val model = FakeModel(answerReply("""{"outcome":"done","reason":"三家新机、两家二手都比了"}""")).logged({ log }, "light")
        OutcomeJudge(model).judge("去京东、拼多多比比 iPhone Duo 512G 哪个便宜", "拼多多 ¥16899 最便宜")
        val c = calls(dir).single()
        assertEquals("outcome_judge", c["role"]!!.jsonPrimitive.content)
        // 系统提示词全文、用户原话、模型原始回复都在
        assertEquals(Prompts.role("outcome_judge").trim(), c["system"]!!.jsonPrimitive.content.trim().take(Prompts.role("outcome_judge").trim().length))
        val all = c.toString()
        assertTrue("iPhone Duo 512G" in all && "三家新机、两家二手都比了" in all)
        assertFalse("***" in all)
        assertEquals(1, manifest(dir)["calls"]!!.jsonPrimitive.int)
        assertTrue("密码" in manifest(dir)["note"]!!.jsonPrimitive.content)
    }

    @Test fun typedTextAndBigBlocksAreNotMaskedOrCut() = runBlocking {
        val dir = temp.newFolder()
        val log = ModelCallLog(dir)
        val big = "价格 ¥16899 ".repeat(5_000) // 约 55 KB,超过以前的 32 KiB
        val history = listOf(
            Message(Role.User, listOf(Part.Text("帮我比价")), Author.User),
            Message(Role.Assistant, listOf(Part.ToolCall("c1", "phone_type_text", """{"text":"iPhone Duo 512G"}""")), Author.Huanger),
            Message(Role.Tool, listOf(Part.ToolResult("c1", big, false)), Author.Huanger),
        )
        val model = FakeModel(answerReply("好")).logged({ log })
        model.complete("SYSTEM", history, listOf(ToolSpec("phone_type_text", "输入", """{"type":"object"}""")))
        val c = calls(dir).single()
        val parts = c["messages"]!!.jsonArray.flatMap { it.jsonObject["parts"]!!.jsonArray }
        assertTrue(parts.any { it.jsonObject["arguments"]?.jsonPrimitive?.content == """{"text":"iPhone Duo 512G"}""" })
        assertTrue(parts.any { it.jsonObject["content"]?.jsonPrimitive?.content == big })
        assertEquals("phone_type_text", c["tools"]!!.jsonArray.single().jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("main", c["role"]!!.jsonPrimitive.content)
    }

    @Test fun overTheLimitRepeatedScreenTreesGoFirstThenRecordingStops() = runBlocking {
        val dir = temp.newFolder()
        val tree = """{"ok":true,"elements":[${(1..400).joinToString(",") { """{"ref":"@e$it","name":"商品 $it"}""" }}]}"""
        val log = ModelCallLog(dir, limitBytes = 3L * tree.length)
        val model = FakeModel(answerReply("a"), answerReply("b"), answerReply("c"), answerReply("d"), answerReply("e")).logged({ log })
        // 同一份读屏树反复出现在历史里:第一次照记,超限后再出现的换成指纹
        val history = mutableListOf(Message(Role.User, listOf(Part.Text("比价")), Author.User))
        repeat(5) { i ->
            history += Message(Role.Tool, listOf(Part.ToolResult("c$i", tree, false)), Author.Huanger)
            runCatching { model.complete("SYSTEM", history.toList(), emptyList()) }
        }
        val m = manifest(dir)
        assertTrue(m.toString(), (m["dropped"]!!.jsonObject["repeated_screen_tree"]?.jsonPrimitive?.int ?: 0) > 0)
        assertTrue(m.toString(), m["bytes"]!!.jsonPrimitive.content.toLong() <= 3L * tree.length)
        // 留下的调用里回复都在(模型请求和回复优先)
        assertTrue(calls(dir).all { it["reply"] != null })
        assertTrue(calls(dir).isNotEmpty())
    }

    /** 0721 真机:结局判定、方向核对在轨迹封口后才调模型,上传的 calls/ 里一个旁路调用都没有。封口后照记。 */
    @Test fun sideCallsAfterTheRunEndsAreStillRecorded() = runBlocking {
        val root = temp.newFolder()
        val store = TraceStore(root)
        val runId = "20261121-204255-8aglr5"
        val trace = store.start(runId)!!
        val model = FakeModel(answerReply("""{"outcome":"done","reason":"三家都比了"}""")).logged({ store.calls(runId) }, "light")
        store.finish(trace)
        OutcomeJudge(model).judge("帮我去淘宝、闲鱼、小米商城比比小米手环9 哪家最便宜", "闲鱼二手 ¥100 最便宜")
        val c = calls(File(File(root, runId), TraceStore.CALLS_DIR)).single()
        assertEquals("outcome_judge", c["role"]!!.jsonPrimitive.content)
        assertTrue("小米手环9" in c.toString())
    }
}
