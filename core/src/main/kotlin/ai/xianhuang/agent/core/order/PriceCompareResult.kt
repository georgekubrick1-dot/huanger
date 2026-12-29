package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.biz.BizCardItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 比价结果卡(Figma「比价结果卡 PriceCompareCard」5409:15456):
 * 3 列比价表(平台 / 到手价 / 说明),最优价排第一行并高亮;下方给比价结论句和「我再想想」「帮我下单」两个按钮。
 * 按钮只往对话发一句用户消息(不直接下单);除本轮已完成下单或交由用户付款外,卡片一律展示这两个按钮([showActions] 为 true)。
 */
data class PriceCompareResult(
    /** 标题,默认「比价结果」。 */
    val title: String = DEFAULT_TITLE,
    /** 商品与规格摘要,如「iPhone 16 128G 黑色」;展示时拼成「商品 · N 个平台」。 */
    val product: String? = null,
    /** 比价行(最多 [MAX_ROWS] 行,第 0 行按最优高亮展示)。 */
    val rows: List<Row>,
    /** 下方比价结论句,如「对比出来拼多多价格更优惠，需要我帮您下单吗？」;空时不画结论行。 */
    val conclusion: String? = null,
    /** 是否展示底部「我再想想」「帮我下单」操作行。 */
    val showActions: Boolean = true,
) {
    @Serializable
    data class Row(
        val platform: String,
        val price: String,
        val note: String? = null,
    )

    /** 副标题:「iPhone 16 128G 黑色 · 3 个平台」;没填商品时写「共 N 个平台」。 */
    val subLine: String
        get() = if (product != null) "$product · ${rows.size} 个平台" else "${rows.size} 个平台"

    /** 点「帮我下单」时替用户在对话里发出的那句话:点名最优平台和商品名,交由主流程照常确认和收银台付款。 */
    val orderRequestText: String
        get() {
            val best = rows.firstOrNull()?.platform.orEmpty()
            return when {
                best.isNotEmpty() && product != null -> "帮我在${best}下单 $product"
                best.isNotEmpty() -> "帮我在${best}下单"
                else -> "帮我下单"
            }
        }

    fun toCard(id: String): BizCardItem = BizCardItem(
        entityType = TYPE,
        entityId = id,
        title = title,
        subtitle = subLine,
        extra = buildMap {
            put(K_TITLE, title)
            product?.let { put(K_PRODUCT, it) }
            put(K_ROWS, json.encodeToString(rows))
            conclusion?.let { put(K_CONCLUSION, it) }
            put(K_ACTIONS, showActions.toString())
        },
    )

    companion object {
        const val TYPE = "price_compare"
        const val TOOL = "price_compare_card"
        const val DEFAULT_TITLE = "比价结果"
        const val THINK_LABEL = "我再想想"
        const val ORDER_LABEL = "帮我下单"
        const val MAX_ROWS = 5

        private const val K_TITLE = "title"
        private const val K_PRODUCT = "product"
        private const val K_ROWS = "rowsJson"
        private const val K_CONCLUSION = "conclusion"
        private const val K_ACTIONS = "showActions"

        private val json = Json { ignoreUnknownKeys = true }

        fun of(type: String, extra: Map<String, String>): PriceCompareResult? {
            if (type != TYPE) return null
            val rawRows = extra[K_ROWS] ?: return null
            val rows = runCatching { json.decodeFromString<List<Row>>(rawRows) }.getOrNull()
                ?.filter { it.platform.isNotBlank() && it.price.isNotBlank() }
                ?.take(MAX_ROWS)
                ?.takeIf { it.isNotEmpty() } ?: return null
            return PriceCompareResult(
                title = extra[K_TITLE]?.trim()?.takeIf(String::isNotEmpty) ?: DEFAULT_TITLE,
                product = extra[K_PRODUCT]?.trim()?.takeIf(String::isNotEmpty),
                rows = rows,
                conclusion = extra[K_CONCLUSION]?.trim()?.takeIf(String::isNotEmpty),
                showActions = extra[K_ACTIONS] != "false",
            )
        }
    }
}
