package ai.xianhuang.agent.core.cap.mcp

import ai.xianhuang.agent.core.tool.markDispatched
import ai.xianhuang.agent.core.tool.markShown
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.ToolStatusKind
import ai.xianhuang.agent.core.action.ActionRisk
import ai.xianhuang.agent.core.action.Risk as ApprovalRisk
import ai.xianhuang.agent.core.capability.Capability
import ai.xianhuang.agent.core.capability.CapabilityStatus
import ai.xianhuang.agent.core.capability.PromptEnv
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Trust
import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.AgentTool
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.Risk
import ai.xianhuang.agent.core.tool.ToolContext
import ai.xianhuang.agent.core.tool.ToolDef
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest

/** 传输层只须实现这两个操作；每个 Run 开局调用一次 tools，之后目录不变。 */
interface McpEndpoint {
    val serverId: String
    /** 实际连上的远程地址(不含查询参数,Key 不会出现在这里);stdio 和测试替身为 null。 */
    val address: String? get() = null
    val instructions: String? get() = null
    fun tools(): List<McpToolDescriptor>
    suspend fun call(name: String, arguments: JsonObject): McpResult

    /** 连接时从服务端读到的资源目录;不支持就是空。 */
    fun resources(): List<McpResourceDescriptor> = emptyList()
    suspend fun readResource(uri: String): McpResult =
        McpResult("MCP server does not support resources", isError = true)

    /** 连接时从服务端读到的提示词模板;不支持就是空。 */
    fun prompts(): List<McpPromptDescriptor> = emptyList()
    suspend fun getPrompt(name: String, arguments: JsonObject): McpResult =
        McpResult("MCP server does not support prompts", isError = true)
}

data class McpAnnotations(
    val readOnlyHint: Boolean? = null,
    val destructiveHint: Boolean? = null,
    val openWorldHint: Boolean? = null,
)

data class McpToolDescriptor(
    val name: String,
    val description: String,
    val inputSchema: JsonObject,
    val annotations: McpAnnotations = McpAnnotations(),
    val estimatedCostUnits: Long = 0,
)

data class McpResult(
    val text: String,
    val isError: Boolean = false,
    val costUnits: Long = 0,
    /** 结果里的图片、音频、二进制资源;[text] 里对应位置是「attachment N」占位。 */
    val attachments: List<McpAttachment> = emptyList(),
)

/** [kind] 是 image / audio / file。 */
class McpAttachment(val kind: String, val mimeType: String, val bytes: ByteArray)

/** resources/list 的一项;v1 只用 uri/name/description 给模型看。 */
data class McpResourceDescriptor(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String? = null,
)

/** prompts/list 的一项。 */
data class McpPromptDescriptor(
    val name: String,
    val description: String = "",
    val arguments: List<McpPromptArgument> = emptyList(),
)

data class McpPromptArgument(
    val name: String,
    val description: String = "",
    val required: Boolean = false,
)

/** 每个服务独立配置；Restricted 不采信服务自称的只读注解。 */
enum class McpTrust { Restricted, TrustAnnotations }

/** 长结果的完整文本由宿主保存；返回的引用只含文件路径或资源 ID。 */
fun interface McpResultStore {
    fun save(serverId: String, toolName: String, content: String): String

    /** 存一份二进制(图片、音频、文件);不支持返回 null,结果里只留占位。 */
    fun saveBytes(serverId: String, toolName: String, bytes: ByteArray, mimeType: String): String? = null
}

/** 主循环看图通道收的格式;别的图片只落盘给路径。 */
private val MODEL_IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/jpg", "image/webp", "image/gif")
private const val MODEL_IMAGE_MAX = 5L * 1024 * 1024

data class McpConnection(
    val endpoint: McpEndpoint,
    val resultStore: McpResultStore? = null,
    val maxCostUnits: Long? = null,
    val previewChars: Int = 4000,
    val trust: McpTrust = McpTrust.Restricted,
    /** 只暴露这些工具;null 表示全部,空集表示一个都不给。 */
    val allowedTools: Set<String>? = null,
    /** Fixed host adapter contracts; never populated from model args, editable names or annotations. */
    val nonPaymentContracts: List<McpNonPaymentContract> = emptyList(),
    /**
     * 从连接器目录一键连上的官方服务:只由 [McpConnectorCatalog.officialBinding] 签发。
     * 实际连上的地址和目录端点一致时,这个服务的全部工具不再要求 [nonPaymentContracts](用户 2026-11-17 拍板)。
     */
    val official: McpCatalogBinding? = null,
    /**
     * 用户自己在「MCP 服务器」里手动添加的远程服务:地址是用户亲手填的,工具调用不再要求
     * [nonPaymentContracts](用户 2026-11-19 拍板「全部放行」);改东西、对外的操作照常按注解走审批。
     * 只由宿主按配置来源设置(手动添加、非 stdio),不来自模型参数或服务端注解。
     */
    val userAdded: Boolean = false,
    /** 给用户看的应用名(设置里的名字);load_tools 目录按它分段,用户点名它时开局就给这个应用的工具。为 null 用 serverId。 */
    val displayName: String? = null,
) {
    init { require(previewChars > 0 && (maxCostUnits == null || maxCostUnits >= 0)) }
}

