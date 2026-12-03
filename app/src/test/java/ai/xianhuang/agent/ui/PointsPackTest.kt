package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.MemberOrder
import ai.xianhuang.agent.account.MemberPlan
import ai.xianhuang.agent.account.PayChannel
import ai.xianhuang.agent.account.PointsPack
import ai.xianhuang.agent.account.PurchaseResult
import ai.xianhuang.agent.account.TierBenefits
import ai.xianhuang.agent.account.parseBenefits
import ai.xianhuang.agent.account.pointsOrderBody
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 收银台支付通道置灰(全没通 / 通一个 / 都通 / 老后端)与点数包(解析、下单参数、文案)。 */
class PointsPackTest {
    private val tier = """"parallelTasks":1,"cloudBackup":false,"conversationSync":false,"earlyAccess":false,"memberGroup":false,
        "monthlyPoints":0,"dailyPoints":0,"weeklyPoints":500,"onlineDevices":1,"routebookCapTimes":1"""

    private fun benefits(extra: String) = parseBenefits(Json.parseToJsonElement(
        """{"member":{$tier},"free":{$tier},"purchasable":true$extra}""") as JsonObject)!!

    private val pack = PointsPack("standard", "20,000 点", 99.9, 20000, null)
    private val plan = MemberPlan("lite", "轻享会员", 9.9, 0, TierBenefits(2, true, true, false, false, 2000, 0, 1, 1.0))

    // 0.6.16.1 B3:都能选,选了才说接入中
    @Test fun `通道全没通：两个都能选，默认不选，选了按钮显示支付通道接入中`() {
        val ch = benefits(""","payChannels":[]""").payChannels
        val rows = PaySheetCopy.channelRows(ch, wechatInstalled = true)
        assertEquals(listOf(PayChannel.Wechat, PayChannel.Alipay), rows.map { it.channel })
        assertTrue(rows.all { it.usable && it.note == null })
        assertNull(MemberCopy.defaultChannel(ch, wechatInstalled = true))
        assertEquals("支付通道接入中", PaySheetCopy.payButton(PayChannel.Wechat, 99.9, paying = false, available = ch))
    }

