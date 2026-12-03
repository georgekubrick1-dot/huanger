package ai.xianhuang.agent.core.action

import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunEvent
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiStates
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.assembly.toolDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val ROW = listOf(0, 300, 999, 380)
private val SWITCH = listOf(820, 310, 980, 370)

/** 一行「限制广告追踪」:左边是文字(整行能点),右边是开关;另有一个点进下一页的「隐私」。 */
private fun settingsPage(pkg: String = "com.android.settings", checked: Boolean = false, tree: Boolean = true, id: String = "s1") = ScreenSnapshot(
    id, pkg,
    listOf(
        UiElement("@e1", "LinearLayout", "限制广告追踪", 500, 340, ROW, null, clickable = true, editable = false, scrollable = false),
        UiElement("@e2", "Switch", "", 900, 340, SWITCH, null, clickable = true, editable = false, scrollable = false,
            states = if (checked) setOf(UiStates.CHECKED) else emptySet()),
        UiElement("@e3", "TextView", "隐私", 500, 500, listOf(0, 460, 999, 540), null, clickable = true, editable = false, scrollable = false),
    ),
    1080, 2400,
    windows = if (!tree) emptyList() else listOf(UiWindowTree(1, "application", 0, null, pkg, true, true, listOf(
        UiTreeNode("LinearLayout", ROW, "@e1", text = "限制广告追踪", clickable = true, children = listOf(
            UiTreeNode("Switch", SWITCH, "@e2", checkable = true, checked = checked),
        )),
        UiTreeNode("TextView", listOf(0, 460, 999, 540), "@e3", text = "隐私", clickable = true),
    ))),
)

class SettingToggleTest {
    @Test fun findsTheSwitchWhetherTheRowOrTheSwitchIsTapped() {
        val s = settingsPage()
        val row = SettingToggle.find(s, s.elements[0])!!
        assertEquals(SettingToggle.Hit("限制广告追踪", false, "com.android.settings"), row)
        assertTrue(row.turnsOn)
        // 点开关本身:名字取同一行左边的文字
        assertEquals("限制广告追踪", SettingToggle.find(s, s.elements[1])!!.label)
        // 没有窗口树时按元素表的角色和状态认
        val flat = settingsPage(checked = true, tree = false)
        assertEquals(SettingToggle.Hit("限制广告追踪", true, "com.android.settings"), SettingToggle.find(flat, flat.elements[0]))
        assertEquals(true, SettingToggle.stateOf(flat, "限制广告追踪"))
    }

    @Test fun ordinaryTapsAreNotSettingChanges() {
        val s = settingsPage()
        // 点进下一页
        assertNull(SettingToggle.find(s, s.elements[2]))
        // 普通 App 里一模一样的开关也不算(只拦系统设置一类的包)
        val app = settingsPage(pkg = "com.example.shop")
        assertNull(SettingToggle.find(app, app.elements[0]))
        assertTrue(SettingToggle.isSettings("com.miui.securitycenter"))
        assertTrue(SettingToggle.isSettings("com.vendor.settings"))
        assertFalse(SettingToggle.isSettings("com.tencent.mm"))
    }

    @Test fun finalStateKeepsTheFirstBeforeAndTheLastAfter() {
        val changes = listOf(
            SettingChange("限制广告追踪", "com.android.settings", before = false, after = true),
            SettingChange("蓝牙", "com.android.settings", before = true, after = false),
            SettingChange("限制广告追踪", "com.android.settings", before = true, after = false),
        )
        assertEquals(listOf("「限制广告追踪」: off -> off", "「蓝牙」: on -> off"), SettingToggle.finalStates(changes).map { it.line() })
        assertEquals("「蓝牙」: on -> unknown", SettingChange("蓝牙", "p", true).line())
    }
}

/** 系统设置页:点了开关,开关就翻过来。 */
private class Settings(pkg: String = "com.android.settings") : ScreenPort by FakeScreen() {
    val taps = mutableListOf<String>()
    var checked = false
    private val pkg = pkg
    private var reads = 0
    override suspend fun snapshot() = settingsPage(pkg, checked, id = "s${++reads}")
    override suspend fun peek() = settingsPage(pkg, checked)
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
        taps += ref
        if (ref != "@e3") checked = !checked
        return ActionResult.Ok(changed = true)
    }
}

private class Asker(var active: Boolean = true, var answer: Boolean? = true) : SettingConfirm {
    val asked = mutableListOf<SettingToggle.Hit>()
    override fun active() = active
    override suspend fun ask(hit: SettingToggle.Hit): Boolean? { asked += hit; return answer }
}

