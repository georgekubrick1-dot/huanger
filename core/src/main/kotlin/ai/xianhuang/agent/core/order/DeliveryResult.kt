package ai.xianhuang.agent.core.order

import ai.xianhuang.agent.core.biz.BizCardItem
import ai.xianhuang.agent.core.ride.RideMapBox

/**
 * 订单结果卡(Figma「外卖结果卡 DeliveryResultCard」5409:15294 及其同构的电商/到店团购/酒旅预订结果卡):
 * 订单或预订已经成功后,晃儿从订单页读到什么就填什么。大标题按类型用助理口吻([statusLine]),订单页的状态原文放进商品行([detailLine])。
 * - 外卖([KIND_FOOD]):已帮你下单、商家 · 距离、右上角「约 30 分钟送达」、商品图 + 菜品摘要 + 状态/件数/优惠或骑手、实付、送至 地址;
 * - 电商([KIND_SHOP]):复用同一版式,标题「已帮你付款」、平台/店铺、右上角预计送达/发货时效、商品标题 + 状态·规格×数量·尾号、实付、送至 地址;
 * - 团购/到店([KIND_DEAL]):标题「已帮你买好」(订座取号为「已帮你订好」)、平台/门店、右上角有效期/到店时间、套餐名 + 券码尾号·人数、实付、门店地址;
 * - 酒旅出行([KIND_TRAVEL]):标题「已帮你订好」、平台/酒店或航司、右上角入住/出发日期、房型或车次航班 + 乘车人/尾号、实付、地址或起止站。
 * 价格原样照抄(如「¥36.8」「实付 ¥36.8」),不换算;缺哪个字段就不画那一块。
 */
