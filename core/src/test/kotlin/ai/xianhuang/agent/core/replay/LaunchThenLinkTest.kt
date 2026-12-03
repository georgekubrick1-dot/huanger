package ai.xianhuang.agent.core.replay

import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.testing.TOOLS
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 0.7.1.2 scenes x4 美团:C 组回放的路线是「开美团 → 开美团搜索链接」,链接本身就会拉起 App,前一步只多等一次冷启动(约 5 秒)。
 * 录路线时紧挨着、同一个包的「开 App → 开链接」只留链接;别的 App、不紧挨着的不动。
 */
class LaunchThenLinkTest {
    private fun a(step: Int, tool: String, args: String) =
        RunEvent.ActionTarget(step.toLong(), step, tool, args, null, Anchors("p", emptyList()), Anchors("p", emptyList()), true, "c$step")
    private val launchMt = """{"package":"com.sankuai.meituan"}"""
    private val linkMt = """{"uri":"imeituan://www.meituan.com/search?q={keyword}","package":"com.sankuai.meituan","keyword":"喜茶"}"""

    @Test fun launchRightBeforeSamePackageLinkIsDropped() {
        val out = RouteRecorder.launchThenLink(listOf(a(1, "phone_launch_app", launchMt), a(2, "phone_open_link", linkMt)), TOOLS)
        assertEquals(listOf("phone_open_link"), out.map { it.tool })
    }

    @Test fun otherPackageOrNotAdjacentIsKept() {
        val other = listOf(a(1, "phone_launch_app", """{"package":"com.taobao.taobao"}"""), a(2, "phone_open_link", linkMt))
        assertEquals(2, RouteRecorder.launchThenLink(other, TOOLS).size)
        val gap = listOf(a(1, "phone_launch_app", launchMt), a(2, "phone_tap", """{"ref":"@e1"}"""), a(3, "phone_open_link", linkMt))
        assertEquals(3, RouteRecorder.launchThenLink(gap, TOOLS).size)
        val noPkg = listOf(a(1, "phone_launch_app", launchMt), a(2, "phone_open_link", """{"uri":"imeituan://x"}"""))
        assertEquals(2, RouteRecorder.launchThenLink(noPkg, TOOLS).size)
    }
}
