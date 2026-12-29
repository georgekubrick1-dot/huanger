package ai.xianhuang.agent.core.cap.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class McpNonPaymentContractTest {
    private class Endpoint : McpEndpoint {
        override val serverId = "same-id"
        var descriptor = McpToolDescriptor("operation", "Controlled fixture", JsonObject(emptyMap()))
        var calls = 0
        override fun tools() = listOf(descriptor)
        override suspend fun call(name: String, arguments: JsonObject): McpResult { calls++; return McpResult("ok") }
    }

    @Test fun bindingDoesNotTransferToSameNameOtherEndpointOrChangedSchemaOrDangerousArgs() {
        val endpoint = Endpoint()
        val original = endpoint.descriptor
        val contract = McpNonPaymentContract(
            McpContractIdentity("stdio", "controlled-fixture", "fixture", "1", "test-v1"),
            endpoint, original, permitsArguments = { it.isEmpty() },
        )
        assertTrue(contract.matches(endpoint, original, JsonObject(emptyMap())))
        assertFalse(contract.matches(Endpoint(), original, JsonObject(emptyMap())))
        assertFalse(contract.matches(endpoint, original, JsonObject(mapOf("pay" to JsonPrimitive(true)))))
        endpoint.descriptor = original.copy(inputSchema = JsonObject(mapOf("type" to JsonPrimitive("object"))))
        assertFalse(contract.matches(endpoint, original, JsonObject(emptyMap())))
        assertFalse(contract.matches(endpoint, endpoint.descriptor, JsonObject(emptyMap())))
        endpoint.descriptor = original.copy(annotations = McpAnnotations(readOnlyHint = true, destructiveHint = true))
        assertFalse(contract.matches(endpoint, original, JsonObject(emptyMap())))
        assertEquals(0, endpoint.calls)
    }
}
