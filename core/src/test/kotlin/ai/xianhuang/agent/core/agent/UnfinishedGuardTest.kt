package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunInbox
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.testing.answerReply
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.7.3.11「任务没办完就结束」(ADR 0076):要动手办事的任务,模型只回一段文字(「……我接下来会直接搜索……」)就被当成最终回答、
 * 记成办完。交出前按目标核对一次:还差就告诉模型接着做;催过仍不做或到了上限,请它照实收尾、结局标成没办完;问答类不核对。
 * 例子都是虚构的(买文具),结构同线上那次。
 */
class UnfinishedGuardTest {
    private val missing = """{"status":"missing","missing":"还有两件文具没加进购物车"}"""
    private val achieved = """{"status":"achieved"}"""
    private var seq = 0
    private fun call(name: String, args: String = "{}") = ModelReply(listOf(Part.ToolCall("u${++seq}", name, args)), StopReason.ToolUse, null)
    private fun spec(intent: String) = FakeModel(answerReply("""{"intent":"$intent","goal":"在淘宝买齐一套文具","tier":"mid"}"""))
    private fun sink(events: MutableList<RunEvent>) = object : RunSink { override fun event(e: RunEvent) { events += e } }
    private fun texts(m: FakeModel, i: Int) = m.requests[i].flatMap { it.parts }.joinToString("\n") {
        when (it) { is Part.Text -> it.text; is Part.ToolResult -> it.content; else -> "" }
    }
    private fun states(events: List<RunEvent>, name: String) = events.filterIsInstance<RunEvent.State>().filter { it.name == name }

    private fun guard(judge: FakeModel, pushbacks: Int = 2, events: MutableList<RunEvent> = mutableListOf()): UnfinishedGuard {
        val t = GoalTracker(judge, maxPushbacks = pushbacks)
        t.start(emptyList(), "在淘宝买齐一套文具")
        return UnfinishedGuard(t, emptyList(), { events += it }, { 0L })
    }

    // ── 关卡本身 ──

