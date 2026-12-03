package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.agent.LimitWording.Kind
import ai.xianhuang.agent.core.prompt.Feedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LimitWordingTest {
    private val stepsReached = "这次任务用的步数已经到计划的上限了"
    private val stepsNear = "这次任务用的步数快到计划的上限了"
    private val pointsReached = "这次任务用的点数已经到计划的上限了"
    private val pointsNear = "这次任务用的点数快到计划的上限了"

    @Test fun taskLimitBudgetBecomesSteps() {
        // 截图里的原话
        assertEquals("我这边继续自动挑的话,得一个型号一个型号去搜,${stepsReached}。麻烦你在现在这个页面",
            LimitWording.fix("我这边继续自动挑的话,得一个型号一个型号去搜,本轮预算已经用完。麻烦你在现在这个页面"))
        assertEquals("${stepsReached},要继续吗?", LimitWording.fix("本轮预算用完了,要继续吗?"))
        assertEquals("${stepsNear},先汇报一下", LimitWording.fix("本轮预算快用完了,先汇报一下"))
        assertEquals("${stepsNear}。", LimitWording.fix("这次任务的预算快用完。"))
        assertEquals("${stepsReached}。", LimitWording.fix("本任务预算已用尽。"))
        assertEquals("还剩${"这次任务计划的步数"}的一半", LimitWording.fix("还剩本轮预算的一半"))
        assertEquals("${stepsReached}。", LimitWording.fix("步数预算用完了。", Kind.Points))
    }

    @Test fun pointsLimitUsesPointsWording() {
        assertEquals("${pointsReached}。", LimitWording.fix("本轮预算已经用完。", Kind.Points, limitHit = true))
        assertEquals("${pointsNear},先停在这里", LimitWording.fix("本任务预算快用完了,先停在这里", Kind.Points, limitHit = true))
        assertEquals("${pointsReached}。", LimitWording.fix("Token 预算用完了。"))
        assertEquals("${pointsReached}。", LimitWording.fix("点数预算已经用完。"))
    }

    @Test fun bareBudgetOnlyWhenLimitWasHit() {
        assertEquals("预算已经用完,要继续吗", LimitWording.fix("预算已经用完,要继续吗"))
        assertEquals("${stepsReached},要继续吗", LimitWording.fix("预算已经用完,要继续吗", limitHit = true))
        assertEquals("${pointsNear}", LimitWording.fix("预算快用完了", Kind.Points, limitHit = true))
        assertEquals("看了 12 款,${stepsReached}。", LimitWording.fix("看了 12 款,预算已经用完。", limitHit = true))
    }

    @Test fun usersOwnBudgetIsLeftAlone() {
        val own = listOf(
            "预算 500 元以内的手机有这几款",
            "人均预算 100 元,推荐这三家",
            "你的预算是 2000 元",
            "预算上限 300,按价格排好了",
            "按预算参数口碑推荐 2–3 款",
            "你的预算已经用完了,这单超了 50 元",
            "人均预算快用完了",
            "这个月的预算已经用完了",
            "预算 500 用完了还差多少",
            "装修预算不够了",
            "任务预算 500 元以内",
            "旅行预算快不够了",
            "手机预算不够了,要不要看便宜一点的",
            "这次任务预算有限,先看 2000 元以内的",
        )
        for (s in own) {
            assertEquals(s, s, LimitWording.fix(s))
            assertEquals(s, s, LimitWording.fix(s, Kind.Points, limitHit = true))
        }
    }

    @Test fun noBudgetNoChange() {
        val s = "这次任务用的步数快到计划的上限了,我先把表单存好。"
        assertEquals(s, LimitWording.fix(s, limitHit = true))
    }

    @Test fun limitNoticesNeverSayBudget() {
        val keys = listOf("budget_warn", "budget_extended_write", "budget_extended", "budget_exceeded", "budget_wrap_up", "budget_closeout", "token_limit_closeout")
        for (k in keys) {
            val text = Feedback.format(k, "tier" to "mid", "used" to TierBudget(Tier.Mid, 0).line(3, 1_000), "progress" to "")
            assertFalse("$k: $text", "budget" in text.lowercase())
            assertFalse("$k: $text", "预算" in text.replace("never 预算", "").replace("never call it 预算", ""))
        }
        assertTrue("step limit" in Feedback.format("budget_exceeded", "tier" to "mid", "used" to "x"))
        assertTrue(stepsReached in Feedback.format("budget_exceeded", "tier" to "mid", "used" to "x"))
        assertTrue(stepsNear in Feedback.format("budget_warn", "tier" to "mid", "used" to "x"))
        assertTrue("points limit" in Feedback.format("token_limit_closeout", "progress" to ""))
        assertTrue(pointsReached in Feedback.format("token_limit_closeout", "progress" to ""))
        assertFalse("budget" in TierBudget(Tier.Mid, 0).line(3, 1_000).lowercase())
        assertFalse("budget" in TaskSpec(IntentGate.Intent.Act, "goal").render().lowercase())
    }
}
