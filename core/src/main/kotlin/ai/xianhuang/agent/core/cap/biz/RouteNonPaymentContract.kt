package ai.xianhuang.agent.core.cap.biz

import kotlinx.serialization.json.*

/** 修改类工具的付款判定:放行 / 可能付款(按付款处理) / 未知工具或参数不合(按参数错误返回)。 */
enum class PaymentVerdict { ALLOW, PAYMENT, INVALID }

/**
 * Host-owned non-payment contract for remote business mutations.
 *
 * 清单 v19 起后端给每个修改类工具带 `payment:"none"`(明确声明不会引起付款),这里直接放行、不比对参数结构;
 * 后端没写 `payment`(旧清单)时回退到本地契约:只认名字、group、risk、confirm 都对得上的几个免费路线/回流操作,
 * 且实际传入的键都在允许集合内(不再要求参数结构与本地文件逐字相等,后端加可选字段不会让旧 App 整体拒绝)。
 *
 * 判定分三档,见 [PaymentVerdict]。
 */

internal object RouteNonPaymentContract {

    /** 认得住的后端根地址:只有这些后端声明的「不涉及付款」才算数。自建后端把自己的根地址加在这里。 */
    private val roots = setOf("https://api.example.com")

    private data class Local(val group: String, val risk: String, val confirm: Boolean)

    /**
     * 旧清单回退时认得住的非付款修改类工具。没写 payment 的只会是 v18 及更早的旧后端,confirm 照旧后端声明的值;
     * v20 起后端改为用户表达意图后不再二次确认(confirm=false),但新清单都带 payment=none,不走这里。
     */
    private val localTools = mapOf(
        "biz_route_save" to Local("biz_route", "self_change", false),
        "biz_route_publish" to Local("biz_route", "outward", true),
        "biz_route_decide" to Local("biz_route", "outward", true),
        "biz_route_apply" to Local("biz_route", "outward", false),
        "biz_research_submit" to Local("biz_place", "self_change", false),
        "biz_route_order_record" to Local("biz_route", "self_change", true),
        "biz_route_refund_record" to Local("biz_route", "self_change", true),
    )

    private val fields = mapOf(
        "biz_route_save" to setOf("routeId", "revision", "title", "city", "date", "description", "nodes", "planningContext"),
        "biz_route_publish" to setOf("routeId", "maxParticipants", "perPersonPriceCents", "meetingPlace", "meetingAt", "applyDeadlineAt",
            "requirements", "requiresApproval", "meetingNote", "costMode", "prepaidStops", "pricePerPersonCents"),
        "biz_route_decide" to setOf("applicationId", "decision", "reason"),
        "biz_route_apply" to setOf("routeId", "message"),
        "biz_research_submit" to setOf("items"),
        "biz_route_order_record" to setOf("routeId", "nodeSortOrder", "orderNo", "dealName", "quantity", "paidCents"),
        "biz_route_refund_record" to setOf("routeId", "orderNo", "status", "refundedCents", "note"),
    )
    private val required = mapOf(
        "biz_route_save" to setOf("title", "city", "date", "nodes"),
        "biz_route_publish" to setOf("routeId", "maxParticipants", "meetingPlace", "meetingAt", "applyDeadlineAt"),
        "biz_route_decide" to setOf("applicationId", "decision"),
        "biz_route_apply" to setOf("routeId"),
        "biz_research_submit" to setOf("items"),
        "biz_route_order_record" to setOf("routeId", "orderNo", "dealName", "quantity", "paidCents"),
        "biz_route_refund_record" to setOf("routeId", "orderNo", "status"),
    )

    /** 旧的布尔入口:放行与否(合同测试与端口沿用)。 */
    fun accepts(root: String, item: BizToolItem, args: JsonObject): Boolean = judge(root, item, args) == PaymentVerdict.ALLOW

    /** 这个工具名是否在本地契约里(旧清单回退用;合同测试据此断言 v19 清单里的修改类都能被旧 App 认识)。 */
    fun knownLocal(name: String): Boolean = name in localTools

