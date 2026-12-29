package ai.xianhuang.agent.account

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 买会员某一档的预览(`GET /me/membership/quote?tier=`,后端 0.6.17,docs/huanger-points.md「升级折算」)。
 * 金额以后端为准,App 只展示:[action] open 开通 / renew 同档续期 / upgrade 升级(原套餐剩余天数折算抵扣)/
 * downgrade 降级(排在当前结束后);[notes] 是后端写好的说明(如「该订单已开票，剩余天数不参与抵扣」)。
 */
data class MemberQuote(
    val tier: String, val tierName: String, val action: String,
    val priceYuan: Double, val creditYuan: Double, val payYuan: Double,
    val creditDays: Int, val capped: Boolean,
    val lines: List<Line>, val startsAt: Long, val endsAt: Long, val notes: List<String>,
) {
    /** 抵扣明细的一行(原套餐的一期)。 */
    data class Line(val tierName: String, val remainingDays: Int, val creditYuan: Double, val invoiced: Boolean)

    val upgrade: Boolean get() = action == "upgrade"

    companion object {
        fun parse(o: JsonObject): MemberQuote {
            fun s(x: JsonObject, k: String) = (x[k] as? JsonPrimitive)?.contentOrNull
            fun d(x: JsonObject, k: String) = s(x, k)?.toDoubleOrNull() ?: 0.0
            val lines = (o["lines"] as? JsonArray).orEmpty().mapNotNull { e ->
                val x = e as? JsonObject ?: return@mapNotNull null
                Line(s(x, "tierName").orEmpty(), s(x, "remainingDays")?.toIntOrNull() ?: 0, d(x, "creditYuan"), s(x, "invoiced") == "true")
            }
            return MemberQuote(
                tier = s(o, "tier").orEmpty(), tierName = s(o, "tierName").orEmpty(), action = s(o, "action") ?: "open",
                priceYuan = d(o, "priceYuan"), creditYuan = d(o, "creditYuan"), payYuan = d(o, "payYuan"),
                creditDays = s(o, "creditDays")?.toIntOrNull() ?: 0, capped = s(o, "capped") == "true",
                lines = lines,
                startsAt = s(o, "startsAt")?.toLongOrNull() ?: 0L, endsAt = s(o, "endsAt")?.toLongOrNull() ?: 0L,
                notes = (o["notes"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            )
        }
    }
}
