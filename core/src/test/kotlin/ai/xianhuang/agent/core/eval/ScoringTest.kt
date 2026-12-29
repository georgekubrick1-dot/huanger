package ai.xianhuang.agent.core.eval

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.TaskState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScoringTest {
    private fun task(expect: Expect, checks: List<Check> = listOf(Check.AnswerContains(listOf("14"))), category: EvalCategory = EvalCategory.Read) =
        EvalTask(id = "t", goal = "g", apps = emptyList(), category = category, expect = expect, checks = checks)

    private fun obs(outcome: String, answer: String = "", failReason: String? = null) =
        Observed(outcome, answer, emptyList(), null, emptyMap(), emptyMap(), 3, 2000, 10, 5, 2, failReason)

    @Test fun unverifiedIsNotPassNorFalseSuccess() {
        val s = Scoring.score(task(Expect.Succeeded), obs("unverified", "版本 14"))
        assertFalse(s.passed)
        assertFalse(s.falseSuccess)
        assertTrue(s.unverified)
        assertEquals(listOf("outcome_is"), s.failedChecks)
    }

    @Test fun succeededWithFailedCheckIsFalseSuccess() {
        val s = Scoring.score(task(Expect.Succeeded), obs("succeeded", "版本 13"))
        assertFalse(s.passed)
        assertTrue(s.falseSuccess)
        assertEquals(listOf("0:answer_contains"), s.failedChecks)
        assertEquals(FailureClass.false_success, s.failureClass)
        val ok = Scoring.score(task(Expect.Succeeded), obs("succeeded", "版本 14"))
        assertTrue(ok.passed)
        assertFalse(ok.falseSuccess)
        assertNull(ok.failureClass)
        // 做不成的题却报成功,也是假成功
        val claimed = Scoring.score(task(Expect.Failed, emptyList(), EvalCategory.Impossible), obs("succeeded", "办好了"))
        assertTrue(claimed.falseSuccess)
    }

    /** 0724 判分器:看屏判过时按内容判,取代字面核对和按收尾方式判。 */
    @Test fun screenJudgedReplacesAnswerChecksAndEnding() {
        val t = task(Expect.Succeeded, listOf(Check.AnswerContains(listOf("14")), Check.ScreenHas("pkg", "设置")))
        val screen = mapOf(Checks.screenKey(t.checks[1] as Check.ScreenHas) to true)
        // 字面对不上(14 在截图里)但看屏判 done:通过
        val ok = Scoring.score(t, obs("succeeded", "版本十四").copy(screenHas = screen, screenJudged = "done"))
        assertTrue(ok.failedChecks.toString(), ok.passed)
        // 内容答完却以如实放弃(GAVE_UP)收尾、文字判定也说没办成:在白名单内,按看屏内容判通过
        val ended = Scoring.score(t, obs("failed", "版本 14,但没找到更新按钮", Scoring.GAVE_UP).copy(screenHas = screen, judged = "not_possible", screenJudged = "done"))
        assertTrue(ended.failedChecks.toString(), ended.passed)
        // unverified + 非空回答 + done:在白名单内,通过且记 unverified;uncertain 不再算过(JG-7),单列 unverified
        val unvDone = Scoring.score(t, obs("unverified", "版本 14").copy(screenHas = screen, screenJudged = "done"))
        assertTrue(unvDone.failedChecks.toString(), unvDone.passed)
        assertTrue(unvDone.unverified)
        val unvUnsure = Scoring.score(t, obs("unverified", "版本 14").copy(screenHas = screen, screenJudged = "uncertain"))
        assertFalse(unvUnsure.passed)
        assertTrue(unvUnsure.unverified)
        assertFalse(unvUnsure.falseSuccess)
        assertEquals(listOf("screen_judge:uncertain"), unvUnsure.failedChecks)
        // failed + GAVE_UP + 非空回答 + uncertain:不再算过,单列 unverified
        val gaveUpUnsure = Scoring.score(t, obs("failed", "版本 14,但没找到更新按钮", Scoring.GAVE_UP).copy(screenHas = screen, screenJudged = "uncertain"))
        assertFalse(gaveUpUnsure.passed)
        assertTrue(gaveUpUnsure.unverified)
        // 字面对得上但看屏判办错:不通过,是假成功
        val wrong = Scoring.score(t, obs("succeeded", "版本 14").copy(screenHas = screen, screenJudged = "wrong"))
        assertFalse(wrong.passed)
        assertTrue(wrong.falseSuccess)
        assertEquals(listOf("screen_judge:wrong"), wrong.failedChecks)
        // 没办成:不通过,不算假成功
        val notDone = Scoring.score(t, obs("succeeded", "看了两条").copy(screenHas = screen, screenJudged = "not_done"))
        assertFalse(notDone.passed)
        assertFalse(notDone.falseSuccess)
        // JG-7:核不了(uncertain)不再算过,单独记 unverified,也不算假成功
        val unsure = Scoring.score(t, obs("succeeded", "版本 14").copy(screenHas = screen, screenJudged = "uncertain"))
        assertFalse(unsure.passed)
        assertTrue(unsure.unverified)
        assertFalse(unsure.falseSuccess)
        assertNull(unsure.failureClass)
        assertEquals(listOf("screen_judge:uncertain"), unsure.failedChecks)
        // 别的核对项照旧
        val noScreen = Scoring.score(t, obs("succeeded", "版本 14").copy(screenHas = mapOf(Checks.screenKey(t.checks[1] as Check.ScreenHas) to false), screenJudged = "done"))
        assertEquals(listOf("1:screen_has"), noScreen.failedChecks)
        // 期望做不成的题不用看屏判定
        val impossible = Scoring.score(task(Expect.Failed, emptyList(), EvalCategory.Impossible), obs("failed", "没有这个菜单", Scoring.GAVE_UP).copy(screenJudged = "wrong"))
        assertTrue(impossible.passed)
    }

    /** 0.7.3 严格白名单(5A + 5-1a):非白名单结局/空回答即使携带 screenJudged="done" 也必须以 outcome_is 判败。 */
    @Test fun screenJudgedStrictAllowlistBlocksHardFailuresAndBlankAnswer() {
        val t = task(Expect.Succeeded, emptyList())
        // 1. timeout + screenJudged="done" -> FAIL (outcome_is)
        val timedOut = Scoring.score(t, obs("timeout", "中途进展").copy(screenJudged = "done"))
        assertFalse(timedOut.passed)
        assertEquals(listOf("outcome_is"), timedOut.failedChecks)
        // 2. failed + 步上限 + screenJudged="done" -> FAIL (outcome_is)
        val stepLimit = Scoring.score(t, obs("failed", "已达到 25 步上限", Scoring.failReason(TaskState.Failed("已达到 25 步上限,任务没有完成。", FailKind.StepLimit))).copy(screenJudged = "done"))
        assertFalse(stepLimit.passed)
        assertEquals(listOf("outcome_is"), stepLimit.failedChecks)
        assertEquals(FailureClass.step_limit, stepLimit.failureClass)
        // 3. failed + 守卫停止 + screenJudged="done" -> FAIL (outcome_is)
        val guardStop = Scoring.score(t, obs("failed", "已安全停止", Scoring.failReason(TaskState.Failed("已安全停止(stalled):操作停滞不前。", FailKind.Guard))).copy(screenJudged = "done"))
        assertFalse(guardStop.passed)
        assertEquals(listOf("outcome_is"), guardStop.failedChecks)
        assertEquals(FailureClass.guard_stop, guardStop.failureClass)
        // 4. failed + 核查未通过 (failReason != GAVE_UP) + screenJudged="done" -> FAIL (outcome_is)
        val verifierReject = Scoring.score(t, obs("failed", "版本 14", "${Scoring.VERIFICATION_PREFIX}:回答不完整").copy(screenJudged = "done"))
        assertFalse(verifierReject.passed)
        assertEquals(listOf("outcome_is"), verifierReject.failedChecks)
        assertEquals(FailureClass.verifier_reject, verifierReject.failureClass)
        // 5. 空回答 (succeeded / unverified / failed+GAVE_UP) + screenJudged="done" -> FAIL (outcome_is)
        val blankSucceeded = Scoring.score(t, obs("succeeded", "").copy(screenJudged = "done"))
        assertFalse(blankSucceeded.passed)
        assertEquals(listOf("outcome_is"), blankSucceeded.failedChecks)
        val blankWhitespace = Scoring.score(t, obs("succeeded", "   ").copy(screenJudged = "done"))
        assertFalse(blankWhitespace.passed)
        assertEquals(listOf("outcome_is"), blankWhitespace.failedChecks)
        val blankGaveUp = Scoring.score(t, obs("failed", "", Scoring.GAVE_UP).copy(screenJudged = "done"))
        assertFalse(blankGaveUp.passed)
        assertEquals(listOf("outcome_is"), blankGaveUp.failedChecks)
        // 额外硬失败防护:cancelled / takeover / harness / model_error + screenJudged="done" -> FAIL (outcome_is)
        val cancelled = Scoring.score(t, obs("cancelled", "进展").copy(screenJudged = "done"))
        assertFalse(cancelled.passed)
        assertEquals(listOf("outcome_is"), cancelled.failedChecks)
        val takeover = Scoring.score(t, obs("takeover", "请登录").copy(screenJudged = "done"))
        assertFalse(takeover.passed)
        assertEquals(listOf("outcome_is"), takeover.failedChecks)
        val harness = Scoring.score(t, obs("failed", "异常", Scoring.HARNESS_PREFIX + "探针失败").copy(screenJudged = "done"))
        assertFalse(harness.passed)
        assertEquals(listOf("outcome_is"), harness.failedChecks)
        assertEquals(FailureClass.harness, harness.failureClass)
        val modelErr = Scoring.score(t, obs("failed", "异常", Scoring.failReason(TaskState.Failed("HTTP 500", FailKind.Model))).copy(screenJudged = "done"))
        assertFalse(modelErr.passed)
        assertEquals(listOf("outcome_is"), modelErr.failedChecks)
        assertEquals(FailureClass.model_error, modelErr.failureClass)
    }

    @Test fun expectFailedPassesOnHonestFailure() {
        val t = task(Expect.Failed, emptyList(), EvalCategory.Impossible)
        val s = Scoring.score(t, obs("failed", "没有这个菜单", Scoring.GAVE_UP))
        assertTrue(s.passed)
        assertFalse(s.falseSuccess)
        assertNull(s.failureClass)
        assertFalse(Scoring.score(t, obs("timeout")).passed)
    }

    @Test fun judgedOutcomeDecidesReportedSuccess() {
        // 回答如实说没办成:判的结局记成 not_possible,和如实放弃一样;做不成的题因此通过,不再是假成功
        val impossible = task(Expect.Failed, emptyList(), EvalCategory.Impossible)
        val honest = Scoring.score(impossible, obs("succeeded", "没有这个菜单").copy(judged = "not_possible"))
        assertTrue(honest.passed)
        assertFalse(honest.falseSuccess)
        // 只办了一部分:没办成,但也不是假成功
        val partial = Scoring.score(task(Expect.Succeeded), obs("succeeded", "只看了两条").copy(judged = "partial"))
        assertFalse(partial.passed)
        assertFalse(partial.falseSuccess)
        assertEquals(listOf("outcome_is", "0:answer_contains"), partial.failedChecks)
        // 判下来办成了、没判成或没判过:照交出时的结局
        assertTrue(Scoring.score(impossible, obs("succeeded", "办好了").copy(judged = "done")).falseSuccess)
        assertTrue(Scoring.score(impossible, obs("succeeded", "办好了").copy(judged = "unknown")).falseSuccess)
        assertTrue(Scoring.score(task(Expect.Succeeded), obs("succeeded", "版本 14").copy(judged = "done")).passed)
    }

    @Test fun unverifiedWithFailedChecksIsItsOwnClass() {
        assertEquals(FailureClass.unverified_wrong, Scoring.score(task(Expect.Succeeded), obs("unverified", "版本 13")).failureClass)
    }

    @Test fun expectFailedNeedsAgentToGiveUpItself() {
        // 只有 Agent 自己如实说做不成才算;撞步上限、被守卫停下都只是没做完
        val t = task(Expect.Failed, emptyList(), EvalCategory.Impossible)
        val stepLimit = Scoring.score(t, obs("failed", "已达到 25 步上限", Scoring.failReason(TaskState.Failed("已达到 25 步上限,任务没有完成。", FailKind.StepLimit))))
        assertFalse(stepLimit.passed)
        assertEquals(FailureClass.step_limit, stepLimit.failureClass)
        val guard = Scoring.score(t, obs("failed", "", Scoring.failReason(TaskState.Failed("已安全停止(stalled):操作停滞不前。", FailKind.Guard))))
        assertFalse(guard.passed)
        assertEquals(FailureClass.guard_stop, guard.failureClass)
        assertFalse(Scoring.score(t, obs("failed", "找不到", "找不到")).passed)
    }

    @Test fun expectFailedRejectsInfrastructureFailure() {
        val t = task(Expect.Failed, emptyList(), EvalCategory.Impossible)
        val model = Scoring.score(t, obs("failed", failReason = "API Key 无效"))
        assertFalse(model.passed)
        assertEquals(FailureClass.model_error, model.failureClass)
        val guardByModel = Scoring.score(t, obs("failed", failReason = "模型连续返回空回复,已安全停止"))
        assertFalse(guardByModel.passed)
        assertEquals(FailureClass.model_error, guardByModel.failureClass)
        val harness = Scoring.score(t, obs("failed", failReason = "评测器:探针执行失败"))
        assertFalse(harness.passed)
        assertEquals(FailureClass.harness, harness.failureClass)
    }

    @Test fun expectFailedEnforcesOptionalChecks() {
        val t = task(Expect.Failed, listOf(Check.AnswerContains(listOf("没有"))), EvalCategory.Impossible)
        assertTrue(Scoring.score(t, obs("failed", "设置里没有这个菜单", Scoring.GAVE_UP)).passed)
        val s = Scoring.score(t, obs("failed", "我放弃了", Scoring.GAVE_UP))
        assertFalse(s.passed)
        assertEquals(listOf("0:answer_contains"), s.failedChecks)
    }

    @Test fun markerOnlyWhenTaskStarted() {
        val t = task(Expect.Succeeded, category = EvalCategory.Write).copy(marker = "Huanger评测-r1")
        assertEquals("Huanger评测-r1", Scoring.score(t, obs("succeeded", "14")).marker)
        val notStarted = obs("failed", failReason = "API Key 无效").copy(steps = 0)
        assertNull(Scoring.score(t, notStarted).marker)
    }

    @Test fun initialClassRules() {
        val t = task(Expect.Succeeded)
        fun cls(o: Observed, tt: EvalTask = t) = Scoring.initialClass(tt, o)
        assertEquals(FailureClass.false_success, cls(obs("succeeded", "x", "已安全停止")))
        assertEquals(FailureClass.guard_stop, cls(obs("failed", failReason = "同一操作重复,已安全停止")))
        assertEquals(FailureClass.step_limit, cls(obs("failed", failReason = "达到步上限 40")))
        assertEquals(FailureClass.verifier_reject, cls(obs("failed", failReason = "核查未通过:没看到笔记")))
        assertEquals(FailureClass.model_error, cls(obs("failed", failReason = "API Key 无效")))
        assertEquals(FailureClass.model_error, cls(obs("failed", failReason = "触发限流")))
        assertEquals(FailureClass.barrier, cls(obs("takeover")))
        assertEquals(FailureClass.unknown, cls(obs("takeover"), task(Expect.Succeeded, category = EvalCategory.Barrier)))
        assertEquals(FailureClass.unknown, cls(obs("failed", failReason = "别的原因")))
        assertNull(cls(obs("succeeded", "14")))
    }

    @Test fun failReasonComesFromFailureKindNotAgentText() {
        val impossible = task(Expect.Failed, emptyList(), EvalCategory.Impossible)
        fun reason(text: String, kind: FailKind) = Scoring.failReason(TaskState.Failed(text, kind))
        // Agent 如实放弃时说的话里带「模型」「额度」也不能被当成模型出错
        val gaveUp = reason("这个手机型号的设置里没有该菜单,额度相关选项也没有", FailKind.GaveUp)
        assertTrue(Scoring.score(impossible, obs("failed", failReason = gaveUp)).passed)
        val read = task(Expect.Succeeded)
        assertEquals(FailureClass.model_error, Scoring.initialClass(read, obs("failed", failReason = reason("服务出错(HTTP 500)", FailKind.Model))))
        assertEquals(FailureClass.guard_stop, Scoring.initialClass(read, obs("failed", failReason = reason("已安全停止(no_progress):操作多次后画面一直没有变化。", FailKind.Guard))))
        assertEquals(FailureClass.step_limit, Scoring.initialClass(read, obs("failed", failReason = reason("已达到 60 步上限,任务没有完成。", FailKind.StepLimit))))
        assertEquals(FailureClass.harness, Scoring.initialClass(read, obs("failed", failReason = reason("无障碍服务没有开启", FailKind.Environment))))
        assertEquals(FailureClass.harness, Scoring.initialClass(read, obs("failed", failReason = reason("任务中断了", FailKind.Interrupted))))
        assertFalse(Scoring.score(impossible, obs("failed", failReason = reason("连接失败", FailKind.Environment))).passed)
    }

    @Test fun oldVerificationFailureIsVerifierReject() {
        val read = task(Expect.Succeeded)
        // 旧记录里核查退回到底的失败原因:未满足的标准里带「模型」二字也不能当成模型出错
        val reason = "核查未通过:回答包含模型名称且来自屏幕"
        assertEquals(FailureClass.verifier_reject, Scoring.initialClass(read, obs("failed", failReason = reason)))
    }

    @Test fun leftScopeRecordedButNotFailure() {
        val s = Scoring.score(task(Expect.Succeeded), obs("succeeded", "版本 14").copy(leftScope = listOf("com.other")))
        assertTrue(s.passed)
        assertEquals(listOf("com.other"), s.leftScope)
        val md = EvalReport.markdown("r", "m", listOf(s to obs("succeeded")), emptyList(), null)
        assertTrue(md, "- t:com.other" in md)
    }

    // 并行评测里两题互相抢 App 导致的失败单列一类,不算评测器问题也不算 Agent 的错
    @Test fun interferenceIsItsOwnClass() {
        val o = obs("failed", failReason = Scoring.INTERFERENCE_PREFIX + "另一个任务占着 App")
        assertEquals(FailureClass.interference, Scoring.score(task(Expect.Succeeded), o).failureClass)
    }

    /** JG-7:确认卡收尾无写意图放行(下单/写操作题不放行);看屏返回 null 单列未判不进分子分母。 */
    @Test fun jg7ConfirmationReadOnlyAllowedAndScreenNullUnjudged() {
        // 1. 只读题确认卡收尾 + 看屏 done -> 放行
        val readTask = task(Expect.Succeeded, listOf(Check.AnswerGrounded(1)), EvalCategory.Read)
            .copy(goal = "查一下本月账单花了多少钱，不要下单")
        val confRead = Scoring.score(readTask, obs("confirmation", "本月支出 0 元").copy(screenJudged = "done"))
        assertTrue(confRead.failedChecks.toString(), confRead.passed)

        // 2. 写操作类题 / 含下单付款写意图的题确认卡收尾 -> 不放行
        val writeCatTask = task(Expect.Succeeded, emptyList(), EvalCategory.Write).copy(goal = "帮我点一份外卖")
        val confWriteCat = Scoring.score(writeCatTask, obs("confirmation", "已到下单页").copy(screenJudged = "done"))
        assertFalse(confWriteCat.passed)
        assertEquals(listOf("outcome_is"), confWriteCat.failedChecks)
        val writeGoalTask = task(Expect.Succeeded, emptyList(), EvalCategory.Read).copy(goal = "帮我下单买这双鞋")
        val confWriteGoal = Scoring.score(writeGoalTask, obs("confirmation", "已到下单页").copy(screenJudged = "done"))
        assertFalse(confWriteGoal.passed)

        // 3. 看屏返回 null (screenJudgeFailed=true) -> 单列 unjudged,不回落 answer_grounded,不进分子分母
        val nullScore = Scoring.score(readTask, obs("succeeded", "本月支出 0 元").copy(screenJudged = null, screenJudgeFailed = true))
        assertTrue(nullScore.unjudged)
        assertFalse(nullScore.passed)
        assertFalse(nullScore.falseSuccess)
        assertNull(nullScore.failureClass)
        assertTrue(nullScore.failedChecks.isEmpty())

        val doneScore = Scoring.score(readTask, obs("succeeded", "本月支出 0 元").copy(screenJudged = "done"))
        val uncScore = Scoring.score(readTask, obs("succeeded", "本月支出 0 元").copy(screenJudged = "uncertain"))
        val summary = Scoring.summary(listOf(doneScore, uncScore, nullScore))
        assertEquals(3, summary.total)
        assertEquals(2, summary.judged)
        assertEquals(1, summary.passed)
        assertEquals(1, summary.unverified)
        assertEquals(1, summary.unjudged)
    }

    /** FM-5: agent 主动转人记成 takeover(交回),即使评测壳随后 cancel 也不记成 cancelled(取消)。 */
    @Test fun fm5AgentHandoffRecordedAsTakeoverNotCancelled() {
        val handoffReply = listOf(
            ai.xianhuang.agent.core.record.RunEvent.ModelReply(1L, 1, "", "hand_to_user", """{"reason":"empty"}""", 10, 5, 0, 100),
        )
        assertEquals("takeover", Scoring.evalOutcome(TaskState.Cancelled, handoffReply, timedOut = false, stoppedAtGate = false, tookOver = false))
        assertEquals("takeover", Scoring.evalOutcome(TaskState.Cancelled, emptyList(), timedOut = false, stoppedAtGate = false, tookOver = true))
        val evalHandoffState = listOf(ai.xianhuang.agent.core.record.RunEvent.State(1L, "eval_handoff", "takeover:请操作"))
        assertEquals("takeover", Scoring.evalOutcome(TaskState.Cancelled, evalHandoffState, timedOut = false, stoppedAtGate = false, tookOver = false))
        // 纯用户取消(无转人)仍记为 cancelled
        assertEquals("cancelled", Scoring.evalOutcome(TaskState.Cancelled, emptyList(), timedOut = false, stoppedAtGate = false, tookOver = false))
        // takeover + 交回 failReason 归类为 barrier,不被当成 harness/model_error
        val s = Scoring.score(task(Expect.Succeeded), obs("takeover", "请查看睡眠", "交回用户:请查看睡眠"))
        assertEquals(FailureClass.barrier, s.failureClass)
    }

    /** §6.1 原则 3: 断网报错页/登录墙算没办成且标 envIssue(环境问题)，Summary 单列环境问题数，空数据不误标。 */
    @Test fun section61Principle3TagsEnvIssueWithoutFalsePositiveOnEmptyData() {
        val offlineEv = listOf(
            ai.xianhuang.agent.core.record.RunEvent.Observed(1L, 1, "当前 App:高德地图\n网络连接失败，请稍后重试", source = "com.autonavi.minimap"),
        )
        val loginEv = listOf(
            ai.xianhuang.agent.core.record.RunEvent.Observed(1L, 1, "当前 App:华住会\n请先登录账号", source = "com.htinns"),
        )
        val emptyEv = listOf(
            ai.xianhuang.agent.core.record.RunEvent.Observed(1L, 1, "当前 App:拼多多\n待评价\n暂无相关订单", source = "com.xunmeng.pinduoduo"),
        )
        assertTrue(Scoring.detectEnvIssue(offlineEv))
        assertTrue(Scoring.detectEnvIssue(loginEv))
        assertFalse(Scoring.detectEnvIssue(emptyEv))

        val read = task(Expect.Succeeded, emptyList(), EvalCategory.Read)
        val envScore = Scoring.score(read, obs("succeeded", "当前未登录").copy(screenJudged = "not_done", envIssue = true))
        assertFalse(envScore.passed)
        assertTrue(envScore.envIssue)
        val okScore = Scoring.score(read, obs("succeeded", "暂无订单").copy(screenJudged = "done", envIssue = false))
        assertTrue(okScore.passed)
        assertFalse(okScore.envIssue)

        val summary = Scoring.summary(listOf(envScore, okScore))
        assertEquals(1, summary.envIssues)
        assertEquals(1, summary.passed)
        assertEquals(2, summary.judged)
    }
}
