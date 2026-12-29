package ai.xianhuang.agent.core.model

interface ChatModel {
    val capabilities: Capabilities

    /** 模型名,只用于记录。 */
    val name: String get() = ""

    /** 429 限流冷却按它分开算(见 [ai.xianhuang.agent.core.net.RateLimitGovernor]);null 时不参与共享冷却,照 RetryPolicy 逐请求退避。 */
    val rateLimitKey: RateLimitKey? get() = null

    /** 失败时抛 [ModelError]。 */
    suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply
}

/** 支持逐段文字的模型；不支持的实现继续走 [ChatModel.complete]。 */
interface StreamingChatModel : ChatModel {
    /** [onText] 收到的是本次请求已生成的可见文字全文；不包含模型私有思考或工具参数。 */
    suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply
}

/**
 * 限流冷却的归属:请求地址([endpoint],不含查询串)+ 模型名([model])。
 * 不同模型(主模型、轻量模型、看图模型)即使同一家服务商也各自冷却;账户级的冷却见 [RateLimitGovernor] 的 accountWide。
 */
data class RateLimitKey(val endpoint: String, val model: String)
