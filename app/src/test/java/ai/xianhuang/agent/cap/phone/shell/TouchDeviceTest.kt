package ai.xianhuang.agent.cap.phone.shell

import android.view.InputDevice
import org.junit.Assert.assertEquals
import org.junit.Test

/** 小窗里亲手点的触摸带真实触屏的设备号(同 `input tap`),不再是 0(0.6.14 荣耀 S5)。 */
class TouchDeviceTest {
    private val touch = InputDevice.SOURCE_TOUCHSCREEN
    private val keys = InputDevice.SOURCE_KEYBOARD

    @Test fun picksTheRealTouchscreen() {
        assertEquals(4, TouchDevice.pick(listOf(
            TouchDevice.Candidate(-1, keys, true), TouchDevice.Candidate(2, keys, false),
            TouchDevice.Candidate(3, touch, true), TouchDevice.Candidate(4, touch, false))))
    }

    @Test fun fallsBackToAVirtualTouchscreenThenZero() {
        assertEquals(3, TouchDevice.pick(listOf(TouchDevice.Candidate(3, touch, true))))
        assertEquals(0, TouchDevice.pick(listOf(TouchDevice.Candidate(2, keys, false))))
        assertEquals(0, TouchDevice.pick(emptyList()))
    }
}
