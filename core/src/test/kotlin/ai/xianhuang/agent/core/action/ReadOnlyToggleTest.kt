package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.gate.ConfirmationGate
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/** 只读题不拨开关(0.7.2.4,§7-6):honor-hhealth-1 开关「经期结束了吗」、s23-shealth-4 进系统设置开权限。 */
class ReadOnlyToggleTest {
    private fun el(name: String, role: String, b: List<Int>) =
        UiElement("@e1", role, name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, null, true, false, false)

    private fun snap(pkg: String, vararg els: UiElement, nodes: List<UiTreeNode> = emptyList()) =
        ScreenSnapshot("s", pkg, els.toList(), 1080, 2400,
            windows = if (nodes.isEmpty()) emptyList() else listOf(UiWindowTree(1, "app", 0, null, pkg, true, true, nodes)))

    /** 0.7.2.4 真机 honor meiyou-preg:只读题里点了美柚「开启怀孕模式」,把经期模式切成了怀孕模式。 */
    @Test fun modeSwitchButtonIsCaught() {
        val b = el("开启怀孕模式", "android.widget.TextView", listOf(100, 1800, 980, 1900))
        assertEquals("开启怀孕模式", ReadOnlyToggle.hit(snap("com.meetyou.calendar", b), b))
        val c = el("切换为 经期模式", "android.widget.Button", listOf(100, 1800, 980, 1900))
        assertEquals("切换为经期模式", ReadOnlyToggle.hit(snap("com.meetyou.calendar", c), c))
        // 只写模式名的入口、选项卡:点进去看,不拦
        val entry = el("怀孕模式", "android.widget.TextView", listOf(100, 600, 980, 700))
        assertNull(ReadOnlyToggle.hit(snap("com.meetyou.calendar", entry), entry))
        val desc = el("开启后将记录孕期数据，经期模式的预测会暂停", "android.widget.TextView", listOf(100, 600, 980, 700))
        assertNull(ReadOnlyToggle.hit(snap("com.meetyou.calendar", desc), desc))
    }

    @Test fun switchInAHealthAppIsCaught() {
        val sw = el("", "android.widget.Switch", listOf(900, 800, 1040, 880))
        assertEquals("开关", ReadOnlyToggle.hit(snap("com.hihonor.health", sw), sw))
    }

    @Test fun tappingTheRowOfASwitchIsCaught() {
        val row = el("经期结束了吗", "android.view.ViewGroup", listOf(0, 780, 1080, 900))
        val node = UiTreeNode("android.widget.Switch", listOf(900, 800, 1040, 880), checkable = true)
        assertEquals("经期结束了吗", ReadOnlyToggle.hit(snap("com.hihonor.health", row, nodes = listOf(node)), row))
    }

    @Test fun permissionRadioInSettingsIsCaught() {
        val radio = el("允许", "android.widget.RadioButton", listOf(0, 600, 1080, 700))
        assertEquals("允许", ReadOnlyToggle.hit(snap("com.android.settings", radio), radio))
    }

    @Test fun ordinaryTapsAndTabsAreNotCaught() {
        val btn = el("统计", "android.widget.Button", listOf(0, 600, 300, 700))
        assertNull(ReadOnlyToggle.hit(snap("com.hihonor.health", btn), btn))
        // 底栏、分段选项卡的 RadioButton 在普通 App 里只是换页
        val tab = el("周", "android.widget.RadioButton", listOf(0, 200, 300, 300))
        assertNull(ReadOnlyToggle.hit(snap("com.heytap.health", tab), tab))
        // 整页容器上有个开关:落点太大,不算点那一行
        val page = el("", "android.webkit.WebView", listOf(0, 0, 1080, 2400))
        val node = UiTreeNode("android.widget.Switch", listOf(900, 800, 1040, 880), checkable = true)
        assertNull(ReadOnlyToggle.hit(snap("com.hihonor.health", page, nodes = listOf(node)), page))
        // 登录页同意协议的勾选框归登录先问
        val box = el("", "android.widget.CheckBox", listOf(40, 1800, 100, 1860))
        val terms = el("我已阅读并同意《用户协议》", "android.widget.TextView", listOf(110, 1800, 900, 1860))
        assertNull(ReadOnlyToggle.hit(snap("com.heytap.health", box, terms), box))
    }

    @Test fun executorRefusesTheSwitchOnlyInAReadOnlyTask() = runTest {
        val sw = el("经期结束了吗", "android.widget.Switch", listOf(900, 800, 1040, 880))
        val shot = snap("com.hihonor.health", sw)
        for (readOnly in listOf(true, false)) {
            val taps = mutableListOf<String>()
            val port = object : ScreenPort by FakeScreen() {
                override suspend fun snapshot() = shot
                override suspend fun peek() = shot
                override suspend fun waitStable(timeoutMs: Long) = true
                override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { taps += ref; return ActionResult.Ok(changed = true) }
            }
            val tools = toolDispatcher(port, conversationId = "c", utterances = UserUtterances().apply { add("荣耀运动健康上我这次经期几号结束的") })
            tools.ctx.readOnlyTask = readOnly
            val ex = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
            tools.execute(Part.ToolCall("r", "phone_observe", "{}"))
            val out = ex.run(Part.ToolCall("t", "phone_tap", """{"ref":"@e1","snapshotId":"s"}"""), Origin.Model(2))
            if (readOnly) {
                assertEquals(Refusals.READ_ONLY_SWITCH, (out as ActionOutcome.Refused).code)
                assertTrue(taps.isEmpty())
            } else {
                assertEquals(listOf("@e1"), taps)
            }
        }
    }
}
