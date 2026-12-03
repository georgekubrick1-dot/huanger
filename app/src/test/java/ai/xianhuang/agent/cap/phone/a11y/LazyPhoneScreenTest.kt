package ai.xianhuang.agent.cap.phone.a11y

import ai.xianhuang.agent.core.uistate.ActionResult
import ai.xianhuang.agent.core.uistate.ScreenPort
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/** 没有内置助手/无障碍时:不用手机的步骤照常,用到手机才报 phone_unavailable(带怎么弄好),之后还能再试。 */
class LazyPhoneScreenTest {
    private var attempts = 0
    private var available = false
    private val opened = mutableListOf<String>()
    private var bulk = 0

    private val real: ScreenPort = Proxy.newProxyInstance(ScreenPort::class.java.classLoader, arrayOf(ScreenPort::class.java)) { _, m, args ->
        when (m.name) {
            "openApp" -> { opened += args[0] as String; ActionResult.Ok() }
            "bulkCalendarInsert" -> { bulk += 1; ai.xianhuang.agent.core.uistate.SystemActionResult(ActionResult.Ok(), eventUris = listOf("content://e/1")) }
            else -> throw UnsupportedOperationException(m.name)
        }
    } as ScreenPort

    private val screen = LazyPhoneScreen(1080, 2400, listApps = { listOf("a.b" to "A") }) {
        attempts++
        if (!available) throw PhoneUnavailable("手机操作助手没在运行")
        real
    }

    @Test fun blockedAppDoesNotConnectHelper() = runTest {
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }) { attempts++; real }
        val guarded = ai.xianhuang.agent.core.uistate.AppAccessScreenPort(lazy,
            ai.xianhuang.agent.core.access.AppAccessPolicy {
                ai.xianhuang.agent.core.access.AppAccessState(blocked = setOf("bank"))
            }, packages = { emptyList() })
        try {
            guarded.openApp("bank")
            org.junit.Assert.fail("blocked app must be refused")
        } catch (e: ai.xianhuang.agent.core.access.AppAccessDenied) {
            assertEquals("app_blocked", e.code)
        }
        assertEquals(0, attempts)
    }

    @Test fun readsAndAppListWorkWithoutConnecting() = runTest {
        assertFalse(screen.snapshot().hasWindow)
        assertEquals(listOf("a.b" to "A"), screen.listApps())
        assertEquals(ActionResult.Failed("no_app_open"), screen.tapXY(1, 1))
        assertEquals(0, attempts)
        assertFalse(screen.acquired)
    }

    @Test fun launchingAnAppConnectsOrSaysWhy() = runTest {
        assertEquals(ActionResult.Failed(LazyPhoneScreen.PHONE_UNAVAILABLE, "手机操作助手没在运行"), screen.openApp("a.b"))
        assertFalse(screen.acquired)
        available = true
        assertTrue(screen.openApp("a.b") is ActionResult.Ok)
        assertTrue(screen.acquired)
        assertEquals(listOf("a.b"), opened)
        assertEquals(2, attempts)
    }

    /** 0.7.2.7 r3 公用机：询问卡上点了「这次不用」，动作要报 phone_declined（不再让模型发决策卡追问开通）。 */
    @Test fun declinedPhoneUseIsReportedAsDeclined() = runTest {
        val s = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }) { throw PhoneUnavailable("用户这次选择不开通手机操作。", declined = true) }
        assertEquals(ActionResult.Failed(LazyPhoneScreen.PHONE_DECLINED), s.openApp("a.b"))
        try {
            s.connect()
            org.junit.Assert.fail("connect must throw")
        } catch (e: PhoneUnavailable) {
            assertTrue(e.declined)
        }
    }

    /**
     * 0.6.14 A3x 复测 s1a:比价工具开副屏前经 [LazyPhoneScreen.connect] 接上,之后的 launch_app 用同一份屏、不再接第二次
     * (另接一份时第一块屏上比价打开的 App 算在「别的屏」,主屏再开报 app_in_use_by_other_task)。
     */
    @Test fun connectSharesTheSamePortWithLaterLaunches() = runTest {
        available = true
        assertTrue(screen.connect() === real)
        assertTrue(screen.acquired)
        assertTrue(screen.openApp("a.b") is ActionResult.Ok)
        assertEquals(1, attempts)
    }

    @Test fun connectSaysWhyWhenThePhoneIsUnavailable() = runTest {
        try {
            screen.connect()
            org.junit.Assert.fail("must throw")
        } catch (e: PhoneUnavailable) {
            assertEquals("手机操作助手没在运行", e.hint)
            // 比价工具里接不上手机抛的就是它:核心按 phone_unavailable 交回,不当晃儿内部错误(0.6.14 RC1 K12s s1_fail)
            assertTrue(e is ai.xianhuang.agent.core.tool.PhoneNotReady)
        }
        assertFalse(screen.acquired)
    }

    @Test fun bulkCalendarInsertReachesTheRealPort() = runTest {
        // 没转发时一直是接口默认的 not_supported(0.6.8 评测 calendar-event-train)
        available = true
        val r = screen.bulkCalendarInsert(listOf(ai.xianhuang.agent.core.uistate.SystemAction.AddCalendarEvent("t", 1L, 2L, false, null, null)))
        assertTrue(r.result is ActionResult.Ok)
        assertEquals(1, bulk)
    }
}