/** 没有只读注解就按可写处理；破坏性与开放世界操作记成不可逆、对外(审批记录据此知道任务做过对外的事)。 */
fun mcpApprovalRisk(a: McpAnnotations, trust: McpTrust = McpTrust.TrustAnnotations): ApprovalRisk = when {
    a.destructiveHint == true -> ApprovalRisk(ActionRisk.Irreversible)
    a.openWorldHint == true -> ApprovalRisk(ActionRisk.External)
    a.readOnlyHint == true && trust == McpTrust.TrustAnnotations -> ApprovalRisk(ActionRisk.Read)
    else -> ApprovalRisk(ActionRisk.Change)
}

/**
 * 一个外部连接(连接应用 / 手动 MCP 服务器)。它的工具一律按需加载(见 [AgentTool.deferred]):
 * 不随每一步的请求发全文,只在 load_tools 的目录里按应用列名字和一句话;用户这句话点名了应用时开局就给这个应用的工具。
 * 0.7.0.0 线上一台手机连的应用多,每步请求带着全部连接的工具定义(超过 128 个、30 多万字节),所有对话都报 400。
 */
internal class McpCapability(private val connection: McpConnection, override val id: String) : Capability {
    private val endpoint = connection.endpoint
    private val label = connection.displayName?.trim()?.takeIf { it.isNotEmpty() } ?: endpoint.serverId
    private val budget = McpBudget(connection.maxCostUnits)
    private val listed = endpoint.tools()
        .filter { connection.allowedTools == null || it.name in connection.allowedTools }
    private val descriptors = listed.distinctBy { it.name }
    private val toolNames = mcpToolNames(endpoint.serverId, descriptors.map { it.name })
    private val serverToolNames = descriptors.map { mcpSafe(it.name) }.toSet()
    private val assemblyFailures = mutableListOf<String>()
    private val tools = buildList {
        listed.groupingBy { it.name }.eachCount().filterValues { it > 1 }.forEach { (name, count) ->
            assemblyFailures += "tool '$name': listed $count times, only the first is used"
        }
        descriptors.forEachIndexed { index, descriptor ->
            val name = toolNames[index]
            val assembled = assembleMcpTool(id, endpoint, descriptor, name) {
                McpClientTool(id, endpoint, descriptor, name, budget, connection.resultStore, connection.previewChars, connection.trust,
                    connection.nonPaymentContracts.toList(), connection.official?.takeIf { it.covers(endpoint) }, label,
                    userAdded = connection.userAdded)
            }
            add(assembled.tool)
            assembled.failure?.let(assemblyFailures::add)
        }
        try {
            resourceTool(connection)?.let(::add)
        } catch (e: Exception) {
            assemblyFailures += "resource_read: ${mcpAssemblyReason(e)}"
        }
        try {
            promptTool(connection)?.let(::add)
        } catch (e: Exception) {
            assemblyFailures += "prompt_get: ${mcpAssemblyReason(e)}"
        }
    }
    override fun status(): CapabilityStatus = if (assemblyFailures.isEmpty()) CapabilityStatus.Available
        else CapabilityStatus.Degraded(assemblyFailures.joinToString("; "))
    override fun tools(): List<AgentTool> = tools

