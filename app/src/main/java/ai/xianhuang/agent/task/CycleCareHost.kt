package ai.xianhuang.agent.task

import ai.xianhuang.agent.HuangerApp
import ai.xianhuang.agent.core.agenda.CycleCareFollowup
import ai.xianhuang.agent.core.agenda.CycleCarePort
import ai.xianhuang.agent.core.agenda.CycleCareState
import ai.xianhuang.agent.core.agenda.CycleProfile
import ai.xianhuang.agent.core.trigger.Scheduled
import ai.xianhuang.agent.core.trigger.TriggerDefinition
import android.content.Context

/**
 * 晃儿「经期关怀定时任务」宿主实现:
 * - 档案与阶段状态持久化在 [SuperAgendaStore] 中(随账号隔离封存);
 * - 单条四段式动态定时任务经 [TriggerRuntime] 调度(`group = cycle:care`)。
 */
class CycleCareHost(private val context: Context) : CycleCarePort {
    private val app: HuangerApp get() = context.applicationContext as HuangerApp

    override fun profile(): CycleProfile = app.superAgenda.current().cycle

    override fun careState(): CycleCareState = app.superAgenda.current().cycleCare

    override fun saveState(profile: CycleProfile, care: CycleCareState) {
        app.superAgenda.saveCycleAndCare(profile, care)
    }

    override fun schedule(trigger: TriggerDefinition): Scheduled =
        TriggerRuntime.schedule(context, trigger).also {
            ai.xianhuang.agent.settings.AgendaHeadsUp.created(context, trigger.originRun ?: trigger.group ?: trigger.id)
        }

    override fun allTriggers(): List<TriggerDefinition> =
        TriggerRuntime.list(context).filter { it.group?.startsWith(CycleCareFollowup.GROUP_PREFIX) == true }

    override fun removeGroup(group: String): Int =
        TriggerRuntime.removeGroup(context, group)

    override fun enabledTriggerCount(): Int =
        TriggerRuntime.list(context).count { it.enabled }
}

/**
 * 安排页上用户亲手改动经期关怀提醒(改时间、删一条、删整组、开关):先照常改计划,再把改动交给 [ai.xianhuang.agent.core.agenda.CycleCareControl]
 * 记下,之后的推算不把它排回去(0.7.1.2「晃儿要能完全控制日程」)。不是经期提醒的照常走 [TriggerRuntime]。
 */
object CycleCareUserEdits {
    private fun port(context: Context) = CycleCareHost(context.applicationContext)
    private fun isCycle(id: String) = ai.xianhuang.agent.core.agenda.CycleCareControl.stageOf(id) != null

    /** 改时间;经期提醒的改动没记下(关怀没有锚点)时返回 false 并记日志,之后推算可能把它排回(T-22)。 */
    fun reschedule(context: Context, id: String, atMs: Long): Boolean {
        TriggerRuntime.reschedule(context, id, atMs)
        if (!isCycle(id)) return true
        return ai.xianhuang.agent.core.agenda.CycleCareControl.moved(port(context), id, atMs)
            .also { if (!it) android.util.Log.w(TAG, "cycle edit not remembered: reschedule $id") }
    }

    /** 删一条;经期提醒只记「这一阶段跳过」,不自动排下一阶段(T-21)。没记下时返回 false 并记日志(T-22)。 */
    fun remove(context: Context, id: String): Boolean {
        TriggerRuntime.remove(context, id)
        if (!isCycle(id)) return true
        return ai.xianhuang.agent.core.agenda.CycleCareControl.deleted(port(context), id)
            .also { if (!it) android.util.Log.w(TAG, "cycle edit not remembered: delete $id") }
    }

    fun removeGroup(context: Context, group: String): Int =
        if (group == CycleCareFollowup.GROUP) ai.xianhuang.agent.core.agenda.CycleCareControl.paused(port(context))
        else TriggerRuntime.removeGroup(context, group)

    /** 开关:经期提醒按状态有没有写进去判断成没成,不按有没有排上 / 撤掉提醒(T-23:待命开启、本来没提醒的关闭都算成功)。 */
    fun setEnabled(context: Context, id: String, enabled: Boolean): Boolean {
        if (!isCycle(id)) return TriggerRuntime.setEnabled(context, id, enabled)
        val p = port(context)
        return if (enabled) ai.xianhuang.agent.core.agenda.CycleCareControl.resumed(p, null, System.currentTimeMillis())
            else { ai.xianhuang.agent.core.agenda.CycleCareControl.paused(p); !p.careState().active }
    }

    private const val TAG = "CycleCareUserEdits"
}
