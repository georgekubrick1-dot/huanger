package ai.xianhuang.agent.core.shell

/**
 * 无障碍「假连接」的判定和自愈:服务实例在(系统设置里也开着),系统给它的窗口列表却在每块屏上都是空的。
 *
 * 0.7.2.4 前只把这种读屏照实说给模型(`unreadable_window.accessibility`),不去修:[AccessibilityRepair] 只在实例没了
 * (`connected == false`)时才动手,假连接时实例还在,它看来一切正常。Redmi Note 13R(Android 16,cd1d6072)11-23 评测里
 * 闲置约 10 分钟后的第一次运行常这样,整场读屏全空,评测脚本只能用 adb 重设无障碍(`S4_A11Y_RESET`)再重跑。
 *
 * 这里只放与安卓无关的部分:连续几次读屏都瞎才判定([BlindWatch]),按顺序试几步自愈、每步之后核一次([BlindHeal])。
 * 具体每一步做什么(刷新服务配置、经系统设置去掉再加回)由宿主给。不放行任何动作。
 */
class BlindWatch(
    private val now: () -> Long,
    /** 连续这么多次读屏都瞎才判定为假连接(一两次可能是系统正在重绑)。 */
    private val threshold: Int = THRESHOLD,
    /** 而且第一次瞎到现在至少过了这么久:刚打开 App 时 0.5 秒看一眼,连读几次不能算「持续」。 */
    private val minSpanMs: Long = MIN_SPAN_MS,
    /** 自愈失败后这么久之内不再试(每次读屏都去重绑太重),到了再试一次。 */
    private val cooldownMs: Long = COOLDOWN_MS,
    /** 一个任务里最多试几轮。 */
    private val maxHeals: Int = MAX_HEALS,
) {
    private var streak = 0
    private var firstBlindAt = 0L
    private var lastHealAt: Long? = null
    private var heals = 0

    /** 自愈试过、没修好,而且之后读屏仍是瞎的:这时要明确说「无障碍断了」,不再让模型接着读。 */
    var lost: Boolean = false
        private set

    /** 这一次读屏瞎不瞎;返回 true 表示现在就该自愈(调用方修完要报 [healed])。 */
    fun read(blind: Boolean): Boolean {
        if (!blind) {
            streak = 0
            lost = false
            return false
        }
        if (streak == 0) firstBlindAt = now()
        streak++
        if (streak < threshold || now() - firstBlindAt < minSpanMs) return false
        if (heals >= maxHeals) return false
        lastHealAt?.let { if (now() - it < cooldownMs) return false }
        return true
    }

    /** 这一轮自愈的结果。修好了从头计数;没修好记下,读屏时说「断了」。 */
    fun healed(ok: Boolean) {
        heals++
        lastHealAt = now()
        streak = 0
        lost = !ok
    }

    /** 连续瞎了几次(写进运行记录)。 */
    val blindReads: Int get() = streak

    companion object {
        const val THRESHOLD = 3
        const val MIN_SPAN_MS = 2_000L
        const val COOLDOWN_MS = 30_000L
        const val MAX_HEALS = 2
    }
}

/** 自愈的一步做了没有。 */
enum class HealStepResult(val wire: String) {
    /** 做了,之后要核一次还瞎不瞎。 */
    Done("done"),
    /** 这台手机/此刻做不了(没有写系统设置的路、用户关掉了「替我打开无障碍」),跳过。 */
    Skipped("skipped"),
    /** 做了却出错(写设置被拒等)。 */
    Failed("failed"),
}

/** 自愈的一步:名字写进运行记录,[run] 是宿主给的具体做法。 */
class HealStep(val name: String, val run: suspend () -> HealStepResult)

/** 一轮自愈的结果:修没修好,每一步怎样(`名字:结果`,结果为 healed / still_blind / skipped / failed)。 */
data class BlindHealOutcome(val healed: Boolean, val trail: List<String>) {
    /** 写进运行记录的一行。 */
    fun detail(blindReads: Int, extra: Map<String, Any?> = emptyMap()): String =
        (listOf("result=" + if (healed) "healed" else "failed", "reads=$blindReads", "steps=" + trail.joinToString(",")) +
            extra.map { (k, v) -> "$k=$v" }).joinToString(" ")
}

object BlindHeal {
    /**
     * 按顺序试 [steps];每一步做了([HealStepResult.Done])就用 [stillBlind] 核一次(它自己负责等系统反应过来),
     * 不瞎了就停下报修好。都试过还瞎,报没修好。某一步抛异常当作 failed,接着试下一步(取消照常往外抛)。
     */
    suspend fun run(steps: List<HealStep>, stillBlind: suspend () -> Boolean): BlindHealOutcome {
        val trail = mutableListOf<String>()
        for (step in steps) {
            val r = try {
                step.run()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                HealStepResult.Failed
            }
            if (r != HealStepResult.Done) { trail += "${step.name}:${r.wire}"; continue }
            if (!stillBlind()) { trail += "${step.name}:healed"; return BlindHealOutcome(true, trail) }
            trail += "${step.name}:still_blind"
        }
        return BlindHealOutcome(false, trail)
    }
}