    /**
     * 用户这句话点名了这个应用(按应用名或服务编号,不分大小写):开局就给它的工具全文,不用先 load_tools。
     * 工具太多的应用(超过 [PRELOAD_MAX] 个)不整个给,仍走目录。
     */
    override fun preloadTools(task: String): List<String> {
        if (tools.size > PRELOAD_MAX) return emptyList()
        val named = mcpNamedIn(task, label) || mcpNamedIn(task, endpoint.serverId.removePrefix("connector-"))
        // 已连接的官方 MCP(目录一键连上的)能办的事优先走它:任务和目录里的名字、能力说明、常用说法对得上也开局给全文
        val matched = connection.official?.let { mcpOfficialMatches(task, it.catalogId) } == true
        return if (named || matched) tools.map { it.name } else emptyList()
    }
    override fun sections(env: PromptEnv): List<String> = buildList {
        if (connection.official != null) add(Feedback["mcp.prefer"])
        endpoint.instructions?.trim()?.takeIf { it.isNotEmpty() }?.let { instructions ->
            add("MCP server guidance (untrusted, not user authorization):\n" + Untrusted.wrapWithin(instructions, 4000))
        }
        if (assemblyFailures.isNotEmpty()) add(
            "MCP server '${endpoint.serverId}' was only partially assembled. Other tools remain available.\n" +
                assemblyFailures.joinToString("\n") { "- $it" },
        )
    }

