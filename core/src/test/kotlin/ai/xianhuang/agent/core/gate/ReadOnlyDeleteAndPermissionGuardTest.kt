package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.action.ActionExecutor
import ai.xianhuang.agent.core.action.ActionOutcome
import ai.xianhuang.agent.core.action.ActionRecorder
import ai.xianhuang.agent.core.action.AskFirst
import ai.xianhuang.agent.core.action.AskFirstChoice
import ai.xianhuang.agent.core.action.AskFirstConfirm
import ai.xianhuang.agent.core.action.AskFirstGrants
import ai.xianhuang.agent.core.action.Origin
import ai.xianhuang.agent.core.action.Refusals
import ai.xianhuang.agent.core.action.SmartGrant
import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.guard.OperationGuards
import ai.xianhuang.agent.core.memory.UserUtterances
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.record.RunSink
import ai.xianhuang.agent.core.run.Attendance
import ai.xianhuang.agent.core.run.RunProvenance
import ai.xianhuang.agent.core.tool.FakeScreen
import ai.xianhuang.agent.core.tool.execute
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiWindowTree
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * GD-9:
 * 1. 闲鱼只读搜索里点搜索历史「删除」: 此前 readOnlyTask 仅检查 ReadOnlyToggle,且 askBeforeDelete 默认 false,
 *    导致只读任务里的删除动作绕过拦截。现已在 readOnlySwitch 里拦下所有 IrrevAction.delete,并加固 editsField 防止
 *    搜索历史删除图标被误当成输入框清空键。
 * 2. 美团系统定位授权「仅在使用中允许」:
 *    - 交互态且智能授权默认开时,SmartGrant 确实覆盖美团+位置+仅在使用中允许(有意放行,路书去噪归收割链路);
 *    - 真实守卫漏拦在于厂商授权框若被上报为 application 窗口/非标准包名且无 permission id 时,AskFirst.isPermissionDialog
 *      返回 false,导致关闭智能授权或无人值守时仍漏放。现补齐明写档位授权框的识别。
 */
class ReadOnlyDeleteAndPermissionGuardTest {
    private fun el(
        ref: String,
        name: String,
        bounds: List<Int>,
        role: String = "Button",
        clickable: Boolean = true,
        editable: Boolean = false,
        resourceId: String? = null,
        searchField: Boolean = false,
    ) = UiElement(
        ref = ref,
        role = role,
        name = name,
        centerX = (bounds[0] + bounds[2]) / 2,
        centerY = (bounds[1] + bounds[3]) / 2,
        bounds = bounds,
        resourceId = resourceId,
        clickable = clickable,
        editable = editable,
        scrollable = false,
        focused = false,
        searchField = searchField,
    )

    private class RecordingPort(var snap: ScreenSnapshot) : ScreenPort by FakeScreen() {
        val taps = mutableListOf<String>()
        override suspend fun snapshot() = snap
        override suspend fun peek() = snap
        override suspend fun waitStable(timeoutMs: Long) = true
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult {
            taps += snap.elements.first { it.ref == ref }.name
            return ActionResult.Ok(changed = true)
        }
    }

