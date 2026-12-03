package ai.xianhuang.agent.ui

import ai.xianhuang.agent.settings.ThemeMode
import ai.xianhuang.agent.ui.theme.DarkColors
import ai.xianhuang.agent.ui.theme.LightColors
import ai.xianhuang.agent.ui.theme.appearanceDark
import ai.xianhuang.agent.ui.theme.windowBackgroundArgb
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.6.14 RC1 vivo X60:「一直深色」而系统是浅色时,进记忆、路书有一帧白屏——窗口底色要按 App 外观,不按系统。 */
class WindowBackgroundTest {
    @Test fun appearanceFollowsAppSettingNotSystem() {
        assertTrue(appearanceDark(ThemeMode.Dark, systemDark = false))
        assertFalse(appearanceDark(ThemeMode.Light, systemDark = true))
        assertTrue(appearanceDark(ThemeMode.System, systemDark = true))
        assertFalse(appearanceDark(ThemeMode.System, systemDark = false))
    }

    @Test fun windowBackgroundIsThePageBackground() {
        assertEquals(DarkColors.bg.toArgb(), windowBackgroundArgb(true))
        assertEquals(LightColors.bg.toArgb(), windowBackgroundArgb(false))
        // 一直深色时窗口底是深色的,不是浅色主题的 #F7F7F8
        assertNotEquals(0xFFF7F7F8.toInt(), windowBackgroundArgb(appearanceDark(ThemeMode.Dark, systemDark = false)))
    }
}