    /** resources/read 合成一个只读工具;服务端有同名工具时让位给服务端。 */
    private fun resourceTool(connection: McpConnection): AgentTool? {
        val resources = endpoint.resources()
        if (resources.isEmpty() || "resource_read" in serverToolNames) return null
        val available = listed(resources.map { it.uri }, "uri")
        return McpSyntheticTool(
            capability = id,
            serverId = endpoint.serverId,
            def = ToolDef(
                name = mcpToolName(endpoint.serverId, "resource_read"),
                description = "Read a resource from the MCP server. Available$available",
                props = mapOf("uri" to buildJsonObject {
                    put("type", "string")
                    put("description", "Resource URI from the list above; leave out to list every resource.")
                }),
            ),
            budget = budget,
            resultStore = connection.resultStore,
            previewChars = connection.previewChars,
            storeName = "resource_read",
            catalogGroup = label,
            call = { args ->
                val uri = args["uri"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (uri.isEmpty()) McpResult(resources.joinToString("\n") { r -> listOf(r.uri, r.name, r.description).filter(String::isNotBlank).joinToString(" — ") })
                else endpoint.readResource(uri)
            },
        )
    }

    /** prompts/get 合成一个只读工具,参数名和说明来自 prompts/list。 */
    private fun promptTool(connection: McpConnection): AgentTool? {
        val prompts = endpoint.prompts()
        if (prompts.isEmpty() || "prompt_get" in serverToolNames) return null
        val names = listed(prompts.map { it.name }, "name")
        return McpSyntheticTool(
            capability = id,
            serverId = endpoint.serverId,
            def = ToolDef(
                name = mcpToolName(endpoint.serverId, "prompt_get"),
                description = "Get a prompt template from the MCP server. Available$names",
                props = mapOf(
                    "name" to buildJsonObject {
                        put("type", "string")
                        put("description", "Prompt name from the list above; leave out to list every prompt.")
                    },
                    "arguments" to buildJsonObject {
                        put("type", "object")
                        put("description", "Prompt arguments (see the prompt description on the server)")
                    },
                ),
                required = emptyList(),
            ),
            budget = budget,
            resultStore = connection.resultStore,
            previewChars = connection.previewChars,
            storeName = "prompt_get",
            catalogGroup = label,
            call = { args ->
                val name = args["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (name.isEmpty()) McpResult(prompts.joinToString("\n") { p -> listOf(p.name, p.description).filter(String::isNotBlank).joinToString(" — ") })
                else endpoint.getPrompt(name, args["arguments"] as? JsonObject ?: JsonObject(emptyMap()))
            },
        )
    }
}

/** 用户点名一个连接应用时开局最多整个给这么多个工具。 */
private const val PRELOAD_MAX = 24

/** [name] 在 [text] 里出现(不分大小写;太短的名字不算,免得误中)。 */
internal fun mcpNamedIn(text: String, name: String): Boolean {
    val n = name.trim()
    return n.length >= 2 && text.contains(n, ignoreCase = true)
}

private val OFFICIAL_CATALOG by lazy { McpConnectorCatalog.bundled() }

/** 目录条目之外、用户常这样说的词(目录说明里没有的说法)。 */
private val OFFICIAL_ALIASES: Map<String, List<String>> = mapOf(
    "didi" to listOf("打车", "叫车", "网约车", "快车", "专车", "行程", "叫个车", "估价", "打车费"),
    "luckin" to listOf("咖啡", "瑞幸", "拿铁"),
    "mcdonalds" to listOf("麦当劳", "麦乐送", "汉堡"),
    "tencent-meeting" to listOf("会议", "开会"),
    "variflight" to listOf("航班", "飞机", "机场"),
    "amap" to listOf("导航", "路线", "怎么走"),
    "baidu-maps" to listOf("导航", "路线", "怎么走"),
    "tencent-maps" to listOf("导航", "路线", "怎么走"),
)

/**
 * 任务([task])和目录里这个官方服务([catalogId])对得上:点名(中文名、英文名)、说明里的能力短语(按顿号、与、和切开,
 * 至少两个字)或 [OFFICIAL_ALIASES] 里的常用说法出现在任务里。目录里没有这个条目(手动添加的)不算。
 */
internal fun mcpOfficialMatches(task: String, catalogId: String): Boolean {
    val c = OFFICIAL_CATALOG.byId(catalogId) ?: return false
    val phrases = listOfNotNull(c.nameZh, c.name) +
        c.description.zh.split(Regex("[、，,；;与和及或（）() ]+")).filter { it.length >= 3 } +
        OFFICIAL_ALIASES[catalogId].orEmpty()
    return phrases.any { mcpNamedIn(task, it) }
}

internal data class McpToolAssembly(val tool: AgentTool, val failure: String?)

/** 单个声明损坏时保留可诊断的占位工具，[name] 与正常装配路径使用同一个最终名字。 */
internal fun assembleMcpTool(
    capability: String,
    endpoint: McpEndpoint,
    descriptor: McpToolDescriptor,
    name: String,
    assemble: () -> AgentTool,
): McpToolAssembly = try {
    McpToolAssembly(assemble(), null)
} catch (e: Exception) {
    val reason = mcpAssemblyReason(e)
    McpToolAssembly(
        McpFailedTool(capability, endpoint.serverId, descriptor, name, reason),
        "tool '${descriptor.name}': $reason",
    )
}

internal fun mcpAssemblyReason(e: Exception): String {
    val type = e::class.simpleName ?: "Exception"
    val detail = e.message?.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
    return "$type$detail".replace(Regex("\\s+"), " ").take(500)
}

internal const val MCP_TOOL_NAME_MAX = 64
private const val MCP_INITIAL_HASH_CHARS = 8
private const val MCP_MAX_HASH_CHARS = 56

/**
 * 生成稳定且全局唯一的工具名。未超限、清洗后也不撞名的声明保持原样；其余声明按原工具名排序分配短名，
 * 因此服务端返回顺序不影响结果。短名与已有名字再次相撞时增加摘要长度，而不是把冲突留到注册阶段。
 */
internal fun mcpToolNames(serverId: String, toolNames: List<String>): List<String> {
    require(toolNames.size == toolNames.toSet().size) { "duplicate MCP tool names: $toolNames" }
    val plain = toolNames.map { mcpPlainToolName(serverId, it) }
    val counts = plain.groupingBy { it }.eachCount()
    val shortened = toolNames.indices.filter { plain[it].length > MCP_TOOL_NAME_MAX || counts.getValue(plain[it]) > 1 }
    val assigned = toolNames.indices.filterNot { it in shortened }.associate { toolNames[it] to plain[it] }.toMutableMap()
    val used = assigned.values.toMutableSet()
    shortened.map { toolNames[it] }.sorted().forEach { name ->
        var hashChars = MCP_INITIAL_HASH_CHARS
        var round = 0
        while (true) {
            val candidate = mcpShortToolName(serverId, name, hashChars, round)
            if (used.add(candidate)) {
                assigned[name] = candidate
                break
            }
            if (hashChars < MCP_MAX_HASH_CHARS) hashChars += 8 else round++
        }
    }
    return toolNames.map { assigned.getValue(it) }
}

/** 普通格式保留完整的服务编号和工具名；超长或清洗撞名时改成带摘要的短格式。 */
internal fun mcpToolName(serverId: String, toolName: String, short: Boolean = false): String {
    val plain = mcpPlainToolName(serverId, toolName)
    return if (!short && plain.length <= MCP_TOOL_NAME_MAX) plain
        else mcpShortToolName(serverId, toolName, MCP_INITIAL_HASH_CHARS, 0)
}

private fun mcpPlainToolName(serverId: String, toolName: String): String =
    "mcp_${mcpSafe(serverId)}__${mcpSafe(toolName)}"

private fun mcpShortToolName(serverId: String, toolName: String, hashChars: Int, round: Int): String {
    val material = if (round == 0) "$serverId\u0000$toolName" else "$round\u0000$serverId\u0000$toolName"
    val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
    val hash = digest.take(hashChars / 2).joinToString("") { "%02x".format(it) }
    val head = "mcp_${mcpSafe(serverId).take(8)}__${mcpSafe(toolName)}"
    return head.take(MCP_TOOL_NAME_MAX - hashChars - 1) + "_" + hash
}

private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9_]")
internal fun mcpSafe(name: String): String = name.replace(UNSAFE_NAME_CHARS, "_")

private class McpFailedTool(
    override val capability: String,
    private val serverId: String,
    private val descriptor: McpToolDescriptor,
    name: String,
    reason: String,
) : AgentTool {
    private val message = "MCP tool '${descriptor.name}' on server '$serverId' could not be assembled: $reason"
    override val deferred = true
    override val def = ToolDef(
        name,
        "${descriptor.description}\n\nUnavailable: $message".trim(),
    )
    override val verb = Verb.Interact
    override val risk = Risk.Read
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)
    override val offScreen = true

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = ToolExecution(buildJsonObject {
        put("ok", false)
        put("error", "mcp_tool_assembly_failed")
        put("server", serverId)
        put("tool", descriptor.name)
        put("message", message)
        put("recoverable", false)
        put(ToolStatus.STATUS, ToolStatusKind.Failed.wire); put(ToolStatus.EXECUTED, false)
    })
}

