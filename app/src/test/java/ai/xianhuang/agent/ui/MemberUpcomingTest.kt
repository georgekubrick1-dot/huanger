package ai.xianhuang.agent.ui

import ai.xianhuang.agent.account.MemberQuote
import ai.xianhuang.agent.account.PurchaseResult
import ai.xianhuang.agent.account.parsePoints
import ai.xianhuang.agent.i18n.ChineseTexts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/**
 * 畅享期内买轻享(降级排队,后端 /me 的 membership.upcoming):账号页写「之后：轻享会员 起止」,
 * 收银台写几号起生效,付完写「已预订」。按 12-04 第一笔真实付款的数:畅享到 2027-12-03 01:38(北京),轻享接 30 天。
 */
class MemberUpcomingTest {
    @get:Rule val texts = ChineseTexts()

    private val premiumEnd = Instant.parse("2027-12-02T17:38:00Z").toEpochMilli()
    private val liteEnd = Instant.parse("2028-01-01T17:38:00Z").toEpochMilli()

    private fun tier(parallel: Int, monthly: Int) =
        """"parallelTasks":$parallel,"cloudBackup":true,"conversationSync":true,"earlyAccess":false,"memberGroup":false,
           "monthlyPoints":$monthly,"dailyPoints":0,"weeklyPoints":500,"onlineDevices":3,"lushuCapTimes":2"""

    private val benefits = """{
        "member":{${tier(3, 20000)}},"free":{${tier(1, 0)}},
        "plans":[
          {"tier":"lite","name":"轻享会员","priceYuan":9.9,"rank":0,${tier(2, 2000)}},
          {"tier":"plus","name":"进阶会员","priceYuan":49.9,"rank":1,${tier(3, 10000)}},
          {"tier":"premium","name":"畅享会员","priceYuan":99.9,"rank":2,${tier(3, 20000)}}],
        "purchasable":true}"""

    private fun me(membership: String) = parsePoints(Json.parseToJsonElement(
        """{"points":{"daily":0,"usedToday":0,"remaining":20000},"membership":$membership,"benefits":$benefits}""",
    ) as JsonObject)!!

    private val george = me("""{"tier":"premium","endsAt":$premiumEnd,
        "upcoming":[{"tier":"lite","startsAt":$premiumEnd,"endsAt":$liteEnd}]}""")
    private val lite get() = george.benefits!!.plan("lite")!!

    private fun quote(action: String) = MemberQuote(
        tier = "lite", tierName = "轻享会员", action = action, priceYuan = 9.9, creditYuan = 0.0, payYuan = 9.9,
        creditDays = 0, capped = false, lines = emptyList(), startsAt = premiumEnd, endsAt = liteEnd, notes = emptyList(),
    )

    @Test fun `解析 upcoming，账号页在到期日下面写排队的轻享`() {
        assertEquals(listOf("lite"), george.memberUpcoming.map { it.tier })
        assertEquals(listOf("之后：轻享会员 2027-12-03 至 2028-01-02"), SubscribeCopy.upcoming(george))
    }

    @Test fun `老后端没有 upcoming、不是会员、坏数据都不写`() {
        assertTrue(SubscribeCopy.upcoming(me("""{"tier":"premium","endsAt":$premiumEnd}""")).isEmpty())
        assertTrue(SubscribeCopy.upcoming(me("null")).isEmpty())
        val bad = me("""{"tier":"premium","endsAt":$premiumEnd,"upcoming":[{"tier":"lite","startsAt":5,"endsAt":5},{"startsAt":1,"endsAt":2}]}""")
        assertTrue(bad.memberUpcoming.isEmpty())
    }

    @Test fun `收银台：预订写几号起生效，续费写续费后到期日；没取到预览照旧`() {
        val line = PaySheetCopy.member(george, lite, quote("downgrade")).line
        assertTrue(line, line.contains("比当前档位低，2027-12-03 起生效，至 2028-01-02"))
        assertTrue(PaySheetCopy.member(george, lite).line.contains("会在当前会员结束后生效"))
        // 后端判的操作对不上(App 档位还没刷新)不写日期
        assertFalse(PaySheetCopy.member(george, lite, quote("open")).line.contains("2027-12-03"))
        val premium = george.benefits!!.plan("premium")!!
        val renew = quote("renew").copy(tier = "premium", tierName = "畅享会员")
        assertTrue(PaySheetCopy.member(george, premium, renew).line.contains("续费后有效期至 2028-01-02"))
    }

    @Test fun `预订付完写已预订和生效日，开通照旧已开通`() {
        val order = ai.xianhuang.agent.account.MemberOrder("o1", "lite", "轻享会员", 9.9, "paid", true)
        val o = PaySheetCopy.outcome(Result.success(PurchaseResult.Done(order)), lite, george, quote("downgrade"))
        assertEquals("轻享会员已预订", o.title)
        assertTrue(o.line, o.line.startsWith("2027-12-03 起生效，至 2028-01-02"))
        val open = PaySheetCopy.outcome(Result.success(PurchaseResult.Done(order)), lite)
        assertEquals("轻享会员已开通", open.title)
    }
}
