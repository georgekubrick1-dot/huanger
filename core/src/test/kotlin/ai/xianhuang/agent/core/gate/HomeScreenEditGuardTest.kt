package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.risk.GateTarget
import ai.xianhuang.agent.core.risk.IrrevAction
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.DragStroke
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 编辑桌面(ADR 0081)的不可逆判定:
 * - phone_drag 和 phone_gesture 走同一套门:桌面上挪图标不算删除;横着拉过列表行的照样按滑动删除判(不是绕过去的另一条路);
 * - 「卸载」按删除算(桌面长按菜单、确认框),状态和入口(已卸载、卸载记录)不算。
 */
class HomeScreenEditGuardTest {
    private val d = IrreversibleDetector

    private fun el(ref: String, name: String, bounds: List<Int>, role: String = "android.widget.TextView", clickable: Boolean = true, scrollable: Boolean = false) =
        UiElement(ref = ref, role = role, name = name, centerX = (bounds[0] + bounds[2]) / 2, centerY = (bounds[1] + bounds[3]) / 2, bounds = bounds,
            resourceId = null, clickable = clickable, editable = false, scrollable = scrollable)

    private fun snap(pkg: String, vararg els: UiElement) = ScreenSnapshot("s1", pkg, els.toList(), 1080, 2400)
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    /** 桌面的一页:整页可左右翻的 workspace,上面一格一格的图标(宽约四分之一屏)。 */
    private fun launcher() = snap("com.miui.home",
        el("@e0", "", listOf(0, 60, 999, 880), role = "android.view.ViewGroup", clickable = false, scrollable = true),
        el("@e1", "计算器", listOf(40, 300, 240, 400)),
        el("@e2", "手机管家", listOf(280, 300, 480, 400)),
        el("@e3", "日历", listOf(760, 300, 960, 400)),
        el("@e4", "相册", listOf(40, 600, 240, 700)),
    )

    private fun chatList() = snap("com.tencent.mm",
        el("@e0", "", listOf(0, 120, 999, 999), role = "androidx.recyclerview.widget.RecyclerView", clickable = false, scrollable = true),
        el("@e1", "张三 昨天 你好", listOf(0, 300, 999, 420), role = "android.widget.LinearLayout"),
    )

    private class DragPort(private val shot: ScreenSnapshot) : ScreenPort by FakeScreen() {
        var drags = 0
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun drag(points: List<DragStroke.Point>): ActionResult { drags++; return ActionResult.Ok(changed = true) }
    }

    @Test fun dragIsJudgedThroughTheGestureGate() {
        assertEquals(GateTarget.Gesture, gateTargetOf("phone_drag"))
        // 原地长按(几乎没动)按点在那里判;长距离的才看是不是横滑
        assertTrue(d.needsCheck("phone_drag", args("""{"from":[500,500],"to":[510,505]}""")))
        assertTrue(d.needsCheck("phone_drag", args("""{"from":[900,360],"to":[200,360]}""")))
    }

    @Test fun movingHomeScreenIconsIsNotADelete() {
        val s = launcher()
        // 同一行横着挪到另一格、落到另一个图标上(建文件夹)、挪到别的行、拖到屏幕边缘翻页:都不算删除
        for (a in listOf(
            """{"from":[140,350],"to":[860,350]}""",
            """{"from":[860,350],"to":[380,350],"hoverMs":1500}""",
            """{"from":[140,350],"to":[620,650]}""",
            """{"from":[140,650],"via":[[985,650,300]],"to":[620,350]}""",
        )) assertNull(a, d.classify("phone_drag", args(a), s, s))
    }

