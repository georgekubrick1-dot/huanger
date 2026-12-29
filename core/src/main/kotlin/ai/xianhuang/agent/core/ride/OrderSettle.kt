package ai.xianhuang.agent.core.ride

import ai.xianhuang.agent.core.rules.Rules
import ai.xianhuang.agent.core.tool.StatusRead

import ai.xianhuang.agent.core.observation.Untrusted
import ai.xianhuang.agent.core.tool.ToolInfo
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * 0.7.1(待修清单第 9 节):MCP 叫车挂单后,晃儿反复「调用接口 → 等待 10 秒 → 继续等待司机接单」,一次跑了 63 步也没出结果。
 *
 * 两条收尾规则(纯函数 + 一个小状态,循环每做完一个工具调用问一次 [after]):
 * 1. 下单类连接工具(外部连接的工具、没声明只读)返回「已挂单 / 等待接单 / 已提交」这类状态:这一轮已达成(单子已经挂出去,
 *    等司机接单不是晃儿能加速的事),立刻出订单结果卡、收尾。
 * 2. 通用兜底:同一个查询类连接工具(同名、同参数)连续 [UNCHANGED_LIMIT] 次返回一样的结果(中间穿插的「等待」不算打断):
 *    不再轮询,用当前状态出卡、收尾。
 * 只认不碰屏幕的连接工具(MCP 一类);手机屏幕上的读屏、点按另有卡住检测,不归这里管。
 */
class OrderSettle {
    /**
     * [Unconfirmed](0732 M2-23):返回里只有「已提交 / 下单成功」这类说法,没有挂单、等接单、呼叫中这类看得出单子真挂出去的状态
     * (「预估价已提交」也会命中):只出一张标明待确认的卡,不收尾,模型照常往下核对。
     */
    enum class Why { OrderPlaced, Unconfirmed, Unchanged }

    /** 该收尾了:[card] 有就出这张打车/订单结果卡(认不出是打车时为 null,只收尾不出卡);[state] 是当前状态的一句原文。 */
    data class Settled(val why: Why, val card: RideResult?, val state: String, val tool: String)

    private val seen = HashMap<String, Pair<String, Int>>()

    /**
     * 一个工具调用做完之后。[info] 为 null(不认识的工具)、不是不碰屏的连接工具、调用失败的都不管。
     * 等待([Verb.Wait])和别的工具不清计数:轮询之间夹着等待是常态。
     */
    fun after(name: String, info: ToolInfo?, offScreen: Boolean, args: JsonObject, content: JsonObject): Settled? {
        if (info == null || info.capability == null || !offScreen || info.verb != Verb.Interact) return null
        if (StatusRead.isError(content)) return null
        val text = resultText(content) ?: return null
        val rideLike = rideLike(name, args, text)
        // 试用规则(TM-5,降档时不生效、只计数):M2-23 按返回文字认「已下单」;M8-04 看得出真挂单才收尾,否则按待确认出卡;
        // M7-04 从返回 JSON 按键名深找字段拼卡
        if (!info.readsOnly && Rules.fires("ride.order_settle", placed(text) && (rideLike || ORDERISH.containsMatchIn(name + " " + text)))) {
            val sure = Rules.fires("ride.settle_words", confirmedPlaced(text))
            return Settled(if (sure) Why.OrderPlaced else Why.Unconfirmed,
                if (Rules.fires("ride.card_deep_find", rideLike)) card(args, text, pending = true, unconfirmed = !sure) else null, stateLine(text), name)
        }
        if (!query(name, info)) return null
        val key = name + " " + canonical(args)
        val digest = text.trim()
        val (last, n) = seen[key] ?: ("" to 0)
        val count = if (last == digest) n + 1 else 1
        seen[key] = digest to count
        if (count < UNCHANGED_LIMIT) return null
        seen.remove(key)
        return Settled(Why.Unchanged, if (Rules.fires("ride.card_deep_find", rideLike)) card(args, text, pending = waiting(text)) else null, stateLine(text), name)
    }

