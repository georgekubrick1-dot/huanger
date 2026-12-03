package ai.xianhuang.agent.core.agent

import kotlin.math.sqrt

/**
 * 压缩触发点按每步增长自动调。一次压缩的代价 C(压完后固定前缀之后的内容按原价重算 + 写摘要),
 * 每步要重读整份上下文(命中缓存,原价的 1/10)。压缩之间走 n 步、每步长 g:
 * 每步平均花费 = C/n + 读价 × (目标 + n·g/2),最省的 n = √(2C/(读价·g)),触发点 = 目标 + √(2·[COST_IN_READS]·g)。
 * 步子小(只聊天、读得少)时触发点低、少带历史;每步读大屏时触发点高、少压几次。
 * 用 小明、hhh 的真实请求回放过:前者最省在 6 万左右,后者 10 万左右。
 */
internal class AdaptiveTrigger {
    private var mean: Double? = null
    private var samples = 0

    /** 一步长了 [grew] 个 token(没压缩的相邻两次请求之差)。 */
    fun observe(grew: Int) {
        val g = grew.coerceAtMost(MAX_STEP).toDouble()
        mean = mean?.let { it * (1 - ALPHA) + g * ALPHA } ?: g
        samples++
    }

    /** 此刻的触发点:样本不够时用 [max](原来的固定触发点),够了按公式算,限在 [min] 和 [max] 之间。 */
    fun trigger(target: Int, min: Int, max: Int): Int {
        val g = mean?.takeIf { samples >= MIN_SAMPLES } ?: return max
        return (target + sqrt(2.0 * COST_IN_READS * g)).toInt().coerceIn(min.coerceAtMost(max), max)
    }

    companion object {
        /**
         * 一次压缩的代价,折成「命中缓存读多少 token」:压完约 6 千 token 按原价重算(×10)、约 3 千 token 摘要输出(×40),再加压缩丢掉细节后多走的步。
         */
        const val COST_IN_READS = 300_000.0
        const val ALPHA = 0.2
        const val MIN_SAMPLES = 3
        /** 单步增长计入的上限:偶尔一次超大结果不该把触发点一下顶到头。 */
        const val MAX_STEP = 30_000
    }
}
