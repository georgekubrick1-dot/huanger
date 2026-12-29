package ai.xianhuang.agent.task

import ai.xianhuang.agent.task.KeyboardWatch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class KeyboardWatchTest {
    @Test fun keyboardShownOrUnreadableIsLeftAlone() {
        assertEquals(Verdict.Shown, KeyboardWatch.next(0, editorSeen = true, ime = 2))
        assertEquals(Verdict.Unknown, KeyboardWatch.next(0, editorSeen = true, ime = -1))
    }

    /** 魅族 Flyme 实测(录制路书):抬手后 300ms 里无障碍还没报出焦点、输入框,不能一看不到就放弃兜底。 */
    @Test fun aFieldSeenLateStillGetsTheFallback() {
        assertEquals(Verdict.Wait, KeyboardWatch.next(300, editorSeen = false, ime = 1))
        assertEquals(Verdict.Wait, KeyboardWatch.next(1_000, editorSeen = true, ime = 1))
        assertEquals(Verdict.Move, KeyboardWatch.next(KeyboardWatch.BOUND_WAIT_MS, editorSeen = true, ime = 1))
    }

    @Test fun notConnectedMovesSoonerThanBoundButHidden() {
        assertEquals(Verdict.Move, KeyboardWatch.next(KeyboardWatch.WAIT_MS, editorSeen = true, ime = 0))
        assertEquals(Verdict.Wait, KeyboardWatch.next(KeyboardWatch.WAIT_MS, editorSeen = true, ime = 1))
    }

    /** 屏上的范围 [左, 上, 右, 下]。 */
    private fun rect(l: Int, t: Int, r: Int, b: Int) = intArrayOf(l, t, r, b)
    /** 0.7.3.5 红米 R8 那一屏(720×1600):算式栏在上面、拿着输入焦点;数字键「1」在左下。 */
    private val expression = rect(52, 640, 668, 770)
    private val keyOne = rect(52, 1275, 190, 1385)

    /**
     * R8:接管中在小米计算器里按数字键「1」。算式栏拿着输入焦点(它自己从不呼出输入法),输入法连着、键盘一直不出。
     * 以前按「屏上有拿焦点的输入框」当成点了输入框,4 秒后把计算器整屏挪到主屏;按的是按键,不该看门。
     */
    @Test fun pressingTheAppsOwnKeyWhileAFieldHoldsFocusIsNotAField() {
        val other = KeyboardWatch.otherControl(listOf(keyOne), expression)
        assertEquals(true, other)
        val seen = KeyboardWatch.tappedField(onEditor = false, editorFocused = true, pressedOtherControl = other)
        assertEquals(false, seen)
        // 一直没看到输入框:到点判「不是输入框」,不管输入法连没连着、等多久都不挪
        assertEquals(Verdict.NotAField, KeyboardWatch.next(KeyboardWatch.EDITOR_WAIT_MS, editorSeen = seen, ime = 1))
        assertEquals(Verdict.NotAField, KeyboardWatch.next(KeyboardWatch.BOUND_WAIT_MS + 5_000, editorSeen = seen, ime = 1))
        assertEquals(Verdict.NotAField, KeyboardWatch.next(KeyboardWatch.BOUND_WAIT_MS, editorSeen = seen, ime = 0))
        // 整页可点的外层容器包着算式栏、按键不包:照样算按在了别的控件上
        assertEquals(true, KeyboardWatch.otherControl(listOf(rect(0, 0, 720, 1600), keyOne), expression))
    }

    /** 反例:真点了输入框、键盘出不来,照旧挪到主屏打字。 */
    @Test fun tappingTheFieldItselfStillMovesWhenTheKeyboardNeverShows() {
        // 点的位置上就是可编辑的节点:哪怕同一位置还有可点的外框,也算点了输入框
        val seen = KeyboardWatch.tappedField(onEditor = true, editorFocused = true, pressedOtherControl = true)
        assertEquals(true, seen)
        assertEquals(Verdict.Move, KeyboardWatch.next(KeyboardWatch.WAIT_MS, editorSeen = seen, ime = 0))
        assertEquals(Verdict.Move, KeyboardWatch.next(KeyboardWatch.BOUND_WAIT_MS, editorSeen = seen, ime = 1))
        assertEquals(Verdict.Shown, KeyboardWatch.next(KeyboardWatch.BOUND_WAIT_MS, editorSeen = seen, ime = 2))
    }

    /** 反例:点的位置读不出可编辑节点(自绘界面、输入法认不上窗口),但没按在别的控件上、有框拿着焦点:照旧按输入框看门。 */
    @Test fun focusedFieldStillCountsWhenTheTapWasNotOnAnotherControl() {
        // 点在空白处或读不出节点
        assertEquals(false, KeyboardWatch.otherControl(emptyList(), expression))
        // 点在包着输入框的可点外框上(搜索栏的外框):多半就是要往框里打字
        val searchBar = rect(20, 80, 700, 180)
        val searchField = rect(90, 100, 620, 160)
        assertEquals(false, KeyboardWatch.otherControl(listOf(searchBar), searchField))
        val seen = KeyboardWatch.tappedField(onEditor = false, editorFocused = true, pressedOtherControl = false)
        assertEquals(true, seen)
        assertEquals(Verdict.Move, KeyboardWatch.next(KeyboardWatch.WAIT_MS, editorSeen = seen, ime = 0))
    }

    /** 没有任何框拿着焦点、点的也不是可编辑节点:和以前一样不是输入框。 */
    @Test fun noFocusedFieldAndNoEditorAtTheTapIsNotAField() {
        assertEquals(false, KeyboardWatch.tappedField(onEditor = false, editorFocused = false, pressedOtherControl = false))
        assertEquals(false, KeyboardWatch.tappedField(onEditor = false, editorFocused = false, pressedOtherControl = true))
        // 没有拿焦点的框时,可点的节点都算别的控件
        assertEquals(true, KeyboardWatch.otherControl(listOf(keyOne), null))
    }

    @Test fun neverAFieldGivesUp() {
        assertEquals(Verdict.Wait, KeyboardWatch.next(KeyboardWatch.EDITOR_WAIT_MS - 1, editorSeen = false, ime = 0))
        assertEquals(Verdict.NotAField, KeyboardWatch.next(KeyboardWatch.EDITOR_WAIT_MS, editorSeen = false, ime = 0))
    }
}
