package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 注销预览(后端 0.6.17 ADR 0054,`GET /v1/huanger/me/deletion/preview`):注销完成时将作废的会员、点数、新人礼。
 * App 在注销的最终确认前按它写提醒;拿不到(老后端、网络)时用不带数字的通用提醒。
 */
data class DeletionPreview(
    val membership: Member?,
    /** 现在能用的点数总数。 */
    val pointsTotal: Double,
    /** 其中买的点数包(作废也不退款,单独点出来)。 */
    val pointsPurchased: Double,
    /** 新人礼:none 没有资格 / pending 有资格没领 / granted 已送 / voided 已作废。 */
    val signupGift: String,
    val paidOrders: Int,
) {
    data class Member(val tier: String, val tierName: String, val endDay: String, val daysLeft: Int)

    /** 有新人礼可作废(已送或还能领)。 */
    val hasGift: Boolean get() = signupGift == "granted" || signupGift == "pending"
}

internal fun parseDeletionPreview(o: JsonObject): DeletionPreview {
    fun s(x: JsonObject?, k: String) = (x?.get(k) as? JsonPrimitive)?.contentOrNull
    val m = o["membership"] as? JsonObject
    val points = o["points"] as? JsonObject
    val buckets = points?.get("buckets") as? JsonObject
    val member = m?.let {
        val tier = s(it, "tier") ?: return@let null
        DeletionPreview.Member(tier, s(it, "tierName").orEmpty(), s(it, "endDay").orEmpty(), s(it, "daysLeft")?.toIntOrNull() ?: 0)
    }
    return DeletionPreview(
        membership = member,
        pointsTotal = s(points, "total")?.toDoubleOrNull() ?: 0.0,
        pointsPurchased = s(buckets, "purchase")?.toDoubleOrNull() ?: 0.0,
        signupGift = s(o["signupGift"] as? JsonObject, "status") ?: "none",
        paidOrders = s(o, "paidOrders")?.toIntOrNull() ?: 0,
    )
}
