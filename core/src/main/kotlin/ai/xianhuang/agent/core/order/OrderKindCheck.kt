package ai.xianhuang.agent.core.order

/**
 * 订单卡类型自查:只看模型自己填的字段里有没有明显指向另一类的强信号,宁可不报。
 * 不看平台名、不看包名——同一个平台各种类型都有(0.7.0.3 淘宝闪购外卖被填成团购)。
 * 只用于提醒模型对照订单页再确认一次,不替它改类型。
 */
internal object OrderKindCheck {

    /** 看起来更像 [like] 类;[evidence] 是触发的字段与原文,如「eta「约 30 分钟送达」」。 */
    data class Mismatch(val like: String, val evidence: List<String>)

    private val CLOCK = Regex("""\d{1,2}[:：]\d{2}""")

    /**
     * [kind] 是模型填的类型,[field] 按参数名取模型填的原文(未截短)。
     * 与 [kind] 不一致、且只指向一种类型时返回 [Mismatch],否则 null。
     */
    fun check(kind: String, field: (String) -> String?): Mismatch? {
        fun v(k: String) = field(k)?.trim()?.takeIf(String::isNotEmpty)
        fun ev(k: String) = "$k「${v(k)}」"
        val eta = v(DeliveryResult.K_ETA)
        val rider = v(DeliveryResult.K_RIDER)
        val detail = v(DeliveryResult.K_ITEM_DETAIL)
        val tail = v(DeliveryResult.K_ORDER_TAIL)
        val hits = linkedMapOf<String, MutableList<String>>()
        fun hit(like: String, e: String) { hits.getOrPut(like) { mutableListOf() }.let { if (e !in it) it += e } }

        // 外卖类:有骑手;或送达时间是几十分钟内 / 今天几点
        if (rider != null) hit(DeliveryResult.KIND_FOOD, ev(DeliveryResult.K_RIDER))
        if (eta != null && "送达" in eta && ("分钟" in eta || (("今天" in eta || "今日" in eta) && CLOCK.containsMatchIn(eta)))) {
            hit(DeliveryResult.KIND_FOOD, ev(DeliveryResult.K_ETA))
        }
        // 到店券类:有效期、券码、核销
        if (eta != null && "有效" in eta) hit(DeliveryResult.KIND_DEAL, ev(DeliveryResult.K_ETA))
        for (k in listOf(DeliveryResult.K_ORDER_TAIL to tail, DeliveryResult.K_ITEM_DETAIL to detail)) {
            val t = k.second ?: continue
            if ("券码" in t || "核销" in t) hit(DeliveryResult.KIND_DEAL, ev(k.first))
        }
        // 快递类:发货、物流、快递
        for (k in listOf(DeliveryResult.K_ETA to eta, DeliveryResult.K_ITEM_DETAIL to detail)) {
            val t = k.second ?: continue
            if (SHIPPING.any { it in t }) hit(DeliveryResult.KIND_SHOP, ev(k.first))
        }

        val like = hits.keys.singleOrNull() ?: return null
        if (like == kind) return null
        return Mismatch(like, hits.getValue(like))
    }

    private val SHIPPING = listOf("发货", "物流", "快递")
}
