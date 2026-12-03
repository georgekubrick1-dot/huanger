package ai.xianhuang.agent.cap.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 建虚拟屏的标志:有可信屏权限时和原来完全一样;没有时(有的系统里 shell 没有 ADD_TRUSTED_DISPLAY)
 * 只去掉依赖它的那几项,其余照旧。只有 SecurityException 才值得退回。
 */
class DisplayFlagsTest {
    // DisplayManager.VIRTUAL_DISPLAY_FLAG_*
    private val public = 1 shl 0
    private val ownContentOnly = 1 shl 3
    private val supportsTouch = 1 shl 6
    private val rotatesWithContent = 1 shl 7
    private val destroyContentOnRemoval = 1 shl 8
    private val trusted = 1 shl 10
    private val ownDisplayGroup = 1 shl 11
    private val alwaysUnlocked = 1 shl 12
    private val touchFeedbackDisabled = 1 shl 13
    private val ownFocus = 1 shl 14
    private val stealTopFocusDisabled = 1 shl 16

    private val base = public or ownContentOnly or supportsTouch or rotatesWithContent or destroyContentOnRemoval

    @Test fun trustedFlagsOnAndroid14AreUnchanged() {
        assertEquals(
            base or touchFeedbackDisabled or trusted or ownDisplayGroup or alwaysUnlocked or ownFocus or stealTopFocusDisabled,
            ShellService.displayFlags(sdk = 34, trusted = true),
        )
    }

    @Test fun takeoverDisplayKeepsOwnFocusButMayBecomeTopFocused() {
        // 接管屏:不带 STEAL_TOP_FOCUS_DISABLED,用户点输入框时它成为最上层焦点屏、输入法才弹得出来
        assertEquals(
            base or touchFeedbackDisabled or trusted or ownDisplayGroup or alwaysUnlocked or ownFocus,
            ShellService.displayFlags(sdk = 34, trusted = true, takesTopFocus = true),
        )
        assertEquals(base or touchFeedbackDisabled, ShellService.displayFlags(sdk = 34, trusted = false, takesTopFocus = true))
        assertEquals(ShellService.displayFlags(sdk = 33, trusted = true), ShellService.displayFlags(sdk = 33, trusted = true, takesTopFocus = true))
    }

    @Test fun onlyDisplaysThatCannotTakeTopFocusNeedATakeoverDisplay() {
        // 平时的屏不抢主屏焦点:接管时要换到接管屏;接管屏本身、安卓 14 以前、不可信屏本来就能拿焦点,只改输入法策略
        assertEquals(true, ShellService.needsTakeoverDisplay(ShellService.displayFlags(sdk = 34, trusted = true)))
        assertEquals(true, ShellService.needsTakeoverDisplay(ShellService.displayFlags(sdk = 36, trusted = true)))
        assertEquals(false, ShellService.needsTakeoverDisplay(ShellService.displayFlags(sdk = 34, trusted = true, takesTopFocus = true)))
        assertEquals(false, ShellService.needsTakeoverDisplay(ShellService.displayFlags(sdk = 34, trusted = false)))
        assertEquals(false, ShellService.needsTakeoverDisplay(ShellService.displayFlags(sdk = 33, trusted = true)))
    }

    @Test fun untrustedFlagsOnAndroid14DropOnlyTheTrustedOnes() {
        val flags = ShellService.displayFlags(sdk = 34, trusted = false)
        assertEquals(base or touchFeedbackDisabled, flags)
        // 不能带上的几项
        for (bit in listOf(trusted, ownDisplayGroup, alwaysUnlocked, ownFocus, stealTopFocusDisabled)) {
            assertEquals("flag $bit must be dropped", 0, flags and bit)
        }
        // 不依赖可信屏的照旧留下
        for (bit in listOf(public, ownContentOnly, supportsTouch, rotatesWithContent, destroyContentOnRemoval, touchFeedbackDisabled)) {
            assertEquals("flag $bit must stay", bit, flags and bit)
        }
    }

    @Test fun untrustedFlagsOnAndroid13KeepOnlyTouchFeedbackFromTheVersionSpecificOnes() {
        assertEquals(
            base or touchFeedbackDisabled or trusted or ownDisplayGroup or alwaysUnlocked,
            ShellService.displayFlags(sdk = 33, trusted = true),
        )
        assertEquals(base or touchFeedbackDisabled, ShellService.displayFlags(sdk = 33, trusted = false))
    }

    @Test fun olderSystemsKeepTheBaseFlagsEitherWay() {
        assertEquals(base, ShellService.displayFlags(sdk = 32, trusted = true))
        assertEquals(base, ShellService.displayFlags(sdk = 32, trusted = false))
    }

    @Test fun onlySecurityExceptionGetsTheFallback() {
        assertTrue(ShellService.retryWithoutTrust(SecurityException("no ADD_TRUSTED_DISPLAY")))
        assertFalse(ShellService.retryWithoutTrust(IllegalStateException("create failed")))
        assertFalse(ShellService.retryWithoutTrust(RuntimeException("other")))
        assertFalse(ShellService.retryWithoutTrust(Throwable("other")))
    }
}
