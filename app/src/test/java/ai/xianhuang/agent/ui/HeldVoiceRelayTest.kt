package ai.xianhuang.agent.ui

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldVoiceRelayTest {
    private var now = 0L
    private val relay = HeldVoiceRelay { now }
    private fun step() = HeldVoiceRelay.step(relay.hold.value!!)

    @Test fun holdStartsThenFollowsFingerAndReleases() {
        relay.arm(Offset(100f, 900f))
        assertEquals(HeldVoiceRelay.Step.Start, step())
        val seq = relay.hold.value!!.seq
        relay.started(seq)
        relay.pointer(Offset(100f, 800f), pressed = true)
        assertEquals(HeldVoiceRelay.Step.Move, step())
        assertEquals(Offset(100f, 800f), relay.hold.value!!.at)
        assertEquals(Offset(100f, 900f), relay.hold.value!!.down)
        relay.pointer(Offset(100f, 800f), pressed = false)
        assertEquals(HeldVoiceRelay.Step.Release, step())
        relay.clear(seq)
        assertNull(relay.hold.value)
    }

    @Test fun releasedBeforeChatPickedUpIsDropped() {
        relay.arm(Offset.Zero)
        relay.pointer(Offset.Zero, pressed = false)
        assertEquals(HeldVoiceRelay.Step.Drop, step())
    }

    @Test fun lostPointerAbortsAfterStart() {
        relay.arm(Offset.Zero)
        relay.started(relay.hold.value!!.seq)
        relay.pointerGone()
        assertEquals(HeldVoiceRelay.Step.Abort, step())
        // 之后的触摸不再改这次按住
        relay.pointer(Offset(5f, 5f), pressed = true)
        assertEquals(Offset.Zero, relay.hold.value!!.at)
    }

    @Test fun clearOnlyTheSameHoldAndTrackTouches() {
        relay.arm(Offset.Zero)
        val old = relay.hold.value!!.seq
        relay.arm(Offset(1f, 1f))
        relay.clear(old)
        assertEquals(Offset(1f, 1f), relay.hold.value!!.down)
        now = 1234
        relay.pointer(Offset.Zero, pressed = true)
        assertEquals(1234, relay.lastTouchMs)
        assertTrue(relay.pressing)
        relay.pointerGone()
        assertFalse(relay.pressing)
    }
}
