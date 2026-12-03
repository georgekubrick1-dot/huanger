package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class UhidInputRouterTest {
    private class FakeDevices(val displayId: Int) : UhidInputRouter.Devices {
        var closed = 0
        override fun stroke(xs: IntArray, ys: IntArray, times: LongArray) = true
        override fun key(keyCode: Int): Boolean? = true
        override fun ctrl(keyCode: Int) = AsciiTextKeys.DISPATCHED
        override fun ascii(text: String, guard: () -> Boolean) = AsciiTextKeys.DISPATCHED
        override val isOpen: Boolean get() = closed == 0
        override fun close() { closed++ }
    }

    private class Harness(var eligible: Boolean = true, var denied: Boolean = true, var failCreate: Boolean = false) {
        val created = mutableListOf<FakeDevices>()
        var probes = 0
        var eligibilityChecks = 0
        val router = UhidInputRouter(
            factory = { id ->
                if (failCreate) throw IllegalStateException("EACCES")
                FakeDevices(id).also { created += it }
            },
            eligible = { eligibilityChecks++; eligible },
            probeDenied = { probes++; denied },
        )
    }

    @Test fun offByDefaultTouchesNothing() {
        val h = Harness()
        h.router.onDisplayCreated(7)
        h.router.noteInjectDenied()
        h.router.onDisplayCreated(8)
        assertFalse(h.router.enabled)
        assertFalse(h.router.injectDenied)
        assertEquals(0, h.probes)
        assertEquals(0, h.eligibilityChecks)
        assertTrue(h.created.isEmpty())
        assertNull(h.router.route(7))
        assertNull(h.router.route(8))
    }

    @Test fun enabledButInjectionWorksKeepsNormalPath() {
        val h = Harness(denied = false)
        h.router.setEnabled(true)
        h.router.onDisplayCreated(7)
        assertEquals(1, h.probes)
        assertTrue(h.created.isEmpty())
        assertNull(h.router.route(7))
    }

    @Test fun enabledAndDeniedCreatesDevicesForOwnTrustedDisplay() {
        val h = Harness()
        h.router.setEnabled(true)
        h.router.onDisplayCreated(7)
        assertSame(h.created.single(), h.router.route(7))
        // 已经见过拒绝,下一块屏不再探测
        h.router.onDisplayCreated(9)
        assertEquals(1, h.probes)
        assertEquals(setOf(7, 9), h.router.activeDisplays())
    }

    @Test fun runtimeDenialSwitchesOnlyLaterDisplays() {
        val h = Harness(denied = false)
        h.router.setEnabled(true)
        h.router.onDisplayCreated(7)
        h.router.noteInjectDenied()
        assertNull(h.router.route(7))
        h.router.onDisplayCreated(8)
        assertEquals(8, (h.router.route(8) as FakeDevices).displayId)
    }

    @Test fun mainOrUntrustedDisplayIsRefused() {
        val h = Harness()
        h.router.setEnabled(true)
        h.router.onDisplayCreated(0)
        h.router.onDisplayCreated(-1)
        assertTrue(h.created.isEmpty())
        assertNull(h.router.route(0))
        h.eligible = false
        h.router.onDisplayCreated(5)
        assertTrue(h.created.isEmpty())
        assertNull(h.router.route(5))
    }

    @Test fun createFailureIsReadableAndLeavesNormalPath() {
        val h = Harness(failCreate = true)
        h.router.setEnabled(true)
        h.router.onDisplayCreated(7)
        assertNull(h.router.route(7))
        assertTrue(h.router.activeDisplays().isEmpty())
    }

    @Test fun releaseDisableAndFaultCloseDevices() {
        val h = Harness()
        h.router.setEnabled(true)
        h.router.onDisplayCreated(7)
        h.router.onDisplayCreated(8)
        h.router.onDisplayCreated(9)
        h.router.onDisplayReleased(7)
        assertEquals(1, h.created[0].closed)
        assertNull(h.router.route(7))
        // 设备自己出错关掉后不再路由
        h.created[1].close()
        assertNull(h.router.route(8))
        h.router.setEnabled(false)
        assertEquals(1, h.created[2].closed)
        assertTrue(h.router.activeDisplays().isEmpty())
        assertFalse(h.router.injectDenied)
    }

    @Test fun closeAllOnHelperRelease() {
        val h = Harness()
        h.router.setEnabled(true)
        h.router.onDisplayCreated(3)
        h.router.onDisplayCreated(4)
        h.router.closeAll()
        assertTrue(h.created.all { it.closed == 1 })
        assertTrue(h.router.activeDisplays().isEmpty())
    }

    @Test fun readBackFlagsNeedAllThreeBits() {
        val t = 1 shl 7; val f = 1 shl 11; val s = 1 shl 14
        // Redmi 实测读回值 24448 = 含三位
        assertTrue(UhidInputRouter.readBackEligible(31, 24448, t, f, s))
        assertFalse(UhidInputRouter.readBackEligible(0, 24448, t, f, s))
        assertFalse(UhidInputRouter.readBackEligible(31, 24448 and t.inv(), t, f, s))
        assertFalse(UhidInputRouter.readBackEligible(31, 24448 and f.inv(), t, f, s))
        assertFalse(UhidInputRouter.readBackEligible(31, 24448 and s.inv(), t, f, s))
        // 建屏时的 VIRTUAL_DISPLAY_FLAG 掩码 82944 不能直接当读回位用
        assertFalse(UhidInputRouter.readBackEligible(31, 82944, t, f, s))
    }
}
