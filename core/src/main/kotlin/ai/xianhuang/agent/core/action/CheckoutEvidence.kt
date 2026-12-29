package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/**
 * 只从此刻页面明确标注的唯一最终总额取值，不拿商品单价、模型申报或旧报价补缺口。
 *
 * 树里读不到总额时(0.7.3.11 P3:淘宝新版确认订单页树里没有字,金额只在屏上文字里,设了价格上限就永远 budget_amount_unknown),
 * 再看两处页面上的字:屏上文字(OCR)里整行就是「实付 / 合计 ¥x」的,和被点的那个按钮上写的金额(「立即支付 ¥6.25」)。
 * 几处读到的数必须是同一个;对不上、或一处都没有,照旧算读不出(预算照拦)。OCR 认坏的行(「实付¥1.131优惠前…」)整行对不上,不取。
 */
internal data class CheckoutEvidence(val amount: String?, val quantity: Int?) {
    companion object {
        private val TOTAL = Regex("""^(?:实付|应付|合计|订单总额|总计|总金额|total(?: due)?|amount due)\s*[:：]?\s*((?:(?:CNY|RMB|USD|US\$|EUR|人民币|美元|欧元|[¥￥$€])\s*)?\d+(?:,\d{3})*(?:\.\d{1,2})?\s*(?:元|人民币|美元|欧元|CNY|RMB|USD|EUR)?)$""", RegexOption.IGNORE_CASE)
        private val COUNT = Regex("""^(?:共|数量\s*[:：]?)\s*(\d{1,3})\s*(?:件|份|杯|瓶|个)$""")
        /** 按钮上写的金额:带货币符号的数,后面不再跟数字或小数点。 */
        private val MARKED = Regex("""[¥￥]\s*(\d+(?:,\d{3})*(?:\.\d{1,2})?)(?![\d.])""")
        /** 按钮的字不会长:再长就是一整段说明,里面的数不一定是总额。 */
        private const val BUTTON_MAX = 24

        /** [ocr] 是这一屏的屏上文字,[button] 是被点的按钮上的字;都只在树里读不到总额时才看。 */
        fun from(screen: ScreenSnapshot?, ocr: List<String> = emptyList(), button: String? = null): CheckoutEvidence {
            val lines = screen?.elements.orEmpty().map { it.name.trim() }
            val amounts = lines.mapNotNull { TOTAL.matchEntire(it)?.groupValues?.get(1)?.trim() }.distinct()
            val quantities = lines.mapNotNull { COUNT.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.distinct()
            if (amounts.isNotEmpty()) return CheckoutEvidence(amounts.singleOrNull(), quantities.singleOrNull())
            val seen = ocr.mapNotNull { TOTAL.matchEntire(it.trim())?.groupValues?.get(1)?.trim() } + listOfNotNull(onButton(button))
            // 同一个数写法可能不同(「¥6.25」「¥ 6.25」):按数值比,只有一个数才算读到
            val one = seen.distinctBy { MARKED.find(it)?.groupValues?.get(1)?.replace(",", "")?.toBigDecimalOrNull() ?: it }.singleOrNull()
            return CheckoutEvidence(one, quantities.singleOrNull())
        }

        private fun onButton(button: String?): String? {
            val t = button?.trim()?.takeIf { it.isNotEmpty() && it.length <= BUTTON_MAX } ?: return null
            return MARKED.findAll(t).singleOrNull()?.value?.filterNot(Char::isWhitespace)
        }
    }
}
