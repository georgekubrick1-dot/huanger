package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.agent.FailKind
import ai.xianhuang.agent.core.agent.JudgedOutcome
import ai.xianhuang.agent.core.agent.OutcomeJudge
import ai.xianhuang.agent.core.agent.RunJudge
import ai.xianhuang.agent.core.agent.RunOutcome
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.child.*
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.run.*
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * 0.7.3.2 对话 b2c4ef0c(酒店比价,12 月 4 日入住,先问了入住日期 / 商圈 / 品牌):比价比完了,结尾却显示「没办成」「未确认,建议看一眼」。
 * 原因:① 子任务读到的价格没进父任务证据账本,回答里的价格字面核对全找不到出处,本轮记成 unverified;
 * ② 某平台明确「满房 / 暂无报价」被当成没读到价(not_done no_price);③ 判定(文字 / 看屏)对只比价的结果判 not_possible / partial 没有兜底。
 */
class ComparisonCompareDoneTest {
    private val parent = RunSpec(RunId("parent"), "比比携程美团飞猪哪家便宜", "conversation")
    private val call = """{"targets":[{"package":"ctrip.android.view","question":"p"},{"package":"com.sankuai.meituan","question":"p"},{"package":"com.taobao.trip","question":"p"}]}"""

    @Test fun fullyBookedIsAComparisonResultNotNoPrice() {
        val full = ChildResult(RunId("fz"), ChildPhase.Completed, "飞猪:全季酒店(徐家汇店)12月4日入住显示「满房」,没有可订房型,读不到价格。")
        assertEquals(ComparisonStatus(ComparisonStatus.COMPLETED), ComparisonStatus.of(full))
        assertEquals(ChildPhase.Completed, ComparisonStatus.phase(full))
        // 子任务以 end_not_done 收尾、但说的是满房:也是结果
        assertEquals(ComparisonStatus.COMPLETED, ComparisonStatus.of(ChildResult(RunId("x"), ChildPhase.NotDone, "该日期暂无报价,已售罄", FailKind.GaveUp)).status)
    }

    @Test fun realFailuresStayNotDone() {
        // 登录墙、验证、模型出错、步数用完、真没读到价:照旧没办成
        assertEquals("login", ComparisonStatus.of(ChildResult(RunId("a"), ChildPhase.NotDone, "美团要求登录后才能看到房价,未登录", FailKind.GaveUp)).reason)
        assertEquals("verification", ComparisonStatus.of(ChildResult(RunId("b"), ChildPhase.Completed, "出现滑块验证,没读到价格")).reason)
        assertEquals("no_price", ComparisonStatus.of(ChildResult(RunId("c"), ChildPhase.Completed, "没找到这家酒店,没读到价格")).reason)
        assertEquals(ComparisonStatus.NOT_DONE, ComparisonStatus.of(ChildResult(RunId("d"), ChildPhase.NotDone, "满房", FailKind.StepLimit)).status)
    }

    @Test fun childPricesEnterTheParentEvidenceLedger() = runTest {
        val host = PhoneComparisonHost { _, r -> listOf(
            PhoneComparisonResult(r[0].packageName, 10, ChildResult(RunId("a"), ChildPhase.Completed, "携程:全季酒店(徐家汇店)12月4日 高级大床房 ¥389")),
            PhoneComparisonResult(r[1].packageName, 11, ChildResult(RunId("b"), ChildPhase.Completed, "美团:全季酒店(徐家汇店)12月4日 高级大床房 到手价 376 元")),
            PhoneComparisonResult(r[2].packageName, 12, ChildResult(RunId("c"), ChildPhase.Completed, "飞猪:12月4日满房")),
        ) }
        val d = toolDispatcher(FakeScreen(), runSpec = parent, phoneComparisonHost = host)
        val out = d.execute(Part.ToolCall("c", "phone_parallel_compare", call)).content
        assertEquals("true", out["ok"].toString())
        val replies = d.evidence(fresh = false).ledger.all.filter { it.kind == ObsKind.Reply }
        assertEquals(3, replies.size)
        assertTrue(replies.any { "¥389" in it.text && it.where == "ctrip.android.view" })
        assertTrue(replies.any { "376 元" in it.text })
        // 只读比价不进写操作账本
        assertTrue(d.ctx.effects.all.isEmpty())
    }

    private fun run(rows: String, ended: String = "succeeded", card: Boolean = false): List<RunEvent> = buildList {
        add(RunEvent.TaskStarted(0, "帮我比比12月4日入住徐家汇全季哪家便宜", "m"))
        add(RunEvent.ToolResult(1, 3, "phone_parallel_compare", """{"ok":false,"parallel":true,"intent":"compare","results":[$rows]}""", null, null))
        if (card) add(RunEvent.ToolResult(2, 4, "price_compare_card", """{"ok":true,"shown":true}""", null, null))
        add(RunEvent.TaskEnded(3, ended, "美团最便宜 376 元"))
    }

    private val two = """{"package":"a","status":"completed"},{"package":"b","status":"completed"},{"package":"c","status":"not_done","reason":"login"}"""
    private val one = """{"package":"a","status":"completed"},{"package":"b","status":"not_done","reason":"login"},{"package":"c","status":"not_done","reason":"no_price"}"""

    @Test fun comparedResultIsDoneEvenIfJudgeSaysNotDone() {
        val notPossible = JudgedOutcome(RunOutcome.NotPossible, "携程没读到价格")
        assertEquals(RunOutcome.Done, OutcomeJudge.compareGuard(run(two), notPossible).outcome)
        assertEquals(RunOutcome.Done, OutcomeJudge.compareGuard(run(one, card = true), JudgedOutcome(RunOutcome.Partial, "x")).outcome)
        // 看屏判没办成 / 核不了:比出了结果,按办成
        val screen = RunJudge.Result(RunJudge.Verdict.NotDone, "只有两家")
        assertEquals(RunOutcome.Done, RunJudge.combine(notPossible, screen, run(two)).outcome)
        assertEquals(RunOutcome.Done, RunJudge.combine(notPossible, RunJudge.Result(RunJudge.Verdict.Uncertain, "?"), run(two)).outcome)
    }

    @Test fun reallyNotComparedStaysNotDone() {
        val notPossible = JudgedOutcome(RunOutcome.NotPossible, "只读到一家")
        // 只有一家有结果、没出比价卡:没比出来
        assertEquals(RunOutcome.NotPossible, OutcomeJudge.compareGuard(run(one), notPossible).outcome)
        // 运行失败收尾
        assertEquals(RunOutcome.NotPossible, OutcomeJudge.compareGuard(run(two, ended = "failed"), notPossible).outcome)
        // 看屏判回答与屏上对不上(wrong):照旧
        assertEquals(RunOutcome.NotPossible, RunJudge.combine(notPossible, RunJudge.Result(RunJudge.Verdict.Wrong, "价格写错"), run(two)).outcome)
        // 没走比价工具(下单类任务等):不兜底
        val noCompare = listOf(RunEvent.TaskStarted(0, "订全季", "m"), RunEvent.TaskEnded(1, "succeeded", "x"))
        assertEquals(RunOutcome.Partial, OutcomeJudge.compareGuard(noCompare, JudgedOutcome(RunOutcome.Partial, "x")).outcome)
    }
}
