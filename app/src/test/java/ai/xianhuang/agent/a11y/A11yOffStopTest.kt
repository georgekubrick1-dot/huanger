package ai.xianhuang.agent.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 用户在系统设置里关掉闲晃的无障碍才停任务;系统临时解绑(设置里仍开着)不停。 */
class A11yOffStopTest {
    private val pkg = "xianhuang.mobile"
    private val cls = "ai.xianhuang.agent.a11y.HuangerAccessibilityService"

    @Test fun turnedOffWhenMissingFromTheList() {
        assertTrue(A11yOffStop.turnedOff(null, pkg, cls))
        assertTrue(A11yOffStop.turnedOff("", pkg, cls))
        assertTrue(A11yOffStop.turnedOff("com.other/.Svc", pkg, cls))
    }

    @Test fun stillOnWhenListed() {
        assertFalse(A11yOffStop.turnedOff("com.other/.Svc:$pkg/$cls", pkg, cls))
        assertFalse(A11yOffStop.turnedOff("xianhuang.mobile/.Svc:$pkg/$cls", pkg, cls))
        // 短名写法(包名就是类名前缀时)
        assertFalse(A11yOffStop.turnedOff("ai.xianhuang.agent/.a11y.HuangerAccessibilityService", "ai.xianhuang.agent", cls))
    }
}
