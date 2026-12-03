package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0721 回归(会话 467408fc):五段跨 App 比价,闲鱼段清一次搜索框要用户确认、京东段用户接手过一次,
 * 以前非动作事件照留给每一段,哪一段都被这两件事判成「要用户出手」,一条路线都没记下。
 */
class SegmentEventsTest {
    private fun anchors(pkg: String?, vararg t: String) = Anchors(pkg, t.toList())
    private val field = Selector("edit", "", "n:id/search", listOf(0, 100, 999, 200), 0)

    private fun seg(n: Int, pkg: String, at: Long) =
        RunEvent.State(at, RouteRecorder.SEGMENT_EVENT, "n=$n pkg=$pkg replay=false" + if (n == 1) " start" else "")

    private fun launch(at: Long, pkg: String) = listOf(
        RunEvent.ActionTarget(at, at.toInt(), "phone_launch_app", """{"package":"$pkg"}""", null, anchors(null), anchors(pkg, "首页", "搜索"), true, "l$at"),
        RunEvent.ToolResult(at, at.toInt(), "phone_launch_app", """{"ok":true}""", true, null, callId = "l$at"),
    )

    private fun type(at: Long, pkg: String) = listOf(
        RunEvent.ActionTarget(at, at.toInt(), "phone_type_text", """{"ref":"@e1","snapshotId":"s","text":"iPhone Duo 512G","pressEnter":true}""",
            field, anchors(pkg, "首页", "搜索"), anchors(pkg, "综合", "价格"), true, "t$at"),
        RunEvent.ToolResult(at, at.toInt(), "phone_type_text", """{"ok":true,"typed":15,"secret":false,"verification":"match"}""", true, null, callId = "t$at"),
    )

    private val events = buildList {
        add(RunEvent.TaskStarted(0, "去京东、拼多多看 iPhone Duo 512G 的价格", "m"))
        add(seg(1, "com.jingdong.app.mall", 10))
        addAll(launch(11, "com.jingdong.app.mall")); addAll(type(12, "com.jingdong.app.mall"))
        add(seg(2, "com.xunmeng.pinduoduo", 20))
        addAll(launch(21, "com.xunmeng.pinduoduo"))
        // 拼多多段:清搜索框要确认、用户接手一次
        add(RunEvent.Confirmation(22, "irreversible_delete", "搜索框旧词", null, null, "approved"))
        add(RunEvent.Takeover(23, "self", "complete", 1000, 1))
        addAll(type(24, "com.xunmeng.pinduoduo"))
        add(RunEvent.TaskEnded(30, "succeeded", "京东 ¥17999,拼多多 ¥16899"))
    }

    @Test fun aConfirmationInOneSegmentDoesNotSpoilTheOthers() {
        val first = RouteRecorder.segmentEvents(events, 1, listOf("com.jingdong.app.mall"))
        assertTrue(first.none { it is RunEvent.Confirmation || it is RunEvent.Takeover })
        assertTrue(first.first() is RunEvent.TaskStarted && first.last() is RunEvent.TaskEnded)
        val route = RouteRecorder.record("去京东看 iPhone Duo 512G 的价格", first, 99, TOOLS, allowAsk = true)
        assertNotNull("第 1 段应记下", route)
        assertEquals(listOf("com.jingdong.app.mall"), route!!.packages)
        // 要用户出手的那一段照旧不记
        val second = RouteRecorder.segmentEvents(events, 2, listOf("com.xunmeng.pinduoduo"))
        assertTrue(second.any { it is RunEvent.Confirmation })
        assertNull(RouteRecorder.record("拼多多看 iPhone Duo 512G 的价格", second, 99, TOOLS, allowAsk = true))
    }

    @Test fun toolResultsOfTheSegmentsOwnCallsAreKept() {
        val first = RouteRecorder.segmentEvents(events, 1, listOf("com.jingdong.app.mall"))
        val ids = first.filterIsInstance<RunEvent.ToolResult>().mapNotNull { it.callId }.toSet()
        assertEquals(setOf("l11", "t12"), ids)
    }

    /**
     * 2026-11-22 荣耀 1 档(honor-t1-xhs-city-q0-A-072357 → X2-073917):打开 App 那一下动作后的屏还读不到
     * (before、after 的 App 都是空),这一下没算进这一段,记下的路线从 App 里的点击起步;
     * 回放时 App 还没开,第 1 步就断(the foreground app is not com.xingin.xhs)。
     */
    @Test fun launchWithAnUnreadableScreenAfterItStillOpensTheSegment() {
        val xhs = "com.xingin.xhs"
        val tab = Selector("TextView", "同城", null, listOf(300, 60, 400, 110), 0)
        val run = buildList {
            add(RunEvent.TaskStarted(0, "小红书上看看同城页，最上面三篇笔记的标题是什么", "m"))
            add(seg(1, xhs, 10))
            add(RunEvent.ActionTarget(11, 1, "phone_launch_app", """{"package":"$xhs","reason":"打开小红书"}""", null, anchors(null), anchors(null), true, "l11"))
            add(RunEvent.ToolResult(11, 1, "phone_launch_app", """{"ok":true,"readable":false}""", true, null, callId = "l11"))
            add(RunEvent.ActionTarget(12, 2, "phone_tap", """{"ref":"@e5","snapshotId":"p1"}""", tab, anchors(xhs, "关注", "发现", "同城"), anchors(xhs, "同城", "附近"), true, "t12"))
            add(RunEvent.ToolResult(12, 2, "phone_tap", """{"ok":true,"changed":true}""", true, null, callId = "t12"))
            add(RunEvent.TaskEnded(30, "succeeded", "最上面三篇是 A、B、C"))
        }
        val mine = RouteRecorder.segmentEvents(run, 1, listOf(xhs))
        assertEquals(listOf("phone_launch_app", "phone_tap"), mine.filterIsInstance<RunEvent.ActionTarget>().map { it.tool })
        val route = RouteRecorder.record("小红书上看看同城页", mine, 99, TOOLS, allowAsk = true)
        assertNotNull(route)
        assertEquals("phone_launch_app", route!!.steps.first().tool)
        // 别的段的 App 那一下不算进来;不认识的包名也不算
        assertTrue(RouteRecorder.segmentEvents(run, 2, listOf("com.miui.notes")).none { it is RunEvent.ActionTarget })
    }
}
