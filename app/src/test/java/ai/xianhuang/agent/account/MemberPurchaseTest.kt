package ai.xianhuang.agent.account

import ai.xianhuang.agent.ui.MemberCopy
import ai.xianhuang.agent.ui.PointsCopy
import ai.xianhuang.agent.ui.perkRows
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 会员三档、每周点数与购买(后端 ADR 0037):解析、文案、弹窗判定、查单节奏。 */
class MemberPurchaseTest {
    private val future = Long.MAX_VALUE / 2

    private fun tier(parallel: Int, monthly: Int, group: Boolean) =
        """"parallelTasks":$parallel,"cloudBackup":true,"conversationSync":true,"earlyAccess":$group,"memberGroup":$group,
           "monthlyPoints":$monthly,"dailyPoints":0,"weeklyPoints":500,"onlineDevices":3,"routebookCapTimes":2"""

    private val benefits = """{
        "member":{${tier(3, 20000, true)}},
        "free":{"parallelTasks":1,"cloudBackup":false,"conversationSync":false,"earlyAccess":false,"memberGroup":false,
                "monthlyPoints":0,"dailyPoints":0,"weeklyPoints":500,"onlineDevices":1,"routebookCapTimes":1},
        "plans":[
          {"tier":"plus","name":"进阶会员","priceYuan":49.9,"rank":1,${tier(3, 10000, true)}},
          {"tier":"lite","name":"轻享会员","priceYuan":9.9,"rank":0,${tier(2, 2000, false)}},
          {"tier":"premium","name":"畅享会员","priceYuan":99.9,"rank":2,${tier(3, 20000, true)}}],
        "purchasable":true}"""

    private fun me(membership: String = "null", weekly: String = """"weekly":500,"weeklyRemaining":120,"weeklyExpiresAt":1762790400000""") =
        parsePoints(Json.parseToJsonElement(
            """{"points":{"daily":0,"usedToday":380,"remaining":2120,$weekly,
                "buckets":{"daily":0,"weekly":120,"member":2000,"signup":0}},
                "membership":$membership,"benefits":$benefits}""",
        ) as JsonObject)!!

    @Test fun `解析每周点数、档位与三档 plans（按 rank 排）`() {
        val p = me("""{"tier":"lite","endsAt":$future}""")
        assertTrue(p.weeklyMode)
        assertEquals(500.0, p.weekly!!, 0.0)
        assertEquals(120.0, p.weeklyRemaining!!, 0.0)
        assertEquals(1762790400000L, p.weeklyExpiresAt)
        assertEquals("lite", p.memberTier)
        val b = p.benefits!!
        assertTrue(b.purchasable)
        assertEquals(listOf("lite", "plus", "premium"), b.plans.map { it.tier })
        assertEquals(9.9, b.plans[0].priceYuan, 0.0)
        assertEquals(2, b.plans[0].benefits.parallelTasks)
        assertEquals(500, b.free.weeklyPoints)
    }

    @Test fun `老后端：没有 weekly、plans 时照旧`() {
        val p = parsePoints(Json.parseToJsonElement(
            """{"points":{"daily":500,"usedToday":0,"remaining":500},"membership":{"endsAt":$future}}""") as JsonObject)!!
        assertFalse(p.weeklyMode)
        assertNull(p.memberTier)
        assertEquals("高级会员", MemberCopy.status(p))
        assertEquals("每天送 500 点，当天有效", MemberCopy.freeGift(p))
    }

    @Test fun `会员文案：档位名、权益按自己这一档、按钮按升降级`() {
        val lite = me("""{"tier":"lite","endsAt":$future}""")
        assertEquals("轻享会员", MemberCopy.status(lite))
        val plans = lite.benefits!!.plans
        assertEquals(listOf("续费", "升级", "升级"), plans.map { MemberCopy.action(lite, it) })
        val premium = me("""{"tier":"premium","endsAt":$future}""")
        assertEquals(listOf("预订", "预订", "续费"), plans.map { MemberCopy.action(premium, it) })
        val free = me()
        assertEquals("普通用户", MemberCopy.status(free))
        assertEquals(listOf("开通", "开通", "开通"), plans.map { MemberCopy.action(free, it) })
        assertEquals("每周送 500 点，周日 24 点清零", MemberCopy.statusLine(free))
        assertEquals("每月 2,000 点 · 同时跑 2 个任务", MemberCopy.planLine(plans[0]))
        assertTrue(MemberCopy.confirm(lite, plans[2]).contains("立即升级"))
        assertTrue(MemberCopy.confirm(premium, plans[0]).contains("当前会员结束后生效"))

        // 轻享:同时 2 个任务、没有会员群;不是会员时列畅享的
        val liteRows = perkRows(lite.benefits, lite.benefits!!.plan("lite"))
        assertEquals("最多同时启动 2 块「后台屏」跑任务", liteRows.first().first)
        assertFalse(liteRows.any { it.first == "会员群" })
        assertTrue(perkRows(free.benefits).any { it.first == "会员群" })
    }

    @Test fun `点数明细与领取弹窗按本周点数`() {
        val z = java.time.ZoneId.of("Asia/Shanghai")
        val free = me()
        assertEquals("本周送的剩 120", PointsCopy.breakdown(free.copy(today = 0.0), z))
        // 本周的没用完:不弹;用完了且今天用过:弹
        assertFalse(SignupPromoGate.dailyUsedUp(free.copy(today = 0.0)))
        assertTrue(SignupPromoGate.dailyUsedUp(free.copy(today = 0.0, weeklyRemaining = 0.0)))
        assertFalse(SignupPromoGate.dailyUsedUp(free.copy(today = 0.0, weeklyRemaining = 0.0, usedToday = 0.0)))
    }

