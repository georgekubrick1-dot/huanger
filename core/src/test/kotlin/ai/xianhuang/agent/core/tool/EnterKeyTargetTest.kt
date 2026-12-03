package ai.xianhuang.agent.core.tool

import ai.xianhuang.agent.core.assembly.toolDispatcher
import ai.xianhuang.agent.core.model.Part
import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.Verification
import ai.xianhuang.agent.core.vision.JvmTestImageOps
import ai.xianhuang.agent.core.vision.LocScreen
import ai.xianhuang.agent.core.vision.VisionService
import ai.xianhuang.agent.core.vision.says
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** 回车落在哪:先让输入框自己提交;按键会落到别的窗口的开关行上时不按(联想设置回车关 WLAN,0.6.12)。 */
class EnterKeyTargetTest {
    private val search = UiElement("@e89", "EditText", "电池", 200, 70, listOf(10, 50, 390, 90), null,
        clickable = true, editable = true, scrollable = false, focused = true)
    private val wlan = UiElement("@e4", "LinearLayout", "WLAN", 681, 77, listOf(403, 55, 960, 98), null,
        clickable = true, editable = false, scrollable = false, focused = true)

    private fun split(searchHasKeyFocus: Boolean) = ScreenSnapshot("s1", "com.android.settings", listOf(search, wlan), 1600, 2560,
        windows = listOf(
            UiWindowTree(1, "application", 0, "设置", "com.android.settings", false, searchHasKeyFocus,
                listOf(UiTreeNode("EditText", search.bounds, ref = "@e89", editable = true, focused = true))),
            UiWindowTree(2, "application", 1, "WLAN", "com.android.settings", true, !searchHasKeyFocus,
                listOf(UiTreeNode("LinearLayout", wlan.bounds, ref = "@e4", clickable = true, focused = true,
                    children = listOf(UiTreeNode("Switch", emptyList(), checkable = true, checked = true))))),
        ))

    private class Screen(val shot: ScreenSnapshot, val ime: ActionResult?) : ScreenPort by LocScreen(shot.elements) {
        val calls = mutableListOf<String>()
        override suspend fun snapshot() = shot
        override suspend fun peek() = shot
        override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult {
            calls += "type"; return ActionResult.Ok(changed = true, verification = Verification.MATCH)
        }
        override suspend fun imeEnter(): ActionResult? { calls += "ime"; return ime }
        override suspend fun pressKey(keyCode: Int): ActionResult { calls += "key $keyCode"; return ActionResult.Ok() }
    }

    private var seq = 0
    private fun call(name: String, args: String) = Part.ToolCall("t${++seq}", name, args)
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content
    private fun d(s: Screen) = toolDispatcher(s, vision = VisionService(says(), JvmTestImageOps))

    @Test fun pressEnterUsesTheFieldsOwnSubmit() = runTest {
        val s = Screen(split(searchHasKeyFocus = false), ime = ActionResult.Ok(changed = true))
        val r = d(s).execute(call("phone_type_text", """{"text":"电池","pressEnter":true}""")).content
        assertEquals(r.toString(), "true", r.s("pressedEnter"))
        assertEquals(listOf("type", "ime"), s.calls)
    }

    @Test fun pressEnterIsSkippedWhenTheKeyWouldHitTheSwitchRow() = runTest {
        val s = Screen(split(searchHasKeyFocus = false), ime = null)
        val r = d(s).execute(call("phone_type_text", """{"text":"电池","pressEnter":true}""")).content
        assertEquals(r.toString(), "false", r.s("pressedEnter"))
        assertEquals("true", r.s("enterSkipped"))
        assertFalse(s.calls.any { it.startsWith("key") })
    }

    @Test fun pressEnterStillWorksWhenTheSearchBoxHoldsKeyFocus() = runTest {
        val s = Screen(split(searchHasKeyFocus = true), ime = null)
        d(s).execute(call("phone_type_text", """{"text":"电池","pressEnter":true}"""))
        assertEquals(listOf("type", "ime", "key 66"), s.calls)
    }

    @Test fun bareEnterOnTheSwitchRowIsRefused() = runTest {
        val s = Screen(split(searchHasKeyFocus = false), ime = null)
        val r = d(s).execute(call("phone_press_key", """{"key":"KEYCODE_ENTER"}""")).content
        // 拦截判断先认出会拨开关、要确认,或者工具自己拒绝:都不能真的按下去
        assertFalse(r.toString(), s.calls.any { it.startsWith("key") })
    }
}
