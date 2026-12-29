package ai.xianhuang.agent.core.cap.biz

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class RouteNonPaymentContractTest {
    private val root = "https://api.example.com"
    private fun schema(name: String) = Json.parseToJsonElement(checkNotNull(javaClass.getResourceAsStream("/contracts/$name-v1.json"))
        .bufferedReader().use { it.readText() }).jsonObject
    private fun decide() = BizToolItem("biz_route_decide", group = "biz_route", kind = "mutation", risk = "outward", needLogin = true, confirm = true,
        parameters = schema("biz_route_decide"))
    private fun args(s: String) = Json.parseToJsonElement(s).jsonObject
    @Test fun approvedContractKeepsBusinessReasonAndRejectsScalarCoercion() {
        val good = args("""{"applicationId":"a1","decision":"reject","reason":"行程不合适"}""")
        assertTrue(RouteNonPaymentContract.accepts(root, decide(), good))
        assertFalse(RouteNonPaymentContract.accepts(root, decide(), JsonObject(good + ("reason" to JsonPrimitive("")))))
        assertFalse(RouteNonPaymentContract.accepts(root, decide(), JsonObject(good + ("decision" to JsonPrimitive(true)))))
        assertFalse(RouteNonPaymentContract.accepts(root, decide(), JsonObject(good + ("payment" to JsonPrimitive(1)))))
    }
    @Test fun realV1PreservesBothPlaceKindsButEnforcesXorAndNestedTypes() {
        val item = BizToolItem("biz_route_save",group="biz_route",kind="mutation",risk="self_change",needLogin=true,confirm=false,parameters=schema("biz_route_save"))
        fun request(node: String) = args("""{"title":"周末","city":"wuhan","date":"2026-12-01","nodes":[$node],"planningContext":{"text":"payment is only a planning word"}}""")
        val place = """{"entityType":"shop","entityId":"p1"}"""
        val custom = """{"name":"库外地点","location":{"lat":30.5,"lng":114.3},"hoursSource":"other"}"""
        for (node in listOf("""{"place":$place,"startTime":"09:00","durationMin":30}""", """{"customPlace":$custom,"startTime":"09:00","durationMin":30}""")) {
            assertTrue(node, RouteNonPaymentContract.accepts(root,item,request(node)))
        }
        for (node in listOf(
            """{"startTime":"09:00","durationMin":30}""",
            """{"place":$place,"customPlace":$custom,"startTime":"09:00","durationMin":30}""",
            """{"place":{},"startTime":"09:00","durationMin":30}""",
            """{"place":$place,"startTime":"09:00","durationMin":"30"}""",
            """{"customPlace":{"name":"x","location":{"lat":91,"lng":0}},"startTime":"09:00","durationMin":30}""",
            """{"place":$place,"startTime":"09:00","durationMin":30,"payment":true}""")) {
            assertFalse(node, RouteNonPaymentContract.accepts(root,item,request(node)))
        }
        // 参数结构不再逐字比对:清单里参数怎么改,只要实际传入的键合法就放行(后端加可选字段不再整体拒绝)。
        val props = item.parameters["properties"]!!.jsonObject
        val altered = JsonObject(item.parameters + ("properties" to JsonObject(props + ("nodes" to buildJsonObject { put("type","string") }))))
        assertTrue(RouteNonPaymentContract.accepts(root,item.copy(parameters=altered),request("""{"place":$place,"startTime":"09:00","durationMin":30}""")))
    }

    @Test fun identityVersionRiskLoginAndMalformedSchemaFailClosed() {
        val good = args("""{"applicationId":"a1","decision":"approve"}""")
        val item = decide()
        assertFalse(RouteNonPaymentContract.accepts("https://api.example.com.attacker.invalid",item,good))
        for (bad in listOf(item.copy(version=2), item.copy(risk="read"),item.copy(needLogin=false),item.copy(confirm=false))) {
            assertFalse(RouteNonPaymentContract.accepts(root,bad,good))
        }
    }

    @Test fun paymentNoneShortCircuitsArgumentComparison() {
        val publish = BizToolItem("biz_route_publish", group = "biz_route", kind = "mutation", risk = "outward", needLogin = true, confirm = true,
            parameters = schema("biz_route_publish"), payment = "none")
        // 后端声明不会引起付款:不比对参数结构,空参数也放行。
        assertTrue(RouteNonPaymentContract.accepts(root, publish, JsonObject(emptyMap())))
        // 后端声明可能涉及付款(不是 none):拒,按付款处理。
        assertFalse(RouteNonPaymentContract.accepts(root, publish.copy(payment = "required"), JsonObject(emptyMap())))
    }

    @Test fun oldManifestRecognizesTheThreeNewTools() {
        fun submit() = BizToolItem("biz_research_submit", group = "biz_place", kind = "mutation", risk = "self_change", needLogin = true, confirm = false,
            parameters = JsonObject(emptyMap()))
        fun order() = BizToolItem("biz_route_order_record", group = "biz_route", kind = "mutation", risk = "self_change", needLogin = true, confirm = true,
            parameters = JsonObject(emptyMap()))
        fun refund() = BizToolItem("biz_route_refund_record", group = "biz_route", kind = "mutation", risk = "self_change", needLogin = true, confirm = true,
            parameters = JsonObject(emptyMap()))
        assertTrue(RouteNonPaymentContract.accepts(root, submit(), args("""{"items":[{"kind":"new_place","target":{"entityType":"shop","entityId":"p1"},"payload":{"name":"x"},"source":{"platform":"meituan","seenAt":"2026-11-08T09:00:00+08:00"}}]}""")))
        assertTrue(RouteNonPaymentContract.accepts(root, order(), args("""{"routeId":"R9","orderNo":"M123","dealName":"双人餐","quantity":2,"paidCents":19800}""")))
        assertTrue(RouteNonPaymentContract.accepts(root, refund(), args("""{"routeId":"R9","orderNo":"M123","status":"REFUNDED","refundedCents":19800}""")))
        // 三个新工具都被本地契约认识(合同测试也据此断言)。
        assertTrue(RouteNonPaymentContract.knownLocal("biz_research_submit"))
        assertTrue(RouteNonPaymentContract.knownLocal("biz_route_order_record"))
        assertTrue(RouteNonPaymentContract.knownLocal("biz_route_refund_record"))
    }

    @Test fun publishAcceptsV18NewFieldsAndRejectsUnknownOnes() {
        val publish = BizToolItem("biz_route_publish", group = "biz_route", kind = "mutation", risk = "outward", needLogin = true, confirm = true,
            parameters = schema("biz_route_publish"))
        val good = Json.parseToJsonElement("""{"routeId":"R9","maxParticipants":6,"meetingPlace":{"name":"集合点","location":{"lat":30.5,"lng":114.3}},"meetingAt":"2026-12-01T09:00:00+08:00","applyDeadlineAt":"2026-11-30T09:00:00+08:00","costMode":"ORGANIZER_PAYS","prepaidStops":[0,1],"pricePerPersonCents":9900,"perPersonPriceCents":9900,"meetingNote":"自带水"}""").jsonObject
        assertTrue(RouteNonPaymentContract.accepts(root, publish, good))
        val unknown = JsonObject(good + ("coupon" to JsonPrimitive("FREE")))
        assertFalse(RouteNonPaymentContract.accepts(root, publish, unknown))
        assertEquals(PaymentVerdict.INVALID, RouteNonPaymentContract.judge(root, publish, unknown))
    }

    @Test fun unknownOldManifestMutationIsInvalidNotPayment() {
        val item = BizToolItem("biz_route_future", group = "biz_route", kind = "mutation", risk = "self_change", needLogin = true, confirm = true)
        assertEquals(PaymentVerdict.INVALID, RouteNonPaymentContract.judge(root, item, JsonObject(emptyMap())))
        // 同一个工具,后端声明不付款就放行;不认识的主机一律按付款处理。
        assertEquals(PaymentVerdict.ALLOW, RouteNonPaymentContract.judge(root, item.copy(payment = "none"), JsonObject(emptyMap())))
        assertEquals(PaymentVerdict.PAYMENT, RouteNonPaymentContract.judge("https://evil.invalid", item.copy(payment = "none"), JsonObject(emptyMap())))
    }
}
