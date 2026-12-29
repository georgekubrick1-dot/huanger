package ai.xianhuang.agent.core.gate

import ai.xianhuang.agent.core.uistate.ScreenSnapshot
import ai.xianhuang.agent.core.uistate.UiElement
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0732 final-gate F-1(MEIZU 21 拨号盘):号码框 digits 右边的「删除」是退格,编辑号码,不是删除操作。 */
class DialerBackspaceTest {
    private fun el(ref: String, name: String, b: List<Int>, id: String? = null, editable: Boolean = false, clickable: Boolean = true) =
        UiElement(ref, if (editable) "EditText" else "ImageButton", name, (b[0] + b[2]) / 2, (b[1] + b[3]) / 2, b, id, clickable, editable, false)

    private val digits = el("@e1", "10086", listOf(100, 470, 860, 530), "com.android.dialer:id/digits", editable = true)
    private val back = el("@e2", "删除", listOf(870, 470, 950, 530))
    private val listDelete = el("@e3", "删除", listOf(760, 940, 840, 990))

    @Test fun dialerBackspaceIsEditing() {
        val s = ScreenSnapshot("s", "com.android.dialer", listOf(digits, back, listDelete), 1080, 2340)
        assertTrue(IrreversibleDetector.editsField(back, s))
        // 反例:离号码框远的另一行「删除」照常判
        assertFalse(IrreversibleDetector.editsField(listDelete, s))
    }
}
