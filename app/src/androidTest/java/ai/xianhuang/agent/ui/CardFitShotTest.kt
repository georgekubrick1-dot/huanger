package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.CardFitCases.Scenario
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 各种卡在「全单行选项 / 单行 + 两行混合 / 超长文案」下的样子:浅色、深色(宽 400dp),再加一组 360dp 窄屏(浅色)。
 * 截到外部文件目录 cardfit-shots/<卡>-<文案>-<light|dark|360>.png。不登录、不联网。
 */
@RunWith(AndroidJUnit4::class)
class CardFitShotTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private class Shot(val case: CardFitCases.Case, val scenario: Scenario, val dark: Boolean, val narrow: Boolean, val capsule: Boolean)

    private fun shootAll(cases: List<CardFitCases.Case>, capsule: Boolean) {
        var shot by mutableStateOf<Shot?>(null)
        compose.setContent {
            shot?.let { s ->
                androidx.compose.runtime.key(s) {
                    HuangerTheme(dark = s.dark, reduceMotion = true) {
                        androidx.compose.runtime.CompositionLocalProvider(LocalDecisionBlur provides false) {
                            Box(
                                Modifier.width(if (s.narrow) 360.dp else 400.dp).background(if (s.dark) Color(0xFF121212) else Color(0xFFFCF8F3))
                                    .padding(horizontal = if (s.capsule) 0.dp else 16.dp).testTag("shot"),
                            ) { s.case.content(s.scenario) }
                        }
                    }
                }
            }
        }
        val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "cardfit-shots").apply { mkdirs() }
        for (case in cases) for (scenario in Scenario.entries) for ((name, dark, narrow) in listOf(Triple("light", false, false), Triple("dark", true, false), Triple("360", false, true))) {
            compose.runOnIdle { shot = Shot(case, scenario, dark, narrow, capsule) }
            compose.waitForIdle()
            val bmp = compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap()
            File(dir, "${case.id}-${scenario.id}-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun bodyCards() = shootAll(CardFitCases.body, capsule = false)
    @Test fun capsuleCards() = shootAll(CardFitCases.capsule(), capsule = true)
}
