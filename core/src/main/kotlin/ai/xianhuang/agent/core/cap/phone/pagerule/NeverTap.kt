package ai.xianhuang.agent.core.cap.phone.pagerule

import ai.xianhuang.agent.core.gate.IrreversibleDetector
import ai.xianhuang.agent.core.uistate.Hant

/**
 * 引擎(页面流、路书回接)和影子记录共用的客户端硬约束:元素上的字是付款、下单、发送、转账一类就不点;微信只认页不执行。
 * 写死在客户端,服务端下发的规则改不了,只随 App 发版改。下单类按钮的条件放行见 [EngineGuard]。
 */
object NeverTap {
    /** 规则永远不碰的字(连同 [IrreversibleDetector] 认得的不可逆动作)。 */
    val NEVER: List<String> = listOf(
        "付款", "支付", "付钱", "下单", "提交订单", "结算", "购买", "发送", "转账", "发红包", "确认收货", "开通", "领取", "续费",
        "pay", "send", "transfer", "checkout", "place order", "buy",
    )

    /** 规则永远不点的 App(只做页面识别):微信。 */
    val NEVER_PACKAGES: Set<String> = setOf("com.tencent.mm")

    /** 元素上的字命中永不点名单时返回原因,否则 null(不区分下单类是否条件可点,影子记录用)。 */
    fun hardDenied(label: String): String? {
        val n = Hant.fold(label).filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return null
        IrreversibleDetector.matchName(label)?.let { return "irreversible:${it.name}" }
        return NEVER.firstOrNull { n.contains(it.filterNot(Char::isWhitespace)) }?.let { "never:$it" }
    }
}