    @Test fun `老后端没有 payChannels：同样按都没通（不假定微信可用）`() {
        val b = benefits("")
        assertTrue(b.payChannels.isEmpty())
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(PayChannel.Wechat, b.payChannels))
        assertNull(MemberCopy.defaultChannel(b.payChannels, wechatInstalled = true))
        assertTrue(b.pointsPacks.isEmpty())
        assertFalse(b.pointsPurchasable)
    }

    @Test fun `只通一个：通的排前面可选，另一个置灰标接入中`() {
        val ali = benefits(""","payChannels":["alipay"]""").payChannels
        val rows = PaySheetCopy.channelRows(ali, wechatInstalled = true)
        assertEquals(listOf(PayChannel.Alipay, PayChannel.Wechat), rows.map { it.channel })
        assertTrue(rows[0].usable)
        assertTrue(rows[1].usable)
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(rows[1].channel, ali))
        assertEquals(PayChannel.Alipay, MemberCopy.defaultChannel(ali, wechatInstalled = true))
        assertEquals("支付宝 99.9 元", PaySheetCopy.payButton(PayChannel.Alipay, 99.9, false, ali))

        val wx = listOf(PayChannel.Wechat)
        val wxRows = PaySheetCopy.channelRows(wx, wechatInstalled = false)
        // 微信通了但本机没装:也置灰,说明不同
        assertEquals("没有安装微信，装好后再选", wxRows[0].note)
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(wxRows[1].channel, wx))
        assertNull(MemberCopy.defaultChannel(wx, wechatInstalled = false))
    }

    @Test fun `都通：两个都能选，默认第一个`() {
        val both = benefits(""","payChannels":["wechat","alipay"]""").payChannels
        val rows = PaySheetCopy.channelRows(both, wechatInstalled = true)
        assertTrue(rows.all { it.usable && it.note == null })
        assertEquals(PayChannel.Wechat, MemberCopy.defaultChannel(both, wechatInstalled = true))
        assertEquals("微信支付 9.9 元", MemberCopy.payButton(PayChannel.Wechat, plan, false, both))
    }

    @Test fun `点数包解析：价格、点数、id、有效期；不卖的跳过`() {
        val b = benefits(""","payChannels":["wechat"],"pointsPurchasable":true,"pointsPacks":[
            {"id":"standard","name":"20,000 点","priceYuan":99.9,"points":20000,"validDays":null},
            {"id":"free","name":"x","priceYuan":0,"points":10},
            {"name":"缺 id","priceYuan":1,"points":10}]""")
        assertTrue(b.pointsPurchasable)
        assertEquals(listOf(pack), b.pointsPacks)
    }

    @Test fun `点数包下单参数：packId 与渠道的 orderChannel`() {
        val wx = pointsOrderBody("standard", PayChannel.Wechat)
        assertEquals("standard", wx["packId"]!!.jsonPrimitive.content)
        assertEquals("wechat_app", wx["channel"]!!.jsonPrimitive.content)
        assertEquals("alipay_app", pointsOrderBody("standard", PayChannel.Alipay)["channel"]!!.jsonPrimitive.content)
        assertEquals(setOf("packId", "channel"), wx.keys)
    }

    @Test fun `点数包文案：不过期以后端为准，有 validDays 时写天数`() {
        assertEquals("20,000 点", PointsPackCopy.points(pack))
        assertEquals("买的点数不过期。", PointsPackCopy.validity(pack))
        assertEquals("付款后 365 天内有效，到期未用完的作废。", PointsPackCopy.validity(pack.copy(validDays = 365)))
        val item = PaySheetCopy.points(pack)
        assertEquals("购买 20,000 点", item.title)
        assertEquals(99.9, item.priceYuan, 0.0)
        assertTrue(item.line.contains("到账 20,000 点"))
        assertTrue(item.line.contains("不过期"))
        assertEquals("App 内购买点数即将开放。", PointsPackCopy.footer(pack, purchasable = false))
    }

    @Test fun `点数包结果：到账以服务端查单为准`() {
        val item = PaySheetCopy.points(pack)
        val order = MemberOrder("o", "", "", 99.9, "paid", true, points = 20000, balance = 20500.0)
        val done = PaySheetCopy.outcome(Result.success(PurchaseResult.Done(order)), item)
        assertTrue(done.ok)
        assertEquals("20,000 点已到账", done.title)
        assertEquals("支付成功，正在到账",
            PaySheetCopy.outcome(Result.success(PurchaseResult.Pending(order.copy(status = "pending", fulfilled = false))), item).title)
        assertFalse(PaySheetCopy.outcome(Result.success(PurchaseResult.NotPaid("已取消支付")), item).ok)
    }

    // 0.6.17:测试服 / 正式服只开支付宝(ALIPAY_PAY_PROVIDER=direct),点数包与会员一样按 payChannels 选支付宝
    @Test fun `0_6_17 点数包只通支付宝：默认选支付宝，按钮是支付宝 99_9 元；运营没开卖时按都没通`() {
        val b = benefits(""","payChannels":["alipay"],"pointsPurchasable":true,"pointsPacks":[
            {"id":"standard","name":"20,000 点","priceYuan":99.9,"points":20000,"validDays":null}]""")
        val ch = PaySheetCopy.usableChannels(b.pointsPurchasable, b.payChannels)
        assertEquals(listOf(PayChannel.Alipay), ch)
        val ch0 = MemberCopy.defaultChannel(ch, wechatInstalled = true)
        assertEquals(PayChannel.Alipay, ch0)
        assertEquals("支付宝 99.9 元", PaySheetCopy.payButton(ch0, pack.priceYuan, paying = false, available = ch))
        assertNull(PaySheetCopy.pickedNote(PayChannel.Alipay, ch))
        assertEquals("支付通道接入中", PaySheetCopy.pickedNote(PayChannel.Wechat, ch))
        assertEquals("alipay_app", pointsOrderBody(pack.id, ch0!!)["channel"]!!.jsonPrimitive.content)

        val off = benefits(""","payChannels":["alipay"],"pointsPurchasable":false""")
        assertTrue(PaySheetCopy.usableChannels(off.pointsPurchasable, off.payChannels).isEmpty())
    }

    @Test fun `点数包支付宝下单返回 orderStr：拉起支付宝用它`() {
        val o = MemberOrder.parse(Json.parseToJsonElement(
            """{"id":"p2","outTradeNo":"hgp2","packId":"standard","points":20000,"channel":"alipay_app","amountYuan":99.9,
               "status":"pending","fulfilled":false,"alipay":{"orderStr":"app_id=2021&method=alipay.trade.app.pay&sign=x"}}""") as JsonObject)
        assertFalse(o.paid)
        assertEquals("app_id=2021&method=alipay.trade.app.pay&sign=x", o.alipay?.orderStr)
    }

    @Test fun `点数包订单解析 points 与 balance`() {
        val o = MemberOrder.parse(Json.parseToJsonElement(
            """{"id":"p1","outTradeNo":"hgp1","packId":"standard","points":20000,"channel":"alipay_app","amountYuan":99.9,
               "status":"paid","fulfilled":true,"balance":20500}""") as JsonObject)
        assertTrue(o.paid)
        assertEquals(20000, o.points)
        assertEquals(20500.0, o.balance!!, 0.0)
    }
}