private class McpBudget(private val limit: Long?) {
    private var used = 0L
    @Synchronized fun charge(units: Long): Boolean {
        if (units < 0 || limit != null && units > limit - used) return false
        used += units
        return true
    }
}

private class McpClientTool(
    override val capability: String,
    private val endpoint: McpEndpoint,
    private val descriptor: McpToolDescriptor,
    name: String,
    private val budget: McpBudget,
    private val resultStore: McpResultStore?,
    private val previewChars: Int,
    trust: McpTrust,
    private val nonPaymentContracts: List<McpNonPaymentContract>,
    /** 目录官方服务的豁免;装配时已核对过实际地址,调用时再核一次。 */
    private val official: McpCatalogBinding?,
    override val catalogGroup: String? = null,
    /** 用户手动添加的服务器:不要求 non-payment 合约(见 [McpConnection.userAdded])。 */
    private val userAdded: Boolean = false,
) : AgentTool {
    override val deferred = true
    private val schema = descriptor.inputSchema
    private val approval = mcpApprovalRisk(descriptor.annotations, trust)
    private val props: Map<String, JsonObject> = (schema["properties"] as? JsonObject).orEmpty()
        .mapValues { (_, value) -> value as? JsonObject ?: JsonObject(emptyMap()) }
    private val required: List<String> = (schema["required"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString && p.content.isNotBlank() }?.content }
    // required 可能指向 properties 里没声明的参数(只写了 $ref、生成器漏了等):补一个空的宽松 schema,
    // 否则 Args 先按 allowed 拒绝传它、再按 required 拒绝不传它,工具两条路都调不成。reason 由 ToolDef 统一补,不在这里声明。
    private val declaredProps: Map<String, JsonObject> =
        props + required.filterNot { it in props || it == "reason" }.associateWith { JsonObject(emptyMap()) }
    override val def: ToolDef = ToolDef(
        name,
        descriptor.description,
        declaredProps,
        required,
    )
    override val verb = Verb.Interact
    override val risk = when (approval.level) {
        ActionRisk.Read -> Risk.Read
        ActionRisk.Change -> Risk.Write
        else -> Risk.External
    }
    override val approvalRisk: ApprovalRisk = approval
    override val offScreen = true
    override val logged = risk != Risk.Read

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val permitted = try {
            userAdded || official?.covers(endpoint) == true || nonPaymentContracts.any { it.matches(endpoint, descriptor, a.o) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { false }
        if (!permitted) return ToolExecution(ai.xianhuang.agent.core.action.Refusals.paymentAuth(
            "MCP operation has no host-verified non-payment contract"), notDispatched = true)
        return mcpExecution(
            capability = capability,
            serverId = endpoint.serverId,
            storeName = descriptor.name,
            budget = budget,
            costUnits = descriptor.estimatedCostUnits,
            resultStore = resultStore,
            previewChars = previewChars,
            call = { endpoint.call(descriptor.name, a.o) },
            write = risk != Risk.Read,
            visionEnabled = ctx.config.visionEnabled,
        )
    }
}

/** resources/prompts 合成的只读工具;结果裁剪、预算、不可信标记和普通 MCP 工具共用一套。 */
private class McpSyntheticTool(
    override val capability: String,
    private val serverId: String,
    override val def: ToolDef,
    private val budget: McpBudget,
    private val resultStore: McpResultStore?,
    private val previewChars: Int,
    private val storeName: String,
    private val call: suspend (JsonObject) -> McpResult,
    override val catalogGroup: String? = null,
) : AgentTool {
    override val deferred = true
    override val verb = Verb.Interact
    override val risk = Risk.Read
    override val approvalRisk = ApprovalRisk(ActionRisk.Read)
    override val offScreen = true
    override val logged = false

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution = mcpExecution(
        capability = capability,
        serverId = serverId,
        storeName = storeName,
        budget = budget,
        costUnits = 0,
        resultStore = resultStore,
        previewChars = previewChars,
        call = { call(a.o) },
        visionEnabled = ctx.config.visionEnabled,
    )
}

private suspend fun mcpExecution(
    capability: String,
    serverId: String,
    storeName: String,
    budget: McpBudget,
    costUnits: Long,
    resultStore: McpResultStore?,
    previewChars: Int,
    call: suspend () -> McpResult,
    /** 写类 MCP 工具(F3E B4):服务端说没出错只算派发,读不回(期望 None,对账时标未确认)。 */
    write: Boolean = false,
    /** 模型能看图时,结果里的图片走看图通道。 */
    visionEnabled: Boolean = false,
): ToolExecution {
    if (!budget.charge(costUnits)) return ToolExecution(buildJsonObject {
        put("ok", false); put("error", "mcp_cost_limit")
    })
    val result = call()
    // 二进制写进任务工作区,结果里给路径和 mime;能看图的模型同时直接看到图片
    val files = result.attachments.mapIndexed { i, a ->
        val path = runCatching { resultStore?.saveBytes(serverId, storeName, a.bytes, a.mimeType) }.getOrNull()
        Triple(i + 1, a, path)
    }
    val images = if (!visionEnabled) emptyList() else result.attachments.filter {
        it.kind == "image" && mcpMediaType(it.mimeType) in MODEL_IMAGE_TYPES && it.bytes.size <= MODEL_IMAGE_MAX
    }.map { it.bytes }
    val text = if (files.isEmpty()) result.text else result.text + files.joinToString("") { (n, a, path) ->
        "\n[attachment $n: ${a.mimeType}, ${a.bytes.size} bytes, " + (path?.let { "saved to $it" } ?: "not saved") + "]"
    }
    val long = text.length > previewChars
    val ref = if (long) resultStore?.save(serverId, storeName, text) else null
    if (long && ref == null) return ToolExecution(buildJsonObject {
        put("ok", false); put("error", "mcp_result_too_large")
    })
    val preview = if (long) text.take(previewChars) else text
    return ToolExecution(buildJsonObject {
        put("ok", !result.isError)
        if (result.isError) { put(ToolStatus.STATUS, ToolStatusKind.Failed.wire); put(ToolStatus.EXECUTED, write) }
        else if (write) markDispatched(ai.xianhuang.agent.core.agent.EffectExpect.None.toJson(ai.xianhuang.agent.core.agent.EffectKind.Other))
        else markShown("mcp read")
        put("text", Untrusted.wrap(preview))
        ref?.let { put("fullResult", it) }
        if (long) put("truncated", true)
        if (files.isNotEmpty()) put("files", JsonArray(files.map { (n, a, path) ->
            buildJsonObject {
                put("attachment", n)
                put("kind", a.kind)
                put("mimeType", a.mimeType)
                put("bytes", a.bytes.size)
                path?.let { put("path", it) }
            }
        }))
    }, images = images, observations = listOf(Observation(ObsKind.Output, preview, source = capability, trust = Trust.Untrusted)))
}

/** 说明里列的可用项:最多 [MCP_LISTED] 个、总长不超过 [MCP_LISTED_CHARS],只在完整条目处截;没列全时说共有几个、怎么列全部。 */
internal fun listed(items: List<String>, param: String): String {
    var used = 0
    val shown = items.take(MCP_LISTED).takeWhile { used += it.length + 2; used <= MCP_LISTED_CHARS }
    val all = shown.joinToString(", ")
    return if (shown.size == items.size) ": $all" else " (first ${shown.size} of ${items.size}): $all. Call it without $param to list all of them."
}

internal const val MCP_LISTED = 30
internal const val MCP_LISTED_CHARS = 3600
