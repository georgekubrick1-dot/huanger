package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates

/**
 * 不经身份验证就会扣钱的付款:先用后付、先享后付、免密支付、信用付、月付、分期、0 元下单等。
 *
 * 此类付款没有后续验密边界,不能等收银台或身份验证页才停。
 * 检测结果供统一叶子付款边界在首次实际派发前要求本人接管;
 * 历史审批分类仍可读此信号,但普通订单同意/付款保护开关不得绕过付款接管。
 *
 * 只按两样判:点的按钮本身带这些字(「先用后付」「开通并支付」「免密支付 ¥19.9」),
 * 或按钮是确认、支付、下单一类,同一屏上有这些字且没有被说成「不使用 / 关闭」。商品介绍里顺带写的「支持先用后付」不算。
 */
object DeferredPay {
    /** 免验证扣款的方式。 */
    private val WORDS = Regex(
        "先用后付|先享后付|先体验后付|用后付|极速支付|极速付|一键支付|免密支付|免密付|小额免密|自动扣款|代扣|信用付|月付|分期付|花呗分期|分期免息|" +
            "抖音月付|美团月付|京东白条|白条|买单吧|0元下单|0元购|免押金?|芝麻先享|微信支付分|支付分",
    )

    /**
     * 收银台、商品页上常作为「可选的付款方式」或广告出现的方式(花呗分期、月付、白条、信用付……):
     * 列在那里不等于这一单用它,而且这些在收银台上照样要验密码、指纹。只有按钮本身写着、或这一行说明已选中它
     * (「已选:抖音月付」、选中状态)时才算。
     */
    private val OPTION_WORDS = Regex("信用付|月付|分期付|花呗分期|分期免息|白条|买单吧")
    private val CHOSEN = Regex("已选|已选择|当前(使用|方式)|使用中|本单使用")
    /** 介绍分期的广告:「分期付款 低至¥50/期」「最高12期免息」。 */
    private val PROMO = Regex("低至|最高\\d*期|期免息|/期|每期")
    /** 「分期付款」「分期支付」标签整词(不是「确认分期付款」这类按钮:前面有确认/立即时保留)。 */
    private val INSTALLMENT_TAG = Regex("(?<!确认|立即|去)分期(付款|支付)")

    /** 确认、下单、开通、支付一类的按钮(点下去就成交或开通扣款)。 */
    private val COMMIT = Regex("确认|确定|同意|开通|立即|提交|下单|支付|付款|购买|领取|使用|启用|授权|签约|继续")

    /** 只是介绍、关掉或换别的方式的字样:不算这一步在用它。 */
    private val NEGATED = Regex("(不使用|不用|关闭|取消|暂不|换|其他)(先用后付|先享后付|免密|月付|分期|白条|信用付)")

    /** 商品页、规格页上的介绍:「支持先用后付」「可用月付」。 */
    private val ADVERT = Regex("(支持|可用|可享|享受?)(先用后付|先享后付|月付|分期|白条|免押)")

    /**
     * 这一步是免验证扣款时返回命中的字样,否则 null。[target] 是动作落在的元素(找不到为 null),[screen] 是那一屏。
     */
    /** 这一行说明本单用的就是它:写着已选,或控件是选中状态;分期广告不算。 */
    private fun chosen(e: UiElement, text: String): Boolean =
        !PROMO.containsMatchIn(text) && (CHOSEN.containsMatchIn(text) || UiStates.CHECKED in e.states || UiStates.SELECTED in e.states)

    fun detect(target: UiElement?, screen: ScreenSnapshot?): String? {
        val name = target?.name?.let(Hant::fold).orEmpty()
        // 商品卡、标签上的「分期付款」是付款方式介绍:它里头的「付款」不算确认/支付按钮(0.7.2.4 真机拼多多商品卡被拦)
        val commit = COMMIT.containsMatchIn(name.replace(INSTALLMENT_TAG, ""))
        WORDS.find(name)?.let { m ->
            // 点「花呗分期」「白条」一行只是选付款方式(之后照样验身份),不是扣款
            val picksOption = OPTION_WORDS.containsMatchIn(m.value) && !commit
            if (!picksOption && !NEGATED.containsMatchIn(name) && !ADVERT.containsMatchIn(name) && !PROMO.containsMatchIn(name)) return m.value
        }
        if (!commit) return null
        // 同一屏上被选中 / 正说明本次要用的方式:去掉否定和介绍后还剩;可选方式一类只认已选中的
        for (e in screen?.elements.orEmpty()) {
            val t = Hant.fold(e.name)
            if (NEGATED.containsMatchIn(t) || PurchaseDispatchBoundary.isManualPaymentDisclosure(t)) continue
            val m = WORDS.find(ADVERT.replace(t, "")) ?: continue
            if (OPTION_WORDS.containsMatchIn(m.value) && !chosen(e, t)) continue
            return m.value
        }
        return null
    }
}
