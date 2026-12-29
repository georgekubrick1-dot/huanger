package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.core.cap.phone.OperatingPace
import ai.xianhuang.agent.settings.FeatureFlags
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 0.7.0.1「按应用设置节奏」(移植上游 Mika #673):
 * 1) 任务运行 › 操作节奏下有「按应用设置」入口;
 * 2) 首次打开预置 8 个 careful App 为「像人」,未装的也能按 App 知识显示中文名;
 * 3) 点某一项弹出 快 / 标准 / 像人 / 删除 对话框;
 * 浅深色各截一张存外部文件目录 mika-pace/。
 */
@RunWith(AndroidJUnit4::class)
class AppPaceShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private var dark by mutableStateOf(false)
    private var body by mutableStateOf<(@Composable () -> Unit)?>(null)
    private var hosted = false

    private fun show(content: @Composable () -> Unit) {
        body = content
        if (!hosted) {
            hosted = true
            compose.setContent {
                HuangerTheme(dark = dark, reduceMotion = true) {
                    Box(Modifier.width(360.dp).height(760.dp).background(HuangerTheme.colors.bg).testTag("shot")) {
                        body?.invoke()
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun save(name: String, bmp: Bitmap = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()) {
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "mika-pace").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bothThemes(name: String, check: () -> Unit = {}) {
        for (d in listOf(false, true)) {
            compose.runOnIdle { dark = d }
            compose.waitForIdle()
            check()
            save("$name-${if (d) "dark" else "light"}")
        }
    }

    @Test fun duringWorkAndPerAppListLightAndDark() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = ctx.getSharedPreferences("app_pace_shot_test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val flags = FeatureFlags(prefs)

        show {
            DuringWorkScreen(
                keepScreenOn = true, onKeepScreenOn = {},
                muteTarget = true, onMuteTarget = {},
                parallel = null, onParallelMax = {},
                onBack = {}, operatingPace = OperatingPace.STANDARD,
            )
        }
        compose.onNodeWithText("按应用设置").performScrollTo()
        bothThemes("01-during-work-pace") {
            compose.onNodeWithText("按应用设置").assertIsDisplayed()
        }

        show {
            AppPaceScreen(global = OperatingPace.STANDARD, flags = flags, onBack = {})
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("微信")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(flags.appPaceOverrides().values.all { it == OperatingPace.HUMAN })
        bothThemes("02-app-pace-list") {
            compose.onNodeWithTag("app-pace-page").assertIsDisplayed()
            compose.onNodeWithText("微信").assertIsDisplayed()
        }

        // 点「微信」弹出三档 + 删除对话框,浅深色各截一张
        compose.onNodeWithText("微信").performClick()
        compose.waitForIdle()
        for (d in listOf(false, true)) {
            compose.runOnIdle { dark = d }
            compose.waitForIdle()
            compose.onNodeWithText("删除（跟随全局档位）").assertIsDisplayed()
            save("03-app-pace-edit-${if (d) "dark" else "light"}", compose.onNode(isDialog()).captureToImage().asAndroidBitmap())
        }
    }
}
