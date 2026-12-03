package ai.xianhuang.agent.ui

import android.graphics.Bitmap
import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.ui.theme.HuangerTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 关于页展示版本、官网与运营主体；无需登录或真实模型请求。 */
@RunWith(AndroidJUnit4::class)
class SourceEditionUiTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    @Test fun companyAboutShowsVersionAndOfficialWebsite() {
        val opened = mutableListOf<String>()
        compose.setContent {
            HuangerTheme {
                AboutScreen(
                    versionName = "0.3.8", build = "source-check", beta = false,
                    update = ai.xianhuang.agent.about.UpdateState(), issueUrl = "",
                    onCheck = {}, onOpenUrl = { opened += it }, onBack = {},
                )
            }
        }
        compose.onAllNodesWithText("闲晃").assertCountEquals(0)
        compose.onAllNodesWithText(AboutCopy.TAGLINE).assertCountEquals(0)
        compose.onAllNodesWithTag("about-license").assertCountEquals(1)
        compose.onNodeWithText("版本 0.3.8").assertIsDisplayed()
        compose.onNodeWithText("闲晃官网").assertIsDisplayed()
        compose.onNodeWithText("xianhuang.ai").assertIsDisplayed()
        compose.onNodeWithText("帮助与支持").assertIsDisplayed()
        compose.onNodeWithText("闲晃官网").performClick()
        compose.runOnIdle { assertEquals(listOf("https://xianhuang.ai"), opened) }
        screenshot("source-edition-about.png")
        compose.onNodeWithText(AboutCopy.AUTHOR).performScrollTo().assertIsDisplayed()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
