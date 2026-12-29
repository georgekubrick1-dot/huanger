package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.prompt.Feedback
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C-6 回归测试: inlineScreen 开启且工具带 showsScreenAfter 时,LaunchApp 不得在 App 首帧渲染前
 * 用单次 peek() 抢先写顶层 readable=false 与 unreadable_window 提示;统一交由 withScreen() 轮询后判定。
 */
class LaunchAppReadableTest {
    private fun screen(pkg: String, unreadable: Boolean, elements: List<UiElement>): ScreenSnapshot =
        ScreenSnapshot(
            snapshotId = if (unreadable) "u1" else "r1",
            packageName = if (unreadable) null else pkg,
            elements = elements,
            width = 1080,
            height = 2400,
            unreadableApp = if (unreadable) pkg else null,
        )

    @Test fun inlineScreenLaunchDoesNotStampPrematureReadableFalse() = runTest {
        val pkg = "com.autonavi.minimap"
        val ready = screen(pkg, unreadable = false, elements = listOf(
            UiElement("@e1", "button", "查找地点", 500, 300, listOf(100, 200, 900, 400), null, true, false, false),
        ))
        val booting = screen(pkg, unreadable = true, elements = emptyList())
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Ok(changed = true)
            override suspend fun peek(): ScreenSnapshot = booting
            override suspend fun snapshot(): ScreenSnapshot = ready
        }
        val d = toolDispatcher(port, inlineScreen = true)
        val res = d.execute(Part.ToolCall("c1", "phone_launch_app", """{"package":"$pkg"}""")).content
        assertTrue(res.toString(), res["ok"]!!.jsonPrimitive.boolean)
        // 顶层绝不能残留伪 readable=false 与 unreadable_window 提示
        assertNull("must not stamp top-level readable=false when inlineScreen handles screen polling", res["readable"])
        assertFalse(res["hint"]?.jsonPrimitive?.content.orEmpty().contains("cannot be read"))
        val attached = res["screen"]!!.jsonObject
        assertNull(attached["readable"])
        assertEquals(1, attached["elements"]!!.jsonArray.size)
    }

    /** 0.7.3.20 vivo 抖音冷启动:打开那一步的最后一眼窗口还没报上来,在这一步里等到了就不说读不到;一直没来才说,而且不说连接坏了。 */
    @Test fun aLaunchWaitsForTheWindowThatIsNotUpYet() = runTest {
        val pkg = "com.ss.android.ugc.aweme"
        val ready = screen(pkg, unreadable = false, elements = listOf(
            UiElement("@e1", "button", "首页", 500, 300, listOf(100, 200, 900, 400), null, true, false, false),
        ))
        val booting = screen(pkg, unreadable = true, elements = emptyList()).copy(accessibilityBlind = true, windowPending = true)
        class Port(val comes: Boolean) : ScreenPort by FakeScreen() {
            var up = false
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Ok(changed = true)
            override suspend fun peek(): ScreenSnapshot = if (up) ready else booting
            override suspend fun snapshot(): ScreenSnapshot = peek()
            override suspend fun awaitWindow(): Boolean { up = comes; return comes }
        }
        suspend fun launch(p: Port) = toolDispatcher(p, inlineScreen = false).execute(Part.ToolCall("c1", "phone_launch_app", """{"package":"$pkg"}""")).content
        val came = launch(Port(comes = true))
        assertNull(came.toString(), came["readable"])
        val never = launch(Port(comes = false))
        assertEquals(false, never["readable"]!!.jsonPrimitive.boolean)
        assertTrue(never.toString(), Feedback.format("unreadable_window.pending", "app" to pkg) in never["hint"]!!.jsonPrimitive.content)
    }

    @Test fun nonInlineLaunchStillReportsUnreadableWhenWindowUnreadable() = runTest {
        val pkg = "com.secure.bank"
        val booting = screen(pkg, unreadable = true, elements = emptyList())
        val port = object : ScreenPort by FakeScreen() {
            override suspend fun openApp(packageName: String, cold: Boolean): ActionResult = ActionResult.Ok(changed = true)
            override suspend fun peek(): ScreenSnapshot = booting
            override suspend fun snapshot(): ScreenSnapshot = booting
        }
        val d = toolDispatcher(port, inlineScreen = false)
        val res = d.execute(Part.ToolCall("c1", "phone_launch_app", """{"package":"$pkg"}""")).content
        assertTrue(res["ok"]!!.jsonPrimitive.boolean)
        assertEquals(false, res["readable"]!!.jsonPrimitive.boolean)
        assertTrue(res["hint"]!!.jsonPrimitive.content.contains(pkg))
    }
}
