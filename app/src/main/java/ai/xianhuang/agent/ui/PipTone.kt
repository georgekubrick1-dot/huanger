package ai.xianhuang.agent.ui

import ai.xianhuang.agent.task.ComparisonStatus
import ai.xianhuang.agent.ui.theme.HuangerColors
import androidx.compose.ui.graphics.Color

/**
 * 小窗(单屏 [AgentPip]、多屏 [ComparisonPips] 的每一块)边框光表达的状态。两边都从这里取颜色和辉光,不各写一套:
 * - [Running] 干活中:细绿边;
 * - [Waiting] 等一下(多屏里这块屏在重试模型):静止的橙边,不呼吸、不放光晕(和「要你处理」分开);
 * - [NeedsYou] 要你处理 / 接管:橙色呼吸边 + 外圈光晕;
 * - [Done] 完成:没有边框光,整窗略淡;
 * - [Failed] 没做完:红边。
 * 颜色一律取自 [HuangerColors](浅色、深色主题各取自己的那套)。
 */
enum class PipTone {
    Running, Waiting, NeedsYou, Done, Failed;

    /** 边框光的颜色种类,和宽度;没有边框光时 [Glow.kind] 为 null。 */
    data class Glow(val kind: Kind?, val widthDp: Float, val breathing: Boolean, val halo: Boolean, val windowAlpha: Float)

    enum class Kind { Ok, Warn, Bad }

    val glow: Glow get() = when (this) {
        Running -> Glow(Kind.Ok, 2f, breathing = false, halo = false, windowAlpha = 1f)
        Waiting -> Glow(Kind.Warn, 2f, breathing = false, halo = false, windowAlpha = 1f)
        NeedsYou -> Glow(Kind.Warn, 2f, breathing = true, halo = true, windowAlpha = 1f)
        Done -> Glow(null, 0f, breathing = false, halo = false, windowAlpha = 0.85f)
        Failed -> Glow(Kind.Bad, 2f, breathing = false, halo = false, windowAlpha = 1f)
    }

    /** 边框光的颜色(不含呼吸的透明度);没有边框光为 null。 */
    fun color(c: HuangerColors): Color? = when (glow.kind) {
        Kind.Ok -> c.ok
        Kind.Warn -> c.warnSolid
        Kind.Bad -> c.bad
        null -> null
    }

    /** 小窗上写状态的那行字用的颜色(多屏的说明条):和边框光同一种,完成时用次要文字色。 */
    fun textColor(c: HuangerColors): Color = when (glow.kind) {
        Kind.Ok -> c.ok
        Kind.Warn -> c.warn
        Kind.Bad -> c.bad
        null -> c.ink2
    }

    companion object {
        /** 单屏:任务的小窗状态。 */
        fun of(mode: PipMode): PipTone = when (mode) {
            PipMode.Running -> Running
            PipMode.NeedsYou -> NeedsYou
            PipMode.Done -> Done
        }

        /** 多屏:每块屏自己的状态。用户正在这块屏上亲手操作时按「要你处理」(和单屏接管时一样的呼吸光)。 */
        fun of(status: ComparisonStatus, handControl: Boolean = false): PipTone = when {
            handControl -> NeedsYou
            status == ComparisonStatus.Running -> Running
            status == ComparisonStatus.Retrying -> Waiting
            status == ComparisonStatus.Done -> Done
            else -> Failed
        }
    }
}