    companion object {
        const val UNCHANGED_LIMIT = 3
        /** [Why.Unconfirmed] 的卡上写的状态。 */
        const val UNCONFIRMED_STATUS = "已提交，是否叫到车待确认"

        /** 挂单、等接单、已提交一类说法(中英)。已取消、失败的不算。 */
        private val PLACED = Regex(
            "已挂单|挂单成功|等待(司机)?接单|等待(司机)?应答|正在(为您)?呼叫|呼叫中|派单中|正在派单|订单已(提交|创建|生成)|已提交|提交成功|下单成功|叫车成功|" +
                "司机已接单|waiting for (a )?driver|awaiting (a )?driver|order (placed|created|submitted)|\\bdispatching\\b",
            RegexOption.IGNORE_CASE,
        )
        private val WAITING = Regex("已挂单|挂单成功|等待(司机)?接单|等待(司机)?应答|正在(为您)?呼叫|呼叫中|派单中|正在派单|waiting for|awaiting|dispatching", RegexOption.IGNORE_CASE)
        /** 看得出单子真挂出去了:挂单、等接单、呼叫、派单、司机已接单。只有「已提交 / 下单成功」不算(见 [Why.Unconfirmed])。 */
        private val CONFIRMED = Regex("已挂单|挂单成功|等待(司机)?接单|等待(司机)?应答|正在(为您)?呼叫|呼叫中|派单中|正在派单|司机已接单|waiting for (a )?driver|awaiting (a )?driver|\\bdispatching\\b", RegexOption.IGNORE_CASE)
        /** 还要用户确认才下单(「预估价已提交,请确认后下单」):不算挂单。 */
        private val NOT_YET = Regex("请确认|确认后(下单|叫车|提交)|待确认|please confirm", RegexOption.IGNORE_CASE)
        /** 「errorCode」「error_code」这类字段名不算失败(M2-23 反例 {"order":"下单成功","errorCode":0})。 */
        private val FAILED = Regex("失败|已取消|取消成功|无法|错误|\\berror\\b|failed|cancell?ed", RegexOption.IGNORE_CASE)
        private val RIDE = Regex("叫车|打车|网约车|出租|专车|快车|司机|滴滴|高德|曹操|T3|首汽|花小猪|\\bride\\b|taxi|driver|\\bcar\\b|trip", RegexOption.IGNORE_CASE)
        private val ORDERISH = Regex("订单|下单|叫车|预订|预约|\\border\\b|book|reserv", RegexOption.IGNORE_CASE)
        private val QUERY_NAME = Regex("query|status|state|get|detail|check|poll|fetch|info|查询|状态|详情", RegexOption.IGNORE_CASE)

        internal fun placed(text: String) = PLACED.containsMatchIn(text) && !FAILED.containsMatchIn(text) && !NOT_YET.containsMatchIn(text)
        internal fun confirmedPlaced(text: String) = CONFIRMED.containsMatchIn(text)
        internal fun waiting(text: String) = WAITING.containsMatchIn(text)
        internal fun query(name: String, info: ToolInfo) = info.readsOnly || QUERY_NAME.containsMatchIn(name)
        internal fun rideLike(name: String, args: JsonObject, text: String) =
            RIDE.containsMatchIn(name) || RIDE.containsMatchIn(args.toString()) || RIDE.containsMatchIn(text)

        /** 连接工具结果正文(去掉不可信包裹);没有正文为 null。 */
        internal fun resultText(content: JsonObject): String? {
            val raw = (content["text"] as? JsonPrimitive)?.contentOrNull ?: return null
            return raw.removePrefix(Untrusted.OPEN).removeSuffix(Untrusted.CLOSE).trim().takeIf { it.isNotEmpty() }
        }

        private fun canonical(args: JsonObject): String = args.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }

        private fun parse(text: String): JsonElement? =
            runCatching { Json.parseToJsonElement(text) }.getOrNull()?.takeIf { it is JsonObject || it is JsonArray }

