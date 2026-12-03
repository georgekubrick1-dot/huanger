package ai.xianhuang.agent.core.usage

import ai.xianhuang.agent.core.model.ChatModel
import ai.xianhuang.agent.core.model.Message
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.ModelRole
import ai.xianhuang.agent.core.model.StreamingChatModel
import ai.xianhuang.agent.core.model.ToolSpec
import ai.xianhuang.agent.core.model.Usage
import kotlinx.coroutines.currentCoroutineContext

/** 一次调用是为哪个用途发的。存储里记 [key];认不出的 key(以后的版本写的)读成 [Other]。 */
enum class UsagePurpose(val key: String) {
    Main("main"), Vision("vision"), Light("light"), Other("other"), Proactive("proactive");

    companion object {
        fun of(role: ModelRole): UsagePurpose = when (role) {
            ModelRole.Main -> Main
            ModelRole.Vision -> Vision
            ModelRole.Light -> Light
        }

        fun of(key: String): UsagePurpose = entries.firstOrNull { it.key == key } ?: Other
    }
}

/** 一个模型是谁的、为哪个用途建的:记用量时原样带上。[providerName] 是建模型时服务商的名字(服务商删了也留着)。 */
data class UsageSource(val providerId: String, val providerName: String, val model: String, val purpose: UsagePurpose)

/** 一次调用的结果:[usage] 为 null 表示服务商没报用量(或调用失败),这次只算次数,不估 token。 */
fun interface UsageSink {
    fun record(source: UsageSource, usage: Usage?)
}

/**
 * 给模型套上计量:每次 [ChatModel.complete](及逐段文字的那一路)结束都记一笔,成功且带用量的记 token,
 * 没报用量、抛错(含取消)的只记次数。对调用方透明:名字、能力照旧,异常原样抛出,逐段文字照常回调;
 * 原模型支持逐段文字,套上的也支持。记账本身出错不影响调用。
 *
 * 每次真正发请求之前先看上限:本次运行的 Token 上限([RunUsageTally.checkBudget]),再是 [beforeCall]
 * (宿主查这家服务商当天的用量,到了抛 [ai.xianhuang.agent.core.model.ModelError.DailyBudgetExceeded])。
 * 被拦下的请求不调用模型、不记账,运行合计也不加一笔。
 */
fun ChatModel.metered(
    source: UsageSource, sink: UsageSink,
    /**
     * 适配器在同一次调用里再发一个请求(兼容重试、刷新令牌后重发)之前调,第二个参数是这次调用已经发出的请求数——
     * 它们要等这次调用结束才记进账本,按次数设上限的调用方得自己把它们加上。抛出就不再发,这次调用以这个错误结束。
     */
    beforeRetry: (UsageSource, Int) -> Unit = { _, _ -> },
    beforeCall: (UsageSource) -> Unit = {},
): ChatModel =
    if (this is StreamingChatModel) MeteredStreamingModel(this, source, sink, beforeCall, beforeRetry)
    else MeteredModel(this, source, sink, beforeCall, beforeRetry)

private open class MeteredModel(
    private val inner: ChatModel,
    protected val source: UsageSource,
    protected val sink: UsageSink,
    private val beforeCall: (UsageSource) -> Unit,
    private val beforeRetry: (UsageSource, Int) -> Unit,
) : ChatModel {
    override val capabilities get() = inner.capabilities
    override val name: String get() = inner.name
    override val rateLimitKey get() = inner.rateLimitKey

    override suspend fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): ModelReply =
        counted { inner.complete(system, messages, tools) }

    protected suspend fun counted(call: suspend () -> ModelReply): ModelReply {
        // 在一次运行里调用的,也记到这次运行名下(见 RunUsageTally)
        val tally = currentCoroutineContext()[RunUsageTally]
        // 拦下时不发请求,也不记一笔不存在的调用
        tally?.checkBudget()
        beforeCall(source)
        val reply = try {
            call()
        } catch (e: Throwable) {
            note(null, tally)
            throw e
        }
        note(reply.usage, tally)
        return reply
    }

    private fun note(usage: Usage?, tally: RunUsageTally?) {
        runCatching { sink.record(source, usage) }
        tally?.add(usage)
    }
}

private class MeteredStreamingModel(
    private val inner: StreamingChatModel,
    source: UsageSource,
    sink: UsageSink,
    beforeCall: (UsageSource) -> Unit,
    beforeRetry: (UsageSource, Int) -> Unit,
) : MeteredModel(inner, source, sink, beforeCall, beforeRetry), StreamingChatModel {
    override suspend fun completeStreaming(
        system: String, messages: List<Message>, tools: List<ToolSpec>, onText: (String) -> Unit,
    ): ModelReply = counted { inner.completeStreaming(system, messages, tools, onText) }
}
