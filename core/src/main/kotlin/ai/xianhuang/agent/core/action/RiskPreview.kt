package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 不执行、只预看:点这个控件会不会被执行入口判成不可逆(付款、下单、发送、删除……)或免验证扣款。
 * 给路书软回放挑候选用——这类控件根本不放进决策模型的选项,遇到就交还主模型。
 * 真正执行时仍只由 [ActionExecutor] 判定、拦截;这里的结论不放行任何东西。
 */
object RiskPreview {
    fun tapIsRisky(e: UiElement, s: ScreenSnapshot): Boolean {
        val args = JsonObject(mapOf("ref" to JsonPrimitive(e.ref), "snapshotId" to JsonPrimitive(s.snapshotId)))
        if (IrreversibleDetector.classify(GateTarget.Tap, args, s) != null) return true
        return DeferredPay.detect(e, s) != null
    }
}
