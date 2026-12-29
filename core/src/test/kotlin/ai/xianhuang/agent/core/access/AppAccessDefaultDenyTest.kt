package ai.xianhuang.agent.core.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.7.2.7 新开通用户默认不授权:只挡按目标打开,读屏和屏上动作仍只看禁用名单;老用户(defaultDeny=false)不变。 */
class AppAccessDefaultDenyTest {
    @Test fun legacyUsersUnchanged() {
        val s = AppAccessState(blocked = setOf("com.bank"))
        assertEquals(AppTier.Normal, s.tier("com.taobao"))
        assertNull(s.openDenial("com.taobao"))
        assertFalse(s.notYetAllowed("com.taobao"))
        assertEquals("app_blocked", s.openDenial("com.bank")!!.code)
    }

    @Test fun defaultDenyBlocksOnlyOpeningUnallowedApps() {
        val s = AppAccessState(defaultDeny = true, allowed = setOf("com.meituan"), blocked = setOf("com.bank"), stepConfirm = setOf("com.alipay"))
        assertEquals(AppTier.Off, s.tier("com.taobao"))
        assertTrue(s.notYetAllowed("com.taobao"))
        assertEquals(AppAccessDenied.NOT_ALLOWED, s.openDenial("com.taobao")!!.code)
        // 读屏和屏上动作只看禁用名单:输入法、系统界面不因没授权被挡
        assertNull(s.denial("com.taobao"))
        assertNull(s.openDenial("com.meituan"))
        assertEquals(AppTier.StepConfirm, s.tier("com.alipay"))
        assertFalse("单个任务询问的算授权过", s.notYetAllowed("com.alipay"))
        assertEquals("禁用的仍报禁用", "app_blocked", s.openDenial("com.bank")!!.code)
        assertTrue(AppAccessDenied.isAppAccessCode(AppAccessDenied.NOT_ALLOWED))
    }
}
