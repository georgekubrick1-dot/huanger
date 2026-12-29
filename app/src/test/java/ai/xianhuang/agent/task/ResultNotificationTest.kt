package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 任务完成通知:晃儿主界面在前台时不弹(结果在应用内已看得到),退到后台或切到别的 App 才弹(移植上游 Mika 29774152d)。 */
class ResultNotificationTest {
    @Test fun hiddenWhileMainScreenVisible() {
        assertFalse(TaskService.resultNotificationShown(mainVisible = true))
    }

    @Test fun shownWhenAway() {
        assertTrue(TaskService.resultNotificationShown(mainVisible = false))
    }
}
