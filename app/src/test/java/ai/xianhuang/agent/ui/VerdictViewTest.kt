package ai.xianhuang.agent.ui

import ai.xianhuang.agent.capsule.CapsuleThreads
import ai.xianhuang.agent.capsule.PastTurn
import ai.xianhuang.agent.capsule.ThreadItem
import ai.xianhuang.agent.capsule.succeededCapsuleLine
import ai.xianhuang.agent.core.agent.JudgedOutcome
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.agent.TaskState
import ai.xianhuang.agent.core.agent.Turn
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.i18n.ChineseTexts
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.task.TaskService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 0732 修法 E1(U-1 对话页、U-2 通知、U-5 胶囊):判定的显示由同一个开关项([VerdictView.mode])管。
 * 默认 [VerdictMode.Unconfirmed]:非办成一律「未确认,建议看一眼」;切到 [VerdictMode.Evidence]:有读屏证据的没办成写「没有完成」。
 */
class VerdictViewTest {
    @get:Rule val texts = ChineseTexts()

    @After fun reset() { VerdictView.mode = VerdictMode.Unconfirmed }

    private val unconfirmed = "未确认，建议看一眼"
    private val checking = "已结束，核对中"

    // ---- 映射本身,两种模式 ----

    @Test fun defaultModeShowsEveryNonSuccessAsUnconfirmed() {
        val m = VerdictMode.Unconfirmed
        // 原句:看屏判没办成(有读屏证据)默认也不写「没有完成」
        assertEquals(Verdict.Unconfirmed, VerdictView.of("not_possible", seen = true, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("partial", seen = true, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("not_possible", seen = false, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("unverified", seen = true, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("unknown", seen = false, m = m))
        // 反例:办成、旧记录(没判过)照旧
        assertEquals(Verdict.Done, VerdictView.of("done", seen = true, m = m))
        assertEquals(Verdict.Done, VerdictView.of(null, seen = false, m = m))
    }

    @Test fun evidenceModeShowsNotDoneOnlyWithScreenEvidence() {
        val m = VerdictMode.Evidence
        assertEquals(Verdict.NotDone, VerdictView.of("not_possible", seen = true, m = m))
        assertEquals(Verdict.NotDone, VerdictView.of("partial", seen = true, m = m))
        // 反例:只看回答文字判的没办成不写「没有完成」;核不了、没判成也不写
        assertEquals(Verdict.Unconfirmed, VerdictView.of("not_possible", seen = false, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("unverified", seen = true, m = m))
        assertEquals(Verdict.Unconfirmed, VerdictView.of("unknown", seen = false, m = m))
        assertEquals(Verdict.Done, VerdictView.of("done", seen = true, m = m))
    }

    @Test fun judgingIsCheckingUntilStale() {
        assertEquals(Verdict.Checking, VerdictView.of(VerdictView.JUDGING, false, endedAt = 1_000L, now = 2_000L))
        assertEquals(Verdict.Unconfirmed, VerdictView.of(VerdictView.JUDGING, false, endedAt = 1_000L, now = 1_000L + VerdictView.JUDGING_STALE_MS + 1))
    }

    @Test fun legacyModeKeepsTheOldLook() {
        assertNull(VerdictView.of("not_possible", seen = true, m = VerdictMode.Legacy))
        assertNull(VerdictView.of(VerdictView.JUDGING, seen = false, m = VerdictMode.Legacy))
    }

    @Test fun switchResolution() {
        assertEquals(VerdictMode.Unconfirmed, FeatureFlags.verdictModeOf(null, emptyMap()))
        assertEquals(VerdictMode.Evidence, FeatureFlags.verdictModeOf(null, mapOf(FeatureFlags.VERDICT_EVIDENCE_REMOTE to true)))
        assertEquals(VerdictMode.Legacy, FeatureFlags.verdictModeOf(null, mapOf(FeatureFlags.VERDICT_LEGACY_REMOTE to true)))
        // 本机设过的优先
        assertEquals(VerdictMode.Evidence, FeatureFlags.verdictModeOf("evidence", mapOf(FeatureFlags.VERDICT_LEGACY_REMOTE to true)))
    }

    // ---- U-1 对话页:卡片那一行、顶栏、最后一步 ----

    private fun done(result: String?, seen: Boolean = false) =
        ChatViewModel.fromTurn(Turn("删闹钟", "删好了", "succeeded", result = result, resultSeen = seen)).status as ExchangeStatus.Done

    @Test fun chatCardAndTitleDefault() {
        assertEquals(unconfirmed, done("not_possible", seen = true).unverifiedLine)
        assertEquals(unconfirmed, WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = done("not_possible", seen = true)))?.first)
        assertEquals(checking, WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = done(VerdictView.JUDGING)))?.first)
        // 反例:办成照旧「已完成」,卡片不加行
        assertNull(done("done").unverifiedLine)
        assertEquals("已完成", WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = done("done")))?.first)
    }

    /** 0.7.3.11 真机回归:结局带着原因(交出前核对说还差什么)时,卡片那一行接在「未确认」后面,不只剩一句。 */
    @Test fun chatCardShowsWhyItIsUnconfirmed() {
        fun line(note: String?, result: String = "done") = (ChatViewModel.fromTurn(
            Turn("买齐一套文具", "加好了 5 件", "unverified", result = result, note = note)).status as ExchangeStatus.Done).unverifiedLine
        assertEquals("$unconfirmed：可能还差:还有两件文具没加进购物车", line("可能还差:还有两件文具没加进购物车"))
        assertEquals("$unconfirmed：可能还差:还有两件文具没加进购物车", line("可能还差:还有两件文具没加进购物车", result = "not_possible"))
        // 没有原因的照旧只有一句
        assertEquals(unconfirmed, line(null))
        assertEquals(unconfirmed, line(" "))
    }

    @Test fun chatCardAndTitleEvidenceMode() {
        VerdictView.mode = VerdictMode.Evidence
        assertEquals("回答交出了,但可能没办成", done("not_possible", seen = true).unverifiedLine)
        assertEquals("没有完成", WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = done("not_possible", seen = true)))?.first)
        assertEquals(unconfirmed, done("not_possible", seen = false).unverifiedLine)
        assertEquals(unconfirmed, WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = done("not_possible", seen = false)))?.first)
    }

    @Test fun liveSucceededShowsCheckingBeforeTheVerdict() {
        val ex = ChatViewModel.reduce(Exchange("g", emptyList(), ExchangeStatus.Working, live = true), TaskState.Succeeded("好了"))
        val d = ex.status as ExchangeStatus.Done
        assertEquals(VerdictView.JUDGING, d.judged)
        assertNull(d.unverifiedLine)
        assertEquals(checking, WorkPanel.endedTitleStatus(ex)?.first)
    }

    private fun act(failed: Boolean) = RunEvent.Activity(0, 1, "act", "phone_tap", "com.example", null, title = "开始", failed = failed)

    @Test fun lastStepIsNotForcedOk() {
        // 原 :2626 一律写 Ok:最后一步没成、判定不是办成都不打勾
        val failedLast = Exchange("g", emptyList(), done("done"), live = false, activities = listOf(act(failed = true)))
        assertEquals(StepState.Dim, ChatViewModel.rows(failedLast, ToolLabels(ai.xianhuang.agent.core.assembly.knownTools())) { it }.last().state)
        val unconfirmedRun = Exchange("g", emptyList(), done("not_possible", seen = true), live = false, activities = listOf(act(failed = false)))
        assertEquals(StepState.Dim, ChatViewModel.rows(unconfirmedRun, ToolLabels(ai.xianhuang.agent.core.assembly.knownTools())) { it }.last().state)
        val judging = Exchange("g", emptyList(), done(VerdictView.JUDGING), live = false, activities = listOf(act(failed = false)))
        assertEquals(StepState.Wait, ChatViewModel.rows(judging, ToolLabels(ai.xianhuang.agent.core.assembly.knownTools())) { it }.last().state)
        // 反例:办成、最后一步成了照旧 Ok
        val ok = Exchange("g", emptyList(), done("done"), live = false, activities = listOf(act(failed = false)))
        assertEquals(StepState.Ok, ChatViewModel.rows(ok, ToolLabels(ai.xianhuang.agent.core.assembly.knownTools())) { it }.last().state)
    }

    // ---- U-5 胶囊 ----

    private fun capsuleNote(result: String?, seen: Boolean = false) =
        CapsuleThreads.pastItems(0, PastTurn(Turn("删闹钟", "删好了", "succeeded", runId = "r", result = result, resultSeen = seen)))
            .filterIsInstance<ThreadItem.Note>().map { it.text }

    @Test fun capsuleFollowsTheVerdict() {
        assertEquals(listOf(unconfirmed), capsuleNote("not_possible", seen = true))
        assertEquals(listOf(checking), capsuleNote(VerdictView.JUDGING))
        assertEquals(emptyList<String>(), capsuleNote("done"))
        assertEquals(checking, succeededCapsuleLine())
        VerdictView.mode = VerdictMode.Evidence
        assertEquals(listOf("没有完成"), capsuleNote("not_possible", seen = true))
        assertEquals(listOf(unconfirmed), capsuleNote("not_possible", seen = false))
        assertTrue(succeededCapsuleLine(VerdictMode.Legacy).startsWith("办好了"))
    }

    // ---- U-2 通知、recordTurn ----

    @Test fun notificationTitleFollowsTheVerdict() {
        val end = TaskState.Succeeded("删好了")
        val notDoneSeen = JudgedOutcome(RunOutcome.NotPossible, "屏上还在", seen = true)
        assertEquals(unconfirmed, TaskService.describe(end, verdict = TaskService.verdictOf(notDoneSeen, true, VerdictMode.Unconfirmed)).first)
        assertEquals("任务没有完成", TaskService.describe(end, verdict = TaskService.verdictOf(notDoneSeen, true, VerdictMode.Evidence)).first)
        assertEquals(unconfirmed, TaskService.describe(end, verdict = TaskService.verdictOf(notDoneSeen.copy(seen = false), true, VerdictMode.Evidence)).first)
        // 判定还没出来:先发「核对中」;判定出错结束了:未确认
        assertEquals(checking, TaskService.describe(end, verdict = TaskService.verdictOf(null, false, VerdictMode.Unconfirmed)).first)
        assertEquals(unconfirmed, TaskService.describe(end, verdict = TaskService.verdictOf(null, true, VerdictMode.Unconfirmed)).first)
        // 反例:办成照旧「任务完成」;紧急回退不看判定
        assertEquals("任务完成", TaskService.describe(end, verdict = TaskService.verdictOf(JudgedOutcome(RunOutcome.Done), true, VerdictMode.Unconfirmed)).first)
        assertEquals("任务完成", TaskService.describe(end, verdict = TaskService.verdictOf(notDoneSeen, true, VerdictMode.Legacy)).first)
    }

    @Test fun recordTurnStoresJudgingUntilTheVerdictIsWrittenBack() {
        assertEquals(VerdictView.JUDGING, TaskService.recordedResult(TaskState.Succeeded("好")))
        assertNull(TaskService.recordedResult(TaskState.Cancelled))
        assertEquals("unknown", TaskService.unjudgedResult(failed = true))
        assertNull(TaskService.unjudgedResult(failed = false))
    }

    // ---- F3/E B6:账本对账仍有没读回的写操作(这一轮记成 unverified)时,判定说办成也不显示办成 ----

    @Test fun ledgerDoubtfulTurnIsNotShownAsDone() {
        // 原句:「把 7 点半的闹钟删掉」,判定说办成,但账本里那一笔交回答前没读回 → 这一轮记成 unverified
        val doubtful = ChatViewModel.fromTurn(Turn("把7点半的闹钟删掉", "删好了", "unverified", unconfirmed = listOf("第3步 删除 闹钟 07:30"),
            result = "done", resultSeen = true)).status as ExchangeStatus.Done
        assertEquals(Verdict.Unconfirmed, doubtful.verdict)
        assertEquals(unconfirmed, WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = doubtful))?.first)
        // 反例:账本全核实(succeeded)、判定办成 → 照旧「已完成」
        assertEquals(Verdict.Done, done("done", seen = true).verdict)
        // 反例:判定还在核对中的不提前下结论
        assertEquals(VerdictView.JUDGING, ExchangeStatus.Done.judgedOf(VerdictView.JUDGING, doubtful = true))
        assertEquals("not_possible", ExchangeStatus.Done.judgedOf("not_possible", doubtful = true))
        assertEquals("done", ExchangeStatus.Done.judgedOf("done"))
        // 反例:没走判定的旧 unverified 记录不改显示
        assertNull(ExchangeStatus.Done.judgedOf(null, doubtful = true))
    }

    @Test fun notificationTitleFollowsTheLedger() {
        val doubtful = TaskState.Succeeded("删好了", verified = false, reviewed = true, unconfirmed = listOf("第3步 删除 闹钟 07:30"))
        val v = TaskService.ledgerVerdict(TaskService.verdictOf(JudgedOutcome(RunOutcome.Done), true, VerdictMode.Unconfirmed), doubtful)
        assertEquals(unconfirmed, TaskService.describe(doubtful, verdict = v).first)
        // 反例:全部核实 → 「任务完成」;紧急回退(null)照旧
        val clean = TaskState.Succeeded("删好了")
        assertEquals("任务完成", TaskService.describe(clean, verdict = TaskService.ledgerVerdict(Verdict.Done, clean)).first)
        assertNull(TaskService.ledgerVerdict(null, doubtful))
        assertEquals(Verdict.NotDone, TaskService.ledgerVerdict(Verdict.NotDone, doubtful))
    }

    // ---- JG-2 (D1): 外部来源结局文案给出答案并注明来源,不直接写「没办成」 ----

    @Test fun externalSourceShowsOriginNoteInsteadOfNotDone() {
        val wire = VerdictView.externalSourceWire("网页", "大众点评")
        val want = "这次是从网页查到的，没在大众点评里查到"
        assertEquals(Verdict.ExternalSource, VerdictView.of(wire, seen = true, m = VerdictMode.Unconfirmed))
        assertEquals(Verdict.ExternalSource, VerdictView.of(wire, seen = true, m = VerdictMode.Evidence))
        assertEquals(want, VerdictView.externalSourceLine(wire))

        VerdictView.mode = VerdictMode.Evidence
        val ex = done(wire, seen = true)
        assertEquals(Verdict.ExternalSource, ex.verdict)
        assertEquals(want, ex.unverifiedLine)
        assertEquals(want, WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = ex))?.first)
        assertEquals(listOf(want), capsuleNote(wire, seen = true))
    }

    // ---- JG-3: 用户插话叫停显示「已按你的要求停下」;判分目标含插话而 ShareGoal 保持不动 ----

    @Test fun userStoppedShowsStoppedCopyAndSteerGoalSeparatesFromShareGoal() {
        assertEquals(Verdict.UserStopped, VerdictView.of(VerdictView.USER_STOPPED, seen = false))
        val ex = done(VerdictView.USER_STOPPED, seen = false)
        assertEquals("已按你的要求停下", ex.unverifiedLine)
        assertEquals("已按你的要求停下", WorkPanel.endedTitleStatus(Exchange("g", emptyList(), live = false, status = ex))?.first)
        assertEquals(listOf("已按你的要求停下"), capsuleNote(VerdictView.USER_STOPPED, seen = false))

        val interactions = listOf(ai.xianhuang.agent.core.agent.Interaction(kind = "ask", question = "去哪", answer = "武汉站"))
        assertEquals("打车去哪（武汉站）", ai.xianhuang.agent.core.lushu.ShareGoal.of("打车去哪", interactions))
        assertEquals(
            "打车去哪（武汉站）（中途改为：改成汉口站）",
            ai.xianhuang.agent.task.judgeGoalOf("打车去哪", interactions, listOf("改成汉口站")),
        )
        assertTrue(ai.xianhuang.agent.task.isUserStopSteer(listOf("停下")))
        assertTrue(ai.xianhuang.agent.task.isUserStopSteer(listOf("不用做了")))
        assertFalse(ai.xianhuang.agent.task.isUserStopSteer(listOf("改成汉口站")))
    }

    // ---- 后台通知(TaskService.describe / verdictOf)同步支持 ExternalSource 与 UserStopped ----

    @Test fun notificationTitleSupportsExternalSourceAndUserStopped() {
        val end = TaskState.Succeeded("示例咖啡 4.9 分")
        val extWire = VerdictView.externalSourceWire("网页", "大众点评")
        val extVerdict = TaskService.verdictOf(JudgedOutcome(RunOutcome.NotPossible, seen = true), true, VerdictMode.Unconfirmed, extWire)
        assertEquals(Verdict.ExternalSource, extVerdict)
        assertEquals(
            "这次是从网页查到的，没在大众点评里查到",
            TaskService.describe(end, verdict = extVerdict, verdictRaw = extWire).first,
        )
        // 无 rawResult 兜底仍给出带来源的温和文案，不写「任务没有完成」
        assertEquals(
            "这次是从网页查到的",
            TaskService.describe(end, verdict = Verdict.ExternalSource, verdictRaw = null).first,
        )

        val stopVerdict = TaskService.verdictOf(null, true, VerdictMode.Unconfirmed, VerdictView.USER_STOPPED)
        assertEquals(Verdict.UserStopped, stopVerdict)
        assertEquals("已按你的要求停下", TaskService.describe(end, verdict = stopVerdict, verdictRaw = VerdictView.USER_STOPPED).first)
    }
}