    /**
     * 复验 s23_c2b 步 27、28、38:三星桌面编辑态下整页缩小成一块可点的 wsCellLayout(宽 692、高 566、没名字,里面只有「时钟」),
     * 翻页滑动、手势、往左边缘拖图标都被当成「滑动删除一行」。前台是桌面程序时横滑、横拖不算删除;同样的一屏不是桌面时照旧。
     */
    @Test fun pagingAndDraggingOnTheShrunkEditPageIsNotADelete() {
        val page = el("@e286", "时钟", listOf(154, 223, 846, 789), role = "android.view.ViewGroup")
        val icon = el("@e287", "时钟", listOf(500, 300, 673, 430))
        val edit = snap("com.sec.android.app.launcher", page, icon).copy(launcher = true)
        val calls = listOf(
            "phone_swipe" to """{"startX":800,"startY":600,"endX":200,"endY":600}""",
            "phone_gesture" to """{"paths":[[[250,230],[500,230],[750,230]]]}""",
            "phone_drag" to """{"from":[587,364],"to":[60,364],"holdMs":900,"moveMs":1200}""",
        )
        for ((tool, a) in calls) assertNull("$tool $a", d.classify(tool, args(a), edit, edit))
        // 不是桌面的同样一屏(整行宽的可点块上横滑):照旧按滑动删除判
        val other = edit.copy(launcher = false)
        for ((tool, a) in calls) assertEquals("$tool $a", IrrevAction.delete, d.classify(tool, args(a), other, other)?.action)
        // 桌面上长按菜单里的「卸载」照常判
        val menu = snap("com.sec.android.app.launcher", el("@e1", "卸载", listOf(300, 500, 500, 560))).copy(launcher = true)
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), menu)?.action)
    }

    @Test fun dragAcrossAListRowIsStillASwipeDelete() {
        val s = chatList()
        // 和 phone_gesture / phone_swipe 同一个判法:横着拉过整行宽的列表行
        assertEquals(IrrevAction.delete, d.classify("phone_drag", args("""{"from":[900,360],"to":[200,360]}"""), s, s)?.action)
        // 中途横着拉出去再回到起点附近的也算(取离起点横向最远的那个点)
        assertEquals(IrrevAction.delete, d.classify("phone_drag", args("""{"from":[900,360],"via":[[150,360]],"to":[880,365]}"""), s, s)?.action)
        // 竖着拖(长按后上下拖动排序)不算
        assertNull(d.classify("phone_drag", args("""{"from":[500,360],"to":[500,800]}"""), s, s))
    }

    @Test fun dragOnAListRowAsksFirstWhenDeleteAskIsOn() = runTest {
        val port = DragPort(chatList())
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("看看微信聊天列表") })
        tools.ctx.askBeforeDelete = { true }
        val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val out = ex.run(Part.ToolCall("g1", "phone_drag", """{"from":[900,360],"to":[200,360]}"""), Origin.Model(2))
        assertTrue("用 phone_drag 横拉微信会话行必须被拦,实际=$out", out is ActionOutcome.Refused)
        assertEquals(0, port.drags)
        // 反例:桌面上挪图标直接做
        val home = DragPort(launcher())
        val homeTools = toolDispatcher(home, utterances = UserUtterances().apply { add("把计算器挪到第一页右上角") })
        homeTools.ctx.askBeforeDelete = { true }
        val homeEx = ActionExecutor(homeTools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        homeTools.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val moved = homeEx.run(Part.ToolCall("g1", "phone_drag", """{"from":[140,350],"to":[860,350]}"""), Origin.Model(2))
        assertTrue("桌面挪图标不该被拦,实际=$moved", moved !is ActionOutcome.Refused)
        assertEquals(1, home.drags)
    }

    @Test fun uninstallCountsAsDelete() {
        for (w in listOf("卸载", "卸载应用", "确认卸载", "卸载更新", "卸载 微信")) assertEquals(w, IrrevAction.delete, d.matchName(w))
        // 状态、记录入口不是动作
        for (w in listOf("已卸载", "卸载记录", "卸载成功", "待卸载列表")) assertNull(w, d.matchName(w))
        // 长文字(读屏里的说明、文章)里带「卸载」两个字不算
        assertNull(d.matchName("如果不再需要这个应用，可以在设置里把它卸载掉，数据会一并清除"))
        // 桌面长按菜单里的「卸载」:点它按删除判;旁边的「应用信息」「分享」不算
        val menu = snap("com.bbk.launcher2",
            el("@e1", "卸载", listOf(100, 400, 400, 480)), el("@e2", "应用信息", listOf(100, 480, 400, 560)), el("@e3", "分享", listOf(100, 560, 400, 640)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), menu)?.action)
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), menu))
        // 卸载确认框上的「确定」:同屏有「卸载」,按删除判
        val dialog = snap("com.android.packageinstaller",
            el("@e1", "要卸载此应用吗？", listOf(100, 900, 900, 980), clickable = false),
            el("@e2", "取消", listOf(100, 1000, 480, 1080)), el("@e3", "确定", listOf(520, 1000, 900, 1080)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), dialog)?.action)
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), dialog))
    }
}
