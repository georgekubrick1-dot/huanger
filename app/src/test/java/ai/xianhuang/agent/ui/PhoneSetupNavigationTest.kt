package ai.xianhuang.agent.ui

import ai.xianhuang.agent.core.shell.SetupStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PhoneSetupNavigationTest {
    @Test fun honorStartsWatchingBeforeOpeningUsbAndWirelessSettings() {
        for ((step, fix) in listOf(SetupStep.UsbDebugging to Fix.OpenUsbDebugging, SetupStep.WirelessDebugging to Fix.OpenDeveloperOptions)) {
            val calls = mutableListOf<Any>()
            openPhoneSetupStep(step, honor = true, beginPairing = { calls += "watch" }, onFix = { calls += it })
            assertEquals(listOf("watch", fix), calls)
        }
    }

    @Test fun otherBrandsWaitForPairingStepAndOtherActionsNeverStartWatching() {
        for (honor in listOf(false, true)) for (step in SetupStep.entries) {
            var starts = 0
            openPhoneSetupStep(step, honor, { starts++ }, {})
            val expected = step == SetupStep.PairingCode || (honor && step in listOf(SetupStep.UsbDebugging, SetupStep.WirelessDebugging))
            assertEquals("$honor $step", if (expected) 1 else 0, starts)
        }
        // Success/closed screens have no current step: stopping the Activity must not reopen a watch.
        assertFalse(null.watchesPairingOnLeave(honor = true))
        assertFalse(SetupStep.Connect.watchesPairingOnLeave(honor = true))
    }
}
