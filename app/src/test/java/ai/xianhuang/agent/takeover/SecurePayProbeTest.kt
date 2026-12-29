package ai.xianhuang.agent.takeover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 付款交接取证的解析:输出取自安卓 16 模拟器上 [SecurePayProbe.COMMAND] 的真实格式(微信窗口按 ColorOS 的形状补了 SECURE)。 */
class SecurePayProbeTest {
    private val out = """
        ##xh-probe windows
          Window #0 Window{24238ac u0 ScreenDecorOverlayBottom}:
            mDisplayId=0 mSession=Session{f0accaf 947:u0a10186} mClient=android.os.BinderProxy@2c5480
              fl=NOT_FOCUSABLE NOT_TOUCHABLE NOT_TOUCH_MODAL LAYOUT_IN_SCREEN FLAG_SLIPPERY
            isVisible=false
          Window #5 Window{66a1292 u0 com.tencent.mm/com.tencent.mm.plugin.wallet_index.ui.OrderHandlerUI}:
            mDisplayId=0 taskId=31 mSession=Session{a1d8eb4 1082:u0a10183} mClient=android.os.BinderProxy@68592c7
              fl=LAYOUT_IN_SCREEN SECURE SPLIT_TOUCH HARDWARE_ACCELERATED
            isVisible=true
          Window #6 Window{7a0004c u0 com.sankuai.meituan/com.meituan.Pay}:
            mDisplayId=5 taskId=30 mSession=Session{a1d8eb4 1082:u0a10183} mClient=android.os.BinderProxy@cc1edaa
              fl=SECURE HARDWARE_ACCELERATED
            isVisible=true
          Window #7 Window{bbb282f u0 com.tencent.mm/com.tencent.mm.ui.LauncherUI}:
            mDisplayId=0 mSession=Session{f0accaf 947:u0a10186} mClient=android.os.BinderProxy@728a60e
              fl=SECURE LAYOUT_IN_SCREEN
            isVisible=false
        ##xh-probe focus
          Display: mDisplayId=5 (organized)
          mCurrentFocus=null
          Display: mDisplayId=0 (organized)
          mCurrentFocus=Window{66a1292 u0 com.tencent.mm/com.tencent.mm.plugin.wallet_index.ui.OrderHandlerUI}
        ##xh-probe displays
            mBaseDisplayInfo=DisplayInfo{"Built-in Screen", displayId 0, displayGroupId 0, FLAG_SECURE, FLAG_SUPPORTS_PROTECTED_BUFFERS, FLAG_TRUSTED, real 1080 x 2400
            mBaseDisplayInfo=DisplayInfo{"huanger-agent", displayId 5, displayGroupId 1, FLAG_TRUSTED, FLAG_OWN_DISPLAY_GROUP, FLAG_ALWAYS_UNLOCKED, FLAG_TOUCH_FEEDBACK_DISABLED, real 720 x 1280
            mBaseDisplayInfo=DisplayInfo{"cast", displayId 6, displayGroupId 0, FLAG_PRIVATE, FLAG_PRESENTATION, real 1920 x 1080
    """.trimIndent()

    @Test
    fun parsesSecureFocusAndPublicScreens() {
        val r = SecurePayProbe.parse(out)
        // 只算主屏上看得见的:副屏上的、看不见的都不算
        assertEquals(listOf(SecurePayProbe.SecureWindow(0, "com.tencent.mm")), r.mainSecure)
        assertEquals("com.tencent.mm", r.mainFocus)
        assertEquals(listOf(5, 6), r.screens!!.map { it.displayId })
        // 不带 FLAG_PRIVATE 的就是 PUBLIC
        assertEquals(listOf("huanger-agent"), r.publicScreens!!.map { it.name })
        assertEquals(
            "stage=hand_back main_secure=yes(com.tencent.mm) focus=com.tencent.mm " +
                "public_vd=huanger-agent#5[TRUSTED,OWN_DISPLAY_GROUP,ALWAYS_UNLOCKED,TOUCH_FEEDBACK_DISABLED] pay_task=com.tencent.mm@0",
            SecurePayProbe.line("hand_back", r, "com.tencent.mm", 0),
        )
    }

    @Test
    fun cleanMainScreen() {
        val r = SecurePayProbe.parse(
            """
            ##xh-probe windows
              Window #5 Window{66a1292 u0 com.tencent.mm/com.tencent.mm.ui.LauncherUI}:
                mDisplayId=0 taskId=31
                  fl=LAYOUT_IN_SCREEN SPLIT_TOUCH
                isVisible=true
            ##xh-probe focus
              Display: mDisplayId=0 (organized)
              mCurrentFocus=null
            ##xh-probe displays
                mBaseDisplayInfo=DisplayInfo{"Built-in Screen", displayId 0, displayGroupId 0, FLAG_SECURE, real 1080 x 2400
            """.trimIndent(),
        )
        assertEquals(emptyList<SecurePayProbe.SecureWindow>(), r.mainSecure)
        assertNull(r.mainFocus)
        assertEquals("stage=handover main_secure=no focus=- public_vd=none", SecurePayProbe.line("handover", r, null, null))
    }

    @Test
    fun unreadableSectionsAreUnknown() {
        val r = SecurePayProbe.parse("sh: dumpsys: inaccessible or not found")
        assertNull(r.mainSecure)
        assertNull(r.screens)
        assertEquals("stage=cancel main_secure=unknown focus=- public_vd=unknown pay_task=com.tencent.mm@-1",
            SecurePayProbe.line("cancel", r, "com.tencent.mm", -1))
    }
}
