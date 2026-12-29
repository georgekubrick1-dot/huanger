package ai.xianhuang.agent.core.agent

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.ModelReply
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.model.StopReason
import ai.xianhuang.agent.core.observation.ObsKind
import ai.xianhuang.agent.core.observation.Observation
import ai.xianhuang.agent.core.observation.Place
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolExecution
import ai.xianhuang.agent.core.tool.Verb
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private var seq = 0
private fun call(name: String, args: String = "{}") = Part.ToolCall("tp${++seq}", name, args)
private fun reply(vararg parts: Part) = ModelReply(parts.toList(), StopReason.ToolUse, null)
private fun finish(answer: String = "done") = ai.xianhuang.agent.core.testing.answerReply(answer)

class TaskProgressTest {
    @Test fun progressBlockMergesQuantityAndBoundaryWithoutLeakingIntoNarration() {
        val first = CompletionPlanBlock.extract("""
            <task_progress>{"criteria":["36 条都已保存"],"metric":{"name":"已保存","done":12,"total":36,"boundary":"第 12 条"},"complete":false}</task_progress>
            继续保存
        """.trimIndent())
        assertEquals("继续保存", first.text)
        assertTrue(first.errors.isEmpty())
        val plan = CompletionPlan().apply(first.updates.single())
        assertEquals(12, plan.metric?.done)
        assertFalse(plan.complete)
        val done = plan.apply(CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":36,"boundary":"第 36 条"}}</task_progress>""").updates.single())
        assertEquals(36, done.metric?.total)
        assertTrue(done.complete)
        assertEquals("已保存 · 36/36 · 第 36 条", done.metric?.state()?.display)
    }

    @Test fun explicitCompletionDoesNotRequireAMetric() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"criteria":["已回答目标"],"complete":true}</task_progress>完成""")
        val plan = CompletionPlan().apply(parsed.updates.single())
        assertTrue(plan.complete)
        assertNull(plan.metric)
        assertEquals("完成", parsed.text)
    }

    @Test fun malformedProgressIsRemovedAndReported() {
        val parsed = CompletionPlanBlock.extract("""<task_progress>{"metric":{"done":-1}}</task_progress>继续""")
        assertEquals("继续", parsed.text)
        assertTrue(parsed.updates.isEmpty())
        assertTrue(parsed.errors.isNotEmpty())
    }

    @Test fun incompleteBlockIsHiddenFromStreaming() {
        assertEquals("保存", CompletionPlanBlock.visible("保存<task_pro"))
        assertEquals("保存", CompletionPlanBlock.visible("保存<task_progress>{\"done\":"))
        assertEquals("前后", CompletionPlanBlock.visible("前<task_progress>{\"done\":1}</task_progress>后"))
        assertTrue(CompletionPlanBlock.extract("继续<task_progress>{\"done\":").errors.any { "unclosed" in it })
    }

    @Test fun onlyRealNewDataResetsTheStreak() {
        val tracker = NewDataTracker()
        fun seen(text: String, verb: Verb = Verb.Observe) = tracker.after(verb, exec(text))
        assertFalse(seen("第 1 条"))
        assertFalse(seen("第 1 条"))
        assertEquals(1, tracker.stale)
        assertFalse(seen("第 1 条", Verb.Tap)) // 非采集调用既不清零也不递增
        assertEquals(1, tracker.stale)
        assertFalse(seen("第 2 条", Verb.Scroll))
        assertEquals(0, tracker.stale)
        assertFalse(seen("第 2 条", Verb.Scroll))
        assertFalse(seen("第 2 条", Verb.Scroll))
        assertTrue(seen("第 2 条", Verb.Scroll))
    }

    /** 计数到了:先提醒收尾,模型照常回答(仍走独立核对),块不进历史。 */
    @Test fun reachedCountNudgesCloseoutAndAnswersNormally() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val m = FakeModel(
            reply(Part.Text("""<task_progress>{"metric":{"name":"已保存","done":2,"total":2}}</task_progress>保存最后一条"""), call("phone_observe")),
            finish(),
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("保存两条")
        ai.xianhuang.agent.core.testing.assertAnswered("done", end)
        assertEquals(2, m.requests.size)
        val last = m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>()
        assertTrue(last.none { "<task_progress>" in it.text })
        assertTrue(last.any { "More work, repeated checks or proof are not needed" in it.text && "已保存 · 2/2" in it.text })
        assertEquals(1, events.filterIsInstance<RunEvent.State>().count { it.name == "closeout_noticed" })
    }

    /** 提醒过还要接着操作:强制收尾,只给 end_not_done。 */
    @Test fun keepsWorkingAfterCloseoutNoticeIsForcedToFinish() = runTest {
        val m = FakeModel(
            reply(Part.Text("""<task_progress>{"metric":{"name":"已保存","done":2,"total":2}}</task_progress>"""), call("phone_observe")),
            reply(call("phone_observe")),
            finish(),
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE").run("保存两条")
        ai.xianhuang.agent.core.testing.assertAnswered("done", end)
        assertEquals(3, m.requests.size)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
    }

    /** 申报了采集进度后连续 3 次没读到新内容:停止翻页,给部分结果。 */
    @Test fun collectionWithoutNewDataStops() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val m = FakeModel(
            reply(Part.Text("""<task_progress>{"metric":{"name":"已收集","done":1,"boundary":"第 1 条"}}</task_progress>开始收集"""), call("phone_observe")),
            reply(call("phone_observe")),
            reply(call("phone_observe")),
            reply(call("phone_observe")),
            finish(),
        )
        val end = AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("收集记录")
        ai.xianhuang.agent.core.testing.assertAnswered("done", end)
        assertEquals(5, m.requests.size)
        assertEquals(listOf("end_not_done"), m.offeredTools.last())
        assertTrue(m.requests.last().flatMap { it.parts }.filterIsInstance<Part.Text>().any {
            "no new content" in it.text && "已收集 · 1 · 第 1 条" in it.text
        })
    }

    /** 没申报采集进度的任务不按「无新数据」停(等加载时连读同一屏归卡住检测管)。 */
    @Test fun noProgressBlockNoNewDataCloseout() = runTest {
        val events = mutableListOf<RunEvent>()
        val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }
        val m = FakeModel(reply(call("phone_observe")), reply(call("phone_observe")), reply(call("phone_observe")), reply(call("phone_observe")), finish())
        AgentLoop(m, toolDispatcher(FakeScreen()), "BASE", sink = sink).run("看看")
        assertTrue(events.filterIsInstance<RunEvent.State>().none { it.name == "no_new_data" })
    }

    @Test fun newResultsFromOtherToolsAlsoResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        // 命令跑出新结果、子 Agent 交回新成果:任务仍在推进,不能算进连续的采集重复
        assertFalse(tracker.after(Verb.RunCommand, exec("测试 1 通过")))
        assertEquals(0, tracker.stale)
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.SpawnAgent, exec("子 Agent:检查完成")))
        assertEquals(0, tracker.stale)
        // 重复的采集结果仍然累计
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertTrue(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(NewDataTracker.LIMIT, tracker.stale)
    }

    @Test fun repeatedResultsFromOtherToolsDoNotResetTheStreak() {
        val tracker = NewDataTracker()
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertFalse(tracker.after(Verb.Observe, exec("第 1 条")))
        assertEquals(1, tracker.stale)
        // 和上次一样的结果不是新进展:既不清零也不递增
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertEquals(1, tracker.stale)
        assertFalse(tracker.after(Verb.RunCommand, exec("同样的输出")))
        assertEquals(1, tracker.stale)
    }

    private fun exec(text: String) = ToolExecution(
        buildJsonObject { put("ok", true) },
        observations = listOf(Observation(ObsKind.Read, text, place = Place.app("example.app"))),
    )
}
