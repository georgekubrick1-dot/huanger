package ai.xianhuang.agent.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 「从断点继续」发出去的话只放原话(0.7.1.2 问题 6,安全项):不再拼「上次做到第 N 步：旁白」——旁白是晃儿写的,
 * 续跑后被当成了要求(0.7.1.1 淘宝:「必须用之前允许的免密支付直接扣款」),中文界面下还可能是英文旁白。
 * 上次的进展由 core ResumeCarry 分来源交给模型。
 */
class ResumeRequestTest {
    private val req = { g: String -> "从断点继续：$g" }
    private val goal = "去淘宝闪购点常点的牛肉粿条，加两份牛肉丸"

    private fun ex(status: ExchangeStatus = ExchangeStatus.Failed("网络断了"), narrations: List<String> = emptyList(), line: String = "", lastStep: Int = 0, g: String = goal) =
        Exchange(g, emptyList(), status, live = false, narrations = narrations, line = line, lastStep = lastStep)

    @Test fun onlyTheGoalIsSentNotTheLastNarration() {
        val e = ex(narrations = listOf("Going to pay with the password-free option the user allowed"), lastStep = 38)
        val text = ResumeRequest.text(e, req)
        assertEquals("从断点继续：$goal", text)
        assertFalse(text, "password-free" in text || "上次做到" in text)
    }

    @Test fun stopSummaryAndLineAreNotSentEither() {
        assertEquals("从断点继续：$goal", ResumeRequest.text(ex(status = ExchangeStatus.Cancelled(summary = "已加进购物车"), line = "正在打开"), req))
    }

    @Test fun nestedResumeAndOldProgressLineKeepInnermostGoalOnly() {
        val e = ex(g = "从断点继续：从断点继续：$goal\n上次做到第 5 步：旧进展", narrations = listOf("新进展"), lastStep = 9)
        assertEquals("从断点继续：$goal", ResumeRequest.text(e, req))
        assertEquals(goal, ResumeRequest.originalGoal("$goal\n上次做到第 5 步：旧进展", "从断点继续："))
    }
}
