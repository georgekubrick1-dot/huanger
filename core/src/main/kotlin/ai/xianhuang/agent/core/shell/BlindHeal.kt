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

    /**
     * 按次数和时长都够得上「连接坏了」(不管这一刻要不要动手修)。只有晃儿的屏空着、还没到这一步时,只是新页的窗口还没报上来
     * (见 [WindowGap]),不能跟模型说连接坏了。
     */
    var sustained: Boolean = false
        private set

    /** 自愈试过、没修好,而且之后读屏仍是瞎的:这时要明确说「无障碍断了」,不再让模型接着读。 */
    var lost: Boolean = false
        private set

    /**
     * 这一次读屏瞎不瞎;返回 true 表示现在就该自愈(调用方修完要报 [healed])。[immediate]: 明确断连等一等触发无需等满阈值。
     * [spanMs]:这一种瞎法要持续多久才算数([OTHER_DISPLAY_SPAN_MS] 只有目标屏空着时用)。
     */
    fun read(blind: Boolean, immediate: Boolean = false, spanMs: Long = minSpanMs): Boolean {
        if (!blind) {
            streak = 0
            sustained = false
            lost = false
            return false
        }
        if (streak == 0) firstBlindAt = now()
        streak++
        sustained = immediate || (streak >= threshold && now() - firstBlindAt >= spanMs)
        if (!sustained) return false
        if (heals >= maxHeals) return false
        lastHealAt?.let { if (now() - it < cooldownMs) return false }
        return true
    }

    /** 这一轮自愈的结果。修好了从头计数;没修好记下,读屏时说「断了」。 */
    fun healed(ok: Boolean) {
        heals++
        lastHealAt = now()
        streak = 0
        sustained = false
        lost = !ok
    }

    /** 连续瞎了几次(写进运行记录)。 */
    val blindReads: Int get() = streak

    companion object {
        const val THRESHOLD = 3
        const val MIN_SPAN_MS = 2_000L

        /**
         * 主屏读得到、只有晃儿的屏一个窗口都没有:连接是好的,多半是 App 正在启动,这块屏的窗口还没报上来,过几秒自己就有。
         * 0.7.3.20 真机逐 300 毫秒看窗口列表:红米 13R 飞猪冷启动空两段(0–1.2 秒、8.4–10.2 秒),OPPO 大麦也空两段(0–2.8 秒、5.7–6.0 秒),
         * 都没修自己就回来了。照 2 秒算,农场 vivo 上打开抖音、航旅纵横几乎次次触发自愈(抖音 44/45、航旅纵横 36/36),
         * 重绑时整台手机的无障碍还要断一下;没有这一项自愈的老版本上,抖音 322 次里 285 次自己等到了。
         */
        const val OTHER_DISPLAY_SPAN_MS = 10_000L
        const val COOLDOWN_MS = 30_000L
        const val MAX_HEALS = 2
    }
}

/**
 * 主屏读得到、只有晃儿的屏一个窗口都没有:多半是 App 刚启动、正在换页,新窗口还没报上来,过一会儿自己就有。
 * 读屏在这一步里等它,窗口一来就接着读,不把这一眼的空当成「连接坏了」交给模型。
 * 同一段空窗一共只等 [limitMs](从第一次看到空算起):等过还没来的,后面几次读屏不再各等一遍。
 */
class WindowGap(private val now: () -> Long, private val limitMs: Long = LIMIT_MS, private val pollMs: Long = POLL_MS) {
    private var since: Long? = null

    /** 看到窗口了(或换成了别的读不到的情形):这一段空窗结束。 */
    fun over() { since = null }

    /** 等到 [empty] 不再成立,等到返回 true;这一段的时间用完返回 false。 */
    suspend fun await(sleep: suspend (Long) -> Unit, empty: () -> Boolean): Boolean {
        val deadline = (since ?: now().also { since = it }) + limitMs
        while (empty()) {
            if (now() >= deadline) return false
            sleep(pollMs)
        }
        over()
        return true
    }

    companion object {
        /**
         * 和「空满多久才算连接坏了」同一个数:没到那时都由读屏自己等。vivo(V2357A)12-25 冷启动逐 300 毫秒看窗口列表:
         * 抖音空 8.0 秒、拼多多 3.7 秒;荣耀 7605 上豆瓣、小红书、转转、B 站 0.6–0.95 秒。
         */
        const val LIMIT_MS = BlindWatch.OTHER_DISPLAY_SPAN_MS
        const val POLL_MS = 150L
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
     * Step 1 前无障碍活性预检(C-3): 启动时若已失明/断连，不等 3 次读屏阈值直接跑一轮自愈；健康时直接返回 null。
     */
    suspend fun preflight(
        isBlind: suspend () -> Boolean,
        steps: List<HealStep>,
        stillBlind: suspend () -> Boolean,
    ): BlindHealOutcome? {
        if (!isBlind()) return null
        return run(steps, stillBlind)
    }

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
