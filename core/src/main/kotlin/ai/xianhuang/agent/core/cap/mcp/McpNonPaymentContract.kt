package ai.xianhuang.agent.core.cap.mcp

import kotlinx.serialization.json.JsonObject

/**
 * Only a fixed host adapter with an audited transport/operation contract may issue this binding.
 * Neither a user-edited connection config nor server annotations are evidence of non-payment.
 * Identity fields are audit provenance, NOT authenticated by this value object: the issuing adapter
 * must verify them against the actual connected transport/server before constructing a binding.
 */
data class McpContractIdentity(
    val transport: String,
    val exactAddressOrPackageDigest: String,
    val serverName: String,
    val serverVersion: String,
    val adapterVersion: String,
) {
    init {
        require(transport in setOf("streamable-http", "http-sse", "stdio"))
        require(listOf(exactAddressOrPackageDigest, serverName, serverVersion, adapterVersion).all { it.isNotBlank() })
    }
}

/** Per-connection, per-original-operation binding. It is never portable to a second endpoint. */
class McpNonPaymentContract(
    val identity: McpContractIdentity,
    private val endpoint: McpEndpoint,
    private val original: McpToolDescriptor,
    /** Must enforce the audited operation's complete argument grammar/effects, not its annotations. */
    private val permitsArguments: (JsonObject) -> Boolean,
) {
    fun matches(actualEndpoint: McpEndpoint, descriptor: McpToolDescriptor, args: JsonObject): Boolean =
        actualEndpoint === endpoint && descriptor == original &&
            !descriptor.annotations.let { it.destructiveHint == true || it.openWorldHint == true } &&
            // Detect changed live catalogs too; the same tool name alone is never a binding.
            actualEndpoint.tools().singleOrNull { it.name == original.name } == original &&
            permitsArguments(args)
}