data class DeliveryResult(
    /** 卡片种类:food / shop / deal / travel。 */
    val kind: String = KIND_FOOD,
    /** 订单页上的状态原文,如「商家已接单」「已发货」「团购已出券」;用来拦未成功态并显示在商品行,不当标题。 */
    val status: String? = null,
    /** 店铺或平台名,如「老乡鸡」「拼多多 · 品牌旗舰店」「海底捞（光谷店）」。 */
    val merchant: String? = null,
    /** 距离原文(如「1.8 公里」「850m」)或平台补充。 */
    val distance: String? = null,
    /** 右上角状态胶囊原文,如「约 30 分钟送达」「预计明天送达」「90 天内有效」。 */
    val eta: String? = null,
    /** 商品/菜品/套餐摘要主行,如「农家小炒肉套餐 + 鸡汤」。 */
    val itemTitle: String? = null,
    /** 商品副行(件数、规格、满减优惠、骑手、券码后四位、订单号后四位等),如「共 2 件 · 已用满减券省 8 元」。 */
    val itemDetail: String? = null,
    /** 实付金额原文,如「¥36.8」「36.8元」。 */
    val price: String? = null,
    /** 配送地址、门店地址或行程起止点原文,如「光谷软件园 C3 栋 6 楼」。 */
    val address: String? = null,
    /** 订单号或券码后四位(仅 4 位数字或字母数字尾号,不存完整核销码)。 */
    val orderTail: String? = null,
    /** 骑手姓名或配送状态补充,如「骑手王师傅配送中」。 */
    val rider: String? = null,
) {
    /** 标题行:一律按种类用助理口吻;团购里订座取号(状态原文含「订座/取号/预订」)说「已帮你订好」。 */
    val statusLine: String
        get() = when (kind) {
            KIND_SHOP -> DEFAULT_SHOP_STATUS
            KIND_DEAL -> if (status != null && BOOKING_STATUS.containsMatchIn(status)) DEFAULT_BOOKING_STATUS else DEFAULT_DEAL_STATUS
            KIND_TRAVEL -> DEFAULT_TRAVEL_STATUS
            else -> DEFAULT_FOOD_STATUS
        }

    /** 标题下方的副标题:「老乡鸡 · 距您 1.8 公里」;都没有为 null。 */
    val subLine: String?
        get() = listOfNotNull(
            merchant,
            distance?.let { d ->
                if (kind == KIND_FOOD && !d.startsWith("距") && ANY_DISTANCE_UNIT.containsMatchIn(d)) "距您 $d" else d
            },
        ).joinToString(" · ").ifEmpty { null }

    /** 右上角绿色胶囊:外卖送达时间不带「送达/到/内/发」时补「送达」,其余原样。 */
    val badgeTag: String?
        get() = eta?.let { e ->
            if (kind == KIND_FOOD && ! ETA_ENDINGS.any { e.contains(it) }) "${e}送达" else e
        }

    /** 中间灰底块里的第二行:把订单页状态原文、itemDetail、骑手、尾号按「 · 」拼成一行;都没有为 null。 */
    val detailLine: String?
        get() {
            // 状态原文与标题相同、或已包含在其它几项里时不重复显示
            val statusPart = status?.takeIf { st ->
                st != statusLine && listOfNotNull(itemDetail, rider).none { it.contains(st) || st.contains(it) }
            }
            val tailPart = orderTail?.let { t ->
                val label = if (kind == KIND_DEAL) "券码尾号 $t" else "尾号 $t"
                if (itemDetail?.contains(t) == true) null else label
            }
            val riderPart = rider?.takeIf { itemDetail?.contains(it) != true }
            return listOfNotNull(statusPart, itemDetail, riderPart, tailPart).joinToString(" · ").ifEmpty { null }
        }

    /** 中间商品块要不要画:商品名、副行或商品图至少有一项才画。 */
    fun hasItemBlock(hasImage: Boolean): Boolean = itemTitle != null || detailLine != null || hasImage

    /** 价格拆成左侧标签(默认「实付」)与右侧橙色金额原文(去掉重复的前缀「实付」空白后补货币符号或保留原文)。 */
    val priceLabel: String?
        get() = price?.let { p ->
            PRICE_LABELS.firstOrNull { p.startsWith(it) } ?: "实付"
        }

    val priceValue: String?
        get() = price?.let { p ->
            val stripped = PRICE_LABELS.fold(p) { acc, w -> if (acc.startsWith(w)) acc.removePrefix(w).trimStart(' ', ':', '：') else acc }
            stripped.ifEmpty { p }
        }

    /** 底行右侧地址:外卖/电商不带「送至/收货/自提/门店」前缀时补「送至 」,团购补「门店 」,已有前缀原样显示。 */
    val addressLine: String?
        get() = address?.let { a ->
            when {
                ADDRESS_PREFIXES.any { a.startsWith(it) } -> a
                kind == KIND_FOOD || kind == KIND_SHOP -> "送至 $a"
                kind == KIND_DEAL -> "门店 $a"
                else -> a
            }
        }

    /** 底行要不要画:有价格或有地址才画。 */
    val hasFooter: Boolean get() = priceValue != null || addressLine != null

    fun toCard(id: String, imagePath: String? = null): BizCardItem = BizCardItem(
        entityType = TYPE,
        entityId = id,
        title = statusLine,
        subtitle = subLine ?: itemTitle,
        extra = buildMap {
            put(K_KIND, kind)
            status?.let { put(K_STATUS, it) }
            merchant?.let { put(K_MERCHANT, it) }
            distance?.let { put(K_DISTANCE, it) }
            eta?.let { put(K_ETA, it) }
            itemTitle?.let { put(K_ITEM_TITLE, it) }
            itemDetail?.let { put(K_ITEM_DETAIL, it) }
            price?.let { put(K_PRICE, it) }
            address?.let { put(K_ADDRESS, it) }
            orderTail?.let { put(K_ORDER_TAIL, it) }
            rider?.let { put(K_RIDER, it) }
            imagePath?.let { put(K_IMAGE, it) }
        },
    )

    companion object {
        const val TYPE = "delivery_result"
        const val TOOL = "order_result_card"

        const val KIND_FOOD = "food"
        const val KIND_SHOP = "shop"
        const val KIND_DEAL = "deal"
        const val KIND_TRAVEL = "travel"
        val KINDS = setOf(KIND_FOOD, KIND_SHOP, KIND_DEAL, KIND_TRAVEL)

        const val DEFAULT_FOOD_STATUS = "已帮你下单"
        const val DEFAULT_SHOP_STATUS = "已帮你付款"
        const val DEFAULT_DEAL_STATUS = "已帮你买好"
        const val DEFAULT_BOOKING_STATUS = "已帮你订好"
        const val DEFAULT_TRAVEL_STATUS = "已帮你订好"
        private val BOOKING_STATUS = Regex("订座|取号|预订")

        const val K_KIND = "kind"
        const val K_STATUS = "status"
        const val K_MERCHANT = "merchant"
        const val K_DISTANCE = "distance"
        const val K_ETA = "eta"
        const val K_ITEM_TITLE = "itemTitle"
        const val K_ITEM_DETAIL = "itemDetail"
        const val K_PRICE = "price"
        const val K_ADDRESS = "address"
        const val K_ORDER_TAIL = "orderTail"
        const val K_RIDER = "rider"
        const val K_IMAGE = "imagePath"

        private val ANY_DISTANCE_UNIT = Regex("""(公里|千米|km|KM|米|m)\b|公里|米""")
        private val ETA_ENDINGS = listOf("送达", "到达", "必达", "自取", "出餐", "发货", "有效")
        private val PRICE_LABELS = listOf("实付款", "实付", "合计", "总价", "已付", "支付")
        private val ADDRESS_PREFIXES = listOf("送至", "配送至", "收货", "门店", "自提", "到店", "入住")
        private val TAIL = Regex("""[A-Za-z0-9]{4}""")

        /**
         * 未下单成功态拦截:购物车、确认订单、待支付/等待付款、收银台、已取消、退款中等状态绝不出结果卡。
         * 返回拦截原因码;允许出卡返回 null。
         */
        private val UNFINISHED_STATUS = Regex(
            """待付款|等待付款|等待买家付款|待支付|等待支付|未支付|未付款|请支付|去支付|立即支付|确认订单|提交订单|填写订单|购物车|结算页|收银台|已取消|交易关闭|订单关闭|支付失败|出票失败|预订失败""",
        )

        fun unfinishedReason(status: String?): String? {
            if (status == null) return null
            return if (UNFINISHED_STATUS.containsMatchIn(status)) "order_not_completed" else null
        }

        fun parse(get: (String) -> String?): DeliveryResult {
            fun f(k: String, max: Int = 60) = get(k)?.trim()?.takeIf(String::isNotEmpty)?.take(max)
            val rawKind = f(K_KIND, 16)?.lowercase()
            val kind = if (rawKind in KINDS) rawKind!! else KIND_FOOD
            val tail = f(K_ORDER_TAIL, 32)?.let { raw -> TAIL.findAll(raw).lastOrNull()?.value }
            return DeliveryResult(
                kind = kind,
                status = f(K_STATUS, 20),
                merchant = f(K_MERCHANT, 32),
                distance = f(K_DISTANCE, 20),
                eta = f(K_ETA, 24),
                itemTitle = f(K_ITEM_TITLE, 60),
                itemDetail = f(K_ITEM_DETAIL, 60),
                price = f(K_PRICE, 28),
                address = f(K_ADDRESS, 60),
                orderTail = tail,
                rider = f(K_RIDER, 24),
            )
        }

        fun of(type: String, extra: Map<String, String>): DeliveryResult? =
            if (type != TYPE) null else parse(extra::get)
    }
}

