package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.gate.Irreversible
import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement

/**
 * 安全中心 › 付款保护的两个开关(0.7.1.2,取代「自主模式」):
 * - [placeOrder]「帮你下单」:关着时提交订单、确认下单一类会生成订单的那一下不点,停下交用户接管自己点下单;
 * - [advanceToPay]「推进到付款」:开着时晃儿替用户点付款(去支付、立即付款、收银台上普通的「确认支付」,[PayStep.CashierConfirm]);
 *   关着时这几下都不点,停下交用户自己点(0.7.2.0 用户 11-21)。
 * 免密 / 先用后付 / 信用付 / 月付一类点了就扣钱、不经验密的([PayStep.Charge]),不论开关一律先弹付款卡,用户这一次确认了才点;
 * 输密码、指纹、人脸由 [PaymentAuth] 拦下交本人(副屏放大交给用户),和这两个开关无关。判定在 [ActionExecutor] 的付款先问里,不靠提示词。
 */
data class PaySwitches(val placeOrder: Boolean = true, val advanceToPay: Boolean = true) {
    companion object {
        val DEFAULT = PaySwitches()
    }
}

/** 会花钱的那一下属于哪一层(见 [PaySwitches])。 */
enum class PayStep {
    /** 生成订单:提交订单、确认下单、立即下单;约车、叫车的确认呼叫也算(0.7.2)。 */
    Order,
    /** 订单生成后进收银台:去支付、立即付款(还不扣钱,收银台上还要确认、验密)。 */
    PayEntry,
    /** 下单和付款连在一个按钮上(下单并支付、提交订单并付款):两个开关都要开。 */
    OrderAndPay,
    /**
     * 收银台上普通的「确认支付 / 确认付款」(屏上没有免密、先用后付一类):归「推进到付款」(0.7.2.0)。
     * 点完通常进输密码 / 指纹页,那一步由 [PaymentAuth] 拦下交本人。
     */
    CashierConfirm,
    /** 点了就扣钱、不经验密:免密 / 先用后付 / 信用付 / 月付 / 小额免密([DeferredPay])。不论开关,一律先弹付款卡。 */
    Charge;

