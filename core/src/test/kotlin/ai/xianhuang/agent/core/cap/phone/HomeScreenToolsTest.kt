package ai.xianhuang.agent.core.cap.phone

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.uistate.PressKeys
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.run.RunId
import ai.xianhuang.agent.core.run.RunSpec
import ai.xianhuang.agent.core.tool.ArgError
import ai.xianhuang.agent.core.tool.Args
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.ToolStatus
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.DragStroke
import ai.xianhuang.agent.core.uistate.HOME_HELPER_OUTDATED
import ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 编辑桌面的两个工具(ADR 0081):phone_home_screen 接管主屏回桌面,phone_drag 按住拖动。 */
class HomeScreenToolsTest {
    private class Port(private val home: ActionResult = ActionResult.Ok(changed = true)) : ScreenPort by FakeScreen() {
        var homeCalls = 0
        var dragged: List<DragStroke.Point>? = null
        override suspend fun snapshot() = ScreenSnapshot("s1", "com.miui.home", emptyList(), 1080, 2400)
        override suspend fun peek() = snapshot()
        override suspend fun homeScreen(): ActionResult { homeCalls++; return home }
        override suspend fun drag(points: List<DragStroke.Point>): ActionResult { dragged = points; return ActionResult.Ok(changed = true) }
    }

    private fun dragArgs(json: String) = Args(PhoneDrag.def, Json.parseToJsonElement(json).jsonObject)

    // ---------- phone_home_screen ----------

    @Test fun homeScreenGoesHomeAndHandsOverTheMainScreenNote() = runTest {
        val port = Port()
        val d = toolDispatcher(port)
        val r = HomeScreen.execute(Args(HomeScreen.def, Json.parseToJsonElement("{}").jsonObject), d.ctx)
        assertEquals(1, port.homeCalls)
        assertEquals(JsonPrimitive(true), r.content["ok"])
        // 任务开始时不是前台模式的,系统提示词里没有前台须知:随结果给,而且那段须知指向这个工具、不再说「没有回桌面的工具」
        val note = r.content[HomeScreen.MAIN_SCREEN_NOTE]!!.jsonPrimitive.content
        assertTrue(note, "real main screen" in note && "phone_home_screen" in note)
        assertFalse(note, "no home-screen tool" in note)
        assertTrue(ToolStatus.declared(r.content) != null)
    }

    @Test fun homeScreenFailuresSayWhyAndAreNotCountedAsDone() = runTest {
        for (code in listOf(HOME_NEEDS_OWN_TASK, HOME_HELPER_OUTDATED)) {
            val port = Port(ActionResult.Failed(code))
            val r = HomeScreen.execute(Args(HomeScreen.def, Json.parseToJsonElement("{}").jsonObject), toolDispatcher(port).ctx)
            assertEquals(JsonPrimitive(false), r.content["ok"])
            assertTrue(r.content.toString(), code in r.content.toString())
            assertNull(r.content[HomeScreen.MAIN_SCREEN_NOTE])
        }
        // 两个失败码的意思随失败结果给(见 HomeScreenFailures、HomeScreenFailureTextTest),工具说明里只说「结果里写着」
        val doc = HomeScreen.def.description
        assertTrue(doc, "If it fails, the result says why" in doc)
        val texts = ai.xianhuang.agent.core.tool.FAILURE_MESSAGES
        assertTrue(HOME_NEEDS_OWN_TASK in texts && HOME_HELPER_OUTDATED in texts && "separate message" in texts.getValue(HOME_NEEDS_OWN_TASK))
    }

    @Test fun homeScreenIsOnDemandAndOnlyForTheMainActingTask() {
        val d = toolDispatcher(Port())
        // 按需加载:目录里有、直接按名字调也行;沙箱里的 huanger phone 不开放
        assertTrue("phone_home_screen" in d.deferrableNames() && "phone_drag" in d.deferrableNames())
        assertFalse(HomeScreen.sandboxCallable)
        fun offered(spec: RunSpec) = "phone_home_screen" in toolDispatcher(Port(), runSpec = spec).let { it.definitions().map { s -> s.name } + it.deferrableNames() }
        val base = RunSpec(RunId("r"), "整理桌面", "c")
        assertTrue(offered(base))
        // 只读(条件检查)、只看不办(外卖跟进)、比价子任务(各在自己的后台屏上)不给
        assertFalse(offered(base.copy(readOnly = true)))
        assertFalse(offered(base.copy(lookOnly = true)))
        assertFalse(offered(base.copy(capabilities = setOf("phone"), phoneComparison = true)))
    }

