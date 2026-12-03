package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.account.KickPreview
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.PhoneSetupFlow
import ai.xianhuang.agent.core.shell.SetupInputs
import ai.xianhuang.agent.ui.theme.HuangerTheme
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isDialog
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** 0.6.17 小修截图:引导页无线调试一步的 Wi-Fi 说明(浅/深),以及登录前「会让哪台手机下线」弹窗。 */
@RunWith(AndroidJUnit4::class)
class Shot0617Test {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()

    private fun dir() = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "0617-shots").apply { mkdirs() }

    private fun save(name: String, bmp: Bitmap) {
        File(dir(), "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun setup(dark: Boolean) {
        compose.setContent {
            HuangerTheme(dark = dark, reduceMotion = true) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).testTag("shot")) {
                    PhoneSetupContent(
                        view = PhoneSetupFlow.view(SetupInputs(true, false, BuiltinShellStatus.NotPaired)),
                        onStepAction = {}, onFailureFix = {}, onAllowNotifications = {}, onConfirmStep = {},
                        onSubmit = { _, _ -> }, onClose = {}, headsUpLowered = false, onOpenHeadsUp = {},
                        onAppInfo = {}, onRevisit = {}, onOpenPairingChannel = {}, onDiagnostics = null,
                        scanning = false, onConnectPort = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("只要配置时连一次", substring = true).assertExists()
        save(if (dark) "setup-wifi-dark" else "setup-wifi-light", compose.onNodeWithTag("shot").captureToImage().asAndroidBitmap())
    }

    @Test fun setupWifiLight() = setup(false)
    @Test fun setupWifiDark() = setup(true)

    @Test fun kickConfirmDialog() {
        val now = System.currentTimeMillis()
        compose.setContent {
            HuangerTheme(dark = false, reduceMotion = true) {
                KickConfirmDialog(KickPreview(3, listOf(KickPreview.Device("OPPO PKD130", now - 2 * 3600_000L))), busy = false, onConfirm = {}, onCancel = {})
            }
        }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithTag("kick-device").fetchSemanticsNodes().size)
        compose.onNodeWithText("OPPO PKD130", substring = true).assertExists()
        save("kick-confirm-light", compose.onNode(isDialog()).captureToImage().asAndroidBitmap())
    }
}
