package ai.xianhuang.agent.core.guard

/**
 * 操作守卫的判定规则。每条规则看的都是同一种事实:做了什么动作、作用在哪个目标(两者合成动作签名 [actionSignature]),
 * 动作的实际效果(effect),以及之后界面到了哪个状态;[OperationGuards] 按这些事实记计数,这里只把计数换成该给的级别。纯函数。
 *
 * 走进死胡同时先提醒(nudge):说清卡在哪,并给三条出路(换一条明显不同的路、问用户、把已有的交出来并说明缺什么)。
 * 每条阶梯的最后一级才叫停,它只是最后的安全网,门槛远在提醒之后;慢慢兜圈子的几条按本次任务的步数上限定(见 [lateStop]):
 *
 * | 信号 | 提醒 | 叫停(安全网) |
 * |---|---|---|
 * | 同一动作 + 同一目标重复(最近 [LOOP_WINDOW] 次里) | 3、6 | 12 |
 * | 同上,诊断类看界面的工具(按工具计) | 6、9 | 15 |
 * | 动作没有效果(effect 为 no_effect,或动过之后界面不变),连续 | 3、6、9 | 12 |
 * | 页面没变时又读了一遍、没读出新内容 | 5、8 | 12 |
 * | 连续失败(第 4 次起附出路) | 2、4 | 8 |
 * | 不可恢复的失败 | 1 | 3 |
 * | 回到同一状态(兜圈时不重复,由兜圈那条说;开关 loopGuard 开着才判) | 3、6 | 步数上限的 1/4(至少 10) |
 * | 在两三个状态之间兜圈(整圈数;开关 loopGuard 开着才判) | 3、4 | 步数上限的 1/5(至少 6) |
 * | 连续 N 个动作没到过任何新状态 | 8、16 | 步数上限的 1/2(至少 24) |
 * | 同一屏、同一个落点,做了之后界面变过又原样回到这一屏再做(两遍之间到过新状态的从头数;默认生效) | 第 3、5 遍 | 第 7 遍 |
 * | 建了一样东西又删掉,删完回到和上一回一样的界面(只删不建的不数;默认生效) | 第 2、3 遍 | 第 5 遍 |
 *
 * 不知道步数上限、或任务不设步数上限(正常任务)时按 [DEFAULT_BUDGET] 算。
 */
internal object GuardRules {
    /** 计数到了阶梯的哪一级:[threshold] 是这一级的门槛。 */
    data class Rung(val threshold: Int, val severity: Severity)

    /** 重复动作看最近多少次动作。 */
    const val LOOP_WINDOW = 16

    /** 不知道任务的步数上限时按这么多步算。 */
    const val DEFAULT_BUDGET = 60

    /** 重复动作的阶梯:提醒、再提醒、叫停。诊断类看界面本来就常重复,门槛更高。 */
    fun repeatLadder(diagnostic: Boolean): List<Int> = if (diagnostic) listOf(6, 9, 15) else listOf(3, 6, 12)

    /** 动作没有效果的阶梯。 */
    val NO_EFFECT_LADDER = listOf(3, 6, 9, 12)

    /**
     * 同一屏同一个落点、界面变过又回到原样再做的阶梯(第几遍)。第 2 遍是正常的(改错了重选、进详情退回来再进),不提醒;
     * 第 3、5 遍提醒,第 7 遍叫停。依据 0.7.2.1 时钟选日期那次:一遍 3 步(点「设置日期」、选日子、点完成),约 40 秒;
     * 第 3 遍提醒时花了 1 分多钟,第 7 遍叫停时不到 5 分钟、约 20 步(那次转了约 9 分钟,用户手动停的)。
     * 正常操作里没有「同一屏、期间没到过任何新状态、同一个控件做 7 遍」的:逐项处理每一项都会到新状态,计数会从头来。
     */
    val SAME_SPOT_LADDER = listOf(3, 5, 7)

    /**
     * 同一屏(只有数值在变)、同一列/同一行上的小幅调整(拨滚轮、点步进)的阶梯(第几下):第 8、14 下提醒,第 20 下叫停。
     * 依据 0.7.2.1 正式服魅族 21 设闹钟:Flyme 时钟的时间轮盘一格一格拨,分钟 29→31→33→34→36,每下约 9 秒;
     * 交电费那次 51 步、7 分 50 秒还差 30 多格,喝水那次 22 步时人工停的。正常拨一个滚轮是一下大的加两三下修正(≤4 下),
     * 时、分、上下午三个滚轮各在各的列上分开数;一列上到 8 下已是正常的两倍(约 70 秒),20 下约 3 分钟。
     */
    val FINE_ADJUST_LADDER = listOf(8, 14, 20)
    /** 在一屏上调过这么多下、离开过、又回来接着调:提醒一次「两个办法来回换不会收敛」。 */
    const val FINE_ADJUST_REENTRY = 4

