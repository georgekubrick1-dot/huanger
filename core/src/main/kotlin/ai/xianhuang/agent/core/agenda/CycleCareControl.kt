package ai.xianhuang.agent.core.agenda

import ai.xianhuang.agent.core.trigger.TriggerDefinition
import java.time.ZoneId

/**
 * 用户对经期关怀提醒的直接改动(0.7.1.2「晃儿要能完全控制日程」):在对话里让晃儿改期 / 删掉 / 暂停那条提醒,
 * 或在安排页手动改。宿主在用户改动生效后调这里:记下改动,让之后的推算照用户的来,不按旧推算把它排回去。
 *
 * - 改了时间:记 [CycleCareOverride] (锚点 + 阶段 → 时刻)。之后这一轮这一阶段再排,都用用户定的时刻。
 * - 删了一条:记「这一阶段跳过」,接着排这一轮的下一个阶段(不是整条关怀断掉,也不会再排回被删的那条)。
 * - 暂停 / 删掉整组:关怀整组停下(等同 cycle_care pause),之后不再自动排。
 * - 恢复:重新按当前档案推算。
 */
object CycleCareControl {
    /** 提醒 id(`cycle:care#<stage>`)对应的阶段;不是经期关怀提醒为 null。 */
    fun stageOf(triggerId: String): CycleCareStage? {
        if (!triggerId.startsWith(CycleCareFollowup.GROUP + "#")) return null
        val wire = triggerId.substringAfter('#')
        return CycleCareStage.entries.firstOrNull { it.wire == wire }
    }

    private fun record(care: CycleCareState, stage: CycleCareStage, atMs: Long?): CycleCareState {
        val anchor = care.anchorDate ?: return care
        val kept = care.overrides.filterNot { it.anchorDate == anchor && it.stage == stage }
        return care.copy(overrides = kept + CycleCareOverride(anchor, stage, atMs))
    }

    /** 用户把 [triggerId] 改到了 [atMs](宿主已经改好了那条计划):记下,之后推算不覆盖。返回 false 表示不是经期提醒。 */
    fun moved(port: CycleCarePort, triggerId: String, atMs: Long): Boolean {
        val stage = stageOf(triggerId) ?: return false
        port.saveState(port.profile(), record(port.careState(), stage, atMs))
        return true
    }

    /**
     * 用户删掉了 [triggerId](宿主已经删了):记下这一阶段跳过,并排这一轮接下来的阶段。
     * 返回新排上的那条(没有为 null)。
     */
    fun deleted(port: CycleCarePort, triggerId: String, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): TriggerDefinition? {
        val stage = stageOf(triggerId) ?: return null
        val care = record(port.careState(), stage, null)
        val profile = port.profile()
        if (!care.active || !profile.enabled) { port.saveState(profile, care); return null }
        val thread = care.threadId ?: return null.also { port.saveState(profile, care) }
        // 跳过被删的这一阶段:按「这一阶段已经发过」推进,推进出的若还是被删的,applyOverrides 会继续往后跳
        val stepped = CycleCareFollowup.advanceAfterPromptOrDelay(profile, care.copy(stage = stage), thread, nowMs, zone)
        val (next, trigger) = CycleCareFollowup.applyOverrides(profile, stepped, thread, nowMs, zone)
        port.removeGroup(CycleCareFollowup.GROUP)
        port.saveState(profile, next)
        trigger?.let(port::schedule)
        return trigger
    }

    /** 用户暂停或删掉了整组经期关怀:整组停。返回撤掉几条。 */
    fun paused(port: CycleCarePort): Int {
        val removed = port.removeGroup(CycleCareFollowup.GROUP)
        port.saveState(port.profile(), port.careState().copy(
            active = false, stage = CycleCareStage.Standby, arrivalFollowupCount = 0, endFollowupCount = 0,
        ))
        return removed
    }

    /** 用户恢复了经期关怀:按当前档案重新推算(带上她之前的改动)。 */
    fun resumed(port: CycleCarePort, threadId: String?, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): TriggerDefinition? {
        val care = port.careState().copy(active = true)
        val thread = threadId ?: care.threadId ?: return null
        return replan(port, care.copy(threadId = thread), nowMs, zone)
    }

    /**
     * 升级后重算(6300 这类用旧推算排错的提醒):关怀开着、排它的推算版本旧于 [CycleCareFollowup.ALGO_VERSION] 时,
     * 按新算法重算一次。已经问满转入静默待命的不重算(免得升级就又去问一遍),只记下版本。
     * 返回是否重算了。
     */
    fun recomputeIfStale(port: CycleCarePort, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val care = port.careState()
        val profile = port.profile()
        if (care.plannedVersion >= CycleCareFollowup.ALGO_VERSION) return false
        // 关着的不动(也不写:账号档案可能还没切过来,别往别的账号的档案里记版本)
        if (!care.active || !profile.enabled || care.threadId == null) return false
        if (care.stage == CycleCareStage.Standby && care.anchorDate != null) {
            port.saveState(profile, care.copy(plannedVersion = CycleCareFollowup.ALGO_VERSION))
            return false
        }
        // 旧推算排的锚点不算数,从档案重新推;用户手动改动跟着锚点走,锚点变了旧改动自然不再套用
        replan(port, care.copy(anchorDate = null, stage = CycleCareStage.Standby), nowMs, zone)
        return true
    }

    private fun replan(port: CycleCarePort, care: CycleCareState, nowMs: Long, zone: ZoneId): TriggerDefinition? {
        val profile = port.profile()
        val thread = care.threadId ?: return null
        val planned = CycleCareFollowup.planNext(profile, care, thread, nowMs, zone)
        val (next, trigger) = CycleCareFollowup.applyOverrides(profile, planned, thread, nowMs, zone)
        port.removeGroup(CycleCareFollowup.GROUP)
        port.saveState(profile, next)
        trigger?.let(port::schedule)
        return trigger
    }
}
