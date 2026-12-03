package ai.xianhuang.agent.ui

import ai.xianhuang.agent.R
import ai.xianhuang.agent.core.shell.BuiltinShellStatus
import ai.xianhuang.agent.core.shell.HelperRestart
import ai.xianhuang.agent.core.shell.PhoneSetupFlow
import ai.xianhuang.agent.core.shell.SetupInputs
import ai.xianhuang.agent.i18n.tr
import ai.xianhuang.agent.settings.AccessibilityState
import ai.xianhuang.agent.settings.SystemStatus
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local TCP is a separate, explicit flow; these tests never connect or alter system settings. */
@RunWith(AndroidJUnit4::class)
class LocalTcpSetupScreenTest {
    @get:Rule val compose = createComposeRule()
    private val calls = mutableListOf<String>()
    private fun status(sdk: Int = 30) = SystemStatus(sdk, BuiltinShellStatus.NotPaired, AccessibilityState.Off, true)

    @Test fun validatesPortWithoutOfferingWirelessOnOldSystem() {
        compose.setContent {
            LocalTcpSetup(status(), {}, { calls += "close" }, onWireless = null) { calls += "port:$it" }
        }
        compose.onNodeWithTag("setup-local-tcp").assertExists()
        compose.onNodeWithTag("setup-use-wireless").assertDoesNotExist()
        compose.onNodeWithTag("setup-code").assertDoesNotExist()
        // 字母打不进去(框里是空的),点连接同样提示端口范围
        for (bad in listOf("abc", "0", "65536")) {
            compose.onNodeWithTag("setup-local-tcp-port").performScrollTo().performTextClearance()
            compose.onNodeWithTag("setup-local-tcp-port").performTextInput(bad)
            compose.onNodeWithTag("setup-local-tcp-connect").performScrollTo().performClick()
            compose.onNodeWithText(PhoneSetupCopy.PORT_OUT_OF_RANGE).assertExists()
            assertEquals(emptyList<String>(), calls)
        }
        compose.onNodeWithTag("setup-local-tcp-port").performScrollTo().performTextClearance()
        compose.onNodeWithTag("setup-local-tcp-port").performTextInput("5555")
        compose.onNodeWithTag("setup-local-tcp-connect").performScrollTo().performClick()
        assertEquals(listOf("port:5555"), calls)
    }

    @Test fun wirelessSwitchRequiresExplicitTap() {
        compose.setContent {
            LocalTcpSetup(status(31), {}, {}, onWireless = { calls += "wireless" }) { calls += "port:$it" }
        }
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithTag("setup-use-wireless").performScrollTo().performClick()
        assertEquals(listOf("wireless"), calls)
    }

    private fun showWireless(inputs: SetupInputs) = compose.setContent {
        PhoneSetupContent(
            view = PhoneSetupFlow.view(inputs), onStepAction = {}, onFailureFix = {}, onAllowNotifications = {},
            onConfirmStep = {}, onSubmit = { _, _ -> }, onClose = {}, onLocalTcp = { calls += "local" },
        )
    }

    @Test fun unavailableWirelessStillOffersLocalConnection() {
        showWireless(SetupInputs(false, false, BuiltinShellStatus.NotPaired, wirelessMissing = true, developerSettingsMissing = true))
        compose.onNodeWithTag("setup-open-local-tcp").performScrollTo().performClick()
        assertEquals(listOf("local"), calls)
    }

    @Test fun failedWirelessStillOffersLocalConnection() {
        showWireless(SetupInputs(true, true, BuiltinShellStatus.Failed(ai.xianhuang.agent.core.shell.BuiltinShellFailure.ConnectFailed)))
        compose.onNodeWithTag("setup-open-local-tcp").performScrollTo().performClick()
        assertEquals(listOf("local"), calls)
    }

    @Test fun forgettingLocalConnectionNeedsConfirmationAndExplainsListener() {
        compose.setContent {
            PhoneOpsScreen(
                status().copy(builtinShell = BuiltinShellStatus.Running, helperRestart = HelperRestart.LocalTcp),
                androidRelease = "11", onProblem = {}, onRepair = { calls += "repair" },
                onUnpair = { calls += "forget" }, onBack = {},
            )
        }
        compose.onNodeWithText(PhoneSetupCopy.UNPAIR).assertDoesNotExist()
        compose.onNodeWithText(tr(R.string.phone_local_tcp_disconnect)).performScrollTo().performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onAllNodesWithText(tr(R.string.phone_local_tcp_disconnect_body))[1].assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.cancel)).performClick()
        assertEquals(emptyList<String>(), calls)
        compose.onNodeWithText(tr(R.string.phone_local_tcp_disconnect)).performScrollTo().performClick()
        compose.onAllNodesWithText(tr(R.string.phone_local_tcp_disconnect))[2].performClick()
        assertEquals(listOf("forget"), calls)
    }
}
