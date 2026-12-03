package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.uistate.KeyTarget
import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import ai.xianhuang.agent.core.uistate.UiTreeNode
import ai.xianhuang.agent.core.uistate.UiWindowTree
import ai.xianhuang.agent.core.uistate.keyTarget
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 联想平板设置分两栏:左栏搜索框打了「电池」,系统按键焦点还在右栏的 WLAN 行(里面有开关)。
 * 回车按焦点窗口落在 WLAN 行上,把 Wi‑Fi 关了(dm0611-lenovo-r1 settings-battery-level_v1,0.6.12)。
 */
class KeyTargetTest {
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private val search = UiElement("@e89", "EditText", "电池", 200, 70, listOf(10, 50, 390, 90), "android:id/search_src_text",
        clickable = true, editable = true, scrollable = false, focused = true)
    private val wlanRow = UiElement("@e4", "LinearLayout", "WLAN", 681, 77, listOf(403, 55, 960, 98), null,
        clickable = true, editable = false, scrollable = false, focused = true)

    private fun lenovo(rightFocused: Boolean = true, leftFocused: Boolean = false) = ScreenSnapshot(
        "s1", "com.android.settings", listOf(search, wlanRow), 1600, 2560,
        windows = listOf(
            UiWindowTree(1, "application", 0, "设置", "com.android.settings", active = false, focused = leftFocused,
                nodes = listOf(UiTreeNode("EditText", search.bounds, ref = "@e89", editable = true, focused = true))),
            UiWindowTree(2, "application", 1, "WLAN", "com.android.settings", active = true, focused = rightFocused,
                nodes = listOf(UiTreeNode("LinearLayout", wlanRow.bounds, ref = "@e4", clickable = true, focused = true,
                    children = listOf(UiTreeNode("Switch", emptyList(), checkable = true, checked = true))))),
        ),
    )

    @Test fun keyLandsOnTheFocusedWindowNotTheFirstFocusedElement() {
        val t = keyTarget(lenovo())
        assertTrue(t is KeyTarget.Element)
        t as KeyTarget.Element
        assertEquals("@e4", t.element.ref)
        assertTrue("WLAN 行里有开关", t.toggle)
    }

    @Test fun enterOnASwitchRowIsGated() {
        val hit = IrreversibleDetector.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), lenovo())
        assertNotNull("回车会拨 WLAN 开关,要确认", hit)
        assertTrue(hit!!.matched.contains("WLAN"))
    }

    @Test fun enterInTheSearchBoxWhenItHoldsKeyFocusPasses() {
        val s = lenovo(rightFocused = false, leftFocused = true)
        assertEquals("@e89", (keyTarget(s) as KeyTarget.Element).element.ref)
        assertNull(IrreversibleDetector.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), s))
    }

    @Test fun twoFocusedWindowsWithNoFocusedWindowIsUnclear() {
        val s = lenovo(rightFocused = false, leftFocused = false)
        assertEquals(KeyTarget.Unclear, keyTarget(s))
        assertNotNull(IrreversibleDetector.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), s))
    }
}
