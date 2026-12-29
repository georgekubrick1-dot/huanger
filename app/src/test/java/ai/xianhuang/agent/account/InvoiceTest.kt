package ai.xianhuang.agent.account

import ai.xianhuang.agent.ui.InvoiceCopy
import ai.xianhuang.agent.ui.components.ValueTone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 开发票:eligible 解析、表单校验与请求体、状态文案。 */
class InvoiceTest {
    private val now = 1_800_000_000_000L
    private val list = """[
      {"orderId":"o1","tier":"lite","tierName":"轻享会员","amountYuan":9.9,"paidAt":1790000000000,"serviceEndsAt":1792592000000,
       "canApply":true,"reason":null,"invoice":null},
      {"orderId":"o2","tier":"plus","tierName":"进阶会员","amountYuan":49.9,"paidAt":"2027-01-01T00:00:00Z","serviceEndsAt":1900000000000,
       "canApply":false,"reason":"in_service","reasonText":"服务期未结束","invoice":null},
      {"orderId":"o3","tier":"premium","tierName":"畅享会员","amountYuan":99.9,"paidAt":1,"serviceEndsAt":2,"canApply":false,
       "invoice":{"id":"i3","status":"pending","title":"张三","adminNote":null,"createdAt":3}},
      {"orderId":"o4","tier":"lite","tierName":"轻享会员","amountYuan":9.9,"paidAt":1,"serviceEndsAt":2,"canApply":false,
       "invoice":{"id":"i4","status":"issued","title":"某某科技有限公司","createdAt":3}},
      {"orderId":"o5","tier":"lite","tierName":"轻享会员","amountYuan":9.9,"paidAt":1,"serviceEndsAt":2,"canApply":true,
       "invoice":{"id":"i5","status":"rejected","title":"x","adminNote":"税号有误","createdAt":3}},
      {"orderId":"p1","kind":"points","tier":"points","tierName":"点数包 20,000 点","amountYuan":99.9,"paidAt":1790000000000,
       "serviceEndsAt":1790000000000,"canApply":true,"reason":null,"invoice":null},
      {"orderId":"p2","kind":"points","tier":"points","tierName":"点数包 20,000 点","amountYuan":99.9,"paidAt":1790000000000,
       "serviceEndsAt":1790000000000,"canApply":false,"canEarly":true,"reason":"points_left","reasonText":"这包点数还剩 5,000 点，用完后才能开发票","invoice":null},
      {"tier":"bad"}
    ]"""

    private fun orders() = InvoiceOrder.parseList(Json.parseToJsonElement(list) as JsonArray)

