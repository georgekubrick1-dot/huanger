package ai.xianhuang.agent.core.model

data class Capabilities(
    val toolCalls: Boolean,
    val vision: Boolean,
    val contextTokens: Int,
    val reasoning: Boolean,
    /**
     * 看图定位(在截图上框出元素)的准度已经过验证。没验证的模型框出来的点,find_visually 要另有佐证才交出去。
     */
    val groundingVerified: Boolean = false,
    /** 服务端怎样复用相同的提示词开头(省钱、提速);由适配器按它决定请求里带不带缓存标记。 */
    val promptCaching: PromptCaching = PromptCaching.Implicit,
    /** 服务商明确公布的一次请求图片上限;未知时不猜。 */
    val maxImages: Int = Int.MAX_VALUE,
    /** 可选的本地压缩触发点，按整份请求的 token 数计。 */
    val compactionTriggerTokens: Int? = null,
    /**
     * 可选的压缩目标:一次压缩把整份请求压到这个 token 数以下。压缩后固定前缀之后的内容都要按原价重算,
     * 压得越深这一笔越便宜;不给时按窗口算(可用窗口的一半)。
     */
    val compactionTargetTokens: Int? = null,
    /**
     * 可选:压缩触发点按每步增长自动调整的下限。给了时触发点在它和 [compactionTriggerTokens] 之间按每步平均增长算
     * (见 ai.xianhuang.agent.core.agent.AdaptiveTrigger):步子小的少带历史,读屏大的少压几次。
     */
    val compactionMinTriggerTokens: Int? = null,
    /**
     * 这个模型一次回复最多多少 token;null 是不知道。
     * 适配器和上下文预留都经 [OutputLimit] 取用,不直接读它。
     */
    val maxOutputTokens: Int? = null,
    /**
     * 接口接受调用这次请求的工具表里没有声明的工具,历史里有这种调用也不报错(0.7.3.8 C1 第二步)。主模型为真时,
     * 开局以后新加的工具不改工具表,全文作为一条上下文放进历史:请求开头(系统提示、工具表)不变,缓存不从工具定义处断开。
     * 没核实过的服务商不填;为假的模型(如轻量模型)收到的工具表里仍带上这些全文(见 ModelCaller.historySpecs)。
     */
    val undeclaredToolCalls: Boolean = false,
)

/**
 * [Implicit]:服务端自动按相同开头复用,请求里不用标。[Explicit]:要在消息上标出缓存到哪里(cache_control),
 * 不标就不复用。[None]:不复用。
 */
enum class PromptCaching(val wire: String) {
    Implicit("implicit"), Explicit("explicit"), None("none");

    companion object {
        fun of(wire: String?): PromptCaching = entries.firstOrNull { it.wire == wire } ?: Implicit
    }
}

enum class ModelRole { Main, Vision, Light }
