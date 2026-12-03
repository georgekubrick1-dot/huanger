package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 只读的「点几下读数」路线(副屏提速 S1 美柚):点的底栏「我」碰巧在原话「告诉我…」里出现一次,
 * 以前当成原话里的私有片段,固定词核查(至少 2 字)不过,整条作废。单字和常见导航词不和原话比对;
 * 原话里的人名、手机号照旧整条不记。
 */
class RouteNavLabelTest {
    private val pkg = "com.lingan.seeyou"
    private val home = Anchors(pkg, listOf("美柚", "记录"))
    private val mine = Anchors(pkg, listOf("经期设置", "周期28天，经期5天"))
    private val record = Anchors(pkg, listOf("分析", "11月"))

    private fun tap(step: Int, name: String, before: Anchors, after: Anchors, role: String = "TextView") = listOf(
        RunEvent.ActionTarget(step.toLong(), step, "phone_tap", """{"ref":"@e$step","snapshotId":"s$step"}""",
            Selector(role, name, "x:id/t$step", listOf(0, 900, 200, 999), 0), before, after, true, "c$step", false, source = "rule"),
        RunEvent.ToolResult(step.toLong(), step, "phone_tap", """{"ok":true,"changed":true}""", true, null, callId = "c$step", source = "rule"),
    )

    private fun run(goal: String, vararg taps: List<RunEvent>) = listOf(
        RunEvent.TaskStarted(0, goal, "m"),
        RunEvent.ActionTarget(1, 1, "phone_launch_app", """{"package":"$pkg"}""", null, Anchors(null, emptyList()), home, true, "c1", false),
        RunEvent.ToolResult(1, 1, "phone_launch_app", """{"ok":true}""", true, null, callId = "c1"),
    ) + taps.flatMap { it } + RunEvent.TaskEnded(99, "succeeded", "11月3日，28天")

    @Test fun singleCharTabInGoalKeepsTheRoute() {
        val goal = "打开美柚，告诉我最近一次经期是哪天开始的，月经周期是多少天。只看，不要新增、修改或删除任何记录"
        val r = RouteRecorder.record(goal, run(goal, tap(2, "我", home, mine), tap(3, "记录", mine, record), tap(4, "分析", record, record)), 1, TOOLS)
        assertNotNull("「我」「记录」是导航词,不该让路线作废", r)
        assertEquals(4, r!!.steps.size)
        assertEquals(0, r.slots)
        assertEquals(listOf("我", "记录"), r.steps.drop(1).take(2).map { it.target?.name })
    }

    @Test fun navLabelRule() {
        assertTrue(RouteRecorder.isNavLabel("我"))
        assertTrue(!RouteRecorder.isNavLabel("写"))
        assertTrue(RouteRecorder.isNavLabel(" 首页 "))
        assertTrue(!RouteRecorder.isNavLabel("经期设置"))
        assertTrue(!RouteRecorder.isNavLabel("张三"))
    }

    /** 人名、手机号这类原话里的私有片段(出现两次绑不成槽,只能按名字认)照旧整条不记;导航词放行不影响它们。 */
    @Test fun personNameOrPhoneInGoalStillVoidsTheRoute() {
        val byName = "打开美柚，告诉我张三最近一次经期，再告诉张三一声"
        assertNull(RouteRecorder.record(byName, run(byName, tap(2, "我", home, mine), tap(3, "张三", mine, record)), 1, TOOLS))
        val byPhone = "打开美柚，查13800138000的经期，结果发到13800138000"
        assertNull(RouteRecorder.record(byPhone, run(byPhone, tap(2, "我", home, mine), tap(3, "13800138000", mine, record)), 1, TOOLS))
    }
}

/** 真机轨迹(PLD110 美柚 mB2-3,规则点「我」→「记录」→分析→周期变化→所有记录)能记成路线。 */
class RouteNavLabelRealRunTest {
    @org.junit.Ignore("开源版不带这项测试依赖的内容(第三方 App 的知识、规则、录屏数据或内部工具)") @Test fun meiyouRealRunRecords() {
        val evs = javaClass.getResourceAsStream("/replay/s1-meiyou-mB2-3.events.jsonl")!!.bufferedReader().readLines()
            .filter { it.isNotBlank() }.mapNotNull { runCatching { RunEvent.decode(it) }.getOrNull() }
        val goal = (evs.first { it is RunEvent.TaskStarted } as RunEvent.TaskStarted).goal
        val r = RouteRecorder.record(goal, evs, 1, TOOLS, allowAsk = true)
        assertNotNull(r)
        assertTrue(r!!.steps.any { it.target?.name == "我" })
    }
}