/**
 * 商品缩略图裁剪框(0–999 网格):商品小图比打车地图小,最小像素边长 36px 即可裁出。
 * 坐标单位:[左, 上, 右, 下] 是相对整张截图原图的比例(0–999,与读屏元素位置同一口径),
 * 不是像素,也不是发给模型的缩小图的像素;判最小边长时按原图宽高 [width]/[height] 换算成像素。
 */
object OrderImageBox {
    const val MIN_SIDE = 36

    /**
     * 框为什么裁不出来:format(不是 4 个数)、out_of_grid(有数不在 0–999,多半是传了像素)、
     * reversed(右≤左或下≤上)、too_small(换算成像素后某边不到 [MIN_SIDE]);合格返回 null。
     * 只用于提醒模型重框,不改 [normalized] 的裁图规则。
     */
    fun problem(box: List<Int>?, width: Int, height: Int): String? {
        if (box == null || box.size != 4) return "format"
        if (box.any { it !in 0..999 }) return "out_of_grid"
        val (l, t, r, b) = box
        if (r <= l || b <= t) return "reversed"
        if (width > 1 && height > 1 && ((r - l) * width / 1000 < MIN_SIDE || (b - t) * height / 1000 < MIN_SIDE)) return "too_small"
        return null
    }

    /** 这张截图上一条边至少要占多少网格单位才够 [MIN_SIDE] 像素。 */
    fun minGrid(px: Int): Int = if (px <= 0) 0 else (MIN_SIDE * 1000 + px - 1) / px

    fun normalized(box: List<Int>?, width: Int, height: Int): IntArray? {
        if (box == null || box.size != 4 || width <= 1 || height <= 1) return null
        val c = box.map { it.coerceIn(0, 999) }
        val (l, t, r, b) = c
        if (r <= l || b <= t) return null
        if ((r - l) * width / 1000 < MIN_SIDE || (b - t) * height / 1000 < MIN_SIDE) return null
        return intArrayOf(l, t, r, b)
    }

    /** 兼容 [RideMapBox] 同样的 JSON 数组读取。 */
    fun fromJson(arr: kotlinx.serialization.json.JsonArray?): List<Int>? =
        arr?.map { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()?.toInt() ?: return null }
            ?.takeIf { it.size == 4 }
}
