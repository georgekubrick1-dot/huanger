package ai.xianhuang.agent.cap.phone.a11y

import org.junit.Assert.assertFalse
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
}
