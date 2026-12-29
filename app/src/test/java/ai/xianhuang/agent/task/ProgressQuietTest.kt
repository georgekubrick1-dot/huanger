package ai.xianhuang.agent.task

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 进度通知(0.7.2.7):闲晃在前台(任一页面)时只静默更新通知栏,不弹横幅;后台、锁屏时照旧。 */
class ProgressQuietTest {
    @Test fun quietInApp() = assertTrue(TaskService.progressQuiet(appInForeground = true))
    @Test fun normalInBackground() = assertFalse(TaskService.progressQuiet(appInForeground = false))
}
