package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.Hant
import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 付款卡(0.7.2.0,用户 11-21):所有付款相关的先问(免密 / 先用后付 / 信用付 / 月付这类点了就扣钱的、再付一笔、再购规格对不上)
 * 都用它,外观沿用决策卡,单独成型。卡上写 App、商户 / 店名、商品摘要、金额(醒目)和支付方式;两个按钮「确认付款」「不付了」,
 * 没有「以后都允许」。拒绝、没回答、超时都不点。字段原样照抄页面,读不到为 null。
 */
data class PayCard(
    val merchant: String? = null,
    val items: List<String> = emptyList(),
    val amount: String? = null,
    /** 支付方式:「免密支付」「先用后付」「月付」…;普通付款读不出为 null。 */
    val method: String? = null,
    /** 这次已经付过一笔(再付一笔的卡):已付的金额;不是为 null。 */
    val paidBefore: String? = null,
) {
    companion object {
        private val SHOP = Regex("[店铺馆]|旗舰|专营|超市|餐厅|(?i)store|shop")
        private val SKIP = Regex("确认|提交|支付|付款|合计|实付|金额|地址|配送|优惠|红包|返回|[¥￥]")

        /** 从付款先问那一屏和命中里取卡上的字段。 */
        fun of(screen: ScreenSnapshot?, hit: AskFirst.Hit, method: String?): PayCard {
            val amount = CheckoutEvidence.from(screen).amount
                ?: hit.items.firstOrNull { it.startsWith("金额 ") }?.removePrefix("金额 ")
            val texts = screen?.elements.orEmpty().filter { !it.clickable }.map { it.name.trim() }.filter { it.length in 2..40 }
            val merchant = texts.firstOrNull { SHOP.containsMatchIn(Hant.fold(it)) && !SKIP.containsMatchIn(it) }
            val specs = hit.items.filterNot { it.startsWith("金额 ") || it.startsWith("已付 ") }
            val items = specs.ifEmpty { ReorderCheck.specLines(screen).take(2) }
            val paid = hit.items.firstOrNull { it.startsWith("已付 ") }?.removePrefix("已付 ")?.trim()?.ifEmpty { null }
            return PayCard(merchant, items.take(3), amount, method?.trim()?.take(16)?.ifEmpty { null }, paid)
        }
    }
}
