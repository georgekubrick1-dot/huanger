package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot

/** 只从此刻页面明确标注的唯一最终总额取值，不拿商品单价、模型申报或旧报价补缺口。 */
internal data class CheckoutEvidence(val amount: String?, val quantity: Int?) {
    companion object {
        private val TOTAL = Regex("""^(?:实付|应付|合计|订单总额|总计|总金额|total(?: due)?|amount due)\s*[:：]?\s*((?:(?:CNY|RMB|USD|US\$|EUR|人民币|美元|欧元|[¥￥$€])\s*)?\d+(?:,\d{3})*(?:\.\d{1,2})?\s*(?:元|人民币|美元|欧元|CNY|RMB|USD|EUR)?)$""", RegexOption.IGNORE_CASE)
        private val COUNT = Regex("""^(?:共|数量\s*[:：]?)\s*(\d{1,3})\s*(?:件|份|杯|瓶|个)$""")
        fun from(screen: ScreenSnapshot?): CheckoutEvidence {
            val lines = screen?.elements.orEmpty().map { it.name.trim() }
            val amounts = lines.mapNotNull { TOTAL.matchEntire(it)?.groupValues?.get(1)?.trim() }.distinct()
            val quantities = lines.mapNotNull { COUNT.matchEntire(it)?.groupValues?.get(1)?.toIntOrNull() }.distinct()
            return CheckoutEvidence(amounts.singleOrNull(), quantities.singleOrNull())
        }
    }
}
