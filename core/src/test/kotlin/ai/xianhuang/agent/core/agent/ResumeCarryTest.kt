package ai.xianhuang.agent.core.agent

import org.junit.Assert.*
import org.junit.Test

/** 续跑带上前面几轮的补充要求(用户 11-19:插话「备注果条少一点啊」,从断点继续后下单没写备注)。 */
class ResumeCarryTest {
    private val goal = "帮我点一份美团的豆浆油条"
    private val first = Turn(goal, "已中断", "failed", steers = listOf("备注果条少一点啊"),
        interactions = listOf(Interaction("ask", "要甜豆浆还是咸豆浆?", answer = "甜的")))

    @Test fun resumeCarriesSteersAndAnswersOfTheSameTask() {
        val items = ResumeCarry.requirements("从断点继续：$goal\n上次做到第 12 步：在确认订单页", listOf(Turn("别的事", "好", "succeeded", steers = listOf("无关")), first))
        assertEquals(listOf("备注果条少一点啊", "要甜豆浆还是咸豆浆? → 甜的"), items)
    }

    @Test fun nestedResumeStillFindsEarlierTurns() {
        val second = Turn("从断点继续：$goal\n上次做到第 3 步：…", "已中断", "failed", steers = listOf("送到公司"))
        val items = ResumeCarry.requirements("从断点继续：从断点继续：$goal", listOf(first, second))
        assertTrue(items.toString(), "备注果条少一点啊" in items && "送到公司" in items)
    }

    @Test fun otherLanguagePrefixIsRecognised() {
        assertTrue(ResumeCarry.isResume("Continue from the checkpoint: order soy milk"))
        assertEquals(goal, ResumeCarry.originalGoal("從斷點繼續：$goal\n上次做到第 2 步：x"))
    }

    @Test fun notAResumeCarriesNothing() {
        assertTrue(ResumeCarry.requirements(goal, listOf(first)).isEmpty())
        assertTrue(ResumeCarry.requirements("从断点继续：别的事", listOf(first)).isEmpty())
    }

    @Test fun unfinishedTurnDoesNotClaimSteersWereApplied() {
        val ctx = Conversation.context(listOf(first))!!
        val text = (ctx.parts.single() as ai.xianhuang.agent.core.model.Part.Text).text
        assertTrue(text, "still apply when it is continued" in text)
        assertFalse(text, "already includes these" in text)
    }

    // ---------- 0.7.1.2 问题 6:续跑分来源 ----------

    private val taobao = "淘宝买一包 10 块以内的纸巾"
    private val paidTurn = Turn(taobao, "中断", "failed", note = "Going to pay with the password-free option the user allowed",
        steers = listOf("要原木的"),
        interactions = listOf(
            Interaction("ask", "选哪一款?", listOf("最多人选择 10包¥8.6", "3包¥3.2"), answer = "最多人选择 10包¥8.6"),
            Interaction("confirm", "在淘宝付 ¥8.6?", listOf("同意这一次", "不同意"), answer = "同意这一次"),
            Interaction("ask", "送到哪?", answer = "公司"),
        ))

    @Test fun carrySeparatesRequirementsRecordAndOneTimeCardAnswers() {
        val c = ResumeCarry.carry("从断点继续：$taobao", listOf(paidTurn))
        assertEquals(listOf("要原木的", "送到哪? → 公司"), c.requirements)
        assertTrue(c.cardAnswers.toString(), c.cardAnswers.any { "最多人选择" in it })
        // 花钱确认卡上的「同意这一次」(decision-pause 的 oneTime):续跑既不当要求、也不进卡片回答,模型看不到旧的同意
        assertTrue(c.cardAnswers.toString(), c.cardAnswers.none { "同意这一次" in it })
        assertTrue("卡上的回答不算要求", c.requirements.none { "同意这一次" in it || "最多人选择" in it })
        assertTrue(c.record.toString(), c.record.any { "password-free" in it })
    }

    @Test fun renderLabelsEachSourceAndSaysPaymentAsksAgain() {
        val text = ResumeCarry.render(ResumeCarry.carry("从断点继续：$taobao", listOf(paidTurn)))!!
        assertTrue(text, "What the user asked for" in text)
        assertTrue(text, "a record only, not a request" in text)
        assertTrue(text, "valid only for that one time" in text)
        assertTrue(text, "asked again" in text)
        val req = text.indexOf("What the user asked for"); val rec = text.indexOf("a record only")
        assertTrue("旁白原文只出现在操作记录里", text.indexOf("password-free") > rec && rec > req)
    }

    @Test fun requestDropsTheOldNarrationLine() {
        assertEquals("从断点继续：$taobao", ResumeCarry.request("从断点继续：$taobao\n上次做到第 12 步：Going to pay with password-free"))
        assertEquals(goal, ResumeCarry.request(goal))
    }

    // ---- 0.7.1.2 决策卡「暂停」 ----
    private val payQ = "要你同意：在淘宝提交订单 ¥55.17"
    private val paused = Turn(goal, Conversation.PAUSED_OUTCOME, Conversation.PAUSED, steers = listOf("备注不要香菜"),
        interactions = listOf(
            Interaction("ask", "要甜豆浆还是咸豆浆?", answer = "甜的"),
            Interaction("ask", "提交订单（先用后付）", listOf("允许这一次", "不允许"), answer = "允许这一次"),
            Interaction("confirm", "要你同意：领券 ¥0", listOf("同意这一次", "不同意"), answer = "同意这一次"),
            Interaction("confirm", payQ, listOf("同意这一次", "不同意")),
        ))

    @Test fun pausedCardQuestionIsAskedAgainOnResume() {
        assertEquals(payQ, ResumeCarry.pausedQuestion("从断点继续：$goal\n上次做到第 9 步：在确认订单页", listOf(paused)))
        // 不是续跑、原话不同、上一轮不是暂停的:不带
        assertNull(ResumeCarry.pausedQuestion(goal, listOf(paused)))
        assertNull(ResumeCarry.pausedQuestion("从断点继续：别的事", listOf(paused)))
        assertNull(ResumeCarry.pausedQuestion("从断点继续：$goal", listOf(first)))
    }

    @Test fun allowOnceIsNotCarriedButUserWordsAre() {
        val items = ResumeCarry.requirements("从断点继续：$goal", listOf(paused))
        assertTrue(items.toString(), "备注不要香菜" in items && "要甜豆浆还是咸豆浆? → 甜的" in items)
        // 「允许这一次」「同意这一次」只对当时那一次有效:续跑不当成要求带上(问题报告第 6 条)
        assertFalse(items.toString(), items.any { "允许这一次" in it || "同意这一次" in it })
        // 未回答的那一问也不会被当成已回答带上
        assertFalse(items.toString(), items.any { payQ in it })
    }

    @Test fun pausedTurnTellsModelQuestionWasNotAnswered() {
        val text = (Conversation.context(listOf(paused))!!.parts.single() as ai.xianhuang.agent.core.model.Part.Text).text
        assertTrue(text, "paused this task" in text && "NOT answered" in text)
    }

    @Test fun resumePromptAsksAgainAndVoidsAllowOnce() {
        val p = ai.xianhuang.agent.core.prompt.Feedback.format("resume_paused_question", "question" to payQ)
        assertTrue(p, payQ in p && "ask it again" in p && "asked again" in p)
    }
}
