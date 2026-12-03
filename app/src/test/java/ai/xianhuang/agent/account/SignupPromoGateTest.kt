package ai.xianhuang.agent.account

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 点数用完判定、金额格式与注册送会员接口解析(后端 ADR 0029;0.6.16 起弹窗判定见 SignupWelcomeGateTest)。 */
class SignupPromoGateTest {
    private fun pts(today: Double?, used: Double, remaining: Double) =
        HuangerPoints(daily = 500.0, usedToday = used, remaining = remaining, today = today, signup = 20000.0)

    @Test
    fun dailyUsedUpLooksAtTheDailyBucket() {
        // 每日桶用完了,注册点数还剩很多:也算用完
        assertTrue(SignupPromoGate.dailyUsedUp(pts(today = 0.0, used = 500.0, remaining = 20000.0)))
        assertFalse(SignupPromoGate.dailyUsedUp(pts(today = 12.0, used = 488.0, remaining = 20012.0)))
        // 每日额度是 0 / 没开扣点:今天没用过点数不算用完
        assertFalse(SignupPromoGate.dailyUsedUp(pts(today = 0.0, used = 0.0, remaining = 20000.0)))
        // 老后端没给分桶:看总余额
        assertTrue(SignupPromoGate.dailyUsedUp(pts(today = null, used = 1000.0, remaining = 0.0)))
        assertFalse(SignupPromoGate.dailyUsedUp(pts(today = null, used = 10.0, remaining = 990.0)))
        assertFalse(SignupPromoGate.dailyUsedUp(null))
    }

    @Test
    fun yuanFormatting() {
        assertEquals("99.9", SignupPromoGate.yuan(99.9))
        assertEquals("99", SignupPromoGate.yuan(99.0))
        assertEquals("0.5", SignupPromoGate.yuan(0.50))
    }

    @Test
    fun parsesServerShapes() {
        val o = parseSignupOffer(Json.parseToJsonElement("""
            {"active":true,"eligible":true,"claimed":false,"canClaim":true,"mode":"claim","months":1,"days":30,
             "valueYuan":99.9,"title":"送你 30 天高级会员","body":"正文","endDay":null,"claimedAt":null}
        """).jsonObject)
        assertEquals(SignupOffer(true, false, 1, 30, 99.9, "送你 30 天高级会员", "正文", mode = "claim"), o)
        // 0.6.16 自动发放:开户即 claimed,带发放时刻与结束日
        val auto = parseSignupOffer(Json.parseToJsonElement("""
            {"claimed":true,"canClaim":false,"mode":"auto","days":30,"months":1,"valueYuan":9.9,"title":"t","body":"b",
             "endDay":"2026-11-30","claimedAt":1794571200000}
        """).jsonObject)
        assertEquals("auto", auto.mode); assertEquals(1794571200000L, auto.claimedAt); assertEquals("2026-11-30", auto.endDay)
        val c = parseSignupClaim(Json.parseToJsonElement(
            """{"ok":true,"claimed":true,"already":true,"months":1,"membership":{"tier":"premium","endsAt":1767225600000}}""",
        ).jsonObject)
        assertEquals(SignupClaim(already = true, months = 1, memberUntil = 1767225600000), c)
        assertNull(parseSignupClaim(Json.parseToJsonElement("""{"already":false,"months":1,"membership":null}""").jsonObject).memberUntil)
    }
}
