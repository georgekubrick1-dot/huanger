package ai.xianhuang.agent.cap.phone.display

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 换屏的几条路(接管、交回、出不了帧换屏)在 Android 类里,单测里起不来;这里按源码把住不能回去的写法
 * (0.6.16 用户反馈:接管、交回后 App 回到首页)。规则本身在 [ScreenSwitchTest] 里测。
 */
class KeepAppStateSourceTest {
    private fun src(path: String): String = (File(path).takeIf { it.exists() } ?: File("app/$path")).readText()

    private val taskRun by lazy { src("src/main/java/ai/xianhuang/agent/task/TaskRun.kt") }
    private val shell by lazy { src("src/main/java/ai/xianhuang/agent/cap/phone/shell/ShellService.kt") }

    private fun body(text: String, start: String, end: String): String {
        val i = text.indexOf(start)
        assertTrue("missing $start", i >= 0)
        return text.substring(i, text.indexOf(end, i + start.length).takeIf { it > 0 } ?: text.length)
    }

    @Test fun handBackFrameCheckNeverReopensOrRestartsTheApp() {
        val ensure = body(taskRun, "private suspend fun ensureFrames", "private fun shellSwitchPort")
        assertFalse("ensureFrames must not reopen the app", "openApp(" in ensure)
        assertFalse("ensureFrames must not cold-start", "cold = true" in ensure)
        assertFalse("ensureFrames must not restart", "restartApp" in ensure)
        // 换屏只在任务挪全后才放旧屏
        assertTrue(ensure.contains("ScreenSwitch.keepNewDisplay"))
    }

    @Test fun takeoverAndHandBackOnlyMoveTasksById() {
        val takeover = body(shell, "private fun takeover(displayId: Int", "override fun endTakeover")
        val undo = body(shell, "private fun undoSwap", "private val strandedSwaps")
        for (b in listOf(takeover, undo)) {
            assertFalse("no relaunch while switching displays", "startActivityAsUser" in b || "\"am\", \"start\"" in b || "force-stop" in b)
        }
        assertTrue(takeover.contains("ScreenSwitch.moveAll"))
        assertTrue(undo.contains("ScreenSwitch.moveAll"))
        // 接管屏上还有任务时不放(放了就随屏关掉)
        assertTrue(undo.contains("ScreenSwitch.canRelease"))
        // 接管屏的 dpi 不能无条件改(改了没处理密度变化的页面会重建、回首页)
        assertFalse(shell.contains("spec.dpi + TAKEOVER_DPI_DELTA"))
        assertTrue(takeover.contains("ScreenSwitch.takeoverDpiDelta"))
    }
}
