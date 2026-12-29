package ai.xianhuang.agent.core.usage

/**
 * 用户可设的 Token 上限(每任务、每个自带 Key 的服务商每天)的取值范围与预设。null 在设置层表示不限制(默认)。
 * 计量口径都是服务商已报告的输入加输出(缓存命中已含在输入里,不另加)。
 */
object TokenBudgetLimits {
    const val MIN = 10_000L
    const val MAX = 100_000_000L
    val PRESETS = listOf(500_000L, 1_000_000L, 5_000_000L, 10_000_000L)

    fun valid(value: Long): Boolean = value in MIN..MAX
}
