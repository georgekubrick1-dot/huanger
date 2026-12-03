package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.ApprovalSettings
import ai.xianhuang.agent.core.action.PaySwitches
import ai.xianhuang.agent.core.gate.ConfirmationGate

/**
 * 一个任务自己的审批设置(0.7.1.2 起没有「自主模式」):每个任务都有确认关卡,付款按 [paySwitches] 两个开关。
 * [alwaysAsk] 的任务(电脑经 MCP 交来、对话里带通知提醒的)不放宽:两个开关现读、关着照拦,开着也照旧先问下单、去支付。
 */
class RunApproval(private val store: ApprovalStore? = null, val alwaysAsk: Boolean = false) : ApprovalSettings {
    /** 自主模式已删除:永远为 false(保留字段给 core 的评测 / MCP 入口)。 */
    val startedAutonomous: Boolean = false

    override fun autonomous(): Boolean = false

    /** 付款保护两个开关,每一步现读:中途改了,下一步起生效。 */
    fun paySwitches(): PaySwitches = store?.pay?.value ?: PaySwitches.DEFAULT

    /** 这个任务(和它的子任务)用的付款确认关卡,每次一份新的。 */
    fun gate(): ConfirmationGate = ConfirmationGate()
}

/** 发给每个任务的审批设置;开关本身在 [ApprovalStore]。 */
class ApprovalControl(private val store: ApprovalStore) {
    @Synchronized fun start(alwaysAsk: Boolean = false): RunApproval = RunApproval(store, alwaysAsk)

    @Synchronized fun end(run: RunApproval) = Unit

    fun setPlaceOrder(on: Boolean) = store.setPlaceOrder(on)

    fun setAdvanceToPay(on: Boolean) = store.setAdvanceToPay(on)
}
