package ai.xianhuang.agent.task

import ai.xianhuang.agent.R
import ai.xianhuang.agent.i18n.tr

/** 此刻最多能同时跑几个任务;[reason] 说明为什么只能一个(设置页显示),没有限制时为空。 */
data class ParallelLimit(val max: Int, val reason: String?)

/**
 * 按设备能力决定并行几个任务:每块虚拟屏要有独立焦点(安卓 14+);低内存设备不并行;
 * 第二块屏这次运行里建失败过就不再尝试;其余按用户设定的上限,限定在 1–3。
 */
object ParallelCapability {
    const val MIN_SDK = 34
    const val DEFAULT_MAX = 3
    private const val MAX = 3
    val SECOND_DISPLAY_FAILED: String get() = tr(R.string.parallel_second_display_failed)

    /** [perk]:账号权益给的上限(高级会员 3、其余 1;null 不限),比设备和用户设定都优先说明。 */
    fun detect(sdk: Int, lowRam: Boolean, userMax: Int, secondDisplayFailed: Boolean, perk: Int? = null): ParallelLimit = when {
        sdk < MIN_SDK -> ParallelLimit(1, tr(R.string.parallel_needs_14))
        lowRam -> ParallelLimit(1, tr(R.string.parallel_low_ram))
        secondDisplayFailed -> ParallelLimit(1, SECOND_DISPLAY_FAILED)
        perk != null && perk < userMax.coerceIn(1, MAX) -> ParallelLimit(perk.coerceIn(1, MAX), tr(R.string.parallel_member_only))
        else -> ParallelLimit(userMax.coerceIn(1, MAX), null)
    }

    /** 一个任务里同时比价能不能开额外的屏:只看系统版本和是不是低内存设备;能开几块由当时的可用内存定([ComparisonMemory]),这里不设上限。 */
    fun comparisonAvailable(sdk: Int, lowRam: Boolean): Boolean = sdk >= MIN_SDK && !lowRam
}

/**
 * 一个任务里同时比价最多开几块屏:会员副屏额度([perk],即 [ParallelCapability.detect] 里的会员上限;没登录、用自己的模型为 null 不限)
 * 叠加设备能力(安卓 14 以下、低内存设备、第二块屏这次建失败过时只有本任务自己那一块)。比价不受「不同对话同时跑几个任务」的用户设定限制。
 */
fun comparisonScreenLimit(sdk: Int, lowRam: Boolean, secondDisplayFailed: Boolean, perk: Int?): ai.xianhuang.agent.core.child.ComparisonScreenLimit =
    ai.xianhuang.agent.core.child.ComparisonScreenLimit(member = perk?.coerceAtLeast(1),
        device = if (sdk < ParallelCapability.MIN_SDK || lowRam || secondDisplayFailed) 1 else null)
