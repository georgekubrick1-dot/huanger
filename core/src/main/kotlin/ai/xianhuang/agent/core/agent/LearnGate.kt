package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.lushu.GoalVerdict
import ai.xianhuang.agent.core.userscreen.UserScreenMessage

/**
 * 一次运行能不能当成「办成了」来学:个人技能和 App 知识的起草、经验路线的记录与成功计数、
 * 试用的技能和 App 知识转正式、路书自动分享、从这次的话里提取记忆,都只问这一处。
 *
 * 看交出回答后判的结局([OutcomeJudge]),不看最终核查:交出了回答([TaskState.Succeeded])、结局是 [RunOutcome.Done]、
 * 没有退回一次后仍没对上的值;核查跑过的([TaskState.Succeeded.reviewed])还要核实通过——跑过却没通过照样挡住,没跑不挡。
 *
 * 方向核对([direction],任务收尾时 [ai.xianhuang.agent.core.lushu.GoalJudge] 判一次,几处共用):
 * 改错了项、调过了头、开关拨反(`wrong_target` / `setting_wrong`)的运行即使回答说办成了,也什么都不学、不分享、不提取记忆
 * (S17-b 改了「字体大小」而不是「显示大小」、S19-a 拿「触摸提示音」顶替按键音)。没判过、判不成的不挡(方向说不准时照旧)。
 */
object LearnGate {
    fun done(end: TaskState, outcome: RunOutcome, direction: GoalVerdict? = null): Boolean =
        end is TaskState.Succeeded && learnable(end) && outcome == RunOutcome.Done && end.unconfirmed.isEmpty() && !end.doubtful && !offTarget(direction)

    /**
     * 这次运行能不能学(P1,界面怎么显示另算):如实停下的([StopKind],受阻的和用户说算了的)和运行中被标成不可学的
     * ([TaskState.unlearnableReasons])一律不学——不存回放路线、不自动上传路书、不起草技能和 App 知识(含从没办成的运行里学)、
     * 不给试用的技能和 App 知识记结果。
     *
     * 别的线程要把一次运行标成不可学(统一入口):
     * - 运行中:调 `ToolContext.markUnlearnable(原因)`;主循环收尾时把原因并进结局,写进运行记录 `task_ended.unlearnable`。
     * - 收尾之后(宿主判结局时才看得出来的):用 [withUnlearnable] 改结局再问这里,并往运行记录追加一条 [event]。
     * [RouteRecorder][ai.xianhuang.agent.core.replay.RouteRecorder] 两种都认。原因写成小写下划线的短码(如 `mistaken_follow`)。
     */
    fun learnable(end: TaskState): Boolean = end.unlearnableReasons.isEmpty()

    /** 运行记录里「这次不可学」的事件名(收尾之后标的,见 [learnable])。 */
    const val EVENT = "unlearnable_marked"

    fun event(atMs: Long, reason: String) = ai.xianhuang.agent.core.record.RunEvent.State(atMs, EVENT, reason)

    /** 方向核对判出改错了项、调过了头或开关拨反。 */
    fun offTarget(direction: GoalVerdict?): Boolean = direction?.stage?.offTarget == true

    /** 方向错了的按「只办了一部分」算(技能试用记失败,App 知识只学走不通的地方);别的原样。 */
    fun effective(outcome: RunOutcome, direction: GoalVerdict?): RunOutcome =
        if (offTarget(direction) && outcome == RunOutcome.Done) RunOutcome.Partial else outcome

    /**
     * 这次运行记不记成经验路线:开着路线、办成了([done],方向没错)、有运行编号(路线从落盘的事件里取)。
     * 目标带着用户屏幕的不记:意思在屏幕上,按字记的路线下次对不上。
     */
    fun shouldSaveRoute(routesOn: Boolean, end: TaskState, outcome: RunOutcome, runId: String?, goal: String, direction: GoalVerdict? = null): Boolean =
        routesOn && done(end, outcome, direction) && runId != null && !UserScreenMessage.has(goal)

    /** 不问用户直接分享成路书:只发方向核对判为达成([GoalVerdict.achieved])的;没判、判不成、没达成的留给用户看过预览再决定。 */
    fun mayAutoShare(direction: GoalVerdict?): Boolean = direction?.achieved == true

    /** 从这次的话里提取记忆:方向错了的运行不提取(S19-a 把「触摸提示音 已关闭」记成了偏好);任务里 memory_save 存下的不受影响。 */
    fun mayExtractMemory(direction: GoalVerdict?): Boolean = !offTarget(direction)
}
