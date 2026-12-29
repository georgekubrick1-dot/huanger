package ai.xianhuang.agent.core.child

import ai.xianhuang.agent.core.model.Capabilities
import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.run.RunId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NumericAgentTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun exactDecimalsAndSortKeepTheOriginalItemIndices() {
        assertEquals("\"0.3\"", NumericAgent.calculate(obj("""{"operation":"sum","values":["0.1","0.2"]}"""))["result"].toString())
        assertEquals("1", NumericAgent.calculate(obj("""{"operation":"compare","values":["15.001","15"]}"""))["result"].toString())
        assertEquals("[{\"index\":1,\"value\":\"9.9\"},{\"index\":0,\"value\":\"15\"},{\"index\":2,\"value\":\"15\"}]",
            NumericAgent.calculate(obj("""{"operation":"sort","values":["15","9.90","15.00"]}"""))["result"].toString())
        for (bad in listOf("""{"operation":"divide","values":["1","0"]}""", """{"operation":"sum","values":["NaN"]}""",
            """{"operation":"shell","values":["1"]}""")) assertTrue(runCatching { NumericAgent.calculate(obj(bad)) }.isFailure)
    }

    @Test fun realChildFlowReceivesOnlyDataAndPureCalculationTool() = runTest {
        val sent = mutableListOf<Pair<String, List<Message>>>()
        var calls = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 16_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                sent += system to messages.toList()
                assertEquals(listOf("calculate_numbers"), tools.map { it.name })
                return if (calls++ == 0) ModelReply(listOf(Part.ToolCall("n", "calculate_numbers",
                    """{"operation":"sum","values":["12","4"]}""")), StopReason.ToolUse, null)
                else ModelReply(listOf(Part.Text("""{"findings":"总价16，超过15元预算"}""")), StopReason.EndTurn, null)
            }
        }
        val store = MemoryChildRunStore()
        val result = NumericAgent(model, store).check(RunId("parent"), "核对含配送费的总价是否在预算内", obj("""{"item":"12","delivery":"4","budget":"15","currency":"CNY"}"""))
        assertEquals(ChildPhase.Completed, result.phase)
        assertTrue(result.text, "\"result\":\"16\"" in result.text)
        assertEquals(ChildPhase.Completed, store.all().single().phase)
        assertEquals(1, sent.first().second.size)
        assertTrue(sent.first().first.length < 1000)
        assertFalse(sent.first().second.toString().contains("<memory>"))
        assertFalse(sent.first().first.contains("phone_tap"))
    }

    @Test fun unknownToolCannotBecomeExternalActionAndCancellationIsRecorded() = runTest {
        var calls = 0
        val model = object : ChatModel {
            override val capabilities = Capabilities(true, false, 16_000, false)
            override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply {
                if (calls++ > 0) {
                    assertTrue(messages.toString().contains("tool_not_available"))
                    throw CancellationException("cancelled")
                }
                return ModelReply(listOf(Part.ToolCall("bad", "phone_tap", "{}")), StopReason.ToolUse, null)
            }
        }
        val store = MemoryChildRunStore()
        try { NumericAgent(model, store).check(RunId("parent"), "compare", obj("""{"a":1}""")) }
        catch (_: CancellationException) { }
        assertEquals(ChildPhase.Interrupted, store.all().single().phase)
    }
}