    /**
     * 同一个 dispatch_* 停止码连着出现的阶梯(中间没有一个写屏动作做成):第 3 次提醒重新打开 App,第 6 次叫停。
     * 依据 11-22 13R 副屏 8 次运行:App 窗口读不到根节点,投递前的目标核对每次都拦,写动作全败(uuXuXuXuX),
     * 中间成功的读屏把连续失败数清零,too_many_failures 到不了,模型空转到步数上限。
     */
    val DISPATCH_LADDER = listOf(3, 6)

    /**
     * 建了又删的阶梯(第几遍:建了一样东西又删掉,删完回到和上一回一样的界面):第 2、3 遍提醒,第 5 遍叫停。
     * 依据 0.7.2.1 正式服荣耀 AGI-AN00 时钟(hn_12–hn_18):23 步、6 分 45 秒里建了又删 4 遍,一遍约 5 步、1 分半;
     * 第 2 遍提醒时约 10 步、3 分钟。第 1 遍是正常的(建错了删掉重来)。叫停放在第 5 遍:
     * 逐个替换几样没有名字的东西(删一个旧闹钟、建一个新的)也会被数上,这种任务会收到提醒,但四样以内不会被叫停。
     */
    val MAKE_UNDO_LADDER = listOf(2, 3, 5)

    /** G-1:make_undo 到第 5 遍时,最近这么多个动作都没走到新界面才叫停(约一遍建删的步数);否则只提醒。 */
    const val MAKE_UNDO_STOP_STALE = 6

    /** 页面没变时重读的阶梯。 */
    val REREAD_LADDER = listOf(5, 8, 12)

    /** 连续失败的阶梯;不可恢复的失败另按 [UNRECOVERABLE_LADDER]。 */
    val FAILURE_LADDER = listOf(2, 4, 8)
    val UNRECOVERABLE_LADDER = listOf(1, 3)

    /** 连续失败到这一次起,提醒里附上出路。 */
    const val FAILURE_WAYS_OUT = 4

    /** 兜圈最多看几个状态一圈。 */
    const val MAX_CYCLE = 3

    /** 回到同一状态的阶梯([budget] 是任务的步数上限)。 */
    fun sameStateLadder(budget: Int?) = listOf(3, 6, lateStop(budget, 4, 10))

    /** 兜圈的阶梯(整圈数)。 */
    fun cycleLadder(budget: Int?) = listOf(3, 4, lateStop(budget, 5, 6))

    /** 连续没到过新状态的动作数的阶梯。 */
    fun noNewStateLadder(budget: Int?) = listOf(8, 16, lateStop(budget, 2, 24))

    /** 安全网的门槛:步数上限的 1/[divisor],至少 [floor](要远在提醒之后)。 */
    fun lateStop(budget: Int?, divisor: Int, floor: Int): Int = maxOf(floor, (budget ?: DEFAULT_BUDGET) / divisor)

    /**
     * 计数 [count] 在阶梯 [ladder](升序,最后一级叫停)上到了哪一级。还没到第一级,或这一级([warnedAt] 是已提醒到的门槛)已提醒过为 null;
     * 到最高一级且 [canStop] 时叫停,否则提醒。
     */
    fun climb(count: Int, ladder: List<Int>, warnedAt: Int, canStop: Boolean): Rung? {
        val threshold = ladder.lastOrNull { count >= it } ?: return null
        if (threshold <= warnedAt) return null
        return Rung(threshold, if (threshold == ladder.last() && canStop) Severity.Stop else Severity.Warn)
    }

    /** 末尾在 [period] 个不同状态之间兜圈:[length] 是合这一圈的末尾长度,[rounds] 是走了几整圈。 */
    data class Cycle(val period: Int, val length: Int) {
        val rounds: Int get() = length / period
    }

    /**
     * 先后到过的各状态(相邻的不同)末尾是不是在 2–[MAX_CYCLE] 个状态之间兜圈:A B A B 是 2 个一圈的 2 圈,
     * A B C A B C 是 3 个一圈的 2 圈。没有至少重复一步的为 null;几种圈长都合时取走得最长的。
     */
    fun cycle(trail: List<Long>): Cycle? {
        var best: Cycle? = null
        for (p in 2..MAX_CYCLE) {
            if (trail.size < p + 1) continue
            if (trail.takeLast(p).toSet().size != p) continue
            var len = p
            var i = trail.size - 1
            while (i - p >= 0 && trail[i] == trail[i - p]) { len++; i-- }
            if (len > p && (best == null || len > best.length)) best = Cycle(p, len)
        }
        return best
    }

    /** 连续失败 [consecutive] 次、其中不可恢复 [unrecoverable] 次时该给的级别;不到为 null。 */
    fun failures(consecutive: Int, unrecoverable: Int): Severity? = when {
        consecutive >= FAILURE_LADDER.last() || unrecoverable >= UNRECOVERABLE_LADDER.last() -> Severity.Stop
        consecutive >= FAILURE_LADDER.first() || unrecoverable >= UNRECOVERABLE_LADDER.first() -> Severity.Warn
        else -> null
    }
}
