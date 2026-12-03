package ai.xianhuang.agent.core.routebook

import ai.xianhuang.agent.core.record.RunEvent

/**
 * 0.7.2 分享的段、失败点(契约 §2.2、§2.5;方案 §3.1):从上传用的控件树([DraftTree])和这次的运行记录里推出来,纯函数、可单测。
 *
 * - 分段:tree.steps 按动作前那屏的前台 App 切(相邻同一 App 并成一段,最多 [RoutebookRules.MAX_SEGMENTS] 段,多出的并进最后一段);
 *   给了 [TaskSegmentHint](分段取的段原话)就按包名对上,写进段的 goal。
 * - 段的 money:运行记录里付款保护的事件(`pay_switch`)按时间落在哪一段;Order → order,PayEntry / OrderAndPay → pay_entry。
 *   约车、叫车的「确认呼叫」也算 Order(见 [ai.xianhuang.agent.core.action.PayStep])。
 * - 段的 result:办成的,停在付款保护前的一段是 pay_stop,等用户的是 wait_user,其余 ok;
 *   没办成的,卡住的那一段 failed,之后的 not_reached。
 * - 失败点:用户主动停止、在确认卡上点了「不允许」的算 [StuckReason.USER_CANCEL](不给入口、不计分);其余按结局归类。
 */
object ShareTrace {
    /** 分段取给的一段:显示名、包名、这段的原话。 */
    data class TaskSegmentHint(val packages: List<String>, val clause: String)

    private val SWITCH_STOP = Regex("^pay_switch_(order|pay)\\b")
    private const val GOAL_MAX = 120

    /** 按前台 App 切段;认不出 App 的步并进前一段(开头的并进第一段)。只有一段时也返回一段。 */
    fun segments(tree: DraftTree, hints: List<TaskSegmentHint> = emptyList()): List<DraftSegment> {
        if (tree.steps.isEmpty()) return emptyList()
        val runs = mutableListOf<Triple<String, Int, Int>>() // pkg, from, to
        tree.steps.forEachIndexed { i, s ->
            val pkg = s.before.packageName?.takeIf { it in tree.packages } ?: s.after.packageName?.takeIf { it in tree.packages }
            val last = runs.lastOrNull()
            when {
                last == null -> runs += Triple(pkg ?: tree.packages.firstOrNull().orEmpty(), i, i + 1)
                pkg == null || pkg == last.first -> runs[runs.lastIndex] = last.copy(third = i + 1)
                else -> runs += Triple(pkg, i, i + 1)
            }
        }
        while (runs.size > RoutebookRules.MAX_SEGMENTS) {
            val a = runs.removeAt(runs.lastIndex)
            runs[runs.lastIndex] = runs.last().copy(third = a.third)
        }
        return runs.filter { it.first.isNotEmpty() }.mapIndexed { i, (pkg, from, to) ->
            val goal = hints.firstOrNull { pkg in it.packages }?.clause?.trim()?.take(GOAL_MAX)?.takeIf { it.isNotEmpty() }
            DraftSegment(i + 1, pkg, from, to, goal)
        }
    }

    /**
     * 给段填上 money 和 result。[events] 是这次的运行记录,[stepTimes] 是 tree.steps 每一步的时刻(和 [segments] 下标对应,
     * 读不到时给空,money 全记到最后一段),[achieved] 结局,[stuckStep] 没办成时卡在哪一段(null 为最后一段),
     * [waitingUser] 办成但最后在等用户(叫车待呼叫、订单待确认)。
     */
    fun settle(
        segments: List<DraftSegment>, events: List<RunEvent>, stepTimes: List<Long>, achieved: Boolean,
        stuckStep: Int? = null, waitingUser: Boolean = false,
    ): List<DraftSegment> {
        if (segments.isEmpty()) return segments
        fun segAt(t: Long): Int {
            if (stepTimes.isEmpty()) return segments.size
            val idx = stepTimes.indexOfLast { it <= t }.coerceAtLeast(0)
            return segments.firstOrNull { idx in it.from until it.to }?.n ?: segments.last().n
        }
        val money = HashMap<Int, String>()
        val stopped = HashSet<Int>()
        for (e in events) {
            if (e !is RunEvent.State || e.name != "pay_switch") continue
            val m = moneyOf(e.detail) ?: continue
            val n = segAt(e.atMs)
            money[n] = CardWire.heavier(money[n] ?: CardWire.MONEY_NONE, m)
            if (SWITCH_STOP.containsMatchIn(e.detail)) stopped += n
        }
        val stuck = stuckStep?.coerceIn(1, segments.size) ?: segments.size
        return segments.map { s ->
            val result = if (achieved) when {
                s.n in stopped -> StepResult.PAY_STOP
                s.n == segments.size && waitingUser -> StepResult.WAIT_USER
                s.n == segments.size && money[s.n] == CardWire.MONEY_PAY_ENTRY -> StepResult.PAY_STOP
                else -> StepResult.OK
            } else when {
                s.n < stuck -> if (s.n in stopped) StepResult.PAY_STOP else StepResult.OK
                s.n == stuck -> StepResult.FAILED
                else -> StepResult.NOT_REACHED
            }
            s.copy(money = money[s.n] ?: CardWire.MONEY_NONE, result = result)
        }
    }

    /** `pay_switch` 事件(`allowed order` / `pay_switch_order order` / `pay_switch_pay pay_entry` …)是哪一层的钱;认不出为 null。 */
    fun moneyOf(detail: String): String? {
        val step = detail.trim().substringAfterLast(' ').lowercase()
        return when (step) {
            "order" -> CardWire.MONEY_ORDER
            "payentry", "pay_entry", "orderandpay", "order_and_pay" -> CardWire.MONEY_PAY_ENTRY
            else -> null
        }
    }

    /**
     * 没办成的原因码。[ended] 是 TaskEnded 的 outcome(cancelled / failed / …),[kind] 是失败来源(FailKind 名);
     * 运行里用户在确认卡上点了不允许(`ask_first … deny`)、主动停止的算 [StuckReason.USER_CANCEL]。
     */
    fun stuckReason(ended: String?, kind: String?, events: List<RunEvent>): String {
        if (ended == "cancelled") return StuckReason.USER_CANCEL
        if (events.any { it is RunEvent.State && it.name == "ask_first" && it.detail.trim().endsWith(" deny") }) return StuckReason.USER_CANCEL
        return when (kind?.lowercase()) {
            "gaveup" -> StuckReason.MODEL_GAVE_UP
            "steplimit", "tokenlimit", "timelimit" -> StuckReason.TIMEOUT
            "guard" -> StuckReason.RISK_CONTROL
            else -> StuckReason.PAGE_UNKNOWN
        }
    }

    /** 失败点:卡住的那一段(没给为最后一段)、原因、包名、这个 App 的版本。 */
    fun failure(segments: List<DraftSegment>, tree: DraftTree, reason: String, stuckStep: Int? = null): DraftFailure {
        val seg = stuckStep?.let { n -> segments.firstOrNull { it.n == n } } ?: segments.lastOrNull()
        val pkg = seg?.packageName ?: tree.packages.lastOrNull().orEmpty()
        return DraftFailure(seg?.n ?: 1, reason, pkg, tree.appVersions[pkg])
    }
}
