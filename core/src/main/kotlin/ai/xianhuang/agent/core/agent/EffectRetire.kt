package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.rules.RuleTally
import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.rules.Tier

/**
 * F3/E B5:逐场景防误报规则挂到 `e.retire_scene_guards` 下(施工图 3.7)。独立成类:AgentLoop.loop 贴着 JVM 方法大小上限,
 * 旧规则的调用处一行不加,由 AgentLoop 的 rule()/ruled() 和两个成员函数转进来。
 *
 * - off:旧规则照旧,什么也不记;
 * - shadow(默认):旧规则照旧;旧规则判了、或账本能替代时记一条一致性([report]:`<规则>:old=<旧判定>,ledger=<账本能否替代>`),
 *   旧规则判了且账本能替代时记 shadow 计数(下线条件的影子对比用);
 * - on:账本能替代([cover])的那几次旧规则不再生效,交给交回答前的对账;账本替代不了的(没有对应的写操作)旧规则照旧。
 */
internal class EffectRetire(
    private val ledger: EffectLedger,
    private val tier: () -> Tier = { Rules.tier(EffectSwitches.RETIRE_SCENE_GUARDS) },
    private val report: (String) -> Unit = {},
) {
    enum class Guard(val wire: String) {
        /** ClockAlarmGuard.claimsAlarm(回答说闹钟设好了)。 */
        AlarmClaim("alarm_claim"),
        /** ReminderReply(本次新建的提醒被说成「核对过、仍在生效」)。 */
        ReminderReply("reminder_reply"),
        /** AgendaClaim(回答说还在,可用户已经删了):只在本任务没有删除条目时运行。 */
        AgendaClaim("agenda_claim"),
        /** SubmitTruth 否定词部分:有下单、提交、付款条目时收尾句由账本生成。 */
        SubmitTruth("submit_truth"),
        /** ClockAlarmGuard.launchBlocked(L-9):拦截类规则,按修法 B 降级,on 时不再拦。 */
        ClockLaunch("clock_launch"),
    }

    /** 账本能不能替代这条旧规则这一次的判定。 */
    fun cover(g: Guard): Boolean = when (g) {
        Guard.AlarmClaim -> ledger.all.any { it.tool == SET_ALARM || "闹钟" in it.target }
        // 账本只管「建没建成」,管不了「新建的被说成核对过已有的」这种措辞;施工图 3.7 说的「退回里写明本次新建」没有实现,
        // 核实过的条目又不会被对账退回,所以替代不了——这条旧规则保留(e-on 交付 B4)
        Guard.ReminderReply -> false
        Guard.AgendaClaim -> ledger.has(EffectKind.Delete)
        Guard.SubmitTruth -> ledger.has(EffectKind.Order, EffectKind.Submit, EffectKind.Pay)
        Guard.ClockLaunch -> true
    }

    /** 旧规则判定 [verdict] 过一道下线开关,返回最终是否生效。 */
    fun keep(g: Guard, verdict: Boolean): Boolean {
        val t = tier()
        if (t == Tier.Off) return verdict
        val cover = cover(g)
        // 一致性记录:旧规则判了,或账本里确有能替代它的条目(拦截类 L-9 只在旧规则判了时记,免得每次开 App 都记一条)
        if (verdict || cover && g != Guard.ClockLaunch && !ledger.isEmpty) report("${g.wire}:old=$verdict,ledger=$cover")
        if (!(verdict && cover)) return verdict
        val tally = RuleTally.current()
        return if (t == Tier.On) { tally?.hit(EffectSwitches.RETIRE_SCENE_GUARDS); false }
        else { tally?.shadow(EffectSwitches.RETIRE_SCENE_GUARDS); true }
    }

    /** L-10 `alarmSetThisRun`:on 时账本里核实过的 phone_set_alarm 也算本轮设成了闹钟。 */
    fun alarmSet(old: Boolean): Boolean =
        old || tier() == Tier.On && ledger.byTool(SET_ALARM).any { it.status == EffectStatus.DoneVerified }

    companion object {
        const val STATE = "retire_shadow"
        private const val SET_ALARM = "phone_set_alarm"
    }
}

/**
 * 交还文案由账本生成(施工图 3.5,修法 H 第 2 条),开关 `e.handback`。时钟交还、守卫叫停、步数上限、宿主兜底收尾都走这里。
 * on:失败结局的说明后面接账本的四行;时钟交还写死的「没有保存任何闹钟;原来的日程提醒保留着」整段换成账本的四行(两句都可能是假的)。
 * shadow:结局不变,给出本会用的文案(运行记录 handback_shadow)。账本空时不动(还没有工具记账,不编「无」)。
 */
internal object EffectHandback {
    data class Result(val end: TaskState, val would: String?)

    /** 交还类的结局:守卫叫停、步数/运行上限。模型自己放弃、模型出错不在内。 */
    private val HANDBACK_KINDS = setOf(FailKind.Guard, FailKind.StepLimit)

    fun apply(end: TaskState, ledger: EffectLedger, tier: Tier, stoppedAt: String, clock: Boolean): Result {
        if (end !is TaskState.Failed || end.kind !in HANDBACK_KINDS || ledger.isEmpty || tier == Tier.Off) return Result(end, null)
        val text = ledger.handback(stoppedAt)
        if (tier != Tier.On) return Result(end, text)
        return Result(end.copy(reason = if (clock) text else end.reason.trimEnd() + "\n" + text), text)
    }
}