        private val PICKUP = listOf("pickup", "pickup_name", "pickupName", "from", "from_name", "start", "start_name", "startName", "origin", "origin_name", "上车点", "起点")
        private val DROPOFF = listOf("dropoff", "dropoff_name", "dropoffName", "to", "to_name", "end", "end_name", "endName", "destination", "dest", "dest_name", "终点", "下车点")
        private val CAR = listOf("car_type", "carType", "car_level", "ride_type", "rideType", "product_name", "productName", "product", "service_type", "vehicle_type", "车型")
        private val PRICE = listOf("estimated_price", "estimatedPrice", "estimate_price", "estimatePrice", "price_text", "price", "fare", "estimate", "amount", "预估价", "价格")
        private val ORDER = listOf("order_id", "orderId", "order_no", "orderNo", "order_sn", "orderSn", "trip_id", "tripId", "订单号")
        private val STATUS = listOf("status_text", "statusText", "status_desc", "statusDesc", "status_name", "message", "status", "state", "状态")
        private val PLATFORM = listOf("platform", "provider", "app", "平台")

        /** 按键名(不分大小写)在 JSON 里深找第一个能读成短文字的值;值是对象时取它的 name / title / address。 */
        internal fun find(e: JsonElement?, keys: List<String>): String? {
            if (e == null) return null
            val lower = keys.map { it.lowercase() }
            fun text(v: JsonElement): String? = when (v) {
                is JsonPrimitive -> v.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
                is JsonObject -> listOf("name", "title", "address", "display_name", "text").firstNotNullOfOrNull { k -> v[k]?.let(::text) }
                else -> null
            }
            fun walk(v: JsonElement, depth: Int): String? {
                if (depth > 5) return null
                return when (v) {
                    is JsonObject -> {
                        for (k in lower) v.entries.firstOrNull { it.key.lowercase() == k }?.value?.let(::text)?.let { return it }
                        v.values.firstNotNullOfOrNull { walk(it, depth + 1) }
                    }
                    is JsonArray -> v.firstNotNullOfOrNull { walk(it, depth + 1) }
                    else -> null
                }
            }
            return walk(e, 0)
        }

        private val ORDER_IN_TEXT = Regex("(?:订单号|订单编号|order\\s*(?:id|no\\.?|number))\\s*[:：#]?\\s*([A-Za-z0-9_-]{4,40})", RegexOption.IGNORE_CASE)
        private val PRICE_IN_TEXT = Regex("(?:预估|预计|约|一口价)\\s*[¥￥]?\\s*\\d+(?:\\.\\d+)?\\s*元?|[¥￥]\\s*\\d+(?:\\.\\d+)?")

        /** 当前状态那一句:优先结构化的状态字段(读得懂的中文),否则命中的那几个字;都没有取正文开头。 */
        internal fun stateLine(text: String): String {
            val j = parse(text)
            val s = find(j, STATUS)?.takeIf { CJK.containsMatchIn(it) }
            return (s ?: PLACED.find(text)?.value ?: text.lineSequence().first()).take(40)
        }
        private val CJK = Regex("[\\u4e00-\\u9fff]")

        /** 结果正文(优先 JSON)和调用参数拼出的卡片;字段缺的不显示。 */
        internal fun card(args: JsonObject, text: String, pending: Boolean, unconfirmed: Boolean = false): RideResult {
            val j = parse(text)
            fun pick(keys: List<String>) = find(j, keys) ?: find(args, keys)
            val status = if (unconfirmed) UNCONFIRMED_STATUS
                else stateLine(text).takeIf { CJK.containsMatchIn(it) } ?: if (pending) RideResult.PENDING_STATUS else null
            return RideResult.parse { k ->
                when (k) {
                    "status" -> status
                    "platform" -> find(j, PLATFORM)
                    "pickup" -> pick(PICKUP)
                    "dropoff" -> pick(DROPOFF)
                    "price" -> find(j, PRICE)?.let { p -> if (p.toDoubleOrNull() != null) "约${p}元" else p } ?: PRICE_IN_TEXT.find(text)?.value
                    "carType" -> pick(CAR)
                    "orderId" -> find(j, ORDER) ?: ORDER_IN_TEXT.find(text)?.groupValues?.get(1)
                    "pending" -> if (pending) "1" else null
                    else -> null
                }
            }
        }
    }
}
