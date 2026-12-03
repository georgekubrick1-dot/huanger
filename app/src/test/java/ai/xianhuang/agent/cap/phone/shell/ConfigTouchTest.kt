package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTouchTest {
    private class Pen(val id: Int) : AutoCloseable {
        var closed = 0
        override fun close() { closed++ }
    }

    private class Harness(sdk: Int = 36, var fail: Boolean = false) {
        val pens = mutableListOf<Pen>()
        val logs = mutableListOf<String>()
        val touch = ConfigTouch({ id -> if (fail) throw IllegalStateException("EACCES") else Pen(id).also { pens += it } }, sdk) { logs += it }
    }

    @Test fun createdDisplayGetsOnePenThatIsClosedOnRelease() {
        val h = Harness()
        assertTrue(h.touch.onDisplayCreated(7))
        assertEquals(setOf(7), h.touch.displays())
        h.touch.onDisplayReleased(7)
        assertEquals(1, h.pens.single().closed)
        assertTrue(h.touch.displays().isEmpty())
    }

    @Test fun mainDisplayAndOldSystemsGetNothing() {
        val h = Harness()
        assertFalse(h.touch.onDisplayCreated(0))
        val old = Harness(sdk = 34)
        assertFalse(old.touch.onDisplayCreated(7))
        assertTrue(h.pens.isEmpty() && old.pens.isEmpty())
    }

    @Test fun failureIsLoggedAndLeavesNothingBehind() {
        val h = Harness(fail = true)
        assertFalse(h.touch.onDisplayCreated(7))
        assertTrue(h.touch.displays().isEmpty())
        assertTrue(h.logs.single(), "unavailable" in h.logs.single())
    }

    @Test fun recreatingTheSameDisplayClosesTheOldPenAndCloseAllClosesEverything() {
        val h = Harness()
        h.touch.onDisplayCreated(7)
        h.touch.onDisplayCreated(7)
        h.touch.onDisplayCreated(8)
        assertEquals(1, h.pens[0].closed)
        h.touch.closeAll()
        assertEquals(listOf(1, 1, 1), h.pens.map { it.closed })
        assertTrue(h.touch.displays().isEmpty())
    }
}