/** 照别人的路书做时:拨系统开关先问,点进下一页、普通 App 的点击都不问。 */
class SettingConfirmTest {
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }

    private lateinit var tools: ai.xianhuang.agent.core.tool.ToolDispatcher

    private suspend fun setup(screen: Settings, asker: Asker): ActionExecutor {
        tools = toolDispatcher(screen)
        tools.captureTargets = true
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        return ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(sink), settingConfirm = asker,
            // 这里测路书的拨开关卡:先问用户关卡按「以后都允许」放行(它自己的测试在 AskFirstTest)
            askFirstGrants = ALL_GRANTED)
    }

    private fun tap(ref: String, id: String = "c1", snap: String = "s1") = Part.ToolCall(id, "phone_tap", """{"ref":"$ref","snapshotId":"$snap"}""")

    @Test fun declinedSwitchIsNotTapped() = runTest {
        val s = Settings(); val asker = Asker(answer = false)
        val out = setup(s, asker).run(tap("@e1"), Origin.Model(1))
        out as ActionOutcome.Refused
        assertEquals(Refusals.SETTING_DECLINED, out.code)
        assertEquals("on", (out.content["to"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertTrue(s.taps.isEmpty())
        assertEquals(listOf("限制广告追踪"), asker.asked.map { it.label })
    }

    @Test fun agreedSwitchRunsAndIsNotAskedAgainAndIsRecorded() = runTest {
        val s = Settings(); val asker = Asker(answer = true)
        val ex = setup(s, asker)
        assertTrue(ex.run(tap("@e2"), Origin.Model(1)) is ActionOutcome.Ran)
        assertEquals(listOf("@e2"), s.taps)
        // 运行记录里记下拨的是哪个开关、拨之前和之后
        val t = events.filterIsInstance<RunEvent.ActionTarget>().single()
        assertEquals(SettingChange("限制广告追踪", "com.android.settings", before = false, after = true), t.setting)
        // 再拨回去是另一个方向:要再问
        asker.answer = false
        tools.execute(Part.ToolCall("o2", "phone_observe", "{}"))
        assertTrue(ex.run(tap("@e2", "c2", "s2"), Origin.Model(2)) is ActionOutcome.Refused)
        assertEquals(2, asker.asked.size)
    }

    @Test fun ordinaryTapsAndOwnRoutesAreNotAsked() = runTest {
        // 设置里点进下一页
        val s = Settings(); val asker = Asker()
        assertTrue(setup(s, asker).run(tap("@e3"), Origin.Model(1)) is ActionOutcome.Ran)
        // 普通 App 里的开关
        val app = Settings("com.example.shop")
        assertTrue(setup(app, asker).run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Ran)
        // 没在用别人的路书(自己的路线、没有路书)
        val own = Settings(); asker.active = false
        assertTrue(setup(own, asker).run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Ran)
        assertTrue(asker.asked.isEmpty())
        assertEquals(listOf("@e1"), own.taps)
    }

    @Test fun unansweredSwitchIsHeldAndTheReplayStops() = runTest {
        val s = Settings(); val asker = Asker(answer = null)
        val ex = setup(s, asker)
        val out = ex.run(tap("@e1"), Origin.Replay)
        assertEquals(Refusals.SETTING_UNCONFIRMED, (out as ActionOutcome.Refused).code)
        assertTrue(s.taps.isEmpty())
    }
}

/** 开关已经是用户要的样子:不点,告诉模型如实汇报;方向说不准时照常点。 */
class SettingAlreadyTest {
    private lateinit var tools: ai.xianhuang.agent.core.tool.ToolDispatcher
    private val events = mutableListOf<RunEvent>()
    private val sink = object : RunSink { override fun event(e: RunEvent) { events += e } }

    private suspend fun setup(screen: Settings, vararg said: String): ActionExecutor {
        tools = toolDispatcher(screen)
        tools.captureTargets = true
        tools.execute(Part.ToolCall("o", "phone_observe", "{}"))
        return ActionExecutor(tools, OperationGuards(), null, gate = {}, recorder = ActionRecorder(sink), requests = { said.toList() },
            askFirstGrants = ALL_GRANTED)
    }

    private fun tap(ref: String) = Part.ToolCall("c1", "phone_tap", """{"ref":"$ref","snapshotId":"s1"}""")

    @Test fun switchAlreadyAsWantedIsNotTapped() = runTest {
        for (ref in listOf("@e1", "@e2")) {
            val s = Settings().apply { checked = true }
            val out = setup(s, "打开限制广告追踪").run(tap(ref), Origin.Model(1))
            out as ActionOutcome.Refused
            assertEquals(Refusals.SETTING_ALREADY, out.code)
            assertEquals("on", (out.content["state"] as kotlinx.serialization.json.JsonPrimitive).content)
            assertTrue((out.content["message"] as kotlinx.serialization.json.JsonPrimitive).content.contains("限制广告追踪"))
            assertTrue(s.taps.isEmpty())
        }
        // 关着、用户要关:一样不点
        val off = Settings()
        assertTrue(setup(off, "帮我把限制广告追踪关掉").run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Refused)
        assertTrue(off.taps.isEmpty())
        assertTrue(events.any { it is RunEvent.State && it.name == Refusals.SETTING_ALREADY })
    }

    @Test fun tapsWhenTheDirectionIsWrongOrUnclear() = runTest {
        // 关着、用户要开:照常拨
        val wrong = Settings()
        assertTrue(setup(wrong, "打开限制广告追踪").run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Ran)
        assertEquals(listOf("@e1"), wrong.taps)
        // 说的是效果(反向开关)、只是问问、前后说法相反、没点名:都不拦
        for (said in listOf(listOf("关掉个性化广告"), listOf("限制广告追踪开了吗"), listOf("打开限制广告追踪", "算了,关闭限制广告追踪"), listOf("打开蓝牙"))) {
            val s = Settings().apply { checked = true }
            assertTrue(said.toString(), setup(s, *said.toTypedArray()).run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Ran)
            assertEquals(listOf("@e1"), s.taps)
        }
        // 普通 App 里的开关不管
        val app = Settings("com.example.shop").apply { checked = true }
        assertTrue(setup(app, "打开限制广告追踪").run(tap("@e1"), Origin.Model(1)) is ActionOutcome.Ran)
    }

    @Test fun replayCountsTheStepAsDoneWithoutTapping() = runTest {
        val s = Settings().apply { checked = true }
        val out = setup(s, "打开限制广告追踪").run(tap("@e1"), Origin.Replay)
        assertEquals(Refusals.SETTING_ALREADY, (out as ActionOutcome.Refused).code)
        assertTrue(s.taps.isEmpty())
    }
}

/** 先问用户关卡全部放行(只测别的逻辑时用)。 */
internal val ALL_GRANTED = object : AskFirstGrants {
    override fun granted(category: String) = true
    override fun grant(category: String) {}
}
