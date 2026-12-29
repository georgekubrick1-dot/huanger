package ai.xianhuang.agent.cap.phone.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class UhidInputSenderTest {
    private class Shell

    @Test fun offNeverCallsTheHelper() {
        val calls = mutableListOf<Boolean>()
        val sender = UhidInputSender<Shell> { _, on -> calls += on; 2 }
        sender.update(null, false)
        val a = Shell()
        sender.update(a, false)
        sender.update(a, false)
        sender.update(Shell(), false)
        assertEquals(emptyList<Boolean>(), calls)
        assertEquals(UhidInputAvailability.Off, sender.state.value)
    }

    @Test fun onSendsOncePerHelperAndOffUndoes() {
        val calls = mutableListOf<Boolean>()
        val sender = UhidInputSender<Shell> { _, on -> calls += on; if (on) 1 else 2 }
        val a = Shell()
        sender.update(a, true)
        sender.update(a, true)
        assertEquals(UhidInputAvailability.On, sender.state.value)
        sender.update(a, false)
        assertEquals(listOf(true, false), calls)
        // 新助手默认关:开关关着时不调
        sender.update(Shell(), false)
        assertEquals(listOf(true, false), calls)
        sender.update(Shell(), true)
        assertEquals(listOf(true, false, true), calls)
    }

    @Test fun unavailableReasonsAreReadable() {
        assertEquals(UhidInputAvailability.UnsupportedSdk, UhidInputSender.availability(true, 3))
        assertEquals(UhidInputAvailability.NotShell, UhidInputSender.availability(true, 4))
        assertEquals(UhidInputAvailability.NoDevice, UhidInputSender.availability(true, 5))
        assertEquals(UhidInputAvailability.Denied, UhidInputSender.availability(true, 6))
        assertEquals(UhidInputAvailability.OldHelper, UhidInputSender.availability(true, 0))
        assertEquals(UhidInputAvailability.OldHelper, UhidInputSender.availability(true, null))
        assertEquals(UhidInputAvailability.Off, UhidInputSender.availability(false, null))
    }

    @Test fun helperFailureDoesNotCrash() {
        val sender = UhidInputSender<Shell> { _, _ -> null }
        sender.update(Shell(), true)
        assertEquals(UhidInputAvailability.OldHelper, sender.state.value)
    }
}
