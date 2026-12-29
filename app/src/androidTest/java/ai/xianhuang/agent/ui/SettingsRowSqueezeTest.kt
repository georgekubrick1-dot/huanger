package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.i18n.AppLanguage
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.SystemStatus
import ai.xianhuang.agent.settings.ThemeMode
import ai.xianhuang.agent.ui.components.ListRow
import ai.xianhuang.agent.ui.components.RowChevron
import ai.xianhuang.agent.ui.components.RowValue
import ai.xianhuang.agent.ui.theme.HuangerIcons
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.app.LocaleManager
import android.graphics.Bitmap
import android.os.Build
import android.os.LocaleList
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.6.14 RC0 vivo X60:英文下「Language & appearance」被右边的长值挤成竖排。
 * - [longValueDoesNotSqueezeTitle]:任何语言下都跑,标题最多折两行;
 * - [shotEnglish] / [shotArabic]:安卓 13 起把 App 语言临时换成英文 / 阿拉伯文,画设置页截图到
 *   外部文件目录 settings-row-shots/(adb pull 出来人工看),同时断言标题没被挤窄。
 */
@RunWith(AndroidJUnit4::class)
class SettingsRowSqueezeTest {
    /** 截图用例在界面起来之前换好 App 语言(界面起来以后再换会重建 Activity),测完换回。 */
    @get:Rule(order = Int.MIN_VALUE) val locale = org.junit.rules.TestRule { base, d ->
        object : org.junit.runners.model.Statement() {
            override fun evaluate() {
                val language = when (d.methodName) {
                    "shotEnglish" -> AppLanguage.English
                    "shotArabic" -> AppLanguage.Arabic
                    else -> null
                }
                if (language == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return base.evaluate()
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val lm = context.getSystemService(LocaleManager::class.java)
                val before = lm.applicationLocales
                lm.applicationLocales = LocaleList.forLanguageTags(language.tag)
                val until = SystemClock.uptimeMillis() + 5_000
                while (AppLanguage.resources(context).getString(R.string.ui_locale) != language.tag && SystemClock.uptimeMillis() < until) SystemClock.sleep(50)
                try { base.evaluate() } finally { lm.applicationLocales = before }
            }
        }
    }

    @get:Rule val compose = createComposeRule()

    @Test fun longValueDoesNotSqueezeTitle() {
        compose.setContent {
            HuangerTheme {
                Column(Modifier.width(330.dp)) {
                    ListRow(HuangerIcons.Globe, "Language & appearance", first = true, onClick = {}) {
                        RowValue("English · Follow the system")
                        RowChevron()
                    }
                }
            }
        }
        val title = compose.onNodeWithText("Language & appearance", useUnmergedTree = true).getUnclippedBoundsInRoot()
        // 以前一行一两个字母、十几行高;现在最多折成两行(Body 行高 22dp)
        assertTrue("title height ${title.bottom - title.top}", title.bottom - title.top <= 46.dp)
        assertTrue("title width ${title.right - title.left}", title.right - title.left >= 60.dp)
    }

    @Test fun shotEnglish() = shot(AppLanguage.English, "en")

    @Test fun shotArabic() = shot(AppLanguage.Arabic, "ar")

    private fun shot(language: AppLanguage, name: String) {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        run {
            val res = AppLanguage.resources(context)
            val title = res.getString(R.string.settings_language_appearance)
            compose.setContent {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalContext provides context.createConfigurationContext(res.configuration),
                    androidx.compose.ui.platform.LocalConfiguration provides res.configuration,
                    androidx.compose.ui.platform.LocalLayoutDirection provides
                        if (res.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) androidx.compose.ui.unit.LayoutDirection.Rtl
                        else androidx.compose.ui.unit.LayoutDirection.Ltr,
                ) {
                    HuangerTheme {
                        Column(Modifier.width(360.dp).testTag("shot")) {
                            SettingsContent(
                                status = SystemStatus(34, BuiltinShellStatus.Running, AccessibilityState.On, notificationsAllowed = true),
                                androidRelease = "14", mainModel = "DeepSeek", onBack = {}, onProblem = {},
                                language = language, themeMode = ThemeMode.System, versionName = "0.6.14",
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()
            val b = compose.onNodeWithText(title, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
            val dir = File(context.getExternalFilesDir(null), "settings-row-shots").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue("$name title height ${b.bottom - b.top}", b.bottom - b.top <= 46.dp)
        }
    }
}