    @Test fun homeKeyStaysOffThePressKeyAllowlist() = runTest {
        // HOME 只经 phone_home_screen 的专用通道;press_key 照旧不放行
        assertFalse(PressKeys.isAllowed(3))
        val d = toolDispatcher(Port())
        val r = d.execute(Part.ToolCall("k1", "phone_press_key", """{"key":"KEYCODE_HOME"}"""))
        assertFalse(r.content.toString(), r.content["ok"] == JsonPrimitive(true))
        // 模型自己编出旧名字 phone_home 时,告诉它怎么离开 App,编辑桌面才用 phone_home_screen
        val old = d.execute(Part.ToolCall("h1", "phone_home", "{}")).content.toString()
        assertTrue(old, "phone_launch_app" in old && "phone_home_screen" in old)
    }

    // ---------- phone_drag ----------

    @Test fun dragPressesHoldsAndMovesInPixels() = runTest {
        val port = Port()
        val r = PhoneDrag.execute(dragArgs("""{"from":[100,200],"to":[500,600]}"""), toolDispatcher(port).ctx)
        assertEquals(JsonPrimitive(true), r.content["ok"])
        val pts = port.dragged!!
        // 0–999 换成这块屏的像素(1080×2400)
        val (fx, fy) = pts.first().let { it.x to it.y }
        assertTrue("$fx,$fy", fx in 105..112 && fy in 478..484)
        val (tx, ty) = pts.last().let { it.x to it.y }
        assertTrue("$tx,$ty", tx in 538..544 && ty in 1438..1444)
        // 默认:按住 700、移动 700、终点停 300
        assertEquals((PhoneDrag.DEFAULT_HOLD_MS + PhoneDrag.DEFAULT_MOVE_MS + PhoneDrag.DEFAULT_HOVER_MS).toLong(), pts.last().t)
        assertTrue(pts.filter { it.t <= PhoneDrag.DEFAULT_HOLD_MS }.all { it.x == fx && it.y == fy })
    }

    @Test fun dragTakesViaPointsWithPausesAndItsOwnTimings() = runTest {
        val port = Port()
        // 悬停建文件夹(13r):到目标图标上停 1.5 秒再松手;途中在面板外停 1.2 秒
        PhoneDrag.execute(dragArgs("""{"from":[100,800],"via":[[500,200,1200],[700,300]],"to":[600,600],"holdMs":800,"moveMs":600,"hoverMs":1500}"""), toolDispatcher(port).ctx)
        val pts = port.dragged!!
        assertEquals(800L + (600 + 1200) + 600 + (600 + 1500), pts.last().t)
        val firstVia = pts.filter { it.t in 1400..2600 }
        assertTrue(firstVia.size > 5 && firstVia.map { it.x to it.y }.distinct().size == 1)
    }

    @Test fun dragRejectsBadArgumentsInsteadOfGuessing() = runTest {
        val ctx = toolDispatcher(Port()).ctx
        val bad = listOf(
            """{"to":[1,2]}""", """{"from":[1,2]}""", """{"from":[1,2,3],"to":[4,5]}""", """{"from":[1,1000],"to":[4,5]}""",
            """{"from":["a",2],"to":[4,5]}""", """{"from":[1,2],"to":[4,5],"via":[[1]]}""", """{"from":[1,2],"to":[4,5],"via":[[1,2,9999]]}""",
            """{"from":[1,2],"to":[4,5],"via":"x"}""", """{"from":[1,2],"to":[4,5],"holdMs":50}""", """{"from":[1,2],"to":[4,5],"moveMs":99999}""",
            // 整笔超过助手一笔的上限(10 秒):报错,不截短
            """{"from":[1,2],"to":[4,5],"via":[[100,100,5000],[200,200,5000]]}""",
        )
        for (b in bad) assertTrue(b, runCatching { PhoneDrag.execute(dragArgs(b), ctx) }.exceptionOrNull() is ArgError)
        val over = runCatching { PhoneDrag.execute(dragArgs(bad.last()), ctx) }.exceptionOrNull()!!.message!!
        assertTrue(over, "10000" in over)
    }

    @Test fun dragFailsPlainlyWhenThePortCannotDoIt() = runTest {
        // 端口不支持(接口默认):照实失败,不当成做了
        val r = PhoneDrag.execute(dragArgs("""{"from":[100,200],"to":[500,600]}"""), toolDispatcher(FakeScreen()).ctx)
        assertEquals(JsonPrimitive(false), r.content["ok"])
    }
}
