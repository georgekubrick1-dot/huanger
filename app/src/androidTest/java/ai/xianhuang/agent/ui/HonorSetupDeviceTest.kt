package ai.xianhuang.agent.ui

import ai.xianhuang.agent.ChineseUi
import ai.xianhuang.agent.cap.phone.a11y.DeviceSupport
import ai.xianhuang.agent.cap.phone.setup.DeveloperSettings
import ai.xianhuang.agent.cap.phone.setup.HonorSystem
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.PhoneSetupFlow
import ai.xianhuang.agent.core.shell.SetupInputs
import ai.xianhuang.agent.core.shell.SetupStep
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Brand-specific rendered copy and real app-UID system entry; not proof of wireless pairing. */
@RunWith(AndroidJUnit4::class)
class HonorSetupDeviceTest {
    @get:Rule(order = Int.MIN_VALUE) val chinese = ChineseUi()
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun capture(name: String) {
        val bitmap = instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).takeScreenshot()
            ?: error("screenshot unavailable")
        val file = File(context.getExternalFilesDir(null), "qa/$name.png").also { it.parentFile!!.mkdirs() }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun honorUsbAndWirelessWarningsAreVisibleBeforePairing() {
        assumeTrue(HonorSystem.isHonor)
        val inputs = mutableStateOf(SetupInputs(true, false, BuiltinShellStatus.NotPaired, usbDebugging = false))
        compose.setContent {
            PhoneSetupContent(
                view = PhoneSetupFlow.view(inputs.value), onStepAction = {}, onFailureFix = {},
                onAllowNotifications = {}, onConfirmStep = {}, onSubmit = { _, _ -> }, onClose = {},
            )
        }
        compose.onNodeWithText(PhoneSetupCopy.step(SetupStep.UsbDebugging).body).performScrollTo().assertIsDisplayed()
        capture("honor-usb-guidance")
        compose.runOnIdle { inputs.value = inputs.value.copy(usbDebugging = true) }
        compose.onNodeWithText(PhoneSetupCopy.step(SetupStep.WirelessDebugging).body).performScrollTo().assertIsDisplayed()
        capture("honor-wireless-guidance")
        println("HONOR_SETUP_COPY usbWarningVisible=true wirelessWarningVisible=true fixture=true pairingVerified=false")
    }

    @Test fun systemDeveloperEntryOpensFromAppUidWithoutChangingSwitches() {
        assumeTrue(HonorSystem.isHonor)
        DeviceSupport.service()
        var opened: String? = null
        instrumentation.runOnMainSync {
            firstThatStarts(DeveloperSettings.wirelessDebuggingPage()) { candidate ->
                try {
                    context.startActivity(Intent(candidate).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    opened = candidate.component?.className ?: candidate.action
                    true
                } catch (_: Exception) { false }
            }
        }
        assertTrue("no system settings entry could start", opened != null)
        val foreground = DeviceSupport.pollUntil(5000) {
            DeviceSupport.sh("dumpsys activity activities").lineSequence()
                .firstOrNull { ("mResumedActivity" in it || "topResumedActivity" in it) && "com.android.settings" in it }
        }
        assertTrue("entry fell back to Settings home: $opened; $foreground", foreground?.contains("DevelopmentSettings") == true)
        capture("honor-developer-entry")
        println("HONOR_SETUP_ENTRY appUid=true developerPage=true switchesChanged=false pairingVerified=false")
    }
}
