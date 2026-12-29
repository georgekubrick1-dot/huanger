package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 无障碍「连着却是瞎的」。场景取自 0.7.2.1 Redmi Note 13R 13r-t1-zfb-bill-q0-X1-092843:
 * 服务 09:29:02 报 connected,之后 43 次读屏所有屏的窗口列表都是空的(副屏 582 上支付宝其实开着、拿着焦点)。
 */
class BlindConnectionTest {
    /** 连着,一块屏都没报、或报了的屏全是空的:瞎。 */
    @Test fun connectedWithNoWindowAnywhereIsBlind() {
        assertTrue(BlindConnection.blind(connected = true, windowsPerDisplay = emptyList()))
        assertTrue(BlindConnection.blind(connected = true, windowsPerDisplay = listOf(0, 0)))
    }

    /** 主屏有窗口(状态栏之类)、只是任务那块屏空着:不是瞎,是那块屏上的窗口读不到(启动画面、安全窗口),照旧走原来的说明。 */
    @Test fun anyWindowOnAnyDisplayMeansTheConnectionWorks() {
        assertFalse(BlindConnection.blind(connected = true, windowsPerDisplay = listOf(3, 0)))
        assertFalse(BlindConnection.blind(connected = true, windowsPerDisplay = listOf(0, 1)))
    }

    /** 没连着是「断了」,不归这里管(读屏会等它连回,动作报 dispatch_accessibility_off)。 */
    @Test fun aDisconnectedServiceIsNotCalledBlind() {
        assertFalse(BlindConnection.blind(connected = false, windowsPerDisplay = emptyList()))
    }

    /** C-3: 仅虚拟屏失明(主屏仍有状态栏/导航栏等窗口，但目标虚拟屏上有前台 App 却无窗口)必须触发 TARGET_DISPLAY_BLIND。 */
    @Test fun diagnoseDetectsVirtualDisplayBlindnessWhenMainDisplayHasWindows() {
        assertEquals(
            BlindReason.TARGET_DISPLAY_BLIND,
            BlindConnection.diagnose(
                connected = true,
                windowsPerDisplay = listOf(3, 0),
                targetDisplayHasForegroundApp = true,
                targetDisplayWindows = 0,
            ),
        )
        // 目标屏读得到窗口时正常返回 null
        assertNull(
            BlindConnection.diagnose(
                connected = true,
                windowsPerDisplay = listOf(3, 1),
                targetDisplayHasForegroundApp = true,
                targetDisplayWindows = 1,
            ),
        )
        // 目标屏上本来就没有前台 App 时不误报失明
        assertNull(
            BlindConnection.diagnose(
                connected = true,
                windowsPerDisplay = listOf(3, 0),
                targetDisplayHasForegroundApp = false,
                targetDisplayWindows = 0,
            ),
        )
    }

    /** C-3: 服务实例断开(instance.value==null)必须作为一等触发返回 SERVICE_DISCONNECTED，不再重置失明计数。 */
    @Test fun diagnoseDetectsDisconnectedServiceAndAllDisplaysEmpty() {
        assertEquals(
            BlindReason.SERVICE_DISCONNECTED,
            BlindConnection.diagnose(
                connected = false,
                windowsPerDisplay = emptyList(),
                targetDisplayHasForegroundApp = true,
                targetDisplayWindows = 0,
            ),
        )
        assertEquals(
            BlindReason.ALL_DISPLAYS_EMPTY,
            BlindConnection.diagnose(
                connected = true,
                windowsPerDisplay = listOf(0, 0),
                targetDisplayHasForegroundApp = true,
                targetDisplayWindows = 0,
            ),
        )
    }

    /** 只有晃儿的屏空着、没久到算连接坏了:只是新页的窗口还没出来。所有屏都空、断开、自愈失败过、久到算坏了的,都不是。 */
    @Test fun onlyOurOwnEmptyScreenCountsAsAWindowStillComing() {
        assertTrue(BlindConnection.windowPending(BlindReason.TARGET_DISPLAY_BLIND, lost = false, sustained = false))
        assertFalse(BlindConnection.windowPending(BlindReason.TARGET_DISPLAY_BLIND, lost = false, sustained = true))
        assertFalse(BlindConnection.windowPending(BlindReason.TARGET_DISPLAY_BLIND, lost = true, sustained = false))
        for (r in listOf(BlindReason.ALL_DISPLAYS_EMPTY, BlindReason.SERVICE_DISCONNECTED, null))
            assertFalse(BlindConnection.windowPending(r, lost = false, sustained = false))
    }
}
