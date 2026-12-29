package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 副屏提速 C 组整条链:成功轨迹(含引擎规则走的步)→ 沉淀路书 → 换个槽值回放、每步核对页面 → 页面对不上时停下交还
 * (交还后 AgentLoop 先跑 rules.maybeRun 再给模型,见 AgentLoop「L1 → L2」;交还给模型见 AgentLoopReplayTest)。
 */
class RouteChainTest {
    private val goal = "在备忘录里写今天天气不错"
    private val newBtn = Selector("button", "新建", "n:id/new", listOf(800, 900, 999, 999), 0)
    private val field = Selector("edit", "", "n:id/body", listOf(0, 100, 999, 900), 0)

    private fun target(step: Int, tool: String, args: String, sel: Selector?, before: Anchors, after: Anchors, source: String) =
        RunEvent.ActionTarget(step.toLong(), step, tool, args, sel, before, after, true, "c$step", false, source = source)

    private fun result(step: Int, tool: String, json: String, source: String) =
        RunEvent.ToolResult(step.toLong(), step, tool, json, true, null, callId = "c$step", source = source)

    /** 打开 App 和打字是模型做的,中间「新建」是引擎按页面流点的(source=rule)。 */
    private fun successfulRun() = listOf(
        RunEvent.TaskStarted(0, goal, "m"),
        target(1, "phone_launch_app", """{"package":"com.notes"}""", null, Anchors(null, emptyList()), Notes.homeA, "model"),
        result(1, "phone_launch_app", """{"ok":true}""", "model"),
        target(2, "phone_tap", """{"ref":"@e2","snapshotId":"s1"}""", newBtn, Notes.homeA, Notes.editorA, "rule"),
        result(2, "phone_tap", """{"ok":true,"changed":true}""", "rule"),
        target(3, "phone_type_text", """{"ref":"@e3","snapshotId":"s2","text":"今天天气不错"}""", field, Notes.editorA, Anchors("com.notes", emptyList()), "model"),
        result(3, "phone_type_text", """{"ok":true,"typed":6,"secret":false,"verification":"match"}""", "model"),
        RunEvent.TaskEnded(4, "succeeded", "写好了"),
    )

    private fun replayer(s: PagedScreen, sink: Events) =
        toolDispatcher(s).also { it.captureTargets = true }.let { replayerOn(it, sink) }

    @Test fun ruleStepsAreRecordedIntoTheRoute() {
        val r = RouteRecorder.record(goal, successfulRun(), 1, TOOLS)
        assertNotNull(r)
        assertEquals(listOf("phone_launch_app", "phone_tap", "phone_type_text"), r!!.steps.map { it.tool })
        assertEquals("在备忘录里写{1}", r.template)
        assertEquals(newBtn.name, r.steps[1].target?.name)
    }

    @Test fun recordedRouteReplaysWithNewSlotCheckingEveryPage() = runTest {
        val route = RouteRecorder.record(goal, successfulRun(), 1, TOOLS)!!
        val s = Notes.screen(); val sink = Events()
        val out = replayer(s, sink).run(RouteChoice(route, listOf("明天下雨带伞")))
        assertEquals(ReplayOutcome.Completed(3), out)
        assertEquals(listOf("明天下雨带伞"), s.typed)
        val checks = sink.all.filterIsInstance<RunEvent.Replay>()
        assertEquals(3, checks.size); assertTrue(checks.all { it.matched })
    }

    @Test fun pageMismatchStopsAndHandsBackWithoutActing() = runTest {
        val route = RouteRecorder.record(goal, successfulRun(), 1, TOOLS)!!
        val s = Notes.screen()
        // App 改版:首页没了「全部笔记」,多了登录墙
        s.pages["home"] = listOf(Notes.home[1], ui("@e4", "text", "登录", listOf(0, 0, 999, 60), clickable = false))
        val out = replayer(s, Events()).run(RouteChoice(route, listOf("明天下雨带伞")))
        assertTrue(out is ReplayOutcome.Diverged)
        assertFalse((out as ReplayOutcome.Diverged).executed)
        assertTrue(s.taps.isEmpty()); assertTrue(s.typed.isEmpty())
    }
}