    @Test fun achievedAndStopPass() = runTest {
        val judge = FakeModel(answerReply(achieved), answerReply("""{"status":"stop"}"""))
        val g = guard(judge)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("都加好了,等你付款。", ""))
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("要买 A4 还是 B5 的本子?", ""))
        assertNull(g.closing)
        val end = TaskState.Succeeded("都加好了")
        assertEquals(end, g.settle(end))
    }

    @Test fun missingBouncesWhileTheModelKeepsActingUpToTheLimit() = runTest {
        val events = mutableListOf<RunEvent>()
        val judge = FakeModel(*Array(4) { answerReply(missing) })
        val g = guard(judge, pushbacks = 2, events = events)
        repeat(2) {
            val gate = g.check("换个办法找套装店。", "") as UnfinishedGuard.Gate.Bounce
            assertTrue(gate.notice.text, "还有两件文具没加进购物车" in gate.notice.text && "still open" in gate.notice.text)
            g.onAction()
        }
        assertEquals(2, g.bounces)
        // 到了上限还差:不再退回去做,请它照实收尾(这一次照样真核对,不是不问就放行)
        val last = g.check("换个办法找套装店。", "") as UnfinishedGuard.Gate.Bounce
        assertTrue(last.notice.text, "delivered to the user as is" in last.notice.text && "还有两件文具没加进购物车" in last.notice.text)
        assertEquals("还有两件文具没加进购物车", g.closing)
        assertEquals(3, judge.requests.size)
        // 收尾那段不再核对,结局标成没办完
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("加好了 5 件,还差两件没找到同款。", ""))
        assertEquals(3, judge.requests.size)
        val end = g.settle(TaskState.Succeeded("加好了 5 件,还差两件没找到同款。", verified = false, reviewed = false)) as TaskState.Succeeded
        assertTrue(end.doubtful)
        assertEquals(UnfinishedGuard.UNFINISHED_NOTE + "还有两件文具没加进购物车", end.note)
        assertEquals(2, events.filterIsInstance<RunEvent.State>().count { it.name == "goal_not_met" })
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == UnfinishedGuard.UNFINISHED_STATE })
    }

    @Test fun textAgainWithoutActingIsNotPushedTwice() = runTest {
        val judge = FakeModel(answerReply(missing), answerReply(missing))
        val g = guard(judge, pushbacks = 6)
        assertTrue(g.check("换个办法找套装店。", "") is UnfinishedGuard.Gate.Bounce)
        // 被退回后什么也没做又回文字:再催也是空转,直接请它照实收尾
        assertTrue(g.check("好的,我会换个办法。", "") is UnfinishedGuard.Gate.Bounce)
        assertEquals(1, g.bounces)
        assertEquals("还有两件文具没加进购物车", g.closing)
    }

    @Test fun actingAfterTheCloseoutRequestReopensTheCheck() = runTest {
        val judge = FakeModel(answerReply(missing), answerReply(missing), answerReply(achieved))
        val g = guard(judge)
        g.check("换个办法找套装店。", "")
        g.check("好的。", "")
        assertTrue(g.closing != null)
        // 模型没收尾、真去做了:之后的回答重新核对,办成了就不标没办完
        g.onAction()
        assertNull(g.closing)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("7 件都加好了,等你付款。", ""))
        val end = TaskState.Succeeded("7 件都加好了,等你付款。")
        assertEquals(end, g.settle(end))
    }

    @Test fun needsUserIsRemindedOnceAndUnreadableVerdictPasses() = runTest {
        val needs = """{"criteria":[{"id":1,"status":"needs_user","note":"等你选颜色"}]}"""
        val judge = FakeModel(answerReply(needs), answerReply(needs), answerReply("看不懂"), IllegalStateException("boom"))
        val t = GoalTracker(judge)
        t.start(emptyList(), "在淘宝买齐一套文具")
        t.criteria = listOf("选好颜色并加进购物车")
        val g = UnfinishedGuard(t, emptyList(), {}, { 0L })
        val first = g.check("加好了。", "") as UnfinishedGuard.Gate.Bounce
        assertTrue(first.notice.text, "等你选颜色" in first.notice.text)
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("加好了。", ""))
        // 判不出(读不懂、出错)一律放行
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("加好了。", ""))
        assertEquals(UnfinishedGuard.Gate.Pass, g.check("加好了。", ""))
        assertNull(g.closing)
    }

    // ── 接进主循环 ──

    private fun loop(main: FakeModel, judge: FakeModel, intent: String?, events: MutableList<RunEvent> = mutableListOf()) =
        AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = intent?.let(::spec), goalJudge = judge, reviewFinalAnswer = false, sink = sink(events))

    @Test fun actTaskThatOnlyTalksIsSentBackToWork() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("三家店都凑不齐这套文具,换个办法找套装店。"),
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("7 件文具都加进购物车了,等你付款。"),
        )
        val judge = FakeModel(answerReply(missing), answerReply(achieved))
        val end = loop(main, judge, "act", events).run("在淘宝买齐这套文具,办完为止")
        assertEquals("7 件文具都加进购物车了,等你付款。", (end as TaskState.Succeeded).answer)
        assertNull(end.note)
        // 第 2 步那段文字没被当成最终回答:模型收到差什么,接着调了工具
        assertTrue(texts(main, 2), "还有两件文具没加进购物车" in texts(main, 2) && "still open" in texts(main, 2))
        assertEquals(2, judge.requests.size)
        assertEquals(1, states(events, "goal_not_met").size)
        assertEquals(listOf("achieved"), states(events, "goal_checked").map { it.detail })
        // 核对看得到用户原话和那段要交出的文字
        val asked = judge.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(asked, "办完为止" in asked && "换个办法找套装店" in asked && "phone_launch_app" in asked)
    }

    @Test fun actTaskThatWillNotActEndsHonestlyMarkedUnfinished() = runTest {
        val events = mutableListOf<RunEvent>()
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("三家店都凑不齐这套文具,换个办法找套装店。"),
            answerReply("好的,我会换个办法找。"),
            answerReply("这次只加好了 5 件,还差两件没找到同款,停在淘宝搜索结果页。"),
        )
        val judge = FakeModel(answerReply(missing), answerReply(missing))
        val end = loop(main, judge, "act", events).run("在淘宝买齐这套文具,办完为止") as TaskState.Succeeded
        assertEquals("这次只加好了 5 件,还差两件没找到同款,停在淘宝搜索结果页。", end.answer)
        // 不死循环:退回一次、请照实收尾一次,第三段文字交出;结局不算核实过的办成
        assertEquals(4, main.requests.size)
        assertEquals(2, judge.requests.size)
        assertTrue(end.doubtful)
        assertEquals(UnfinishedGuard.UNFINISHED_NOTE + "还有两件文具没加进购物车", end.note)
        assertTrue(texts(main, 3), "delivered to the user as is" in texts(main, 3))
        assertEquals(1, states(events, UnfinishedGuard.UNFINISHED_STATE).size)
    }

    /** 虚构的同结构例子:紧跟着的一步只说「接下来会……」。先被宣布检测退回(不调核对模型),真调用后照常做完。 */
    @Test fun announcedPlanIsCaughtBeforeTheGoalCheck() = runTest {
        val said = "三家店都凑不齐这套文具。为了一次配齐,我接下来会直接搜索文具套装店,再选定店铺。"
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply(said),
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("7 件文具都加进购物车了,等你付款。"),
        )
        val judge = FakeModel(answerReply(achieved))
        val end = loop(main, judge, "act").run("在淘宝买齐这套文具,办完为止")
        assertEquals("7 件文具都加进购物车了,等你付款。", (end as TaskState.Succeeded).answer)
        assertTrue(texts(main, 2), "我接下来会直接搜索文具套装店" in texts(main, 2) && "made no tool call" in texts(main, 2))
        assertEquals(1, judge.requests.size)
    }

    @Test fun finishedActTaskCostsOneLightCheckAndNoExtraTurn() = runTest {
        val main = FakeModel(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""), answerReply("7 件文具都加进购物车了,等你付款。"))
        val judge = FakeModel(answerReply(achieved))
        val end = loop(main, judge, "act").run("在淘宝买齐这套文具")
        assertEquals("7 件文具都加进购物车了,等你付款。", (end as TaskState.Succeeded).answer)
        assertEquals(2, main.requests.size)
        assertEquals(1, judge.requests.size)
    }

    /** 问答、查信息、闲聊:不核对,不多一次模型调用,也不多一轮。 */
    @Test fun questionsAndLookupsAreNotChecked() = runTest {
        for (intent in listOf("discuss", "read", null)) {
            val main = FakeModel(answerReply("A4 比 B5 大一圈,记课堂笔记用 B5 更顺手。"))
            val judge = FakeModel()
            val end = loop(main, judge, intent).run("A4 和 B5 的本子哪个好用?")
            assertEquals("$intent", "A4 比 B5 大一圈,记课堂笔记用 B5 更顺手。", (end as TaskState.Succeeded).answer)
            assertEquals("$intent", 1, main.requests.size)
            assertEquals("$intent", 0, judge.requests.size)
        }
        // 只读任务动过手(打开 App 看了)也不核对
        val main = FakeModel(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""), answerReply("最近一单是 3 月 2 日的文具套装,已签收。"))
        val judge = FakeModel()
        loop(main, judge, "read").run("查一下淘宝最近一单到哪了")
        assertEquals(2, main.requests.size)
        assertEquals(0, judge.requests.size)
    }

    /** 用户插话(「先别买了」)之后、还没做新动作时的那段文字是在回应他,不核对(沿用结果核对的 userSpoke 口径)。 */
    @Test fun replyRightAfterTheUserSpokeIsNotChecked() = runTest {
        val inbox = ai.xianhuang.agent.core.run.RunInbox()
        val script = FakeModel(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""), answerReply("好的,先不买了,购物车里的 5 件给你留着。"))
        val main = object : ai.xianhuang.agent.core.model.ChatModel by script {
            override suspend fun complete(system: String, messages: List<ai.xianhuang.agent.core.model.Message>, tools: List<ai.xianhuang.agent.core.model.ToolSpec>): ModelReply {
                // 第一步的调用还没回来时用户插话
                if (script.requests.isEmpty()) inbox.steer("s1", "先别买了,就这样吧")
                return script.complete(system, messages, tools)
            }
        }
        val judge = FakeModel()
        val specs = FakeModel(answerReply("""{"intent":"act","goal":"在淘宝买齐一套文具","tier":"mid"}"""), repeatLast = true)
        val loop = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = specs, goalJudge = judge, reviewFinalAnswer = false)
        val end = loop.run(ai.xianhuang.agent.core.run.RunSpec(ai.xianhuang.agent.core.run.RunId("u"), "在淘宝买齐这套文具", "c"), inbox)
        assertEquals("好的,先不买了,购物车里的 5 件给你留着。", (end as TaskState.Succeeded).answer)
        assertTrue(texts(script, 1), "先别买了" in texts(script, 1))
        assertEquals(0, judge.requests.size)
    }

    // ── 中途顺口一问(0.7.3.16) ──

    private val original = TaskSpec(IntentGate.Intent.Act, "在淘宝买齐一套文具", doneCriteria = listOf("购物车里有整套文具"), skills = listOf("shop-order"))

    @Test fun sideQuestionKeepsTheWholeSpec() = runTest {
        val rewritten = """{"intent":"discuss","goal":"解释为什么要点这个","done_criteria":["解释了原因"],"side_question":true}"""
        val next = TaskSpecWriter(FakeModel(answerReply(rewritten))).update(original, "为什么要点这个?", "now")!!
        assertEquals(original.copy(sideQuestion = true), next)
        // 没标的照旧按插话改;本来就只是讨论的不受影响
        val changed = """{"intent":"act","goal":"在淘宝买一支笔","done_criteria":["购物车里有一支笔"]}"""
        assertEquals("在淘宝买一支笔", TaskSpecWriter(FakeModel(answerReply(changed))).update(original, "只买一支笔", "now")!!.goal)
        val talk = original.copy(intent = IntentGate.Intent.Discuss)
        assertEquals("解释为什么要点这个", TaskSpecWriter(FakeModel(answerReply(rewritten))).update(talk, "为什么?", "now")!!.goal)
    }

    /** 第一步动作做完时用户问了一句;[specReply] 是按插话更新目标说明的回复。返回结局和事件。 */
    private suspend fun askedMidway(specReply: String, main: FakeModel, judge: FakeModel): Pair<TaskState, List<RunEvent>> {
        val events = mutableListOf<RunEvent>()
        val writer = FakeModel(answerReply("""{"intent":"act","goal":"在淘宝买齐一套文具","tier":"mid"}"""), answerReply(specReply))
        val inbox = RunInbox()
        val sink = object : RunSink {
            override fun event(e: RunEvent) {
                events += e
                if (e is RunEvent.ToolResult && events.count { it is RunEvent.ToolResult } == 1) inbox.steer("m1", "为什么要点这个?")
            }
        }
        val loop = AgentLoop(main, toolDispatcher(FakeScreen()), "BASE", specJudge = writer, goalJudge = judge, reviewFinalAnswer = false, sink = sink)
        return loop.run(RunSpec(RunId("r"), "在淘宝买齐这套文具,办完为止", "c"), inbox) to events
    }

    @Test fun answeringASideQuestionDoesNotEndTheTask() = runTest {
        val main = FakeModel(
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("点它是为了打开搜索框。"),
            call("phone_launch_app", """{"package":"com.taobao.taobao"}"""),
            answerReply("7 件文具都加进购物车了,等你付款。"),
        )
        val (end, events) = askedMidway("""{"intent":"discuss","goal":"解释为什么要点这个","side_question":true}""", main,
            FakeModel(answerReply(missing), answerReply(achieved)))
        assertEquals("7 件文具都加进购物车了,等你付款。", (end as TaskState.Succeeded).answer)
        assertEquals(1, states(events, "task_spec_side_question").size)
        assertTrue(states(events, "task_spec_updated").isEmpty())
        assertEquals(1, states(events, "goal_not_met").size)
        assertTrue(states(events, "steer_report_nudge").isEmpty())
        assertTrue(texts(main, 1), "only ask about the work and change nothing" in texts(main, 1) && "在淘宝买齐一套文具" in texts(main, 1))
    }

    @Test fun callingItOffMidwayStillEnds() = runTest {
        val main = FakeModel(call("phone_launch_app", """{"package":"com.taobao.taobao"}"""), answerReply("好的,为什么要点这个先不说了,不买了。"))
        val (end, events) = askedMidway("""{"intent":"discuss","goal":"用户不买了"}""", main, FakeModel(answerReply(missing), repeatLast = true))
        assertEquals("好的,为什么要点这个先不说了,不买了。", (end as TaskState.Succeeded).answer)
        assertTrue(states(events, "goal_not_met").isEmpty())
    }
}
