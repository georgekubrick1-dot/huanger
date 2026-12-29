package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 荣耀 S5:跨 task 之后小窗里的点按不再记步、不再转发。 */
class TypingOnMainTest {
    @Test fun aTypingTaskThatIsBackOnTheSecondScreenIsStale() {
        // 记着任务 27 挪到了主屏打字,它其实在接管屏 3 上
        assertTrue(TypingOnMain.stale(27, 3))
    }

    @Test fun stillOnTheMainScreenOrUnknownIsKept() {
        assertFalse(TypingOnMain.stale(27, 0))
        assertFalse(TypingOnMain.stale(27, -1))
        assertFalse("正在挪", TypingOnMain.stale(Int.MAX_VALUE, 3))
        assertFalse("没有", TypingOnMain.stale(-1, 3))
    }

    @Test fun aTapThatOpensAnotherPageIsNotAField() {
        // 搜索结果页点「电池」跳进手机管家:最上面的窗口换了
        assertTrue(TypingOnMain.navigated(101, 205))
        assertFalse(TypingOnMain.navigated(101, 101))
        assertFalse(TypingOnMain.navigated(-1, 205))
        assertFalse(TypingOnMain.navigated(101, -1))
    }
}

/** 0.6.14 荣耀 Play7T:为打字挪到主屏后回到小窗点,先把 App 挪回副屏。 */
class TypingOnMainReturnTest {
    @Test fun pipTouchReturnsAMovedTask() {
        assertTrue(TypingOnMain.returnsOnPipTouch(74))
        assertFalse("正在挪", TypingOnMain.returnsOnPipTouch(Int.MAX_VALUE))
        assertFalse("没有", TypingOnMain.returnsOnPipTouch(-1))
    }
}