    companion object {
        /**
         * 约车、叫车真正发出订单的那一下(0.7.2 方案 §11.1,用户 11-20 定:归现有的「帮你下单」开关,不新增开关、不改默认值):
         * 「帮你下单」关着时停在呼叫前交用户;开着时和 0.7.1.2 一样直接点(以前呼叫不进付款先问,有没有人在都点),
         * 不因为归进来就多出一张确认卡、也不在无人值守时多拦。
         * 只认明确发出叫车的说法:「呼叫客服 / 骑手」「预约用车」(切到预约页的入口)「立即打车」(首页入口)都不算。
         */
        val RIDE_CALL = Regex("确认呼叫|立即呼叫|呼叫(快车|专车|出租车|特惠快车|拼车|顺风车)|(立即|一键|确认|马上)叫车|确认用车|(?i)request\\s*(a\\s*)?ride")

        /** [subject] 是不是约车、叫车的呼叫(见 [RIDE_CALL])。 */
        fun rideCall(subject: String): Boolean = RIDE_CALL.containsMatchIn(Hant.fold(subject).filterNot(Char::isWhitespace)) &&
            !ORDER.containsMatchIn(Hant.fold(subject)) && !PAY.containsMatchIn(Hant.fold(subject))
        private val ORDER = Regex("提交订单|确认下单|立即下单|确认购买|确认订单|下单|(?i)place\\s*order|confirm\\s*purchase|submit\\s*order")
        /** 「确认付款 / 确认支付」:多在收银台上,点了可能当场扣款(开了免密就不再验密),一律当扣款先问。 */
        private val CONFIRM_CHARGE = Regex("确认(并)?(支付|付款)|(?i)confirm\\s*payment")
        private val PAY = Regex("支付|付款|(?i)\\bpay\\b|pay\\s*now")
        /** 收银台上的字(只看不可点的说明文字,免得确认订单页上另有一个「立即支付」按钮就当成收银台)。 */
        private val CASHIER_TEXT = Regex("收银台|选择(支付|付款)方式|支付剩余时间|剩余支付时间|请在\\d+分钟?内(完成)?支付|待支付金额|需付款|(?i)cashier")

        /**
         * 这一下([PaymentAsk] 已认出会花钱)属于哪一层。[irrev] 不可逆判定,[target] 落点元素,[screen] 那一屏,
         * [subject] 先问命中的字(树里认不出时来自模型给的目标),[landed] 落点上的字([Landing.text])。
         *
         * 按钮的字按「落点上的字(没有时是落点元素自己的名字)→ 不可逆判定命中的字 → [subject]」取第一个不空的(0.7.3.10 P1,ADR 0075):
         * 以前写成 `target?.name ?: …`,落点是空名字的整屏容器时空串不是 null、不往后退,淘宝规格面板上的「免密支付 ¥6.8」被当成了普通下单。
         *
         * [orderForm]:这一屏是确认订单页([PurchaseCommitGuard.orderForm])。这种页上只写着付款的按钮(淘宝、美团外卖的「立即支付」)
         * 是生成订单的那一下,归「帮你下单」(0.7.3.11 P6,ADR 0079);订单已经有了(待付款页、订单详情)的「去支付」照旧是 [PayEntry]。
         */
        fun of(
            irrev: Irreversible?, target: UiElement?, screen: ScreenSnapshot?, subject: String, landed: String? = null,
            orderForm: Boolean = false,
        ): PayStep {
            if (DeferredPay.detect(target, screen, landed = landed) != null) return Charge
            val raw = listOf(Landing.label(target, landed), irrev?.matched, subject).firstOrNull { !it.isNullOrBlank() }.orEmpty()
            val name = Hant.fold(raw).filterNot(Char::isWhitespace)
            if (DeferredPay.detect(UiElement("", "button", name, 0, 0, emptyList(), null, true, false, false), null) != null) return Charge
            if (screen != null && cashier(screen)) return CashierConfirm
            if (CONFIRM_CHARGE.containsMatchIn(name)) return CashierConfirm
            val order = ORDER.containsMatchIn(name) || RIDE_CALL.containsMatchIn(name)
            val pay = PAY.containsMatchIn(name) && !PurchaseDispatchBoundary.payMethodOnly(name)
            return when {
                order && pay -> OrderAndPay
                order -> Order
                pay -> if (orderForm) Order else PayEntry
                // 通用「确认」「去结算」以外的下单类判定
                irrev?.action == ai.xianhuang.agent.core.risk.IrrevAction.pay -> PayEntry
                else -> Order
            }
        }

        /** 这一屏是收银台 / 付款面板:付款 App、付款验证页,或屏上的说明文字是收银台一类。 */
        fun cashier(screen: ScreenSnapshot): Boolean =
            PaymentAuth.detect(screen) != null ||
                PurchaseDispatchBoundary.cashier(screen, buttonsCount = false)?.startsWith("payment app") == true ||
                screen.elements.any { !it.clickable && CASHIER_TEXT.containsMatchIn(Hant.fold(it.name).filterNot(Char::isWhitespace)) }
    }
}

/** 按开关这一层要不要停下交用户:不停为 null,停下为拒绝码。[PayStep.Charge] 不在这里(一律先弹付款卡)。 */
fun PaySwitches.stop(step: PayStep): String? = when (step) {
    PayStep.Order -> Refusals.PAY_SWITCH_ORDER.takeUnless { placeOrder }
    PayStep.PayEntry -> Refusals.PAY_SWITCH_PAY.takeUnless { advanceToPay }
    PayStep.OrderAndPay -> if (!placeOrder) Refusals.PAY_SWITCH_ORDER else Refusals.PAY_SWITCH_PAY.takeUnless { advanceToPay }
    PayStep.CashierConfirm -> Refusals.PAY_SWITCH_PAY.takeUnless { advanceToPay }
    PayStep.Charge -> null
}