    @Test fun `解析 eligible：数组或 items 包一层，缺 orderId 的跳过`() {
        val o = orders()
        assertEquals(listOf("o1", "o2", "o3", "o4", "o5", "p1", "p2"), o.map { it.orderId })
        assertFalse(o[0].points)
        assertTrue(o[5].points)
        assertTrue(o[0].canApply)
        assertEquals(9.9, o[0].amountYuan, 0.0)
        assertNull(o[0].invoice)
        assertEquals(java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), o[1].paidAt)
        assertEquals("服务期未结束", o[1].reason)
        assertEquals("pending", o[2].invoice!!.status)
        assertEquals("税号有误", o[4].invoice!!.adminNote)
        val wrapped = InvoiceOrder.parseList(Json.parseToJsonElement("""{"items":$list}""") as JsonObject)
        assertEquals(7, wrapped.size)
    }

    @Test fun `状态文案`() {
        val o = orders()
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()).format(java.util.Date(1900000000000L))
        assertEquals(InvoiceCopy.State("申请开票", ValueTone.Link), InvoiceCopy.state(o[0], now))
        val notYet = InvoiceCopy.state(o[1], now)
        assertEquals(InvoiceCopy.State("提前开票", ValueTone.Link, "服务期结束（$day）后可开；现在开票后不能退款"), notYet)
        assertEquals("待开票", InvoiceCopy.state(o[2], now).label)
        assertEquals("已开票", InvoiceCopy.state(o[3], now).label)
        assertEquals("抬头：某某科技有限公司", InvoiceCopy.state(o[3], now).detail)
        val re = InvoiceCopy.state(o[4], now)
        assertEquals("重新申请", re.label)
        assertEquals("已驳回：税号有误", re.detail)
        assertTrue(InvoiceCopy.NOTE.startsWith("服务期结束或点数用完后可开票；提前开票后不能退款"))
        assertEquals("轻享会员 · 9.9 元", InvoiceCopy.orderTitle(o[0]))
    }

    @Test fun `点数包订单（0_6_17）：用完可直接开、没用完可提前开，不显示服务期`() {
        val p = orders()[5]
        assertEquals(InvoiceCopy.State("申请开票", ValueTone.Link), InvoiceCopy.state(p, now))
        val left = orders()[6]
        assertTrue(left.canEarly)
        assertEquals(InvoiceCopy.State("提前开票", ValueTone.Link, "点数用完后可开；现在开票后不能退款"), InvoiceCopy.state(left, now))
        assertEquals(InvoiceCopy.Tap.ConfirmEarly, InvoiceCopy.tap(left))
        // 既不能直接开也不能提前开
        assertEquals("不可申请", InvoiceCopy.state(p.copy(canApply = false, serviceEndsAt = now + 1), now).label)
        assertEquals("点数包 20,000 点 · 99.9 元", InvoiceCopy.orderTitle(p))
        assertTrue(InvoiceCopy.orderLine(p).endsWith("付款 · 点数包"))
        assertFalse(InvoiceCopy.orderLine(p).contains("服务期"))
    }

    @Test fun `税号与邮箱校验`() {
        assertTrue(InvoiceRules.validTaxNo("91110108MA01ABCD2X"))
        assertTrue(InvoiceRules.validTaxNo("9111 0108ma01abcd2x"))
        assertTrue(InvoiceRules.validTaxNo("110108123456789"))
        assertTrue(InvoiceRules.validTaxNo("11010812345678901234"))
        assertFalse(InvoiceRules.validTaxNo("1101081234567890"))
        assertFalse(InvoiceRules.validTaxNo("91110108MA01ABCD2-"))
        assertFalse(InvoiceRules.validTaxNo(""))
        assertTrue(InvoiceRules.validEmail(" a.b@example.com "))
        assertFalse(InvoiceRules.validEmail("a@b"))
        assertFalse(InvoiceRules.validEmail("a b@c.com"))
    }

    @Test fun `表单：必填项与请求体`() {
        val personal = InvoiceForm("o1", company = false, title = "张三", taxNo = "", email = "z@example.com")
        assertNull(personal.problem())
        val b = personal.body()
        assertEquals("personal", b["titleType"]!!.jsonPrimitive.content)
        assertFalse(b.containsKey("taxNo"))
        assertFalse(b.containsKey("address"))
        assertEquals("请填写发票抬头", personal.copy(title = " ").problem())
        assertEquals("请填写接收发票的邮箱", personal.copy(email = "").problem())
        assertEquals("邮箱格式不对", personal.copy(email = "zz").problem())

        val company = InvoiceForm("o1", company = true, title = "某某科技有限公司", taxNo = "91110108ma01abcd2x", email = "f@example.com",
            bankName = "招商银行", remark = " 请尽快 ")
        assertNull(company.problem())
        val cb = company.body()
        assertEquals("company", cb["titleType"]!!.jsonPrimitive.content)
        assertEquals("91110108MA01ABCD2X", cb["taxNo"]!!.jsonPrimitive.content)
        assertEquals("招商银行", cb["bankName"]!!.jsonPrimitive.content)
        assertEquals("请尽快", cb["remark"]!!.jsonPrimitive.content)
        assertFalse(cb.containsKey("phone"))
        assertEquals("企业抬头要填税号", company.copy(taxNo = "").problem())
        assertEquals("税号应为 15、18 或 20 位字母或数字", company.copy(taxNo = "123").problem())
        assertEquals("请填写公司名称", company.copy(title = "").problem())
    }

    @Test fun `发票对象解析：包一层也认`() {
        val i = Invoice.parse(Json.parseToJsonElement("""{"invoice":{"id":"i1","status":"rejected","title":"t","adminNote":"","createdAt":"5"}}""") as JsonObject)!!
        assertTrue(i.rejected)
        assertNull(i.adminNote)
        assertEquals(5L, i.createdAt)
    }

    @Test fun `提前开票（0_6_17）：没到的可以点，先确认不能退款；文案；请求体带 earlyConsent`() {
        val o = orders()
        // 老后端没有 canEarly：按 reason=in_service 推断
        assertTrue(o[1].canEarly)
        assertFalse(o[0].canEarly)
        assertFalse(o[2].canEarly)
        assertEquals(InvoiceCopy.Tap.Apply, InvoiceCopy.tap(o[0]))
        assertEquals(InvoiceCopy.Tap.ConfirmEarly, InvoiceCopy.tap(o[1]))
        assertEquals(InvoiceCopy.Tap.None, InvoiceCopy.tap(o[2]))
        assertEquals(InvoiceCopy.Tap.None, InvoiceCopy.tap(o[3]))
        // 在办的票不让再提前开(就算服务端给了 canEarly)
        assertEquals(InvoiceCopy.Tap.None, InvoiceCopy.tap(o[2].copy(canEarly = true)))
        assertEquals("现在开票后，这笔订单不能退款。确定现在开票吗？", InvoiceCopy.EARLY_BODY)
        assertEquals("服务期结束或点数用完后可开票；提前开票后不能退款", InvoiceCopy.ENTRY_SUB)
        assertTrue(InvoiceCopy.NOTE.startsWith(InvoiceCopy.ENTRY_SUB))
        // canEarly 显式 false 时不推断
        val noEarly = InvoiceOrder.parse(Json.parseToJsonElement(
            """{"orderId":"x","reason":"in_service","canApply":false,"canEarly":false}""") as JsonObject)!!
        assertFalse(noEarly.canEarly)

        val f = InvoiceForm("o2", company = false, title = "张三", taxNo = "", email = "z@example.com")
        assertFalse(f.body().containsKey("earlyConsent"))
        assertEquals("true", f.copy(earlyConsent = true).body()["earlyConsent"]!!.jsonPrimitive.content)
    }
}
