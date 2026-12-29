package ai.xianhuang.agent.account

import ai.xianhuang.agent.core.action.QuotaState
import ai.xianhuang.agent.core.action.SocialKind
import org.junit.Assert.assertEquals
import org.junit.Test

class GuardLimitsTest {
    @Test fun limitsFallBackToDefaults() {
        assertEquals(GuardLimits(), GuardLimits.parse(null))
        assertEquals(GuardLimits(), GuardLimits.parse("not json"))
        val l = GuardLimits.parse("""{"maxSchedules":20,"minScheduleMinutes":30,"actionDaily":0}""")
        assertEquals(20, l.maxSchedules)
        assertEquals(30, l.schedules.minIntervalMinutes)
        assertEquals(30, l.actionDaily) // 0 不算,用默认
    }

    @Test fun webSearchOnlyWhenBackendSaysSo() {
        assertEquals(false, GuardLimits.parse(null).webSearch)
        assertEquals(false, GuardLimits.parse("""{"maxSchedules":20}""").webSearch)
        assertEquals(false, GuardLimits.parse("""{"webSearch":false}""").webSearch)
        assertEquals(true, GuardLimits.parse("""{"webSearch":true}""").webSearch)
    }

    // 本机先计数,网关回了结论就照网关的:超过上限要确认,超过 3 倍暂停
    @Test fun quotaFollowsLocalCountThenGatewayVerdict() {
        var reply: ActionVerdict? = null
        val q = GatewayActionQuota({ _, _ -> reply }, { 2 }, { it() }, { "2026-11-06" })
        assertEquals(QuotaState.Ok, q.state("com.feed", SocialKind.Like))
        q.done("com.feed", SocialKind.Like)
        q.done("com.feed", SocialKind.Like)
        assertEquals(QuotaState.Confirm, q.state("com.feed", SocialKind.Like))
        assertEquals(QuotaState.Ok, q.state("com.feed", SocialKind.Comment))
        assertEquals(QuotaState.Ok, q.state("com.other", SocialKind.Like))
        reply = ActionVerdict(count = 9, limit = 3, confirm = true, pause = false)
        q.done("com.feed", SocialKind.Like)
        assertEquals(QuotaState.Pause, q.state("com.feed", SocialKind.Like))
    }

    @Test fun countsResetOnANewDay() {
        var day = "2026-11-06"
        val q = GatewayActionQuota({ _, _ -> null }, { 1 }, { it() }, { day })
        q.done("com.feed", SocialKind.Like)
        assertEquals(QuotaState.Confirm, q.state("com.feed", SocialKind.Like))
        day = "2026-11-07"
        assertEquals(QuotaState.Ok, q.state("com.feed", SocialKind.Like))
    }
}
