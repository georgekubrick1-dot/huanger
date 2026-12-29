package ai.xianhuang.agent.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 系统主题改变不能重建主界面:否则私聊/RN 页面容器会被销毁。无需登录或发送消息。 */
@RunWith(AndroidJUnit4::class)
class SystemThemeNavigationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun systemThemeUpdatesWithoutRecreatingMainActivity() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val original = compose.activity
        val info = original.packageManager.getActivityInfo(original.componentName, 0)
        assertTrue("主界面必须就地响应 uiMode", info.configChanges and ActivityInfo.CONFIG_UI_MODE != 0)
        val originalMode = shell("cmd uimode night").substringAfter("Night mode: ").trim()
        assertTrue("无法读取系统主题: $originalMode", originalMode in listOf("yes", "no", "auto", "custom"))
        try {
            for (mode in listOf("no", "yes", "no")) {
                shell("cmd uimode night $mode")
                val expected = if (mode == "yes") Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                compose.waitUntil(timeoutMillis = 15_000) {
                    original.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == expected
                }
                instrumentation.waitForIdleSync()
                compose.runOnIdle {
                    assertFalse("切换系统主题不应销毁主界面", original.isDestroyed)
                    assertSame("切换后必须是同一个主界面", original, compose.activity)
                    assertEquals(expected, original.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK)
                }
            }
        } finally {
            shell("cmd uimode night $originalMode")
        }
    }

    private fun shell(command: String): String =
        InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command).use { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        }
}