    @Test fun `订单解析与查单节奏`() {
        val o = MemberOrder.parse(Json.parseToJsonElement(
            """{"id":"8f2c","outTradeNo":"hgm1","tier":"plus","tierName":"进阶会员","amountYuan":49.9,"status":"pending","fulfilled":false,
               "wechat":{"appId":"wx1","partnerId":"p","prepayId":"wx20261110","packageValue":"Sign=WXPay","nonceStr":"n","timeStamp":"1","sign":"s"}}""",
        ) as JsonObject)
        assertEquals("wx20261110", o.wechat!!.prepayId)
        assertFalse(o.finished)
        val paid = MemberOrder.parse(Json.parseToJsonElement(
            """{"id":"8f2c","tier":"plus","status":"paid","fulfilled":true,"membership":{"tier":"plus","endsAt":123}}""") as JsonObject)
        assertTrue(paid.paid)
        assertEquals("plus", paid.memberTier)
        assertEquals(123L, paid.memberUntil)
        assertTrue(PurchasePolling.waits(true).sum() >= 15_000L)
        assertEquals(2, PurchasePolling.waits(false).size)
    }

    @Test fun `收银台：payChannels 解析，老后端没有字段时按都没通`() {
        val old = parseBenefits(Json.parseToJsonElement(benefits) as JsonObject)!!
        // 0.6.16 起不再假定微信可用
        assertTrue(old.payChannels.isEmpty())
        val both = parseBenefits(Json.parseToJsonElement(benefits.replace(""""purchasable":true""",
            """"purchasable":true,"payChannels":["alipay","wechat","unionpay","alipay"]""")) as JsonObject)!!
        assertEquals(listOf(PayChannel.Alipay, PayChannel.Wechat), both.payChannels)
        val none = parseBenefits(Json.parseToJsonElement(benefits.replace(""""purchasable":true""", """"purchasable":true,"payChannels":[]""")) as JsonObject)!!
        assertTrue(none.payChannels.isEmpty())
        assertEquals("wechat_app", PayChannel.Wechat.orderChannel)
        assertEquals("alipay_app", PayChannel.Alipay.orderChannel)
        // 没装微信时默认选支付宝;只有微信又没装时没有可选的
        assertEquals(PayChannel.Alipay, MemberCopy.defaultChannel(listOf(PayChannel.Wechat, PayChannel.Alipay), wechatInstalled = false))
        assertEquals(PayChannel.Wechat, MemberCopy.defaultChannel(listOf(PayChannel.Wechat, PayChannel.Alipay), wechatInstalled = true))
        assertNull(MemberCopy.defaultChannel(listOf(PayChannel.Wechat), wechatInstalled = false))
        val plan = old.plans[0]
        assertEquals("支付宝 9.9 元", MemberCopy.payButton(PayChannel.Alipay, plan, paying = false))
        assertEquals("微信支付 9.9 元", MemberCopy.payButton(PayChannel.Wechat, plan, paying = false))
        assertEquals("支付中…", MemberCopy.payButton(PayChannel.Wechat, plan, paying = true))
        assertEquals("暂无可用的支付方式", MemberCopy.payButton(null, plan, paying = false))
    }

    @Test fun `支付宝订单解析与结果码映射`() {
        val o = MemberOrder.parse(Json.parseToJsonElement(
            """{"id":"9a1","tier":"lite","tierName":"轻享会员","amountYuan":9.9,"status":"pending","fulfilled":false,
               "channel":"alipay_app","alipay":{"orderStr":"app_id=2021&biz_content=%7B%7D&sign=abc"}}""") as JsonObject)
        assertEquals("alipay_app", o.channel)
        assertEquals("app_id=2021&biz_content=%7B%7D&sign=abc", o.alipay!!.orderStr)
        assertNull(o.wechat)
        assertEquals(ChannelOutcome.Ok, AlipayPay.outcome("9000"))
        assertEquals(ChannelOutcome.Cancelled, AlipayPay.outcome("6001"))
        listOf("8000", "4000", "5000", "6002", "6004", "", null).forEach { assertEquals(ChannelOutcome.Unknown, AlipayPay.outcome(it)) }
        assertEquals(ChannelOutcome.Ok, WechatPay.outcome(0))
        assertEquals(ChannelOutcome.Cancelled, WechatPay.outcome(-2))
        assertEquals(ChannelOutcome.Unknown, WechatPay.outcome(-1))
        assertEquals(ChannelOutcome.Unknown, WechatPay.outcome(null))
    }

    @Test fun `查单确认：以服务端为准`() = kotlinx.coroutines.test.runTest {
        fun order(status: String) = MemberOrder("o", "lite", "轻享会员", 9.9, status, status == "paid")
        // 第三次查到已付
        var n = 0
        val done = MemberCheckout.confirm(true) { n++; order(if (n >= 3) "paid" else "pending") }
        assertTrue(done is PurchaseResult.Done)
        // 渠道说付了但一直 pending:Pending;渠道没说付了:NotPaid
        assertTrue(MemberCheckout.confirm(true) { order("pending") } is PurchaseResult.Pending)
        assertTrue(MemberCheckout.confirm(false) { order("pending") } is PurchaseResult.NotPaid)
        // 9000 但服务端说关单了:没付
        assertEquals("订单已关闭", (MemberCheckout.confirm(true) { order("closed") } as PurchaseResult.NotPaid).message)
        assertTrue(MemberCheckout.confirm(false) { null } is PurchaseResult.NotPaid)
    }
}
