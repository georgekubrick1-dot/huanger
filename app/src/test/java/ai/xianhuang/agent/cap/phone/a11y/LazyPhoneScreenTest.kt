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

    // ---------- 编辑桌面(phone_home_screen,ADR 0081):还没接上时申请主屏再接;接不上撤回;已接上的不改 ----------

    /** 记下主屏申请的每一次置位 / 撤回,和接手机那一刻申请是不是已经置上。 */
    private class MainScreen {
        val calls = mutableListOf<Boolean>()
        var requested = false
        var requestedAtAcquire: Boolean? = null
        val set: (Boolean) -> Unit = { calls += it; requested = it }
    }

    private fun homePort(result: ActionResult, homes: MutableList<String>): ScreenPort =
        Proxy.newProxyInstance(ScreenPort::class.java.classLoader, arrayOf(ScreenPort::class.java)) { _, m, args ->
            when (m.name) {
                "homeScreen" -> { homes += "home"; result }
                "openApp" -> { opened += args[0] as String; ActionResult.Ok() }
                else -> throw UnsupportedOperationException(m.name)
            }
        } as ScreenPort

    @Test fun homeScreenRequestsTheMainScreenBeforeConnecting() = runTest {
        val main = MainScreen()
        val homes = mutableListOf<String>()
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }, mainScreen = main.set) {
            attempts++
            main.requestedAtAcquire = main.requested
            homePort(ActionResult.Ok(), homes)
        }
        assertTrue(lazy.homeScreen() is ActionResult.Ok)
        // 申请在接手机之前置上(接的时候按前台模式接),接上后不撤回
        assertEquals(true, main.requestedAtAcquire)
        assertEquals(listOf(true), main.calls)
        assertEquals(1, attempts)
        assertTrue(lazy.acquired)
        // 再调只是回桌面:不重新接、不再动申请
        assertTrue(lazy.homeScreen() is ActionResult.Ok)
        assertEquals(listOf("home", "home"), homes)
        assertEquals(listOf(true), main.calls)
        assertEquals(1, attempts)
    }

    @Test fun homeScreenWithdrawsTheRequestWhenThePhoneCannotConnect() = runTest {
        val main = MainScreen()
        val homes = mutableListOf<String>()
        var busy = true
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }, mainScreen = main.set) {
            attempts++
            main.requestedAtAcquire = main.requested
            if (busy) throw PhoneUnavailable("主屏已被占用，或手机助手版本不支持前台模式")
            homePort(ActionResult.Ok(), homes)
        }
        assertEquals(ActionResult.Failed(LazyPhoneScreen.PHONE_UNAVAILABLE, "主屏已被占用，或手机助手版本不支持前台模式"), lazy.homeScreen())
        // 没接上:申请撤回,之后别的动作照旧按后台屏接
        assertEquals(listOf(true, false), main.calls)
        assertFalse(main.requested)
        assertFalse(lazy.acquired)
        busy = false
        assertTrue(lazy.openApp("a.b") is ActionResult.Ok)
        assertEquals(false, main.requestedAtAcquire)
        assertEquals(listOf(true, false), main.calls)
    }

    /** 复验3 13r_occB、s23_occB:主屏被别的任务占着是它自己的失败码,不是 phone_unavailable(那一码的说明是去开通助手 / 无障碍)。 */
    @Test fun mainScreenHeldByAnotherTaskHasItsOwnCode() = runTest {
        val busy = ai.xianhuang.agent.core.tool.PhoneNotReady.MAIN_SCREEN_BUSY
        var held = true
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }, mainScreen = { }) {
            if (held) throw PhoneUnavailable("", code = busy)
            throw PhoneUnavailable("手机操作助手没在运行")
        }
        assertEquals(ActionResult.Failed(busy), lazy.homeScreen())
        // 之后是一般的接不上:回到 phone_unavailable,不沿用上一次的码
        held = false
        assertEquals(ActionResult.Failed(LazyPhoneScreen.PHONE_UNAVAILABLE, "手机操作助手没在运行"), lazy.homeScreen())
    }

    /**
     * 复验3 honor_c3b:模型先 phone_launch_app 桌面程序的包。打不开,但不能因此把手机接到后台屏上
     * (接上了 phone_home_screen 就只能报 home_screen_needs_own_task):不接手机,报找不到并指到 phone_home_screen,之后还能申请主屏。
     */
    @Test fun openingTheLauncherAsAnAppDoesNotConnectThePhone() = runTest {
        val main = MainScreen()
        val homes = mutableListOf<String>()
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { listOf("a.b" to "A") }, mainScreen = main.set) {
            attempts++
            homePort(ActionResult.Ok(), homes)
        }
        assertEquals(ActionResult.Failed("app_not_found", LazyPhoneScreen.LAUNCHER_HINT), lazy.openApp("com.hihonor.android.launcher", false))
        assertEquals(ActionResult.Failed("app_not_found", LazyPhoneScreen.LAUNCHER_HINT), lazy.openApp("com.miui.home", false))
        assertEquals(0, attempts)
        assertTrue(lazy.homeScreen() is ActionResult.Ok)
        assertEquals(listOf(true), main.calls)
        // 装着的 App(名字里带 launcher 也一样)、别的找不到的包照旧去接
        val other = LazyPhoneScreen(1080, 2400, listApps = { listOf("x.launcher.pro" to "X") }, mainScreen = { }) { attempts++; real }
        assertTrue(other.openApp("x.launcher.pro", false) is ActionResult.Ok)
        assertEquals(2, attempts)
    }

    @Test fun homeScreenDoesNotSwitchScreensOnceConnected() = runTest {
        val main = MainScreen()
        val homes = mutableListOf<String>()
        // 已经在后台屏上接上的端口自己报不能中途换屏;这里只核对不再申请主屏、原样交回它的结果
        val needsOwnTask = ActionResult.Failed(ai.xianhuang.agent.core.uistate.HOME_NEEDS_OWN_TASK)
        val lazy = LazyPhoneScreen(1080, 2400, listApps = { emptyList() }, mainScreen = main.set) { attempts++; homePort(needsOwnTask, homes) }
        assertTrue(lazy.openApp("a.b") is ActionResult.Ok)
        assertEquals(needsOwnTask, lazy.homeScreen())
        assertTrue(main.calls.isEmpty())
        assertEquals(1, attempts)
    }

    @Test fun homeScreenIsUnsupportedWhereTheHostDoesNotOfferIt() = runTest {
        // 商店包、自检不给主屏申请:不接手机,直接不支持
        assertEquals(ActionResult.Failed("unsupported"), screen.homeScreen())
        assertEquals(0, attempts)
        // 没接上时拖动和别的屏上动作一样:还没有打开的 App
        assertEquals(ActionResult.Failed("no_app_open"), screen.drag(listOf(
            ai.xianhuang.agent.core.uistate.DragStroke.Point(1, 1, 0), ai.xianhuang.agent.core.uistate.DragStroke.Point(2, 2, 100))))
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
