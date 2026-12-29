package ai.xianhuang.agent.task

import ai.xianhuang.agent.cap.phone.display.DisplayLifecycle
import android.view.MotionEvent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * g3-D4(0.7.0.1 荣耀小窗转发 / 误挪回主屏):轨迹里没有小窗 DOWN/UP、为打字挪屏的 task_moved、键盘看门狗的结论,
 * 定位不了是哪一下丢了。这里把住写进运行记录的字段和接线。
 */
class PipTouchLogTest {
    @Test fun onlyDownUpAndCancelAreLogged() {
        assertTrue(PipTouchLog.logged(MotionEvent.ACTION_DOWN))
        assertTrue(PipTouchLog.logged(MotionEvent.ACTION_UP))
        assertTrue(PipTouchLog.logged(MotionEvent.ACTION_CANCEL))
        assertFalse("一次滑动几十个移动,不记", PipTouchLog.logged(MotionEvent.ACTION_MOVE))
    }

    @Test fun fieldsRoundTripThroughTheDetailLine() {
        val f = PipTouchLog.fields(MotionEvent.ACTION_UP, 9, 10, 0.51234f, 0.3f, hand = true,
            typingOnMain = Int.MAX_VALUE, back = false, rec = "up_without_down", injected = null)
        val parsed = DisplayLifecycle.parse(DisplayLifecycle.detail(*f.toList().toTypedArray()))
        assertEquals("up", parsed["action"])
        assertEquals("9", parsed["display"])
        assertEquals("10", parsed["content"])
        assertEquals("0.512", parsed["x"])
        assertEquals("0.300", parsed["y"])
        assertEquals("moving", parsed["typingOnMain"])
        assertEquals("up_without_down", parsed["rec"])
        assertEquals("投递抛错记 error", "error", parsed["injected"])
    }

    @Test fun typingLabels() {
        assertEquals("-1", PipTouchLog.typingLabel(-1))
        assertEquals("moving", PipTouchLog.typingLabel(Int.MAX_VALUE))
        assertEquals("77", PipTouchLog.typingLabel(77))
    }

    @Test fun keyboardVerdictLabels() {
        assertEquals("not_a_field", KeyboardWatch.label(KeyboardWatch.Verdict.NotAField))
        assertEquals("unknown", KeyboardWatch.label(KeyboardWatch.Verdict.Unknown))
    }

    /** 接线:小窗触摸、为打字挪屏(去和回)、看门狗的各个结论都写进运行记录。 */
    @Test fun taskRunWritesTheEvents() {
        val p = "src/main/java/ai/xianhuang/agent/task/TaskRun.kt"
        val src = (File(p).takeIf { it.exists() } ?: File("app/$p")).readText()
        assertTrue(src.contains("DisplayLifecycle.PIP_TOUCH"))
        for (reason in listOf("\"typing\"", "\"typing_return\"", "\"pip_touch_return\""))
            assertTrue("task_moved reason $reason", src.contains(reason))
        for (verdict in listOf("\"navigated\"", "\"gave_up\"", "\"refused\"", "\"moved\"", "KeyboardWatch.label(verdict)"))
            assertTrue("keyboard_watch $verdict", src.contains(verdict))
        // 运行记录关掉之前先撤掉,收尾之后来的触摸不往关了的记录里写
        assertTrue(src.contains("handRecord = sink") && src.contains("handRecord = null"))
    }
}
