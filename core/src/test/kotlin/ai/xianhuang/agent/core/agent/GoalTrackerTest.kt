package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.testing.FakeBiz
import ai.xianhuang.agent.core.tool.FakeScreen
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private var goalSeq = 0
private fun gcall(name: String) = Part.ToolCall("g${++goalSeq}", name, "{}")
private fun tools(vararg c: Part.ToolCall) = ModelReply(c.toList(), StopReason.ToolUse, null)
private fun call(name: String) = gcall(name)
private fun finish(answer: String) = ai.xianhuang.agent.core.testing.answerReply(answer)

class GoalTrackerTest {
    @Test fun rememberedRecipientPreferenceReachesTheIndependentCompletionCheck() = runTest {
        val model = FakeModel(finish("""{"status":"missing","missing":"没有遵守女朋友不要香菜的偏好"}"""))
        val tracker = GoalTracker(model)
        tracker.start(emptyList(), "给女朋友点晚饭")
        tracker.userMemory = "女朋友不要香菜"
        assertTrue(tracker.check("选好了", emptyList(), "订单备注：多放香菜") is GoalTracker.Verdict.Missing)
        val input = model.requests.single().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(input, "女朋友不要香菜" in input && "Later explicit user requests override" in input)
        assertFalse(tracker.requests.contains("女朋友不要香菜"))
    }
    @Test fun parsesVerdicts() {
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.parse("""{"status":"achieved"}"""))
        assertEquals(GoalTracker.Verdict.Stop, GoalTracker.parse("ok {\"status\":\"stop\"}"))
        assertEquals(GoalTracker.Verdict.Missing("还没下单"), GoalTracker.parse("""{"status":"missing","missing":"还没下单"}"""))
        // 说差了什么却没写:放行
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.parse("""{"status":"missing"}"""))
        assertEquals(null, GoalTracker.parse("看不懂"))
    }

    @Test fun goalGrowsWithTheTopic() {
        val g = GoalTracker(FakeModel())
        g.start(listOf("帮我找附近的火锅"), "要人均 100 以内的")
        g.add("要能订座")
        g.add("要能订座")
        assertEquals("- 帮我找附近的火锅\n- 要人均 100 以内的\n- 要能订座", g.goal)
    }

    @Test fun missingPushesBackAtMostTwice() = runTest {
        val judge = FakeModel(*Array(5) { finish("""{"status":"missing","missing":"还没下单"}""") })
        val g = GoalTracker(judge)
        g.start(emptyList(), "点一份外卖")
        assertTrue(g.check("选好了", emptyList()) is GoalTracker.Verdict.Missing)
        assertTrue(g.check("选好了", emptyList()) is GoalTracker.Verdict.Missing)
        assertEquals(GoalTracker.Verdict.Achieved, g.check("选好了", emptyList()))
        assertEquals(2, g.pushbacks)
    }

    @Test fun loopKeepsGoingWhenGoalNotMet() = runTest {
        fun selection(facts: String) = ModelReply(listOf(Part.ToolCall("result-$facts", "check_results",
            """{"results":[{"facts":"$facts"}],"status":"ready"}""")), StopReason.ToolUse, null)
        // 结果核对只管推荐闲晃业务实体的任务(0.6.16):这里先搜店,从那一步起要求核对
        val main = FakeModel(
            tools(call(FakeBiz.SHOPS_SEARCH)),
            selection("找到了店"),
            tools(call("phone_list_apps")),
            selection("楼外楼人均99"),
            finish("推荐楼外楼"),
        )
        val judge = FakeModel(finish("""{"status":"missing","missing":"还没下单"}"""), finish("""{"status":"achieved"}"""))
        val loop = AgentLoop(main, FakeBiz.dispatcher(), "BASE", goalJudge = judge)
        val end = loop.run("推荐一家人均100以内的店")
        assertTrue("$end", end is TaskState.Succeeded && "推荐楼外楼" in (end as TaskState.Succeeded).answer)
        val notes = main.requests[2].flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.content }
        assertTrue(notes.any { "还没下单" in it })
        val checked = judge.requests.flatMap { it }.flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(checked, "<results>" in checked)
        assertFalse(checked, "<answer>" in checked)
        assertFalse(checked, "推荐楼外楼" in checked)
    }

    @Test fun stepLimitDeliversVerifiedPartialOperationsWithoutFailure() = runTest {
        val selection = ModelReply(listOf(Part.ToolCall("partial", "check_results",
            """{"results":[{"facts":"楼外楼人均99"}],"status":"partial","gap":"尚未完成第二项操作"}""")), StopReason.ToolUse, null)
        val main = FakeModel(tools(call(FakeBiz.SHOPS_SEARCH)), selection, finish("找到楼外楼，第二家还没找到。"))
        val judge = FakeModel(finish("""{"status":"achieved"}"""))
        val loop = AgentLoop(main, FakeBiz.dispatcher(), "BASE", maxSteps = 1, goalJudge = judge, reviewFinalAnswer = false)
        val end = loop.run("推荐两家西湖边的店")
        assertTrue("$end", end is TaskState.Succeeded)
        val checked = judge.requests.flatten().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(checked, "<results>" in checked && "尚未完成第二项操作" in checked)
        assertFalse(checked, "<answer>" in checked)
    }

    @Test fun partialWorkCannotBypassResultCheckWithFailureTool() = runTest {
        val failure = ModelReply(listOf(Part.ToolCall("give-up", "end_not_done", """{"message":"已完成一项，还有一项没完成"}""")), StopReason.ToolUse, null)
        val selection = ModelReply(listOf(Part.ToolCall("partial", "check_results",
            """{"results":[{"facts":"楼外楼人均99"}],"status":"partial","gap":"另一家未找到"}""")), StopReason.ToolUse, null)
        val main = FakeModel(tools(call(FakeBiz.SHOPS_SEARCH)), failure, selection, finish("找到楼外楼，另一家未找到。"))
        val judge = FakeModel(finish("""{"status":"achieved"}"""))
        val end = AgentLoop(main, FakeBiz.dispatcher(), "BASE", goalJudge = judge, reviewFinalAnswer = false).run("推荐两家店")
        assertTrue("$end", end is TaskState.Succeeded)
        assertEquals(1, judge.requests.size)
    }

    @Test fun criteriaJudgedOneByOne() {
        val crit = listOf("列出全部有票车次", "新单已出票", "写明净差额")
        val r = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"unmet","note":"只看到 16:00 之前"},{"id":2,"status":"met"},{"id":3,"status":"needs-user","note":"等你选车次"}]}""", crit)!!
        assertEquals(listOf(GoalTracker.Status.Unmet, GoalTracker.Status.Met, GoalTracker.Status.NeedsUser), r.map { it.status })
        assertEquals(GoalTracker.Verdict.Missing("只看到 16:00 之前"), GoalTracker.aggregate(r, progressed = true))
        // 上一轮没有进展:不再退回「还差」,先问用户
        assertEquals(GoalTracker.Verdict.NeedsUser("等你选车次"), GoalTracker.aggregate(r, progressed = false))
        val done = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"met"},{"id":2,"status":"impossible","note":"已售罄"}]}""", crit.take(2))!!
        assertEquals(GoalTracker.Verdict.Impossible("已售罄"), GoalTracker.aggregate(done, progressed = true))
    }

    /** 2026-11-08 口径:下单只差付款、叫车只差点呼叫算达成,两份核对提示词都写着;逐条判 met 时交出,不再追问。 */
    @Test fun lastTapLeftToUserCountsAsAchieved() = runTest {
        for (p in listOf(GoalTracker.PROMPT, GoalTracker.CRITERIA_PROMPT)) {
            assertTrue(GoalTracker.LAST_TAP_RULE in p)
            for (k in listOf("payment", "确认呼叫", "确认订单", "pickup point")) assertTrue(k, k in p)
        }
        val crit = listOf("下单到收银台", "叫好车")
        val r = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"met","note":"只差付款"},{"id":2,"status":"met","note":"只差点确认呼叫"}]}""", crit)!!
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.aggregate(r, progressed = true))
        val g = GoalTracker(FakeModel(finish("""{"status":"achieved"}""")))
        g.start(emptyList(), "帮我点一份外卖")
        assertEquals(GoalTracker.Verdict.Achieved, g.check("已下单到收银台,等你付款", listOf("phone_tap「提交订单」")))
        assertEquals(0, g.pushbacks)
        // 还没选上车点:还差,接着做
        val ride = GoalTracker(FakeModel(finish("""{"status":"missing","missing":"还没选上车点"}""")))
        ride.start(emptyList(), "叫个快车去虹桥站")
        assertEquals(GoalTracker.Verdict.Missing("还没选上车点"), ride.check("打开了滴滴", emptyList()))
    }

    @Test fun pushbacksFollowTier() = runTest {
        val judge = FakeModel(*Array(5) { finish("""{"criteria":[{"id":1,"status":"unmet","note":"没看全"}]}""") })
        val g = GoalTracker(judge, maxPushbacks = Tier.Quick.pushbacks)
        g.criteria = listOf("列表看全")
        g.start(emptyList(), "查车次")
        assertTrue(g.check("有三趟", emptyList(), "G1 14:00") is GoalTracker.Verdict.Missing)
        assertEquals(GoalTracker.Verdict.Achieved, g.check("有三趟", emptyList()))
        assertEquals("0/1", g.summary())
        // 核对依据里带着实际读到的原文
        val input = judge.requests.first().flatMap { it.parts }.filterIsInstance<Part.Text>().joinToString { it.text }
        assertTrue(input.contains("<read>\nG1 14:00"))
    }
    /** vivo Y37 回归:用户选「先给我京东和天猫的对比就行」后,比价技能的完成标准不再按「至少 3 个平台」逼着去拼多多登录。 */
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun narrowedScopeIsNotPushedBackToMorePlatforms() {
        assertTrue("用户缩小了范围" in GoalTracker.CRITERIA_PROMPT)
        assertTrue("先给我京东和天猫的对比就行" in GoalTracker.CRITERIA_PROMPT)
        val skill = javaClass.getResource("/skills/price-compare/SKILL.md")!!.readText()
        assertFalse("至少 3 个平台" in skill)
        assertTrue("用户点名的平台" in skill)
        val crit = listOf("用户点名的平台都按同一规格读到到手价", "推荐写明理由")
        val r = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"met","note":"用户缩小了范围"},{"id":2,"status":"met"}]}""", crit)!!
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.aggregate(r, progressed = true))
    }

    /**
     * 桌面编辑复验(13r_c2b、s23_c2a):用户在卡上选了「先停下，我自己看看桌面」「我自己来拖」,模型照着收尾,核对器却按原目标判「还差」
     * 把它推回去接着动手。后来的话叫停了、或说自己来:剩下的不算没办成(dropped),不退回,也不计入「几条达成」。
     */
    @Test fun droppedByUserIsNotPushedBack() {
        assertTrue("先停下" in GoalTracker.CRITERIA_PROMPT && "\"dropped\"" in GoalTracker.CRITERIA_PROMPT)
        assertTrue("我自己来" in GoalTracker.PROMPT)
        val crit = listOf("「笔记」在第 3 页", "第 1 页不再有「笔记」")
        val r = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"dropped","note":"用户说先停下"},{"id":2,"status":"met"}]}""", crit)!!
        assertEquals(listOf(GoalTracker.Status.NotAsked, GoalTracker.Status.Met), r.map { it.status })
        assertEquals(GoalTracker.Verdict.Achieved, GoalTracker.aggregate(r, progressed = true))
        // 没叫停的照旧:还差就退回
        val open = GoalTracker.parseCriteria("""{"criteria":[{"id":1,"status":"unmet","note":"还在第 4 页"},{"id":2,"status":"met"}]}""", crit)!!
        assertTrue(GoalTracker.aggregate(open, progressed = true) is GoalTracker.Verdict.Missing)
    }
}