    fun judge(root: String, item: BizToolItem, args: JsonObject): PaymentVerdict {
        if (root !in roots || item.kind != "mutation") return PaymentVerdict.PAYMENT
        // 后端明确声明不涉及付款,直接放行,不比参数结构。
        if (item.payment == "none") return PaymentVerdict.ALLOW
        // 后端写了 payment 但不是 none:它可能涉及付款。
        if (item.payment != null) return PaymentVerdict.PAYMENT
        // 旧清单:回退本地契约。
        val local = localTools[item.name] ?: return PaymentVerdict.INVALID
        if (item.version != 1 || item.group != local.group || item.risk != local.risk ||
            !item.needLogin || item.confirm != local.confirm) return PaymentVerdict.INVALID
        val allowed = fields[item.name] ?: return PaymentVerdict.INVALID
        val must = required.getValue(item.name)
        if (!allowed.containsAll(args.keys) || !args.keys.containsAll(must)) return PaymentVerdict.INVALID
        return if (valid(item.name, args)) PaymentVerdict.ALLOW else PaymentVerdict.INVALID
    }

    private fun valid(name: String, args: JsonObject): Boolean {
        fun primitive(v: JsonElement?) = v as? JsonPrimitive
        fun text(key: String, max: Int, needed: Boolean = true): Boolean {
            val v = args[key] ?: return !needed
            return v is JsonPrimitive && v.isString && v.content.trim().let { it.length <= max && (!needed || it.isNotEmpty()) }
        }
        fun integer(key: String, min: Int, max: Int, needed: Boolean = true): Boolean {
            val v = args[key] ?: return !needed
            val n = (v as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return false
            return n in min..max
        }
        fun string(v: JsonElement?, max: Int, min: Int = 1) =
            primitive(v)?.takeIf { it.isString }?.content?.trim()?.length?.let { it in min..max } == true
        fun number(v: JsonElement?, min: Int, max: Int) = primitive(v)?.takeUnless { it.isString }?.intOrNull?.let { it in min..max } == true
        fun optionalInt(key: String, min: Int, max: Int) = args[key] == null || integer(key, min, max, false)
        fun optionalString(key: String, max: Int, min: Int = 0) = args[key] == null || string(args[key], max, min)
        fun enumStr(key: String, values: Set<String>) =
            primitive(args[key])?.takeIf { it.isString }?.content?.let { it in values } == true
        fun intArrayOrNull(key: String, min: Int, max: Int, maxItems: Int): Boolean {
            val v = args[key] ?: return true
            val arr = v as? JsonArray ?: return false
            return arr.size <= maxItems && arr.all { e ->
                (e as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it in min..max } == true
            }
        }
        fun place(v: JsonElement?): Boolean {
            val p = v as? JsonObject ?: return false
            return p.keys == setOf("entityType", "entityId") &&
                primitive(p["entityType"])?.takeIf { it.isString }?.content in setOf("shop", "scenic", "hotel") && string(p["entityId"],64)
        }
        fun meeting(v: JsonElement?): Boolean {
            if (place(v)) return true
            val p = v as? JsonObject ?: return false
            val l = p["location"] as? JsonObject ?: return false
            fun coordinate(key: String, min: Double, max: Double) =
                primitive(l[key])?.takeUnless { it.isString }?.doubleOrNull?.let { it.isFinite() && it in min..max } == true
            return p.keys == setOf("name", "location") && string(p["name"],120) &&
                l.keys == setOf("lat","lng") && coordinate("lat",-90.0,90.0) && coordinate("lng",-180.0,180.0)
        }
        fun customPlace(v: JsonElement?): Boolean {
            val p = v as? JsonObject ?: return false
            if (!p.keys.all { it in setOf("name","address","location","amapPoiId","openingHours","hoursSource","sourceUrl") } ||
                !p.keys.containsAll(setOf("name","location")) || !string(p["name"],80)) return false
            val asMeeting = JsonObject(mapOf("name" to p.getValue("name"), "location" to p.getValue("location")))
            if (!meeting(asMeeting)) return false
            for ((key,max) in mapOf("address" to 200,"amapPoiId" to 32,"openingHours" to 200,"sourceUrl" to 1000)) {
                if (p[key] != null && !string(p[key],max,0)) return false
            }
            return p["hoursSource"] == null || primitive(p["hoursSource"])?.takeIf { it.isString }?.content in setOf("amap","meituan","xhs","dianping","other")
        }
        return when (name) {
            "biz_route_save" -> optionalString("routeId",64,1) && integer("revision",0,Int.MAX_VALUE,false) &&
                text("title",60) && text("city",32) && text("date",10) &&
                runCatching { java.time.LocalDate.parse(args.getValue("date").jsonPrimitive.content) }.isSuccess &&
                optionalString("description",1000) && (args["nodes"] as? JsonArray)?.let { nodes ->
                    nodes.size in 1..12 && nodes.all { node ->
                        val n = node as? JsonObject ?: return@all false
                        n.keys.all { it in setOf("place","customPlace","startTime","durationMin","transportMode","transportMin","note") } &&
                            n.keys.containsAll(setOf("startTime","durationMin")) &&
                            (("place" in n) xor ("customPlace" in n)) &&
                            (if ("place" in n) place(n["place"]) else customPlace(n["customPlace"])) &&
                            string(n["startTime"],5) && Regex("([01]\\d|2[0-3]):[0-5]\\d").matches(n["startTime"]!!.jsonPrimitive.content) &&
                            number(n["durationMin"],5,720) && (n["transportMin"] == null || number(n["transportMin"],0,600)) &&
                            (n["transportMode"] == null || primitive(n["transportMode"])?.takeIf { it.isString }?.content in setOf("walk","transit","drive","ride")) &&
                            (n["note"] == null || string(n["note"],300,0))
                    }
                } == true && (args["planningContext"] == null || args["planningContext"] is JsonObject)
            "biz_route_publish" -> text("routeId",64) && integer("maxParticipants",2,6) && meeting(args["meetingPlace"]) &&
                text("meetingAt",64) && text("applyDeadlineAt",64) &&
                listOf("meetingAt","applyDeadlineAt").all { runCatching { java.time.OffsetDateTime.parse(args[it]!!.jsonPrimitive.content) }.isSuccess } &&
                optionalString("requirements",200) && (args["requiresApproval"] == null || primitive(args["requiresApproval"])?.takeUnless { it.isString }?.booleanOrNull != null) &&
                optionalInt("perPersonPriceCents",0,10_000_000) && optionalString("meetingNote",500) &&
                (args["costMode"] == null || enumStr("costMode", setOf("SELF_PAY","ORGANIZER_PAYS"))) && intArrayOrNull("prepaidStops",0,11,12) &&
                optionalInt("pricePerPersonCents",0,10_000_000)
            "biz_route_decide" -> text("applicationId",64) && text("decision",7) &&
                args["decision"]?.jsonPrimitive?.content in setOf("approve","reject") && optionalString("reason",200,1)
            "biz_route_apply" -> text("routeId",64) && optionalString("message",200,1)
            "biz_research_submit" -> (args["items"] as? JsonArray)?.let { items ->
                items.size in 1..20 && items.all { el ->
                    val o = el as? JsonObject ?: return@all false
                    o.keys.all { it in setOf("kind","target","payload","source") } &&
                        o.keys.containsAll(setOf("kind","target","payload","source")) &&
                        primitive(o["kind"])?.takeIf { it.isString }?.content in setOf("signature_dish","new_place","opening_hours","closed","review_quote") &&
                        o["target"] is JsonObject && o["payload"] is JsonObject && o["source"] is JsonObject
                }
            } == true
            "biz_route_order_record" -> text("routeId",64) && optionalInt("nodeSortOrder",0,11) &&
                text("orderNo",64) && text("dealName",120) && integer("quantity",1,99) && integer("paidCents",0,10_000_000)
            "biz_route_refund_record" -> text("routeId",64) && text("orderNo",64) &&
                enumStr("status", setOf("REFUNDING","REFUNDED","REFUND_FAILED")) &&
                optionalInt("refundedCents",0,10_000_000) && optionalString("note",200)
            else -> false
        }
    }
}
