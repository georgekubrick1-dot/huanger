package ai.xianhuang.agent.settings

import ai.xianhuang.agent.core.action.RoutineOrder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

/**
 * 常规外卖判定的宿主一侧(见 [RoutineOrder]):本机记下的已完成外卖单
 * (订单结果卡出过的 food 单:App、店、菜、地址、实付)。只存在本机设置里,最多 [MAX] 条,不上传、不进云备份。
 */
class FoodOrderBook(private val flags: FeatureFlags) : RoutineOrder.Book {
    @Synchronized override fun past(): List<RoutineOrder.PastOrder> = decode(flags.foodOrders())

    @Synchronized override fun record(order: RoutineOrder.PastOrder) {
        if (order.merchant == null && order.items == null) return
        flags.setFoodOrders(encode((past() + order).takeLast(MAX)))
    }

    companion object {
        const val MAX = 30

        fun encode(orders: List<RoutineOrder.PastOrder>): String = JsonArray(orders.map { o ->
            JsonObject(listOf("app" to o.app, "merchant" to o.merchant, "items" to o.items, "address" to o.address, "amount" to o.amount)
                .mapNotNull { (k, v) -> v?.let { k to JsonPrimitive(it) } }.toMap())
        }).toString()

        fun decode(json: String?): List<RoutineOrder.PastOrder> = runCatching {
            Json.parseToJsonElement(json ?: return emptyList()).jsonArray.map { e ->
                val o = e.jsonObject
                fun f(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                RoutineOrder.PastOrder(f("app"), f("merchant"), f("items"), f("address"), f("amount"))
            }
        }.getOrDefault(emptyList())
    }
}
