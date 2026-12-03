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

    @Test fun neverAFieldGivesUp() {
        assertEquals(Verdict.Wait, KeyboardWatch.next(KeyboardWatch.EDITOR_WAIT_MS - 1, editorSeen = false, ime = 0))
        assertEquals(Verdict.NotAField, KeyboardWatch.next(KeyboardWatch.EDITOR_WAIT_MS, editorSeen = false, ime = 0))
    }
}
