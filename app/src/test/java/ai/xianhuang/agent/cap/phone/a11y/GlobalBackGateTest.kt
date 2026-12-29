package ai.xianhuang.agent.cap.phone.a11y

import android.view.Display
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 返回键降级的最后一级:无障碍全局返回投到系统焦点屏、不认屏号。只有活动窗口只在 Huanger 屏上时才发,
 * 其余情况(焦点在用户主屏、在别的屏、几块屏都有活动窗口、读不到)都不发,不在用户主屏上按返回(移植上游 Mika cd578ebc1)。
 */
class GlobalBackGateTest {
    @Test fun allowedOnlyWhenTheAgentDisplayAloneIsActive() {
        assertTrue(GlobalBackGate.allowed(7, setOf(7)))
    }

    @Test fun refusedWhenFocusIsOnTheMainScreen() {
        assertFalse(GlobalBackGate.allowed(7, setOf(Display.DEFAULT_DISPLAY)))
        assertFalse(GlobalBackGate.allowed(7, setOf(Display.DEFAULT_DISPLAY, 7)))
    }

    @Test fun refusedWhenUnknownOrElsewhere() {
        assertFalse(GlobalBackGate.allowed(7, emptySet()))
        assertFalse(GlobalBackGate.allowed(7, setOf(9)))
    }

    @Test fun neverForTheMainScreenItself() {
        assertFalse(GlobalBackGate.allowed(Display.DEFAULT_DISPLAY, setOf(Display.DEFAULT_DISPLAY)))
    }
}
