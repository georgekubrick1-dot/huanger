package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 付款先问(0.6.18.1 XIAN-438,ADR 0044,部分取代 ADR 0039 的「提交订单不问」):
 * 会产生扣款的那一下 —— 提交订单 / 确认下单、确认付款 / 立即支付一类付款按钮、免密支付 / 先用后付、收银台上的确认 ——
 * 派发前先问(0.7.1.2 起提交订单、去支付改按付款保护两个开关,见 [PaySwitches];直接扣款的仍一律先问):有人值守出决策卡(只有「允许这一次」「不允许」,没有以后都允许),
 * 无人值守、子任务一律不做、交还。
 *
 * 为什么:XIAN-438 唐煜淘宝「再买一单」,确认订单页上没有任何免密字样,晃儿按 ADR 0039 直接点了「提交订单」,
 * 支付宝小额免密在提交那一下就扣了 ¥55.17,没有收银台、也没有验密页,付款边界([PurchaseDispatchBoundary] / [DeferredPay])
 * 都靠屏上字样认,认不出来。淘宝、天猫、拼多多、抖音开了免密的账号在确认订单页上往往不写,所以「提交订单」本身必须当成可能扣款。
 *
 * 只判点按一类(点、网页交互);用户已经同意过的这一下由 [ActionExecutor] 的一次性放行管。
 */
object PaymentAsk {
    /** 按钮上的字说明点了就成交或扣款(树读不到、按坐标点时看模型给的 target / seen)。约车、叫车的呼叫也在内(0.7.2,归「帮你下单」)。 */
    private val CHARGE_WORDS = Regex(
        "提交订单|确认下单|立即下单|确认购买|确认(并)?(支付|付款)|立即(支付|付款)|去(支付|付款)|马上(支付|付款)|下单并(支付|付款)|" +
            "免密支付|免密付|小额免密|极速支付|一键支付|先用后付|先享后付|(?i)place\\s*order|pay\\s*now|confirm\\s*(payment|purchase)|" +
            PayStep.RIDE_CALL.pattern,
    )
    /** 不是付款的(取消订单、退款、确认收货、关掉免密、取消叫车)。 */
    private val NOT_CHARGE = Regex("取消订单|取消呼叫|取消叫车|取消用车|确认收货|退款|退货|申请售后|关闭免密|取消免密|不使用免密|暂不|(?i)cancel|refund")
    /** 取消、退款一类和付款连在一个按钮上(「取消订单并支付」「退款并重新支付」):照付款算,要先问(0.7.0.3 r1 t4b)。 */
    private val COMBINED_PAY = Regex("[并再后](重新)?(支付|付款)|(?i)and\\s*pay")
    private fun notCharge(t: String) = NOT_CHARGE.containsMatchIn(t) && !COMBINED_PAY.containsMatchIn(t)

    /**
     * 这一下会扣钱时返回先问的命中,否则 null。[hit] 是不可逆判定,[target] 是落点元素,[screen] 是那一屏,
     * [said] 是模型说的目标 / 看图确认的字(树里认不出落点时用),[landed] 是落点上的字([Landing.text]:落点元素没名字或是整块容器时才有)。
     */
    fun hit(hit: Irreversible?, target: UiElement?, screen: ScreenSnapshot?, said: List<String?> = emptyList(), landed: String? = null): AskFirst.Hit? {
        val subject = subject(hit, target, screen, said, landed) ?: return null
        val items = listOfNotNull(CheckoutEvidence.from(screen).amount?.let { "金额 $it" }) + ReorderCheck.specLines(screen).take(2)
        return AskFirst.Hit(AskFirst.Kind.Payment, AskFirst.PAYMENT, subject, app = screen?.packageName, items = items)
    }

    private fun subject(hit: Irreversible?, target: UiElement?, screen: ScreenSnapshot?, said: List<String?>, landed: String?): String? {
        DeferredPay.detect(target, screen, landed = landed)?.let { return label(landed) ?: label(target?.name) ?: it }
        if (hit != null) {
            val name = Hant.fold(hit.matched).filterNot(Char::isWhitespace)
            if (notCharge(name) || PurchaseDispatchBoundary.checkoutEntry(name) || PurchaseDispatchBoundary.payMethodOnly(name)) return null
            when (PurchaseCommitGuard.kind(hit, screen)) {
                // 页面原文明说「提交后仍需手动付款、不会自动扣款」的提交:不扣钱,不问(付款那一下照旧交本人)
                PurchaseCommitGuard.Kind.Submit -> return if (manualPayStated(screen) && !PAY_WORDS.containsMatchIn(name)) null else hit.matched.trim().take(24)
                PurchaseCommitGuard.Kind.Pay -> return hit.matched.trim().take(24)
                // 通用「确认」:只有收银台、付款面板上的才是付款
                PurchaseCommitGuard.Kind.Confirm ->
                    if (screen != null && PurchaseDispatchBoundary.cashier(screen) != null) return hit.matched.trim().take(24)
                null -> Unit
            }
            if (PurchaseDispatchBoundary.payButton(name, hit) && hit.action == IrrevAction.pay) return hit.matched.trim().take(24)
        }
        // 判定没认出来(树读不到、按坐标点):按钮本身的字(落点元素没名字时是落点上的字)、模型说的目标里有提交订单 / 付款 / 免密
        val texts = listOf(Landing.label(target, landed)) + said.filterNotNull()
        return texts.map { Hant.fold(it).trim() }.firstOrNull { t ->
            t.isNotEmpty() && t.length <= 40 && !notCharge(t) && CHARGE_WORDS.containsMatchIn(t) &&
                !PurchaseDispatchBoundary.payMethodOnly(t) && !DeferredPay.tagOnItem(t) &&
                // 支付设置、自动续费 / 免密支付管理页上的页签和进下一页的一行(0.7.3.20):和不可逆判定同一个认法
                !ai.xianhuang.agent.core.gate.IrreversibleDetector.isReadOnlyPasswordFreeNav(t, screen, target)
        }?.take(24)
    }

    private val PAY_WORDS = Regex("支付|付款|(?i)\\bpay\\b")
    private fun manualPayStated(s: ScreenSnapshot?) = s?.elements.orEmpty().any { PurchaseDispatchBoundary.isManualPaymentDisclosure(it.name) }

    private fun label(text: String?): String? = text?.trim()?.takeIf { it.isNotEmpty() }?.take(24)
}

/**
 * 协程上下文里的标记:这一次派发是用户在付款先问卡上同意过的(XIAN-438)。
 * 界面一侧派发前的付款边界([ai.xianhuang.agent.core.uistate.Interfaces.around])看到它就放行这一次;只由 [ActionExecutor] 放进去。
 */
class PaymentApproved internal constructor() : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<PaymentApproved>
}