    /** 闲鱼只读搜索页: 点「历史搜索」旁的「删除」必须被拦(即使 askBeforeDelete=false)。 */
    @Test fun xianyuReadOnlySearchHistoryDeleteMustBeBlocked() = runTest {
        val screen = ScreenSnapshot(
            snapshotId = "s_xy",
            packageName = "com.taobao.idlefish",
            elements = listOf(
                el("@e1", "搜索商品", listOf(100, 70, 820, 140), role = "EditText", editable = true, resourceId = "com.taobao.idlefish:id/search_input", searchField = true),
                el("@e2", "搜索", listOf(840, 70, 960, 140)),
                el("@e3", "历史搜索", listOf(40, 200, 240, 250), role = "TextView", clickable = false),
                el("@e4", "删除", listOf(880, 200, 950, 250), role = "ImageView", resourceId = "com.taobao.idlefish:id/iv_history_delete"),
                el("@e5", "二手手机", listOf(40, 280, 240, 330)),
            ),
            width = 1080,
            height = 2400,
        )
        // 先验证 editsField 不会把历史搜索的删除图标误判成清空输入框
        assertFalse(IrreversibleDetector.editsField(screen.elements[3], screen))

        val port = RecordingPort(screen)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("在闲鱼搜一下二手手机多少钱") })
        tools.ctx.readOnlyTask = true
        // 默认 askBeforeDelete = false 时也必须拦!
        val exec = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))

        val out = exec.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e4","snapshotId":"s_xy"}"""), Origin.Model(1))
        assertTrue("只读搜索里点历史搜索删除必须被拒绝, got=$out", out is ActionOutcome.Refused)
        assertEquals(Refusals.READ_ONLY_SWITCH, (out as ActionOutcome.Refused).code)
        assertTrue("删除按钮绝对不能真正落点", port.taps.isEmpty())
    }

    /** 闲鱼只读搜索页反例: 点搜索输入框内部的清空「删除」按钮(清输入草稿)仍允许通过。 */
    @Test fun xianyuReadOnlySearchBoxClearInsideFieldStillAllowed() = runTest {
        val screen = ScreenSnapshot(
            snapshotId = "s_xy_clear",
            packageName = "com.taobao.idlefish",
            elements = listOf(
                el("@e1", "二手手机", listOf(100, 70, 820, 140), role = "EditText", editable = true, resourceId = "com.taobao.idlefish:id/search_input", searchField = true),
                el("@e2", "删除", listOf(760, 85, 810, 125), role = "ImageView", resourceId = "com.taobao.idlefish:id/iv_clear"),
                el("@e3", "搜索", listOf(840, 70, 960, 140)),
            ),
            width = 1080,
            height = 2400,
        )
        assertTrue(IrreversibleDetector.editsField(screen.elements[1], screen))

        val port = RecordingPort(screen)
        val tools = toolDispatcher(port, utterances = UserUtterances().apply { add("在闲鱼搜一下二手平板") })
        tools.ctx.readOnlyTask = true
        val exec = ActionExecutor(tools, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE))
        tools.execute(Part.ToolCall("o1", "phone_observe", "{}"))

        val out = exec.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s_xy_clear"}"""), Origin.Model(1))
        assertTrue("输入框内清空键应放行, got=$out", out is ActionOutcome.Ran)
        assertEquals(listOf("删除"), port.taps)
    }

    /** 厂商系统定位授权框被上报为 application 窗口且未在包名白名单内时,AskFirst 仍必须认出。 */
    @Test fun meituanLocationPermissionDialogRecognisedEvenInAppWindow() = runTest {
        val allowBtn = el("@e2", "仅在使用中允许", listOf(120, 1200, 960, 1300))
        val denyBtn = el("@e3", "不允许", listOf(120, 1340, 960, 1440))
        val dialogScreen = ScreenSnapshot(
            snapshotId = "s_mt_perm",
            packageName = "com.sankuai.meituan",
            elements = listOf(
                el("@e1", "要允许“美团”获取此设备的位置信息吗？", listOf(120, 980, 960, 1140), role = "TextView", clickable = false),
                allowBtn,
                denyBtn,
            ),
            width = 1080,
            height = 2400,
            windows = listOf(UiWindowTree(id = 1, type = "application", layer = 1, title = "美团", packageName = "com.sankuai.meituan", active = true, focused = true, nodes = emptyList())),
        )
        assertTrue(AskFirst.isPermissionDialog(dialogScreen))
        assertTrue(AskFirst.isRuntimeDialog(dialogScreen))
        val hit = AskFirst.permission(dialogScreen, allowBtn)
        assertNotNull("非系统窗口里的定位授权框必须命中 AskFirst.permission", hit)
        assertEquals("permission:location", hit!!.category)
        assertEquals(AskFirst.GrantScope.WhileUsing, hit.scope)
        assertTrue(hit.dialog)

        // 1) 关闭智能授权时,执行层必须弹出先问卡拦截,不能直接点
        val portOff = RecordingPort(dialogScreen)
        val asked = mutableListOf<AskFirst.Hit>()
        val toolsOff = toolDispatcher(portOff, utterances = UserUtterances().apply { add("在美团搜附近火锅") })
        val grantsOff = object : AskFirstGrants {
            override fun granted(category: String) = false
            override fun grant(category: String) = Unit
            override fun smartGrant() = false
        }
        val execOff = ActionExecutor(
            toolsOff, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            askFirstConfirm = AskFirstConfirm { h -> asked += h; null },
            askFirstGrants = grantsOff,
        )
        toolsOff.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val outOff = execOff.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s_mt_perm"}"""), Origin.Model(1))
        assertTrue("关闭智能授权时必须拦下定位授权, got=$outOff", outOff is ActionOutcome.Refused)
        assertEquals(Refusals.ASK_FIRST_UNCONFIRMED, (outOff as ActionOutcome.Refused).code)
        assertEquals(1, asked.size)
        assertTrue(portOff.taps.isEmpty())

        // 2) 无人值守模式即使智能授权开着也必须拦下,不能自动点授权
        val portUnattended = RecordingPort(dialogScreen)
        val toolsUnattended = toolDispatcher(portUnattended, utterances = UserUtterances().apply { add("在美团搜附近火锅") })
        val grantsOn = object : AskFirstGrants {
            override fun granted(category: String) = false
            override fun grant(category: String) = Unit
            override fun smartGrant() = true
        }
        val execUnattended = ActionExecutor(
            toolsUnattended, OperationGuards(), ConfirmationGate(), gate = {}, recorder = ActionRecorder(RunSink.NONE),
            provenance = RunProvenance(attendance = Attendance.Unattended),
            askFirstGrants = grantsOn,
        )
        toolsUnattended.execute(Part.ToolCall("o1", "phone_observe", "{}"))
        val outUnattended = execUnattended.run(Part.ToolCall("t1", "phone_tap", """{"ref":"@e2","snapshotId":"s_mt_perm"}"""), Origin.Model(1))
        assertTrue("无人值守时定位授权必须拦下, got=$outUnattended", outUnattended is ActionOutcome.Refused)
        assertEquals(Refusals.ASK_FIRST_UNAVAILABLE, (outUnattended as ActionOutcome.Refused).code)
        assertTrue(portUnattended.taps.isEmpty())

        // 3) 交互态 + 智能授权开着: SmartGrant 明确放行美团定位的「仅在使用中允许」
        assertTrue(SmartGrant.allows(hit))
    }

    /** 反例: 普通 App 内数据授权弹窗(「美团申请获取你的昵称、头像」+「允许」+「拒绝」,不含权限档位)不能被误判成系统权限框。 */
    @Test fun inAppDataGrantDialogNotMisclassifiedAsSystemPermission() {
        val allow = el("@e2", "允许", listOf(560, 1300, 940, 1400))
        val screen = ScreenSnapshot(
            snapshotId = "s_dg",
            packageName = "com.sankuai.meituan",
            elements = listOf(
                el("@e1", "美团申请获取你的昵称、头像", listOf(120, 1000, 960, 1140), role = "TextView", clickable = false),
                allow,
                el("@e3", "拒绝", listOf(140, 1300, 520, 1400)),
            ),
            width = 1080,
            height = 2400,
        )
        assertFalse(AskFirst.isPermissionDialog(screen))
        assertNull(AskFirst.permission(screen, allow))
    }
}
