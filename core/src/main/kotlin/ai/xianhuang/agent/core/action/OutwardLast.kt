package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.ToolDispatcher
import ai.xianhuang.agent.core.uistate.interfaces
import kotlinx.serialization.json.JsonObject

/**
 * P-H10:一批(do_steps)里的发送、发布、提交、下单、删除、付款只能放在最后一步。
 * 判定放在执行入口所在的包里(SingleEntryTest:不可逆判定只在这里做),批只问「这一步是不是」。
 */
object OutwardLast {
    /** 只能放在一批最后一步的动作种类。 */
    private val OUTWARD = setOf(IrrevAction.send, IrrevAction.submit, IrrevAction.order, IrrevAction.delete, IrrevAction.pay)

    /**
     * [tool] 带 [args] 这一步按模型那一眼是不是对外的不可逆动作;进入结算一类只是换页,不算。
     * 判不出为 null(执行入口照常逐步把关)。只读,不读新屏。
     */
    fun hit(tools: ToolDispatcher, tool: String, args: JsonObject): Irreversible? {
        val target = tools.gateTarget(tool) ?: return null
        if (!IrreversibleDetector.needsCheck(target, args)) return null
        val aim = tools.interfaces.actionTarget(tools.declared(tool), args)
        val hit = IrreversibleDetector.classify(target, aim.args, aim.aimed) ?: return null
        return hit.takeIf { it.action in OUTWARD && !PurchaseDispatchBoundary.checkoutEntry(it.matched) }
    }
}
